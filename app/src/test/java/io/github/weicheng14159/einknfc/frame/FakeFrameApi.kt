package io.github.weicheng14159.einknfc.frame

/** In-memory frame server that behaves like the Pi: stores frames, prunes, tracks the playlist. */
class FakeFrameApi(var width: Int = 800, var height: Int = 480) : FrameApi {
    val stored = linkedMapOf<String, ByteArray>()
    val uploads = mutableListOf<String>()
    var playlist = Playlist(emptyList(), 300, false)
    var nexts = 0

    override fun status() = FrameStatus("test", "fake", "none", width, height, stored.size, playlist, playlist.frames.firstOrNull(), null, null)

    override fun frames(): Set<String> = stored.keys.toSet()

    override fun putFrame(id: String, frame: ByteArray) {
        require(frame.size == width * height / 8) { "wrong frame size ${frame.size}" }
        stored[id] = frame
        uploads += id
    }

    override fun setPlaylist(frames: List<String>, intervalS: Int, shuffle: Boolean, prune: Boolean): FrameStatus {
        val unknown = frames.filter { it !in stored }
        if (unknown.isNotEmpty()) throw FrameException("unknown frames: $unknown", 400)
        if (prune) stored.keys.retainAll(frames.toSet())
        playlist = Playlist(frames, intervalS, shuffle)
        return status()
    }

    override fun next(): FrameStatus { nexts++; return status() }
}
