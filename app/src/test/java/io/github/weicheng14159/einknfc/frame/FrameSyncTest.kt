package io.github.weicheng14159.einknfc.frame

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSyncTest {
    private val api = FakeFrameApi(width = 16, height = 2)
    private fun frame(b: Int) = ByteArray(4) { b.toByte() }

    @Test
    fun `uploads only missing frames, then sets the playlist in order`() {
        api.putFrame("b", frame(2))
        var renders = 0
        val pages = listOf("a", "b", "c").mapIndexed { i, id -> FramePage(id) { renders++; frame(i) } }
        val progress = mutableListOf<Pair<Int, Int>>()
        val status = FrameSync.push(api, pages, intervalS = 600, shuffle = true) { d, t -> progress += d to t }
        assertEquals(listOf("b", "a", "c"), api.uploads)
        assertEquals(2, renders)
        assertEquals(Playlist(listOf("a", "b", "c"), 600, true), status.status.playlist)
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progress)
    }

    @Test
    fun `prunes frames that left the playlist`() {
        FrameSync.push(api, listOf(FramePage("old") { frame(1) }), 300, false)
        FrameSync.push(api, listOf(FramePage("new") { frame(2) }), 300, false)
        assertEquals(setOf("new"), api.frames())
    }

    @Test
    fun `duplicate pages are sent once`() {
        FrameSync.push(api, listOf(FramePage("x") { frame(1) }, FramePage("x") { frame(1) }), 300, false)
        assertEquals(listOf("x"), api.playlist.frames)
        assertEquals(1, api.uploads.size)
    }

    @Test
    fun `ids are stable, valid and content-addressed`() {
        val id = FrameSync.contentId(frame(7))
        assertEquals(id, FrameSync.contentId(frame(7)))
        assertNotEquals(id, FrameSync.contentId(frame(8)))
        assertTrue(FrameApi.ID_PATTERN.matches(id))
        assertEquals(32, FrameSync.keyId("anything").length)
    }

    @Test
    fun `pages that can't be drawn are left out, not fatal`() {
        val pages = listOf(FramePage("ok") { frame(1) }, FramePage("broken") { null })
        val result = FrameSync.push(api, pages, 300, false)
        assertEquals(listOf("broken"), result.skipped)
        assertEquals(listOf("ok"), api.playlist.frames)
    }

    @Test(expected = java.io.IOException::class)
    fun `a playlist where nothing can be drawn is an error`() {
        FrameSync.push(api, listOf(FramePage("broken") { null }), 300, false)
    }
}
