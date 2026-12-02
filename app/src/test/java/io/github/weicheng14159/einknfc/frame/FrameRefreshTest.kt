package io.github.weicheng14159.einknfc.frame

import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.Source
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRefreshTest {

    private val ready = Settings(
        output = Output.FRAME,
        source = Source.CALENDAR,
        autoRefresh = true,
        frameUrl = "https://my-pi.my-tailnet.ts.net",
        frameToken = "token-1234567890",
    )

    @Test
    fun `refreshes a calendar page on a configured frame`() {
        assertTrue(FrameRefresh.wanted(ready))
    }

    @Test
    fun `does nothing until the frame address and token are set`() {
        assertFalse(FrameRefresh.wanted(ready.copy(frameUrl = "")))
        assertFalse(FrameRefresh.wanted(ready.copy(frameToken = "")))
    }

    @Test
    fun `does nothing for collections, NFC or when switched off`() {
        assertFalse(FrameRefresh.wanted(ready.copy(source = Source.COLLECTION)))
        assertFalse(FrameRefresh.wanted(ready.copy(output = Output.NFC)))
        assertFalse(FrameRefresh.wanted(ready.copy(autoRefresh = false)))
    }
}
