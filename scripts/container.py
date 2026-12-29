#!/usr/bin/env python3
"""Runs an Alpine-based Docker image inside an Android app, with no root, daemon or tracer.

container.py pull IMAGE DIR          Docker Hub's linux/arm64 image, unpacked into DIR
container.py run DIR [CMD [ARG]...]  its entrypoint, with CMD in place of the image's own

DIR cannot be moved once pulled. The loader comes from build/loader, else from this version's release.
This maps paths, it does not isolate: a container has the app's rights, files and network
(docs/containers.md).
"""

import hashlib
import io
import json
import os
import re
import shutil
import sys
import tarfile
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
RELEASES = "https://github.com/partwright/sysroot/releases/download"
HUB = "https://registry-1.docker.io/v2"
AUTH = "https://auth.docker.io/token?service=registry.docker.io&scope=repository:{}:pull"
MANIFESTS = ", ".join(
    f"application/vnd.{kind}+json"
    for kind in (
        "oci.image.index.v1",
        "docker.distribution.manifest.list.v2",
        "oci.image.manifest.v1",
        "docker.distribution.manifest.v2",
    )
)
LOADER = "libldjail.so"
MUSL = "lib/ld-musl-aarch64.so.1"
# The kernel's own trees: a link into one stays as it is.
SHARED = ("/proc", "/sys", "/dev")


class Unauthorized(urllib.request.HTTPRedirectHandler):
    """Drops the registry's token on the way to the blob store, which refuses a request with it."""

    def redirect_request(self, *args):
        request = super().redirect_request(*args)
        request.headers.pop("Authorization", None)
        return request


def check(data: bytes, digest: str) -> bytes:
    if "sha256:" + hashlib.sha256(data).hexdigest() != digest:
        sys.exit(f"container: {digest} does not match its content")
    return data


def pull(image: str, dest: Path) -> None:
    if dest.exists():
        sys.exit(f"container: {dest} exists")
    name, _, tag = image.partition(":")
    name = name if "/" in name else f"library/{name}"
    if "@" in image or "." in name.split("/")[0]:
        sys.exit("container: Docker Hub names only, as alpine:3.24 or user/image:tag")
    token = json.load(urllib.request.urlopen(AUTH.format(name)))["token"]
    opener = urllib.request.build_opener(Unauthorized)

    def get(path: str) -> bytes:
        headers = {"Authorization": f"Bearer {token}", "Accept": MANIFESTS}
        return opener.open(urllib.request.Request(f"{HUB}/{name}/{path}", headers=headers), timeout=120).read()

    manifest = json.loads(get(f"manifests/{tag or 'latest'}"))
    if "manifests" in manifest:
        digest = next((m["digest"] for m in manifest["manifests"] if platform(m) == ("linux", "arm64")), None)
        if not digest:
            sys.exit(f"container: {image} has no linux/arm64 build")
        manifest = json.loads(check(get(f"manifests/{digest}"), digest))
    root = dest.resolve() / "rootfs"
    root.mkdir(parents=True)
    config = manifest["config"]["digest"]
    (dest / "config.json").write_bytes(check(get(f"blobs/{config}"), config))
    for layer in manifest["layers"]:
        unpack(check(get(f"blobs/{layer['digest']}"), layer["digest"]), root)
    if not os.path.lexists(root / MUSL):
        sys.exit(f"container: {image} is not built on musl; only Alpine-based images run here")
    place_loader(root)
    print(f"container: {image}, {len(manifest['layers'])} layers in {dest}")


def platform(entry: dict) -> tuple[str, str]:
    return entry["platform"]["os"], entry["platform"]["architecture"]


def inside(root: Path, name: str) -> Path:
    path = root / name
    if not path.parent.resolve().is_relative_to(root):
        sys.exit(f"container: the image writes outside its root: {name}")
    return path


def remove(path: Path) -> None:
    if path.is_dir() and not path.is_symlink():
        shutil.rmtree(path)
    else:
        path.unlink(missing_ok=True)


