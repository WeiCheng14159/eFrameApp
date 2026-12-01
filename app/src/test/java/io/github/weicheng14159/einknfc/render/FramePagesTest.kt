package io.github.weicheng14159.einknfc.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.robolectric.RuntimeEnvironment
import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.collection.CollectionStore
import io.github.weicheng14159.einknfc.frame.FakeFrameApi
import io.github.weicheng14159.einknfc.frame.FramePublisher
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.source.CalendarRepository
import io.github.weicheng14159.einknfc.source.ImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** Collection pages for the Wi-Fi frame: rendering, orientation onto the panel, upload and caching. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class FramePagesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val builder by lazy { PageBuilder(context, CalendarRepository(context), ImageCache(tmp.newFolder("img"))) }
    private val store by lazy { CollectionStore(tmp.newFolder("collections")) }
    private val settings = Settings() // frame output, portrait (270°) on an 800x480 panel

    /** A fake scan: light paper border around a dark figure with a black dot at its top-left corner. */
    private fun scan(): ByteArray {
        val b = Bitmap.createBitmap(600, 1000, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(Color.rgb(235, 235, 230)) }
        val ink = Paint().apply { color = Color.rgb(20, 20, 20) }
        c.drawRect(100f, 100f, 500f, 900f, Paint().apply { color = Color.rgb(250, 250, 250) })
        c.drawRect(100f, 100f, 160f, 160f, ink) // marks the picture's top-left
        c.drawCircle(300f, 500f, 120f, ink)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test
    fun `ink page is portrait and lands on the panel rotated like MyGallery`() {
        val file = store.add("zen", "scan.png", scan().inputStream())
        val g = settings.geometry(Output.FRAME)
        val page = builder.collectionPage(file, settings, g)
        assertEquals(480, page.width)
        assertEquals(800, page.height)
        saveCopy(page, "collection_ink.png")

        val frame = PageBuilder.frameBytes(page, g)
        assertEquals(48_000, frame.size)
        // MyGallery rotates portrait pages 90° counter-clockwise: the picture's top-left corner
        // ends up at the panel's bottom-left. Find the black marker there (bit 1 = black, MSB first).
        val trimmedTopLeftOnPage = (0 until 480).first { x -> Bitmaps.pixels(page).let { px -> (0 until 800).any { y -> px[y * 480 + x] == Color.BLACK } } }
        val pageY = (0 until 800).first { y -> Bitmaps.pixels(page)[y * 480 + trimmedTopLeftOnPage] == Color.BLACK }
        // Page (x, y) -> panel (y, 479 - x) for a 90° counter-clockwise turn.
        val panelX = pageY
        val panelY = 479 - trimmedTopLeftOnPage
        val bit = (frame[(panelY * 800 + panelX) / 8].toInt() shr (7 - panelX % 8)) and 1
        assertEquals(1, bit)
    }

    @Test
    fun `publishing a collection uploads each picture once and reuses cached frames`() {
        store.add("zen", "a.png", scan().inputStream())
        store.add("zen", "b.png", scan().inputStream())
        val cache = tmp.newFolder("frames")
        val publisher = FramePublisher(builder, store, cache)
        val api = FakeFrameApi()

        val first = publisher.publish(settings.copy(rotationSeconds = 900), api)
        assertEquals(2, first.frames)
        assertEquals(2, first.uploaded)
        assertEquals(api.playlist.frames, api.uploads)
        assertEquals(900, api.playlist.intervalS)
        assertEquals(2, cache.listFiles()!!.count { it.name.endsWith(".bin") })

        // Already on the frame: nothing is uploaded again.
        assertEquals(0, publisher.publish(settings, api).uploaded)
        // A fresh frame (e.g. after a reinstall of the Pi) is served from the phone's frame cache.
        val fresh = FakeFrameApi()
        assertEquals(2, publisher.publish(settings, fresh).uploaded)
        assertEquals(api.stored.keys, fresh.stored.keys)
    }

    @Test
    fun `a note becomes one static frame sized to the panel the server reports`() {
        val api = FakeFrameApi(width = 880, height = 528)
        val s = settings.copy(source = Source.NOTE, noteTitle = "Hello", noteBody = "World")
        val result = FramePublisher(builder, store, tmp.newFolder("f")).publish(s, api)
        assertEquals(1, result.frames)
        assertEquals(880 * 528 / 8, api.stored.values.single().size)
        assertEquals(880, result.applyTo(s).frameWidth)
    }

    @Test
    fun `nothing to send is an error, not an empty playlist`() {
        val e = runCatching { FramePublisher(builder, store, tmp.newFolder("f")).publish(settings, FakeFrameApi()) }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().contains("Import a folder"))
    }

    private fun saveCopy(page: Bitmap, name: String) {
        System.getProperty("previews.dir")?.let { dir ->
            File(dir).mkdirs()
            File(dir, name).outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun `a damaged picture is skipped and the rest are sent`() {
        store.add("zen", "good.png", scan().inputStream())
        store.add("zen", "bad.jpg", "not a picture".byteInputStream())
        val result = FramePublisher(builder, store, tmp.newFolder("f")).publish(settings, FakeFrameApi())
        assertEquals(1, result.frames)
        assertEquals(1, result.skipped)
        assertEquals(1, result.uploaded)
    }
}
