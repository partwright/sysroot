package ink.partwright.sysroot

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A stand-in for the built loader: bytes around one blank root slot. */
internal fun fakeLoader(): ByteArray =
    "head".toByteArray() + RootSlot.MARKER.toByteArray() + ByteArray(RootSlot.SIZE) + "tail".toByteArray()

class SysrootTest {
    private val base = Files.createTempDirectory("sysroot").toFile()
    private val native = File(base, "native").apply { mkdirs() }
    private val root = File(base, "root")

    init {
        File(native, LOADER_SOURCE).writeBytes(fakeLoader())
    }

    @Test
    fun `the installed loader names this root in its slot, and nothing else changes`() {
        val sysroot = Sysroot(root, native, { listOf("10.0.0.1") })
        sysroot.prepare()
        val installed = sysroot.loader.readBytes()
        val at = "head".length
        assertEquals(root.path, String(installed, at, root.path.length))
        assertEquals(0, installed[at + root.path.length].toInt())
        assertEquals(fakeLoader().size, installed.size)
        assertContentEquals("tail".toByteArray(), installed.copyOfRange(installed.size - 4, installed.size))
        assertTrue(sysroot.loader.canExecute())
    }

    @Test
    fun `a loader without the slot is refused`() {
        File(native, LOADER_SOURCE).writeText("not ours")
        assertFailsWith<VerificationException> { Sysroot(root, native, { listOf("10.0.0.1") }).prepare() }
        assertFalse(File(root, "lib/ld-musl-aarch64.so.1").exists())
    }

    @Test
    fun `a root longer than the slot is refused`() {
        val long = File("/" + "a".repeat(RootSlot.SIZE))
        assertFailsWith<IllegalArgumentException> { RootSlot.write(fakeLoader(), long.path) }
    }

