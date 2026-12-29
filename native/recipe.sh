# Sourced by musl/build.sh and jail/build.sh in an empty scratch folder: Alpine's musl recipe by hand,
# its sources checked against its sha512sums and its patches applied, in musl-$version, the current
# folder on return. Then abuild's flags from its default.conf. Env: ALPINE, MUSL_VERSION; work, the
# scratch folder.
get() { curl -fsSL -o "$2" "$1"; }

# GitHub's mirror of aports: gitlab.alpinelinux.org answers CI runners with a 418 bot challenge.
raw=https://raw.githubusercontent.com/alpinelinux/aports/$ALPINE-stable/main/musl
get "$raw/APKBUILD" APKBUILD
version=$(sed -n 's/^pkgver=//p' APKBUILD)
release=$(sed -n 's/^pkgrel=//p' APKBUILD)
[[ "$version-r$release" = "$MUSL_VERSION" ]] || { echo "aports has $version-r$release, pinned $MUSL_VERSION"; exit 1; }
# A block of the recipe, one word per line: source= or sha512sums=.
block() { sed -n "/^$1=\"/,/\"/p" APKBUILD | sed "s/^$1=//" | tr -d '"' | sed 's/^[[:space:]]*//' | grep .; }
files=$(block source | grep -v '://')
for f in $files; do get "$raw/$f" "$f"; done
tarball=musl-$version.tar.gz
# The Alpine mirror first: musl.libc.org refuses connections some days.
get "https://distfiles.alpinelinux.org/distfiles/v$ALPINE/$tarball" "$tarball" ||
    get "https://musl.libc.org/releases/$tarball" "$tarball"
block sha512sums > sums
sha512sum -c sums > sums.log || { cat sums.log; exit 1; }

tar -xzf "$tarball"
cd "musl-$version"
for f in $files; do [[ $f = *.patch ]] && patch -p1 -s -i "../$f"; done

# abuild's default.conf, less the -O the recipe drops so musl picks its own.
# The scratch folder's name reaches the debug info and through it the build ID: mapped away, two
# runs give the same bytes.
export CFLAGS="-fstack-clash-protection -Wformat -Werror=format-security -ffile-prefix-map=$work=/build"
export LDFLAGS="-Wl,--as-needed,-O1,--sort-common -Wl,-z,pack-relative-relocs \
-Wl,-z,max-page-size=16384 -Wl,-soname,libc.musl-aarch64.so.1"
