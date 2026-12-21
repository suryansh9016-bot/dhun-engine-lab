package com.flute.engine

data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val thumbnailUrl: String,
)

data class ResolvedStream(
    val url: String,
    val userAgent: String,
    val headers: Map<String, String> = emptyMap(),
    val itag: Int,
    val mimeType: String,
    val sourceClient: String,
    val fetchedAtMs: Long,
    val alternateUrl: String = "",
    val alternateItag: Int = 0,
    val alternateMimeType: String = "",
)
