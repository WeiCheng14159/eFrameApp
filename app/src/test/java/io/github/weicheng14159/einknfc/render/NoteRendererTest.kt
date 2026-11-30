package io.github.weicheng14159.einknfc.render

import android.graphics.Bitmap
import io.github.weicheng14159.einknfc.image.Bitmaps
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NoteRendererTest {

    @Test
    fun `note fills the page and is saved as a preview`() {
        val body = """
            ☐ Milk
            ☐ Eggs
            ☑ Coffee beans
            ☐ Pick up dry cleaning before 6pm
            ☐ Call the plumber about the kitchen sink
        """.trimIndent()
        val page = NoteRenderer.render("Groceries & errands", body, 800, 480)
        val mono = Bitmaps.toMonochrome(page, dither = false, invert = false)
        assertEquals(800, mono.width)
        System.getProperty("previews.dir")?.let { dir ->
            File(dir).mkdirs()
            File(dir, "note.png").outputStream().use { mono.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
