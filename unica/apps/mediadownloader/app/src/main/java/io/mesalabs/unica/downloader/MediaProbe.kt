package io.mesalabs.unica.downloader

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONArray
import org.json.JSONObject

/** One selectable video quality, backed by a concrete format id. */
data class VideoOption(
    /** Short side in pixels, e.g. 1080 for both 1920x1080 and 1080x1920. */
    val res: Int,
    val fps: Int,
    val hdr: Boolean,
    /** Actual `height` field, used by the fallback selector. */
    val height: Int,
    val formatId: String,
    /** True when the format already carries audio (no merge needed). */
    val muxed: Boolean,
    val ext: String,
    val codec: String,
    val sizeBytes: Long?,
) {
    val label: String
        get() = buildString {
            append(res).append('p')
            if (fps >= 48) append(fps)
            if (hdr) append(" HDR")
        }
}

enum class TrackKind { NONE, ORIGINAL, DUBBED, AI_DUBBED }

/** One audio language/track of a video (original or dubbed). */
data class AudioTrack(
    val key: String,
    /** BCP-47 tag such as "ar" or "en-US"; null when the site gives none. */
    val langTag: String?,
    val kind: TrackKind,
    val bestId: String,
    /** AAC/m4a variant, preferred when merging into MP4. */
    val m4aId: String?,
    val sizeBytes: Long?,
)

data class ProbeResult(
    val url: String,
    val title: String,
    val thumbnail: String?,
    val uploader: String?,
    val durationSec: Long,
    val isPlaylist: Boolean,
    val playlistTitle: String?,
    val entries: List<Pair<Int, String>>,
    val videoOptions: List<VideoOption>,
    val audioTracks: List<AudioTrack>,
    val bestAudioSize: Long?,
)

/**
 * Asks yt-dlp for the real, complete format list of a link (every resolution, every
 * audio language) instead of guessing it. The sheet is built from this.
 */
object MediaProbe {

    private const val TAG = "UnicaProbe"