    @Test
    fun `prepare writes the resolvers, the library path, the passwd entry and the private run folder`() {
        val home = File(base, "tools")
        val sysroot = Sysroot(root, native, { listOf("10.0.0.1", "fe80::1%wlan0") }, uid = 1_010_123, passwdHome = home)
        sysroot.prepare()
        assertEquals("nameserver 10.0.0.1\nnameserver fe80::1\n", sysroot.resolvConf.readText())
        val paths = File(root, "etc/ld-musl-aarch64.path").readLines()
        assertEquals(listOf(File(root, "lib").path, File(root, "usr/lib").path), paths)
        assertEquals("u10_a123:x:1010123:1010123::$home:${File(root, "bin/sh")}\n", sysroot.passwd.readText())
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(sysroot.run.toPath())))
        assertTrue(sysroot.shm.isDirectory && home.isDirectory)
    }

    @Test
    fun `no resolvers is no network`() {
        assertFailsWith<NoNetworkException> { Sysroot(root, native, { emptyList() }).prepare() }
    }

    @Test
    fun `sh is bash, else zsh, else nothing, so Android's own answers`() {
        val sysroot = Sysroot(root, native, { emptyList() })
        val sh = File(root, "bin/sh").toPath()
        fun shell(name: String) = File(root, "bin/$name").apply { parentFile.mkdirs() }.apply { writeText(name) }
        sysroot.linkSh()
        assertFalse(Files.isSymbolicLink(sh))
        shell("zsh").setExecutable(true)
        sysroot.linkSh()
        assertEquals("zsh", Files.readSymbolicLink(sh).toString())
        shell("bash").setExecutable(true)
        sysroot.linkSh()
        assertEquals("bash", Files.readSymbolicLink(sh).toString())
        listOf("bash", "zsh").forEach { File(root, "bin/$it").delete() }
        sysroot.linkSh()
        assertFalse(Files.isSymbolicLink(sh))
    }

    @Test
    fun `C++ headers come before libc's, for include_next`() {
        val include = File(root, "usr/include")
        val cxx = File(include, "c++/14.2.0")
        val dirs = listOf(cxx, File(cxx, "aarch64-alpine-linux-musl"), File(cxx, "backward"), include)
        dirs.forEach { it.mkdirs() }
        File(include, "c++/9").mkdirs()
        val env = Sysroot(root, native, { emptyList() }).environment()
        assertEquals(dirs.joinToString(":") { it.path }, env["CPLUS_INCLUDE_PATH"])
    }

    @Test
    fun `PATH is the home's, then the tree's, then Android's`() {
        val home = File(base, "home")
        val path = Sysroot(root, native, { emptyList() }).environment(home).getValue("PATH").split(':')
        val tree = listOf("usr/local/bin", "usr/bin", "bin").map { File(root, it).path }
        assertEquals(listOf(File(home, ".local/bin").path) + tree + "/system/bin", path)
    }

    @Test
    fun `TZ is the zone's file, rewritten when stale, and tzdata's own wins`() {
        val sysroot = Sysroot(root, native, { emptyList() }, zone = { ZoneId.of("Europe/Berlin") })
        val own = File(root, "etc/zoneinfo/Europe/Berlin")
        assertEquals(own.path, sysroot.environment()["TZ"])
        val written = own.readBytes()
        own.writeText("last year's rule")
        sysroot.environment()
        assertContentEquals(written, own.readBytes())
        assertEquals(listOf("Berlin"), own.parentFile.list().orEmpty().toList())
        val packaged = File(root, "usr/share/zoneinfo/Europe/Berlin").apply { parentFile.mkdirs() }
        packaged.writeText("TZif2")
        assertEquals(packaged.path, sysroot.environment()["TZ"])
    }

    @Test
    fun `zsh finds its functions in the tree, not in usr`() {
        val sysroot = Sysroot(root, native, { emptyList() })
        assertEquals(null, sysroot.environment()["FPATH"])
        listOf("usr/share/zsh/site-functions", "usr/share/zsh/functions/Zle").forEach { File(root, it).mkdirs() }
        assertEquals(
            listOf("usr/share/zsh/site-functions", "usr/share/zsh/functions/Zle").joinToString(":") {
                File(root, it).path
            },
            sysroot.environment()["FPATH"]
        )
    }

    @Test
    fun `the bundled keys load`() {
        AlpineKeys.trust()
    }

    @Test
    fun `a lock needs its patchelf group`() {
        assertFailsWith<IllegalArgumentException> { PackageLock.parse("branch v3.24\npython main python3\n") }
        val lock = PackageLock.parse("# c\nbranch v3.24\npython main python3\npatchelf main patchelf\n")
        assertEquals(listOf(LockedPackage("main", "python3")), lock.groups["python"])
    }

    private val stock = "/lib/ld-musl-aarch64.so.1"
    private val tools = File(base, "toolchain/bin").apply { mkdirs() }

    private fun program(name: String, interpreter: String) = File(tools, name).apply {
        writeBytes(fakeElf(true, interpreter))
        setExecutable(true)
    }

    private fun patching(vararg folders: File) =
        Sysroot(root, native, { emptyList() }, patchFolders = { folders.toList() })

    private fun Sysroot.patched() = patchPrograms { programs ->
        programs.forEach {
            check("broken" !in it.name) { "patchelf failed" }
            it.writeBytes(fakeElf(true, loader.path))
        }
    }

    private fun havePatchelf() = File(root, "usr/bin/patchelf").apply { parentFile.mkdirs() }.writeText("x")

    @Test
    fun `programs naming the stock loader get ours, others and links stay`() {
        havePatchelf()
        val rustc = program("rustc", stock)
        val glibc = program("glibc", "/lib/ld-linux-aarch64.so.1")
        val data = File(tools, "notes").apply { writeBytes(fakeElf(true, stock)) }
        val outside = File(base, "outside").apply { writeBytes(fakeElf(true, stock)) }.apply { setExecutable(true) }
        Files.createSymbolicLink(File(tools, "link").toPath(), outside.toPath())
        val sysroot = patching(tools, File(base, "absent"))
        assertEquals(emptyMap(), sysroot.patched())
        assertEquals(sysroot.loader.path, interpreter(rustc))
        assertTrue(rustc.canExecute())
        assertEquals("/lib/ld-linux-aarch64.so.1", interpreter(glibc))
        assertEquals(listOf(stock, stock), listOf(data, outside).map { interpreter(it) })
    }

    @Test
    fun `a program that cannot be patched is named and left whole, the rest are patched`() {
        havePatchelf()
        val broken = program("broken", stock)
        val cargo = program("cargo", stock)
        val sysroot = patching(tools)
        assertEquals(setOf(broken), sysroot.patched().keys)
        assertEquals(stock, interpreter(broken))
        assertEquals(sysroot.loader.path, interpreter(cargo))
        assertEquals(setOf("broken", "cargo"), tools.list().orEmpty().toSet())
    }

    @Test
    fun `no folders, or no patchelf yet, patches nothing`() {
        val rustc = program("rustc", stock)
        assertEquals(emptyMap(), patching(tools).patched())
        havePatchelf()
        assertEquals(emptyMap(), patching().patched())
        assertEquals(stock, interpreter(rustc))
    }
}
