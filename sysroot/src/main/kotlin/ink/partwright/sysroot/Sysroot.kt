package ink.partwright.sysroot

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.ZoneId

/** The Alpine-shaped tree an app's programs run from (docs/design.md); open for app variables. */
open class Sysroot(
    /** Absolute, at most 255 bytes: the loader's root slot holds it. */
    val root: File,
    private val nativeDir: File,
    private val resolvers: () -> List<String>,
    /** For the passwd entry getpwuid answers from; null writes none, as JVM tests do. */
    private val uid: Int? = null,
    private val passwdHome: File? = null,
    /** Folders whose programs [patchPrograms] may rewrite; empty, the default, leaves every program as it came. */
    internal val patchFolders: () -> List<File> = { emptyList() },
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    val loader = File(root, "lib/ld-musl-aarch64.so.1")
    val resolvConf = File(root, "etc/resolv.conf")

    /** Private (0700) sockets and runtime files: some programs refuse a shared directory. */
    val run = File(root, "run")

    /** Named semaphores and shared memory, as our musl finds them: Android has no /dev/shm. */
    val shm = File(root, "dev/shm")

    /** Our musl reads it for `/etc/passwd`: ssh exits without an entry and finds `~/.ssh` only there. */
    val passwd = File(root, "etc/passwd")
    private val libraryPath = File(root, "etc/ld-musl-aarch64.path")
    private val npmrc = File(root, "usr/etc/npmrc")

    open fun prepare() {
        listOfNotNull(loader.parentFile, resolvConf.parentFile, run, shm, passwdHome).forEach { it.mkdirs() }
        Files.setPosixFilePermissions(run.toPath(), PosixFilePermissions.fromString("rwx------"))
        installLoader()
        // musl reads this beside its own `../etc` when started as the interpreter or by path.
        libraryPath.writeText("${File(root, "lib")}\n${File(root, "usr/lib")}\n")
        uid?.let { passwd.writeText(passwdLine(it, passwdHome ?: root, File(root, "bin/sh"))) }
        val servers = resolvers()
        if (servers.isEmpty()) throw NoNetworkException()
        resolvConf.writeText(resolvConfText(servers))
        linkSh()
    }

    private fun installLoader() {
        val wanted = RootSlot.write(File(nativeDir, LOADER_SOURCE).readBytes(), root.path)
        if (loader.exists() && digest(loader.readBytes()).contentEquals(digest(wanted))) return
        val part = File(loader.path + ".part")
        part.writeBytes(wanted)
        // Renamed into place: a running program may exec it at any moment.
        check(part.setExecutable(true, true) && part.renameTo(loader)) { "cannot install $loader" }
    }

    /** What our musl runs for `/bin/sh`: bash, else zsh, which reads sh by that name, else Android's mksh. */
    fun linkSh() {
        val link = File(root, "bin/sh").toPath()
        val shell = listOf("bash", "zsh").firstOrNull { File(root, "bin/$it").canExecute() }
        if (shell == null) {
            Files.deleteIfExists(link)
            return
        }
        if (Files.isSymbolicLink(link) && Files.readSymbolicLink(link).toString() == shell) return
        val part = File(root, "bin/sh.part").toPath()
        Files.deleteIfExists(part)
        Files.createSymbolicLink(part, Paths.get(shell))
        Files.move(part, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun missingLibraries(sonames: List<String>): List<String> =
        sonames.filterNot { name -> listOf("lib", "usr/lib").any { File(root, "$it/$name").exists() } }

    fun shell(): File? = File(root, "bin/zsh").takeIf { it.canExecute() }

    protected open fun caBundle(certs: File): File = certs

    protected open fun path(home: File?): List<File> =
        listOfNotNull(home?.let { File(it, ".local/bin") }) + systemPath()

    protected fun systemPath(): List<File> = listOf("usr/local/bin", "usr/bin", "bin").map { File(root, it) }

    open fun environment(home: File? = null): Map<String, String> {
        val certs = File(root, "etc/ssl/certs/ca-certificates.crt")
        val icu = File(root, "usr/share/icu").listFiles { f -> f.isDirectory }?.maxByOrNull { it.name }
        return buildMap {
            put("PATH", path(home).joinToString(":") { it.path } + ":/system/bin")
            // Only once a package brought the bundle: some programs refuse to start on a missing file.
            if (certs.exists()) {
                val bundle = caBundle(certs)
                listOf("SSL_CERT_FILE", "CURL_CA_BUNDLE", "GIT_SSL_CAINFO").forEach { put(it, bundle.path) }
            }
            // The tree's /usr, named as Termux does; programs that know Termux stop a path walk above it.
            put("PREFIX", File(root, "usr").path)
            put("XDG_RUNTIME_DIR", run.path)
            put("TZ", localZone().path)
            // gcc names /usr/include and /usr/lib, which Android lacks, for libc's headers and crt files.
            put("C_INCLUDE_PATH", File(root, "usr/include").path)
            put("LIBRARY_PATH", File(root, "usr/lib").path)
            cplusIncludePath()?.let { put("CPLUS_INCLUDE_PATH", it) }
            put("GIT_EXEC_PATH", File(root, "usr/libexec/git-core").path)
            put("GIT_TEMPLATE_DIR", File(root, "usr/share/git-core/templates").path)
            put("TERMINFO_DIRS", "${File(root, "usr/share/terminfo")}:${File(root, "etc/terminfo")}")
            // Alpine's npm names /etc/npmrc and /usr/local in its builtin config.
            put("npm_config_globalconfig", npmrc.path)
            put("npm_config_prefix", File(root, "usr/local").path)
            icu?.let { put("ICU_DATA", it.path) }
            zshFunctions()?.let { put("FPATH", it) }
            // uv looks for musl's loader in /lib to pick a download and finds none: the sysroot's Python only.
            put("UV_PYTHON_PREFERENCE", "only-system")
            put("UV_PYTHON_DOWNLOADS", "never")
            // Go's own resolver reads /etc/resolv.conf, which Android lacks; musl's reads ours.
            put("GODEBUG", "netdns=cgo")
        }
    }

    /** The tzdata package's file, else our own (docs/android.md). */
    private fun localZone(): File {
        val zone = zone()
        val packaged = File(root, "usr/share/zoneinfo/${zone.id}")
        if (packaged.isFile) return packaged
        val own = File(root, "etc/zoneinfo/${zone.id}")
        val bytes = zoneFile(zone)
        if (own.isFile && own.readBytes().contentEquals(bytes)) return own
        own.parentFile.mkdirs()
        // Renamed into place, each writer its own part: sessions start at once and running programs read it.
        val part = Files.createTempFile(own.parentFile.toPath(), own.name, ".part")
        Files.write(part, bytes)
        Files.move(part, own.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return own
    }

    /** g++'s headers before libc's: `<cstdlib>` reaches `<stdlib.h>` by `#include_next`. */
    private fun cplusIncludePath(): String? {
        val include = File(root, "usr/include")
        val versions = File(include, "c++").listFiles { f -> f.isDirectory }.orEmpty()
        val cxx = versions.maxByOrNull { it.name.substringBefore('.').toIntOrNull() ?: -1 } ?: return null
        val triple = cxx.listFiles { f -> f.isDirectory && f.name.endsWith(MUSL_TRIPLE_SUFFIX) }.orEmpty()
        val dirs = listOf(cxx) + triple + File(cxx, "backward") + include
        return dirs.filter { it.isDirectory }.joinToString(":") { it.path }
    }

    /** zsh names /usr in its built-in function path; our musl maps its modules, which it takes from no variable. */
    private fun zshFunctions(): String? {
        val share = File(root, "usr/share/zsh").takeIf { it.isDirectory } ?: return null
        val functions = File(share, "functions").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }
        return (listOf(File(share, "site-functions"), File(share, "vendor-completions")) + functions)
            .filter { it.isDirectory }
            .joinToString(":") { it.path }
    }

    fun configureNpm(ignoreScripts: Boolean) {
        npmrc.parentFile.mkdirs()
        npmrc.writeText("ignore-scripts=$ignoreScripts\n")
    }
}

/** No active network, or one without DNS servers: a state to show and wait out, not a bug. */
class NoNetworkException : IOException("no network: the active network has no DNS servers")

/** The loader's name in jniLibs, so Android extracts it into nativeLibraryDir. */
const val LOADER_SOURCE = "libldmusl.so"

/** musl reads at most three nameservers; a scope suffix (`%wlan0`) is not part of its syntax. */
fun resolvConfText(servers: List<String>): String =
    servers.map { it.substringBefore('%') }.distinct().take(MAX_NAMESERVERS).joinToString("") { "nameserver $it\n" }

private const val MAX_NAMESERVERS = 3

/** The app's one passwd entry, named as bionic names it; ssh takes `~` from here, never from `HOME`. */
fun passwdLine(uid: Int, home: File, shell: File): String {
    val name = "u${uid / PER_USER_RANGE}_a${uid % PER_USER_RANGE - FIRST_APPLICATION_UID}"
    return "$name:x:$uid:$uid::${home.path}:${shell.path}\n"
}

private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

private const val PER_USER_RANGE = 100_000
private const val FIRST_APPLICATION_UID = 10_000

private const val MUSL_TRIPLE_SUFFIX = "-linux-musl"
