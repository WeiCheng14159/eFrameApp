package io.github.weicheng14159.einknfc.frame

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPOutputStream

/** [FrameApi] over HTTP(S) with a bearer token. */
class FrameClient(baseUrl: String, private val token: String) : FrameApi {
    private val base: String = normalize(baseUrl)

    override fun status(): FrameStatus = parseStatus(json(request("GET", "/api/status")))

    override fun frames(): Set<String> {
        val array = json(request("GET", "/api/frames")).getJSONArray("frames")
        return (0 until array.length()).map { array.getString(it) }.toSet()
    }

    override fun putFrame(id: String, frame: ByteArray) {
        require(FrameApi.ID_PATTERN.matches(id)) { "Bad frame id: $id" }
        request("PUT", "/api/frames/$id", gzip(frame), "application/octet-stream", gzipped = true)
    }

    override fun setPlaylist(frames: List<String>, intervalS: Int, shuffle: Boolean, prune: Boolean): FrameStatus {
        val body = JSONObject()
            .put("frames", JSONArray(frames))
            .put("interval_s", intervalS.coerceIn(FrameApi.MIN_INTERVAL_S, FrameApi.MAX_INTERVAL_S))
            .put("shuffle", shuffle)
            .put("prune", prune)
        return parseStatus(json(request("PUT", "/api/playlist", body.toString().toByteArray(), "application/json")))
    }

    override fun next(): FrameStatus = parseStatus(json(request("POST", "/api/next", ByteArray(0), "application/json")))

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        gzipped: Boolean = false,
    ): ByteArray {
        val conn = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw FrameException("Bad frame address: $base", cause = e)
        }
        conn.requestMethod = method
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "eFrame/1.0 (Android)")
        try {
            if (body != null) {
                conn.doOutput = true
                contentType?.let { conn.setRequestProperty("Content-Type", it) }
                if (gzipped) conn.setRequestProperty("Content-Encoding", "gzip")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = conn.errorStream?.use { it.readBytes() }?.let(::errorMessage)
                throw FrameException(describe(code, detail), code)
            }
            return conn.inputStream.use { it.readBytes() }
        } catch (e: FrameException) {
            throw e
        } catch (e: IOException) {
            throw FrameException("Can't reach the frame at ${URL(base).host}: ${e.message ?: e.javaClass.simpleName}", cause = e, transient = true)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 30_000

        /** Trims whitespace and trailing slashes; only http(s) URLs are accepted. */
        fun normalize(url: String): String {
            val trimmed = url.trim().trimEnd('/')
            if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
                throw FrameException("The frame address must start with https://")
            }
            return trimmed
        }

        internal fun parseStatus(o: JSONObject): FrameStatus = try {
            val p = o.getJSONObject("playlist")
            val frames = p.getJSONArray("frames")
            FrameStatus(
                version = o.optString("version"),
                panel = o.optString("panel"),
                backend = o.optString("backend"),
                width = o.getInt("width"),
                height = o.getInt("height"),
                frameCount = o.optInt("frame_count"),
                playlist = Playlist(
                    frames = (0 until frames.length()).map { frames.getString(it) },
                    intervalS = p.optInt("interval_s"),
                    shuffle = p.optBoolean("shuffle"),
                ),
                current = o.optStringOrNull("current"),
                shownAt = o.optStringOrNull("shown_at"),
                lastError = o.optStringOrNull("last_error"),
            )
        } catch (e: JSONException) {
            throw FrameException("Unexpected reply from the frame: ${e.message}", cause = e)
        }

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (isNull(key)) null else optString(key).ifEmpty { null }

        private fun json(bytes: ByteArray): JSONObject = try {
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (e: JSONException) {
            throw FrameException("The frame replied with something that isn't JSON. Is the address right?", cause = e)
        }

        private fun errorMessage(bytes: ByteArray): String? =
            runCatching { JSONObject(String(bytes, Charsets.UTF_8)).optString("error").ifEmpty { null } }.getOrNull()

        private fun describe(code: Int, detail: String?): String = when (code) {
            401, 403 -> "The frame rejected the access token. Check it in Settings."
            404 -> "No frame server at this address (HTTP 404)."
            else -> "Frame error (HTTP $code)" + (detail?.let { ": $it" } ?: "")
        }

        private fun gzip(bytes: ByteArray): ByteArray =
            ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
    }
}
