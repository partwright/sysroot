package ink.partwright.sysroot

/**
 * The loader's root slot (native/musl/android.h): 256 bytes of its data that hold a marker in the
 * build and the sysroot's path in an app's copy, so one loader serves every app (docs/loader.md).
 */
object RootSlot {
    const val MARKER = "@SYSROOT-ROOT-SLOT@"

    /** ANDROID_ROOT_MAX: the path and its NUL. */
    const val SIZE = 256

    /** [loader] with [root] written over the marker, NUL-padded to the slot's end. */
    fun write(loader: ByteArray, root: String): ByteArray {
        require(root.startsWith("/")) { "the root must be absolute: $root" }
        val path = root.toByteArray()
        require(path.size < SIZE) { "the root is ${path.size} bytes, the loader's slot holds ${SIZE - 1}: $root" }
        val at = find(loader)
        return loader.copyOf().also { out ->
            out.fill(0, at, at + SIZE)
            path.copyInto(out, at)
        }
    }

    /** The slot's offset; a loader without exactly one marker is not ours, or was written already. */
    fun find(loader: ByteArray): Int {
        val marker = MARKER.toByteArray()
        val hits = (0..loader.size - marker.size).filter { at ->
            loader[at] == marker[0] && marker.indices.all { loader[at + it] == marker[it] }
        }
        if (hits.size != 1) throw VerificationException("the loader has ${hits.size} root slots, not one: not our musl")
        check(hits[0] + SIZE <= loader.size) { "the loader ends inside its root slot" }
        return hits[0]
    }
}
