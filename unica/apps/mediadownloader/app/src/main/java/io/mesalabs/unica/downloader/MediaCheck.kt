package io.mesalabs.unica.downloader

import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.File

/** Post-download sanity checks, so a broken result is retried instead of shown as "done". */
object MediaCheck {

    // yt-dlp leaves "<name>.f137.mp4" / "<name>.fhls-720.mp4" behind when a merge did not finish.
    private val partialFormatFile =
        Regex("""\.f(?:\d|hls|dash|http)[\w=+-]*\.[A-Za-z0-9]{2,5}$""")
    private val tempSuffixes = listOf(".part", ".ytdl", ".temp", ".tmp", ".json", ".vtt", ".srt")

    /** True for the finished output of yt-dlp, false for temp/partial/intermediate files. */
    fun isFinalOutput(file: File): Boolean {
        val name = file.name
        if (tempSuffixes.any { name.endsWith(it, ignoreCase = true) }) return false
        return !partialFormatFile.containsMatchIn(name)
    }

    /** null means "could not tell", which callers must treat as acceptable. */
    fun hasVideo(path: String): Boolean? = flag(path, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)

    fun hasAudio(path: String): Boolean? = flag(path, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)

    private fun flag(path: String, key: Int): Boolean? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.extractMetadata(key) == "yes"
        } catch (e: Exception) {
            Log.w(App.TAG, "metadata probe failed for $path", e)
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }
}
