package io.github.weicheng14159.einknfc.collection

import java.io.File
import java.io.InputStream

/** A named set of pictures kept in the app's private storage. */
data class PhotoCollection(val name: String, val images: List<File>)

/**
 * Collections live as folders under [root]; each image is a file in its folder. Images are copied in,
 * so the collection keeps working after the original files move or a picker permission lapses.
 */
class CollectionStore(private val root: File) {

    fun list(): List<PhotoCollection> =
        (root.listFiles()?.filter { it.isDirectory } ?: emptyList())
            .sortedWith(compareBy(NaturalOrder) { it.name })
            .map { PhotoCollection(it.name, images(it)) }

    fun get(name: String): PhotoCollection? =
        File(root, name).takeIf { it.isDirectory && it.parentFile == root }?.let { PhotoCollection(it.name, images(it)) }

    /** Every image of the [enabled] collections (all collections when empty), in display order. */
    fun rotation(enabled: Set<String>): List<File> =
        list().filter { enabled.isEmpty() || it.name in enabled }.flatMap { it.images }

    /**
     * Adds one image to collection [name] (created if needed) and returns the stored file.
     * Re-importing an identical file under the same name is a no-op, so importing a folder twice
     * doesn't duplicate it; a different file with a clashing name gets a "-2" suffix.
     */
    fun add(name: String, fileName: String, data: InputStream): File {
        val dir = File(root, safeName(name)).apply { mkdirs() }
        val wanted = safeName(fileName)
        val partial = File(dir, ".$wanted.part")
        try {
            partial.outputStream().use { data.copyTo(it) }
            val existing = File(dir, wanted)
            if (existing.isFile && sameContent(existing, partial)) return existing
            val target = uniqueFile(dir, wanted)
            if (!partial.renameTo(target)) throw java.io.IOException("Couldn't save ${target.name}")
            return target
        } finally {
            partial.delete()
        }
    }

    private fun sameContent(a: File, b: File): Boolean =
        a.length() == b.length() && a.readBytes().contentEquals(b.readBytes())

    fun delete(name: String): Boolean {
        val dir = File(root, name)
        return dir.parentFile == root && dir.isDirectory && dir.deleteRecursively()
    }

    private fun images(dir: File): List<File> =
        (dir.listFiles()?.filter { it.isFile && isImageName(it.name) } ?: emptyList())
            .sortedWith(compareBy(NaturalOrder) { it.name })

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var n = 2
        while (candidate.exists()) {
            val dot = name.lastIndexOf('.')
            candidate = if (dot > 0) File(dir, "${name.substring(0, dot)}-$n${name.substring(dot)}") else File(dir, "$name-$n")
            n++
        }
        return candidate
    }

    companion object {
        private val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

        fun isImageName(name: String): Boolean =
            !name.startsWith(".") && name.substringAfterLast('.', "").lowercase() in EXTENSIONS

        /** A file/folder name that is safe on disk: no separators, no leading dots, at most 80 chars. */
        fun safeName(name: String): String {
            val cleaned = name.trim().replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trimStart('.', ' ').take(80).trimEnd()
            return cleaned.ifEmpty { "Photos" }
        }
    }
}

/** Orders "page_2" before "page_10", case-insensitively. */
object NaturalOrder : Comparator<String> {
    private val chunks = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val ca = chunks.findAll(a.lowercase()).map { it.value }.toList()
        val cb = chunks.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ca.size, cb.size)) {
            val x = ca[i]
            val y = cb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                compareValuesBy(x, y, { it.trimStart('0').length }, { it.trimStart('0') })
            } else {
                x.compareTo(y)
            }
            if (c != 0) return c
        }
        return ca.size.compareTo(cb.size).takeIf { it != 0 } ?: a.compareTo(b)
    }
}
