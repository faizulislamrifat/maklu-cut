package com.example.maklucut.data

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object DownloadHelper {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun resolveDirectMp4Url(videoId: String, quality: String = "360"): String = withContext(Dispatchers.IO) {
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val domains = listOf("p.savenow.to", "p.lbserver.xyz", "loader.to")

        for (domain in domains) {
            try {
                val initUrl = "https://$domain/api/v2/download?button=1&format=$quality&url=${URLEncoder.encode(watchUrl, "UTF-8")}"
                val req = Request.Builder()
                    .url(initUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Referer", "https://loader.to/")
                    .header("Origin", "https://loader.to")
                    .build()

                var progressUrl: String? = null
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        val json = JSONObject(body)
                        val direct = json.optString("download_url")
                        if (direct.isNotBlank() && direct.startsWith("http")) {
                            return@withContext direct
                        }
                        progressUrl = json.optString("progress_url")
                    }
                }

                if (!progressUrl.isNullOrBlank()) {
                    for (i in 0 until 16) {
                        delay(650)
                        val pollReq = Request.Builder()
                            .url(progressUrl!!)
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                            .header("Referer", "https://loader.to/")
                            .header("Origin", "https://loader.to")
                            .build()

                        httpClient.newCall(pollReq).execute().use { pollResp ->
                            if (pollResp.isSuccessful) {
                                val pBody = pollResp.body?.string() ?: ""
                                val pJson = JSONObject(pBody)
                                val finalUrl = pJson.optString("download_url")
                                if (finalUrl.isNotBlank() && finalUrl.startsWith("http")) {
                                    return@withContext finalUrl
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // try next domain
            }
        }
        throw Exception("ভিডিও ডিরেক্ট লিংক পাওয়া যায়নি। ইন্টারনেট সংযোগ চেক করুন।")
    }

    fun enqueueDownload(context: Context, downloadUrl: String, title: String, clip: Clip) {
        val cleanTitle = clip.title.filter { it.isLetterOrDigit() || it == ' ' }.take(30).trim().replace(" ", "_")
        val filename = "MAKLU_${cleanTitle.ifBlank { "clip" }}_${clip.start.replace(":", "")}.mp4"

        val request = DownloadManager.Request(Uri.parse(downloadUrl)).apply {
            setTitle("MAKLU CUT: ${clip.title}")
            setDescription("ভিডিও ক্লিপ ডাউনলোড হচ্ছে (${clip.start} - ${clip.end})")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "MAKLU_CUT/$filename")
            addRequestHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            addRequestHeader("Referer", "https://loader.to/")
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
        }
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.enqueue(request)
    }

    fun generateSrtContent(clip: Clip): String {
        val sb = StringBuilder()
        val lines = clip.subtitles.lines().filter { it.isNotBlank() }
        var index = 1

        val pattern = Pattern.compile("\\[([0-9]{2}):([0-9]{2})\\]\\s*(.*)")
        var prevStartSec = clip.startSeconds

        for (line in lines) {
            val matcher = pattern.matcher(line)
            if (matcher.find()) {
                val min = matcher.group(1)?.toIntOrNull() ?: 0
                val sec = matcher.group(2)?.toIntOrNull() ?: 0
                val text = matcher.group(3)?.trim() ?: ""
                val curStartSec = min * 60 + sec
                val curEndSec = (curStartSec + 5).coerceAtMost(clip.endSeconds)

                sb.append("$index\n")
                sb.append(formatSrtTime(curStartSec))
                sb.append(" --> ")
                sb.append(formatSrtTime(curEndSec))
                sb.append("\n")
                sb.append(text)
                sb.append("\n\n")
                index++
                prevStartSec = curEndSec
            } else {
                sb.append("$index\n")
                sb.append(formatSrtTime(prevStartSec))
                sb.append(" --> ")
                sb.append(formatSrtTime((prevStartSec + 4).coerceAtMost(clip.endSeconds)))
                sb.append("\n")
                sb.append(line.trim())
                sb.append("\n\n")
                index++
                prevStartSec += 4
            }
        }

        if (sb.isBlank()) {
            sb.append("1\n")
            sb.append(formatSrtTime(clip.startSeconds))
            sb.append(" --> ")
            sb.append(formatSrtTime(clip.endSeconds))
            sb.append("\n")
            sb.append(clip.hook)
            sb.append("\n\n")
        }

        return sb.toString().trim()
    }

    private fun formatSrtTime(seconds: Int): String {
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return String.format("%02d:%02d:%02d,000", hrs, mins, secs)
    }

    fun saveFileToDownloads(context: Context, filename: String, mimeType: String, content: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MAKLU_CUT")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { os ->
                        os.write(content.toByteArray(Charsets.UTF_8))
                    }
                    true
                } else {
                    false
                }
            } else {
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val targetDir = File(downloadsDir, "MAKLU_CUT")
                if (!targetDir.exists()) targetDir.mkdirs()
                val targetFile = File(targetDir, filename)
                FileOutputStream(targetFile).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                }
                true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
