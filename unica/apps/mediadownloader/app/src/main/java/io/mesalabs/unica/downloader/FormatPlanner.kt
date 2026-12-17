package io.mesalabs.unica.downloader

/**
 * Turns what the user picked in the sheet into a yt-dlp format selector.
 *
 * The selector is a fallback chain: the exact format ids that were probed come first,
 * then language/height filters, then looser filters. A format id that expired between
 * probing and downloading therefore degrades gracefully instead of failing the download.
 * Every video alternative names a video id, uses `bv*`, or is a muxed `b` that is required
 * to carry a picture, so a video request can never be answered with an audio-only format.
 * When the site exposes no video at all, the selector fails and the next strategy runs.
 */
object FormatPlanner {

    /**
     * Muxed fallback for a video request without a height cap. A bare `b` is not safe: when a
     * site lists only audio formats (YouTube does this when it withholds the video streams),
     * yt-dlp reads `b` as "the best of whatever exists" and hands back an audio file.
     * `?` keeps formats whose codec is unknown, which some muxed-only sites report.
     */
    private const val MUXED_WITH_PICTURE = "b[vcodec!=?none]"

    fun selector(item: DownloadItem, relaxed: Boolean): String {
        val lang = item.audioLang
            ?.substringBefore('-')
            ?.lowercase()
            ?.takeIf { it.isNotBlank() && it != "und" }
        val langAudio = lang?.let { "ba[language^=$it]" }

        if (item.audioOnly) {
            val parts = ArrayList<String>()
            if (!relaxed) {
                item.audioFormatId?.let { parts.add(it) }
                langAudio?.let { parts.add(it) }
            }
            parts.add("ba")
            parts.add("b")
            return parts.distinct().joinToString("/")
        }

        val cap = item.heightCap ?: item.quality.toIntOrNull()
        val capFilter = cap?.let { "[height<=$it]" } ?: ""

        val parts = ArrayList<String>()
        val vid = item.videoFormatId
        if (!relaxed && vid != null) {
            if (item.videoMuxed) {
                parts.add(vid)
            } else {
                item.audioFormatId?.let { parts.add("$vid+$it") }
                langAudio?.let { parts.add("$vid+$it") }
                parts.add("$vid+ba")
            }
        }
        if (!relaxed && langAudio != null) parts.add("bv*$capFilter+$langAudio")
        parts.add("bv*$capFilter+ba")
        parts.add(if (cap != null) "b$capFilter" else MUXED_WITH_PICTURE)
        if (cap != null) parts.add("bv*+ba")
        return parts.distinct().joinToString("/")
    }

    /**
     * Sort order used when no exact format id is known (probe failed, playlists).
     * Highest resolution first, then VP9, which the phone decodes in hardware, ahead of AV1.
     */
    const val SORT_ORDER = "res,fps,vcodec:vp9"
}
