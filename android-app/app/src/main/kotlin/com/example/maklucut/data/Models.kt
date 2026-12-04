package com.example.maklucut.data

data class VideoInfo(
    val id: String,
    val url: String,
    val title: String,
    val channel: String = "",
    val thumbnailUrl: String = "",
    val transcript: String = "",
    val durationSeconds: Int = 0,
    val description: String = ""
)

data class Clip(
    val id: String,
    val start: String,
    val end: String,
    val startSeconds: Int,
    val endSeconds: Int,
    val score: Int,
    val hook: String,
    val title: String,
    val description: String,
    val hashtags: String,
    val subtitles: String = "",
    val category: String = "",
    val highlightWords: List<String> = emptyList(),
    val emojisEnabled: Boolean = true,
    val captionStyle: String = "hormozi",
    val layoutMode: String = "reframe"
)

