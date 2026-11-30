package com.example.maklucut.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object YouTubeHelper {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.length == 11 && !trimmed.contains("/") && !trimmed.contains(".")) {
            return trimmed
        }
        val patterns = listOf(
            Pattern.compile("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/watch\\?v=([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/shorts/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/live/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/embed/([a-zA-Z0-9_-]{11})")
        )
        for (pattern in patterns) {
            val matcher = pattern.matcher(trimmed)
            if (matcher.find()) {
                return matcher.group(1)
            }
        }
        return null
    }

    suspend fun fetchVideoDetails(videoId: String): VideoInfo = withContext(Dispatchers.IO) {
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val oembedUrl = "https://www.youtube.com/oembed?url=${URLEncoder.encode(watchUrl, "UTF-8")}&format=json"
        
        var title = "YouTube Video ($videoId)"
        var author = "YouTube Creator"
        val thumbnailUrl = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
        var durationSeconds = 0
        var description = ""

        // 1. Try fetching watch page HTML to get full details (duration, description, chapters)
        try {
            val watchReq = Request.Builder()
                .url(watchUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.9,bn;q=0.8")
                .build()
            client.newCall(watchReq).execute().use { response ->
                if (response.isSuccessful) {
                    val html = response.body?.string() ?: ""
                    val playerPattern = Pattern.compile("ytInitialPlayerResponse\\s*=\\s*(\\{.+?\\});")
                    val matcher = playerPattern.matcher(html)
                    if (matcher.find()) {
                        val jsonStr = matcher.group(1)
                        if (!jsonStr.isNullOrBlank()) {
                            val root = JSONObject(jsonStr)
                            val vd = root.optJSONObject("videoDetails")
                            if (vd != null) {
                                val t = vd.optString("title", "")
                                if (t.isNotBlank()) title = t
                                val a = vd.optString("author", "")
                                if (a.isNotBlank()) author = a
                                durationSeconds = vd.optInt("lengthSeconds", 0)
                                description = vd.optString("shortDescription", "")
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // Fallback to oembed if title still default
        if (title == "YouTube Video ($videoId)") {
            try {
                val oembedReq = Request.Builder()
                    .url(oembedUrl)
                    .header("User-Agent", "Mozilla/5.0 (Android; Mobile; rv:109.0) Gecko/109.0 Firefox/115.0")
                    .build()
                client.newCall(oembedReq).execute().use { response ->
                    if (response.isSuccessful) {
                        val bodyStr = response.body?.string() ?: ""
                        val json = JSONObject(bodyStr)
                        title = json.optString("title", title)
                        author = json.optString("author_name", author)
                    }
                }
            } catch (e: Exception) {
                // fallback gracefully
            }
        }

        var transcript = ""
        try {
            // Try fetching captions from YouTube timedtext
            val timedTextUrl = "https://www.youtube.com/api/timedtext?v=$videoId&lang=bn"
            val ttReq = Request.Builder()
                .url(timedTextUrl)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(ttReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val xml = resp.body?.string() ?: ""
                    transcript = parseTimedTextXml(xml)
                }
            }
        } catch (_: Exception) {}

        if (transcript.isBlank()) {
            try {
                // Try fallback to english timedtext
                val timedTextUrl = "https://www.youtube.com/api/timedtext?v=$videoId&lang=en"
                val ttReq = Request.Builder()
                    .url(timedTextUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                client.newCall(ttReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val xml = resp.body?.string() ?: ""
                        transcript = parseTimedTextXml(xml)
                    }
                }
            } catch (_: Exception) {}
        }

        VideoInfo(
            id = videoId,
            url = watchUrl,
            title = title,
            channel = author,
            thumbnailUrl = thumbnailUrl,
            transcript = transcript,
            durationSeconds = durationSeconds,
            description = description
        )
    }

    private fun parseTimedTextXml(xml: String): String {
        if (!xml.contains("<text")) return ""
        val sb = StringBuilder()
        val pattern = Pattern.compile("<text\\s+start=\"([0-9.]+)\"\\s+dur=\"([0-9.]+)\"[^>]*>([^<]+)</text>")
        val matcher = pattern.matcher(xml)
        var count = 0
        while (matcher.find() && count < 250) {
            val start = matcher.group(1)?.toDoubleOrNull() ?: 0.0
            val text = matcher.group(3)
                ?.replace("&amp;", "&")
                ?.replace("&quot;", "\"")
                ?.replace("&#39;", "'")
                ?.replace("&lt;", "<")
                ?.replace("&gt;", ">")
                ?.trim() ?: ""
            if (text.isNotBlank()) {
                val min = (start / 60).toInt()
                val sec = (start % 60).toInt()
                sb.append(String.format("[%02d:%02d] %s\n", min, sec, text))
                count++
            }
        }
        return sb.toString().trim()
    }
}
