package io.github.weicheng14159.einknfc.source

import android.graphics.Bitmap
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.image.Bitmaps
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The last picture loaded for each image source (photo, Bing, NASA), kept in memory and on disk. */
class ImageCache(private val dir: File) {
    class Entry(val bitmap: Bitmap, val caption: String, val savedAt: Long)

    private val memory = ConcurrentHashMap<Source, Entry>()

    operator fun get(source: Source): Entry? = memory[source] ?: restore(source)

    fun loaded(): Set<Source> = IMAGE_SOURCES.filter { get(it) != null }.toSet()

    fun put(source: Source, image: DailyImage) {
        val bitmap = Bitmaps.decode(image.bytes)
        imageFile(source).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        captionFile(source).writeText(image.caption)
        memory[source] = Entry(bitmap, image.caption, System.currentTimeMillis())
    }

    private fun restore(source: Source): Entry? {
        val file = imageFile(source)
        if (!file.exists()) return null
        return runCatching {
            Entry(
                Bitmaps.decode(file.readBytes()),
                captionFile(source).takeIf { it.exists() }?.readText().orEmpty(),
                file.lastModified(),
            )
        }.getOrNull()?.let { memory.putIfAbsent(source, it) ?: it }
    }

    private fun imageFile(source: Source) = File(dir, "${source.name.lowercase()}.jpg")
    private fun captionFile(source: Source) = File(dir, "${source.name.lowercase()}.txt")

    companion object {
        val IMAGE_SOURCES = listOf(Source.PHOTO, Source.BING, Source.NASA)
    }
}
