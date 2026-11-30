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

    fun get(name: String): PhotoCollection? = dir(name)?.let { PhotoCollection(it.name, images(it)) }

    /**
     * Every image of the [enabled] collections, in display order. Names that no longer exist are
     * ignored; if none of the enabled names exist (or none are given), every collection is used.
     */
    fun rotation(enabled: Set<String>): List<File> {
        val all = list()
        val chosen = all.filter { it.name in enabled }.ifEmpty { all }
        return chosen.flatMap { it.images }
    }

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
            // An identical copy under this name or one of its "-N" variants means it's already here.
            candidates(dir, wanted).takeWhile { it.exists() }.firstOrNull { it.isFile && sameContent(it, partial) }?.let { return it }
            val target = candidates(dir, wanted).first { !it.exists() }
            if (!partial.renameTo(target)) throw java.io.IOException("Couldn't save ${target.name}")
            return target
        } finally {
            partial.delete()
        }
    }

    private fun sameContent(a: File, b: File): Boolean =
        a.length() == b.length() && a.readBytes().contentEquals(b.readBytes())

    fun delete(name: String): Boolean = dir(name)?.deleteRecursively() ?: false

    /** The folder of collection [name], only if it is a real collection directly under [root]. */
    private fun dir(name: String): File? {
        if (name != safeName(name)) return null
        val dir = File(root, name)
        return dir.takeIf { it.isDirectory && it.canonicalFile.parentFile == root.canonicalFile }
    }

    private fun images(dir: File): List<File> =
        (dir.listFiles()?.filter { it.isFile && isImageName(it.name) } ?: emptyList())
            .sortedWith(compareBy(NaturalOrder) { it.name })

    /** name.jpg, name-2.jpg, name-3.jpg, … */
    private fun candidates(dir: File, name: String): Sequence<File> {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return generateSequence(1) { it + 1 }.map { n -> File(dir, if (n == 1) name else "$stem-$n$ext") }
    }

    companion object {
        private val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

        fun isImageName(name: String): Boolean =
            !name.startsWith(".") && name.substringAfterLast('.', "").lowercase() in EXTENSIONS

        private const val MAX_NAME = 80

        /**
         * A file/folder name that is safe on disk: no separators, no leading dots, at most 80 chars.
         * Long names are shortened in the stem so the extension survives.
         */
        fun safeName(name: String): String {
            val cleaned = name.trim().replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trimStart('.', ' ').trimEnd()
            if (cleaned.isEmpty()) return "Photos"
            if (cleaned.length <= MAX_NAME) return cleaned
            val dot = cleaned.lastIndexOf('.')
            val ext = if (dot > 0 && cleaned.length - dot <= 6) cleaned.substring(dot) else ""
            return cleaned.take(MAX_NAME - ext.length).trimEnd() + ext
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
