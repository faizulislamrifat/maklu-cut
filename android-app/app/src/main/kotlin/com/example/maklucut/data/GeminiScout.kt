package com.example.maklucut.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object GeminiScout {
    const val DEFAULT_API_KEY = ""
    const val DEFAULT_MODEL = "gemini-2.5-flash"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun scoutClips(
        video: VideoInfo,
        apiKey: String,
        modelName: String = DEFAULT_MODEL
    ): List<Clip> = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isBlank()) {
            throw Exception("Gemini API Key দেওয়া হয়নি। দয়া করে সেটিংস (⚙️) আইকনে ক্লিক করে আপনার কী পেস্ট করুন।")
        }

        val modelsToTry = listOf(
            modelName.ifBlank { DEFAULT_MODEL },
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-1.5-flash",
            "gemini-2.5-pro"
        ).distinct()

        var lastError: Exception? = null
        for (model in modelsToTry) {
            try {
                return@withContext callGemini(video, trimmedKey, model)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: Exception("Failed to scout clips with Gemini AI.")
    }

    private fun callGemini(video: VideoInfo, apiKey: String, model: String): List<Clip> {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        
        val isBengali = hasBengali(video.title) || hasBengali(video.transcript) || hasBengali(video.description)
        val dur = video.durationSeconds
        val (minClips, maxClips) = when {
            dur in 1..300 -> 1 to 2
            dur in 301..900 -> 2 to 4
            dur in 901..2100 -> 3 to 6
            dur > 2100 -> 5 to 8
            else -> 2 to 5
        }

        val prompt = """
            You are MAKLU CUT, an elite AI viral short-form video scout for YouTube Shorts, Instagram Reels, and TikTok.
            Analyze the following video to understand what it is about, its genre and narrative structure, and identify between $minClips and $maxClips standalone clips.

            Video Title: ${video.title}
            Channel: ${video.channel}
            Duration: ${if (dur > 0) "${dur / 60}m ${dur % 60}s ($dur seconds)" else "Full Video"}
            Video Description & Topics:
            ${video.description.take(1500).ifBlank { "No description available." }}
            
            Video Transcript / Dialogues:
            ${if (video.transcript.isNotBlank()) video.transcript.take(15000) else "No direct transcript available. Analyze the video title, description, and discussion chapters above to identify the strongest standalone viral segments."}

            CRITICAL RULES (FOLLOW STRICTLY):
            1. VIDEO RECOGNITION: First understand what this video is about (e.g. podcast interview, debate, lecture, tutorial, stand-up comedy, tech review, motivational speech) and its central premise.
            2. DYNAMIC CLIP COUNT: Generate between $minClips and $maxClips clips based on the number of distinct valuable moments. Never create duplicate or weak filler clips.
            3. STRICT SINGLE-TOPIC COHERENCE ("মূল কথা" সম্পূর্ণ ও স্পষ্ট হওয়া):
               - ONE TOPIC PER CLIP: Every clip must focus entirely on ONE single topic, question, argument, story, or life lesson.
               - ZERO TOPIC JUMPING: Absolutely NEVER take speech from one topic and combine it with speech from another topic! Never start while a previous topic is ending, and never cut off mid-thought.
               - COMPLETE 3-PART STRUCTURE:
                 * Hook / Setup (0-5s): A clear opening sentence or question that introduces what is being discussed.
                 * Body: Continuous explanation or debate on that exact topic without shifting focus.
                 * Payoff / Conclusion: The clear takeaway, moral, punchline, or resolution on a finished sentence.
               - When a viewer finishes watching the clip, they must 100% understand the core point ("মূল কথা") without feeling confused or feeling that context was lost.
            4. CLIP LENGTH: Each clip must be between 25 and 90 seconds.
            5. LANGUAGE: ${if (isBengali) "BENGALI (বাংলা). Provide hooks, titles, descriptions, and subtitles in fluent natural Bengali (বাংলা)." else "English or match video language."}
            
            Return ONLY a valid JSON Array of objects with NO markdown formatting, matching this exact schema:
            [
              {
                "start": "01:15",
                "end": "02:05",
                "start_seconds": 75,
                "end_seconds": 125,
                "score": 96,
                "hook": "এই ভুলটি আপনিও করছেন না তো? 😱",
                "title": "সফল হওয়ার মূল চাবিকাঠি",
                "description": "ভিডিওটি থেকে জানুন কীভাবে সঠিক সিদ্ধান্ত নিতে হয়!",
                "hashtags": "#Shorts #Reels #TikTok #Viral #MAKLUCUT",
                "subtitles": "[01:15] আপনি যদি জীবনে সফল হতে চান\n[01:25] তাহলে এই একটি ভুল কখনো করবেন না\n[01:45] আর সেটাই হলো আজকের মূল শিক্ষা।"
              }
            ]
        """.trimIndent()

        val jsonRequest = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.7)
                put("maxOutputTokens", 2048)
            })
        }

        val request = Request.Builder()
            .url(endpoint)
            .post(jsonRequest.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string() ?: ""
                throw Exception("Gemini API error (HTTP ${response.code}): $errBody")
            }
            val respBody = response.body?.string() ?: ""
            return parseGeminiResponse(respBody)
        }
    }

    private fun parseGeminiResponse(jsonString: String): List<Clip> {
        val root = JSONObject(jsonString)
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            throw Exception("No response candidates returned by Gemini.")
        }
        val content = candidates.getJSONObject(0).optJSONObject("content")
        val parts = content?.optJSONArray("parts")
        val rawText = parts?.getJSONObject(0)?.optString("text", "") ?: ""
        
        // Clean markdown backticks ```json ... ```
        var cleanJson = rawText.trim()
        if (cleanJson.startsWith("```json")) {
            cleanJson = cleanJson.removePrefix("```json").trim()
        } else if (cleanJson.startsWith("```")) {
            cleanJson = cleanJson.removePrefix("```").trim()
        }
        if (cleanJson.endsWith("```")) {
            cleanJson = cleanJson.removeSuffix("```").trim()
        }

        val firstBracket = cleanJson.indexOf('[')
        val lastBracket = cleanJson.lastIndexOf(']')
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            cleanJson = cleanJson.substring(firstBracket, lastBracket + 1)
        }

        val array = JSONArray(cleanJson)
        val clips = mutableListOf<Clip>()

        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            val startStr = item.optString("start", "00:00")
            val endStr = item.optString("end", "00:45")
            val startSec = item.optInt("start_seconds", parseSeconds(startStr))
            val endSec = item.optInt("end_seconds", parseSeconds(endStr).coerceAtLeast(startSec + 15))
            val score = item.optInt("score", 90)
            val hook = item.optString("hook", "Viral Moment")
            val title = item.optString("title", "Clip #${i + 1}")
            val description = item.optString("description", "")
            val hashtags = item.optString("hashtags", "#Shorts #Reels #MAKLUCUT")
            val subtitles = item.optString("subtitles", "")

            clips.add(
                Clip(
                    id = "clip_${i + 1}",
                    start = startStr,
                    end = endStr,
                    startSeconds = startSec,
                    endSeconds = endSec,
                    score = score,
                    hook = hook,
                    title = title,
                    description = description,
                    hashtags = hashtags,
                    subtitles = subtitles
                )
            )
        }

        if (clips.isEmpty()) {
            throw Exception("Could not find any clips in AI response.")
        }

        return clips
    }

    private fun parseSeconds(timeStr: String): Int {
        val parts = timeStr.split(":")
        return when (parts.size) {
            1 -> parts[0].toIntOrNull() ?: 0
            2 -> (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
            3 -> (parts[0].toIntOrNull() ?: 0) * 3600 + (parts[1].toIntOrNull() ?: 0) * 60 + (parts[2].toIntOrNull() ?: 0)
            else -> 0
        }
    }

    private fun hasBengali(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u0980'..'\u09FF') return true
        }
        return false
    }
}
