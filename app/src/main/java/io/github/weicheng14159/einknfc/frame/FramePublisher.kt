package io.github.weicheng14159.einknfc.frame

import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.collection.CollectionStore
import io.github.weicheng14159.einknfc.render.PageBuilder
import java.io.File
import java.io.IOException

/** What a publish did: the frame's state afterwards, the playlist length and how many frames were uploaded. */
data class PublishResult(val status: FrameStatus, val frames: Int, val uploaded: Int) {
    /** The settings with the panel size the frame reported, so later pages are drawn to fit it. */
    fun applyTo(s: Settings): Settings = s.copy(frameWidth = status.width, frameHeight = status.height)
}

/**
 * Renders the selected source for the Wi-Fi frame and sends it. The phone does all the drawing; the
 * Pi only stores ready 1-bit frames and cycles them.
 */
class FramePublisher(
    private val builder: PageBuilder,
    private val collections: CollectionStore,
    private val frameCache: File,
) {
    /**
     * Sends the current source to the frame. A collection becomes a rotating playlist; any other source
     * becomes a single static frame. [progress] gets (uploaded, toUpload).
     */
    fun publish(s: Settings, api: FrameApi, progress: (Int, Int) -> Unit = { _, _ -> }): PublishResult {
        val status = api.status()
        val sized = s.copy(frameWidth = status.width, frameHeight = status.height)
        val pages = pages(sized)
        var uploaded = 0
        val result = FrameSync.push(api, pages, sized.rotationMinutes * 60, sized.shuffle) { done, total ->
            uploaded = done
            progress(done, total)
        }
        return PublishResult(result, pages.size, uploaded)
    }

    private fun pages(s: Settings): List<FramePage> {
        val g = s.geometry(Output.FRAME)
        if (s.source == Source.COLLECTION) {
            val files = collections.rotation(s.collections)
            if (files.isEmpty()) throw IOException("No pictures in the selected collections. Import a folder first.")
            return files.map { file ->
                val id = FrameSync.keyId(builder.collectionKey(file, s, g))
                FramePage(id) { cached(id) { PageBuilder.frameBytes(builder.collectionPage(file, s, g), g) } }
            }
        }
        val page = builder.build(s, Output.FRAME) ?: throw IOException("Nothing to show yet: set up the ${s.source.label.lowercase()} first.")
        val frame = PageBuilder.frameBytes(page, g)
        return listOf(FramePage(FrameSync.contentId(frame)) { frame })
    }

    /** Collection frames are slow to draw (decode + trim + scale), so keep them on disk. */
    private fun cached(id: String, render: () -> ByteArray): ByteArray {
        val file = File(frameCache, "$id.bin")
        if (file.isFile) return file.readBytes()
        val bytes = render()
        frameCache.mkdirs()
        val tmp = File(frameCache, "$id.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) tmp.delete()
        return bytes
    }
}
