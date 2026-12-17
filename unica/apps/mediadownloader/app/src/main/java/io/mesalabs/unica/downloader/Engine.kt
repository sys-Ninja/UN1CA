package io.mesalabs.unica.downloader

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Single entry point for every yt-dlp invocation. It owns three things that used to be
 * scattered (and fragile): the option set shared by all requests, the self-healing of
 * options the bundled yt-dlp does not understand, and error classification.
 */
object Engine {

    private const val TAG = "UnicaEngine"

    private val unsupported: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var unsupportedLoaded = false

    private val noSuchOption = Regex("no such option: (--?[A-Za-z0-9-]+)")

    fun cacheDir(ctx: Context): File =
        File(ctx.applicationContext.cacheDir, "yt-dlp").apply { mkdirs() }

    /** Options every request gets, regardless of what it does. */
    fun commonOptions(ctx: Context, url: String): List<Opt> = buildList {
        addAll(Profiles.current(ctx).commonOptions)
        // A persistent cache keeps the YouTube player scripts between runs, which is what
        // makes the second extraction several times faster than the first.
        add(Opt("--cache-dir", cacheDir(ctx).absolutePath))
        add(Opt("--no-warnings"))
        if (DownloadRepo.isTikTok(url)) add(Opt("--referer", "https://www.tiktok.com/"))
    }

    /**
     * Runs yt-dlp. If the bundled yt-dlp is too old to know one of our options, that option
     * is remembered and dropped, and the run is repeated, so a new flag can never break
     * downloads on a device that has not updated yet.
     */
    fun execute(
        ctx: Context,
        url: String,
        options: List<Opt>,
        processId: String? = null,
        callback: ((Float, Long, String) -> Unit)? = null,
    ): YoutubeDLResponse {
        App.instance.ensureInit(ctx)
        loadUnsupported(ctx)
        var repairs = 0
        while (true) {
            val request = YoutubeDLRequest(url)
            for (o in options) {
                if (o.flag in unsupported) continue
                val v = o.value
                if (v != null) request.addOption(o.flag, v) else request.addOption(o.flag)
            }
            try {
                return YoutubeDL.getInstance().execute(request, processId, callback)
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: Exception) {
                val bad = noSuchOption.find(e.message ?: "")?.groupValues?.get(1)
                if (bad != null && repairs < 4 && unsupported.add(bad)) {
                    repairs++
                    Log.w(TAG, "yt-dlp does not know $bad, retrying without it")
                    Prefs.get(ctx).unsupportedOptions = unsupported.toSet()
                    continue
                }
                throw e
            }
        }
    }

    /** Called after yt-dlp itself was updated: newer builds may understand more options. */
    fun forgetUnsupported(ctx: Context) {
        unsupported.clear()
        unsupportedLoaded = true
        Prefs.get(ctx).unsupportedOptions = emptySet()
    }

    private fun loadUnsupported(ctx: Context) {
        if (unsupportedLoaded) return
        synchronized(this) {
            if (!unsupportedLoaded) {
                unsupported.addAll(Prefs.get(ctx).unsupportedOptions)
                unsupportedLoaded = true
            }
        }
    }

    /** The most useful single line of a yt-dlp failure. */
    fun cleanError(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errorLine = lines.lastOrNull { it.contains("ERROR:") }
            ?.substringAfter("ERROR:")?.trim()
        return (errorLine ?: lines.last()).take(300)
    }

    /** True when retrying with another method cannot help (private, removed, unsupported...). */
    fun isFatal(ctx: Context, cleaned: String): Boolean {
        if (cleaned.isBlank()) return false
        val lower = cleaned.lowercase()
        return Profiles.current(ctx).fatal.any { lower.contains(it) }
    }

    /** Maps a raw failure to a localized, human sentence. */
    fun friendlyError(ctx: Context, cleaned: String?, audioOnly: Boolean = false): String {
        val lower = cleaned?.lowercase().orEmpty()
        val res = when {
            lower == MARK_NO_VIDEO -> R.string.err_no_video
            // A video request has no video-capable format left: the site only offered audio.
            !audioOnly && lower.contains("requested format is not available") -> R.string.err_no_video
            lower.contains("private") -> R.string.err_private
            lower.contains("members-only") || lower.contains("join this channel") -> R.string.err_members
            lower.contains("not available in your country") || lower.contains("geo") -> R.string.err_geo
            lower.contains("sign in") || lower.contains("log in") || lower.contains("login") ||
                lower.contains("cookies") -> R.string.err_login
            lower.contains("unsupported url") -> R.string.err_unsupported
            lower.contains("removed") || lower.contains("unavailable") -> R.string.err_unavailable
            lower.contains("timed out") || lower.contains("temporary failure") ||
                lower.contains("name resolution") || lower.contains("network") ||
                lower.contains("connection") -> R.string.err_network
            else -> R.string.extract_failed
        }
        return ctx.getString(res)
    }

    /** Marker stored as the failure reason when a "video" download produced no picture. */
    const val MARK_NO_VIDEO = "no video track"
}
