package io.github.weicheng14159.einknfc

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `defaults favour the Wi-Fi frame and the collection rotation`() {
        val s = SettingsStore(context).load()
        assertEquals(Output.FRAME, s.output)
        assertEquals(Source.COLLECTION, s.source)
        assertEquals("", s.frameUrl) // no built-in frame address: the user enters their own
        // The frame hangs portrait: pages are 480x800.
        assertEquals(480, s.pageWidth)
        assertEquals(800, s.pageHeight)
    }

    @Test
    fun `everything round-trips and the token stays out of the backed-up file`() {
        val s = Settings(
            output = Output.NFC, source = Source.NASA, collections = setOf("zen"), inkStyle = InkStyle.INK_FIXED,
            inkLevel = 150, frameUrl = "https://f.ts.net", frameToken = "tok-123", frameOrientation = Orientation.LANDSCAPE,
            frameWidth = 880, frameHeight = 528, rotationSeconds = 7, shuffle = true, autoRefresh = false,
        )
        SettingsStore(context).save(s)
        assertEquals(s, SettingsStore(context).load())
        val backedUp = context.getSharedPreferences("settings", Context.MODE_PRIVATE).all
        assertFalse(backedUp.values.any { it == "tok-123" })
        assertEquals("tok-123", context.getSharedPreferences(SettingsStore.SECRETS_FILE, Context.MODE_PRIVATE).getString("frameToken", null))
    }

    @Test
    fun `page key ignores connection details but not looks`() {
        val s = Settings()
        assertEquals(s.pageKey(), s.copy(frameToken = "x", frameUrl = "y", rotationSeconds = 60, shuffle = true).pageKey())
        assertFalse(s.pageKey() == s.copy(inkLevel = 99).pageKey())
    }

    @Test
    fun `an interval saved in minutes by an older version carries over`() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear()
            .putString("output", "FRAME").putInt("rotationMinutes", 15).commit()
        assertEquals(900, SettingsStore(context).load().rotationSeconds)
    }

    @Test
    fun `the interval defaults to 5 minutes and is kept in range`() {
        assertEquals(300, SettingsStore(context).load().rotationSeconds)
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear()
            .putString("output", "FRAME").putInt("rotationSeconds", 1).commit()
        assertEquals(3, SettingsStore(context).load().rotationSeconds)
    }

    @Test
    fun `NFC-only installs stay on NFC after upgrading`() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().putString("model", "EPD_7IN5").putString("source", "CALENDAR").commit()
        val s = SettingsStore(context).load()
        assertEquals(Output.NFC, s.output)
        assertEquals(Source.CALENDAR, s.source)
    }

    @Test
    fun `the sent snapshot is stored separately`() {
        val sent = SettingsStore(context, SettingsStore.SENT_FILE)
        assertFalse(sent.exists())
        sent.save(Settings(source = Source.CALENDAR))
        assertEquals(Source.CALENDAR, sent.load().source)
        assertEquals(Source.COLLECTION, SettingsStore(context).load().source)
    }

    @Test
    fun `saving a snapshot never overwrites the live token`() {
        SettingsStore(context).save(Settings(frameToken = "new-token"))
        SettingsStore(context, SettingsStore.SENT_FILE).save(Settings(frameToken = "stale-token"))
        assertEquals("new-token", SettingsStore(context).load().frameToken)
    }
}
