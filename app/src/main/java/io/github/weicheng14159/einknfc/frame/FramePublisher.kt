package io.github.weicheng14159.einknfc.frame

import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.collection.CollectionStore
import io.github.weicheng14159.einknfc.render.PageBuilder
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * What a publish did: the frame's state afterwards, the playlist length, how many frames were
 * uploaded and how many pictures were left out because they couldn't be drawn.
 */
data class PublishResult(val status: FrameStatus, val frames: Int, val uploaded: Int, val skipped: Int = 0) {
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
        var done = 0
        val result = FrameSync.push(api, pages, sized.rotationMinutes * 60, sized.shuffle) { d, total ->
            done = d
            progress(d, total)
        }
        val skipped = result.skipped.size
        return PublishResult(result.status, result.status.playlist.frames.size, done - skipped, skipped)
    }

    private fun pages(s: Settings): List<FramePage> {
        val g = s.geometry(Output.FRAME)
        if (s.source == Source.COLLECTION) {
            val files = collections.rotation(s.collections)
            if (files.isEmpty()) throw IOException("No pictures in the selected collections. Import a folder first.")
            return files.map { file ->
                val id = FrameSync.keyId(builder.collectionKey(file, s, g))
                FramePage(id) { cached(id) { drawOrNull(file) { PageBuilder.frameBytes(builder.collectionPage(file, s, g), g) } } }
            }
        }
        val page = builder.build(s, Output.FRAME) ?: throw IOException("Nothing to show yet: set up the ${s.source.label.lowercase()} first.")
        val frame = PageBuilder.frameBytes(page, g)
        return listOf(FramePage(FrameSync.contentId(frame)) { frame })
    }

    /** One unreadable picture must not stop the whole rotation: it is logged and left out. */
    private fun drawOrNull(file: File, draw: () -> ByteArray): ByteArray? = try {
        draw()
    } catch (e: Exception) {
        Log.w(TAG, "Skipping ${file.name}: ${e.message}")
        null
    }

    /** Collection frames are slow to draw (decode + trim + scale), so keep them on disk. */
    private fun cached(id: String, render: () -> ByteArray?): ByteArray? {
        val file = File(frameCache, "$id.bin")
        if (file.isFile) return file.readBytes()
        val bytes = render() ?: return null
        frameCache.mkdirs()
        val tmp = File(frameCache, "$id.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) tmp.delete()
        return bytes
    }

    private companion object {
        const val TAG = "EFramePublish"
    }
}