def unpack(data: bytes, root: Path) -> None:
    with tarfile.open(fileobj=io.BytesIO(data)) as tar:
        for member in tar:
            if Path(member.name) == Path(".") or member.isdev():
                continue
            path = inside(root, member.name)
            if path.name == ".wh..wh..opq":
                for child in path.parent.iterdir():
                    remove(child)
            elif path.name.startswith(".wh."):
                remove(path.with_name(path.name.removeprefix(".wh.")))
            else:
                place(tar, member, path, root)


def place(tar: tarfile.TarFile, member: tarfile.TarInfo, path: Path, root: Path) -> None:
    if not (member.isdir() and path.is_dir()):
        remove(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    if member.issym():
        # The kernel follows a link from Android's root, so an absolute one names the container's.
        target = member.linkname
        inward = target.startswith("/") and not f"{target}/".startswith(tuple(f"{top}/" for top in SHARED))
        path.symlink_to(f"{root}{target}" if inward else target)
    elif member.islnk():
        # SELinux refuses hard links in app storage.
        shutil.copy2(inside(root, member.linkname), path, follow_symlinks=False)
    else:
        member.mode |= 0o700 if member.isdir() else 0o600
        tar.extract(member, root, filter="tar")


def place_loader(root: Path) -> None:
    """The loader with this root over its marker, as RootSlot.kt does for the sysroot's."""
    header = (REPO / "native/jail/jail.h").read_text()
    marker = re.search(r'JAIL_ROOT_MARKER "(.*)"', header)[1].encode()
    size = int(re.search(r"JAIL_ROOT_MAX (\d+)", header)[1])
    value = os.fsencode(root) + b"\0"
    if len(value) > size:
        sys.exit(f"container: {root} is longer than {size - 1} bytes")
    data = loader()
    if data.count(marker) != 1:
        sys.exit("container: the loader holds no root marker")
    at = data.index(marker)
    placed = root / ".rt/ld.so"
    placed.parent.mkdir()
    placed.write_bytes(data[:at] + value + data[at + len(value) :])
    placed.chmod(0o755)
    (root / "dev/shm").mkdir(parents=True, exist_ok=True)


def loader() -> bytes:
    built = REPO / "build/loader" / LOADER
    if built.exists():
        return built.read_bytes()
    version = re.search(r'^version = "(.*)"', (REPO / "sysroot/build.gradle.kts").read_text(), re.M)[1]
    release = f"{RELEASES}/v{version}"
    sums = urllib.request.urlopen(f"{release}/SHA256SUMS").read().decode()
    digest = next(line.split()[0] for line in sums.splitlines() if line.endswith(LOADER))
    return check(urllib.request.urlopen(f"{release}/{LOADER}").read(), f"sha256:{digest}")


def run(dest: Path, command: list[str]) -> None:
    root = dest.resolve() / "rootfs"
    config = json.loads((dest / "config.json").read_text()).get("config") or {}
    argv = (config.get("Entrypoint") or []) + (command or config.get("Cmd") or [])
    if not argv:
        sys.exit("container: the image names no command, so give one")
    if os.path.exists("/etc/resolv.conf"):
        resolvers = Path("/etc/resolv.conf").read_bytes()
        remove(root / "etc/resolv.conf")
        (root / "etc/resolv.conf").write_bytes(resolvers)
    env = {"HOME": "/root", "TERM": os.environ.get("TERM", "xterm")}
    env |= {key: value for key, value in os.environ.items() if key.lower() in ("http_proxy", "https_proxy", "no_proxy")}
    env |= dict(entry.split("=", 1) for entry in config.get("Env") or [])
    folder = root / (config.get("WorkingDir") or "/").lstrip("/")
    folder.mkdir(parents=True, exist_ok=True)
    os.chdir(folder)
    # env looks the command up on the container's PATH and runs a script as well as a program.
    os.execve(root / ".rt/ld.so", ["ld.so", "--argv0", "env", "--", "/usr/bin/env", *argv], env)


match sys.argv[1:]:
    case ["pull", image, dest]:
        pull(image, Path(dest))
    case ["run", dest, *command]:
        run(Path(dest), command)
    case _:
        sys.exit(__doc__)
