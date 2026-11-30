package io.github.weicheng14159.einknfc.source

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A downloaded picture plus a one-line caption. */
class DailyImage(val bytes: ByteArray, val caption: String)

/** "Picture of the day" feeds. Blocking network calls: use a background thread. */
object DailyImages {

    /** Bing homepage image of the day (no key needed). */
    fun bing(market: String = "en-US"): DailyImage {
        val json = JSONObject(fetchText("https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=$market"))
        val image = json.getJSONArray("images").getJSONObject(0)
        val urlBase = image.getString("urlbase")
        val caption = image.optString("title").ifBlank { image.optString("copyright") }
        return DailyImage(fetchBytes("https://www.bing.com${urlBase}_1920x1080.jpg"), caption)
    }

    /**
     * NASA Astronomy Picture of the Day. `DEMO_KEY` works for a few requests per hour;
     * a free personal key from https://api.nasa.gov removes the limit.
     */
    fun nasaApod(apiKey: String): DailyImage {
        val key = apiKey.ifBlank { "DEMO_KEY" }
        val json = JSONObject(fetchText("https://api.nasa.gov/planetary/apod?api_key=$key&thumbs=true"))
        val url = when (json.optString("media_type")) {
            "image" -> json.optString("hdurl").ifBlank { json.getString("url") }
            else -> json.optString("thumbnail_url").ifBlank {
                throw IOException("Today's APOD is a video without a thumbnail")
            }
        }
        return DailyImage(fetchBytes(url), "NASA APOD · ${json.optString("title")}")
    }

    private fun fetchText(url: String) = String(fetchBytes(url), Charsets.UTF_8)

    private fun fetchBytes(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "EInkNfc/1.0 (Android)")
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val hint = if (code == 429) " (rate limited — add your own NASA API key in Settings)" else ""
                throw IOException("HTTP $code from ${URL(url).host}$hint")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}