    fun probe(ctx: Context, url: String): ProbeResult {
        val isPlaylist = DownloadRepo.isPlaylistUrl(url)
        val profile = Profiles.current(ctx)
        var last: Exception? = null
        // The sheet must answer quickly, so only the first two non-refresh strategies are tried.
        for (strategy in profile.strategies.filter { !it.updateFirst }.take(2)) {
            try {
                val opts = buildList {
                    addAll(Engine.commonOptions(ctx, url))
                    addAll(strategy.options)
                    add(Opt("--dump-single-json"))
                    if (isPlaylist) {
                        add(Opt("--yes-playlist"))
                        add(Opt("--flat-playlist"))
                        add(Opt("--playlist-end", "100"))
                    } else {
                        add(Opt("--no-playlist"))
                    }
                }
                val out = Engine.execute(ctx, url, opts).out
                return parse(url, out)
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "probe strategy ${strategy.name} failed", e)
                last = e
                if (Engine.isFatal(ctx, Engine.cleanError(e.message))) break
            }
        }
        throw last ?: IllegalStateException("probe failed")
    }

    internal fun parse(url: String, out: String): ProbeResult {
        val start = out.indexOf('{')
        require(start >= 0) { "no JSON in yt-dlp output" }
        val json = JSONObject(out.substring(start))

        val isPlaylist = json.str("_type") == "playlist" || json.has("entries")
        val entries = ArrayList<Pair<Int, String>>()
        if (isPlaylist) {
            val arr: JSONArray = json.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                entries.add(i + 1 to (e.str("title") ?: "#${i + 1}"))
            }
        }

        val duration = (json.num("duration") ?: 0.0).toLong()
        val formats: List<Fmt> =
            if (isPlaylist) emptyList() else parseFormats(json.optJSONArray("formats"), duration)

        val tracks = buildAudioTracks(formats)
        return ProbeResult(
            url = url,
            title = json.str("title") ?: url,
            thumbnail = json.str("thumbnail") ?: DownloadRepo.getQuickThumbnail(url),
            uploader = json.str("uploader") ?: json.str("channel"),
            durationSec = duration,
            isPlaylist = isPlaylist,
            playlistTitle = if (isPlaylist) json.str("title") else null,
            entries = entries,
            videoOptions = buildVideoOptions(formats),
            audioTracks = tracks,
            bestAudioSize = tracks.mapNotNull { it.sizeBytes }.maxOrNull(),
        )
    }

    // ---------------------------------------------------------------- formats

    private class Fmt(
        val id: String,
        val ext: String,
        val vcodec: String?,
        val acodec: String?,
        val width: Int?,
        val height: Int?,
        val fps: Double?,
        val tbr: Double?,
        val abr: Double?,
        val size: Long?,
        val lang: String?,
        val langPref: Int,
        val note: String,
        val hdr: Boolean,
    ) {
        val hasVideo: Boolean get() = vcodec != "none" && (vcodec != null || height != null)
        val audioOnly: Boolean get() = vcodec == "none" && acodec != "none"
        val muxed: Boolean get() = hasVideo && acodec != "none"
        val bitrate: Double get() = abr ?: tbr ?: 0.0
    }

    private fun parseFormats(arr: JSONArray?, durationSec: Long): List<Fmt> {
        if (arr == null) return emptyList()
        val out = ArrayList<Fmt>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val id = f.str("format_id") ?: continue
            val ext = f.str("ext") ?: ""
            val note = f.str("format_note") ?: ""
            val protocol = f.str("protocol") ?: ""

            // storyboards, DRM and login-only "Premium" streams are never downloadable.
            if (ext == "mhtml" || protocol.startsWith("mhtml") || note.contains("storyboard", true)) continue
            if (f.optBoolean("has_drm", false) || note.contains("premium", true)) continue

            val tbr = f.num("tbr")
            val size = f.num("filesize")?.toLong()
                ?: f.num("filesize_approx")?.toLong()
                ?: if (tbr != null && durationSec > 0) (tbr * 125.0 * durationSec).toLong() else null

            val range = f.str("dynamic_range")
            out.add(
                Fmt(
                    id = id,
                    ext = ext,
                    vcodec = f.str("vcodec"),
                    acodec = f.str("acodec"),
                    width = f.num("width")?.toInt(),
                    height = f.num("height")?.toInt(),
                    fps = f.num("fps"),
                    tbr = tbr,
                    abr = f.num("abr"),
                    size = size,
                    lang = f.str("language"),
                    langPref = f.num("language_preference")?.toInt() ?: 0,
                    note = note,
                    hdr = range != null && !range.equals("SDR", true),
                )
            )
        }
        return out
    }

    private fun codecRank(vcodec: String?): Int {
        val c = vcodec?.lowercase() ?: return 5
        return when {
            c.startsWith("avc") || c.startsWith("h264") -> 0
            c.startsWith("vp09") || c.startsWith("vp9") -> 1
            c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("h265") -> 2
            c.startsWith("av01") || c.startsWith("av1") -> 4
            else -> 3
        }
    }

    private fun codecName(vcodec: String?): String {
        val c = vcodec?.lowercase() ?: return ""
        return when {
            c.startsWith("avc") || c.startsWith("h264") -> "H.264"
            c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
            c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("h265") -> "H.265"
            c.startsWith("av01") || c.startsWith("av1") -> "AV1"
            c == "none" -> ""
            else -> c.substringBefore('.').uppercase()
        }
    }

    private fun shortSide(f: Fmt): Int {
        val h = f.height ?: 0
        val w = f.width ?: return h
        return if (w in 1 until h) w else h
    }

    private fun buildVideoOptions(formats: List<Fmt>): List<VideoOption> {
        val groups = formats
            .filter { it.hasVideo && it.height != null }
            .groupBy { Triple(shortSide(it), if ((it.fps ?: 0.0) >= 48) 60 else 30, it.hdr) }

        val audioSize = bestAudioFor(formats)
        return groups.map { (key, list) ->
            // Prefer the codec the phone decodes in hardware, then a video-only stream (so any
            // audio language can be merged in), then the highest bitrate.
            val best = list.sortedWith(
                compareBy<Fmt>(
                    { codecRank(it.vcodec) },
                    { if (it.muxed) 1 else 0 },
                    { -(it.tbr ?: 0.0) },
                )
            ).first()
            VideoOption(
                res = key.first,
                fps = key.second,
                hdr = key.third,
                height = best.height ?: key.first,
                formatId = best.id,
                muxed = best.muxed,
                ext = best.ext,
                codec = codecName(best.vcodec),
                sizeBytes = best.size?.let { it + if (best.muxed) 0L else (audioSize ?: 0L) },
            )
        }.sortedWith(
            compareByDescending<VideoOption> { it.res }
                .thenByDescending { it.fps }
                .thenBy { it.hdr }
        )
    }

    private fun bestAudioFor(formats: List<Fmt>): Long? =
        formats.filter { it.audioOnly }.maxByOrNull { it.bitrate }?.size

    private fun trackKind(note: String): TrackKind {
        val n = note.lowercase()
        return when {
            n.contains("dubbed-auto") || n.contains("auto-dubbed") -> TrackKind.AI_DUBBED
            n.contains("dubbed") -> TrackKind.DUBBED
            n.contains("original") -> TrackKind.ORIGINAL
            else -> TrackKind.NONE
        }
    }

    private fun buildAudioTracks(formats: List<Fmt>): List<AudioTrack> {
        val byLang = formats.filter { it.audioOnly }.groupBy { it.lang?.lowercase() ?: "und" }
        return byLang.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<Fmt>>> { e -> e.value.maxOf { it.langPref } }
                    .thenBy { it.key }
            )
            .map { (key, list) ->
                val best = list.maxByOrNull { it.bitrate }!!
                val m4a = list
                    .filter { it.ext == "m4a" || it.acodec?.startsWith("mp4a") == true }
                    .maxByOrNull { it.bitrate }
                AudioTrack(
                    key = key,
                    langTag = if (key == "und") null else best.lang,
                    kind = trackKind(best.note),
                    bestId = best.id,
                    m4aId = m4a?.id,
                    sizeBytes = best.size,
                )
            }
    }

    // ---------------------------------------------------------------- json helpers

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONObject.num(key: String): Double? =
        if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }
}
