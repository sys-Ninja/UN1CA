package io.mesalabs.unica.downloader

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL

/**
 * Keeps the extractor side of the feature fresh without touching the ROM.
 *
 * A refresh does two independent things:
 *  1. pulls the newest engine rules (how yt-dlp is driven) from the repository, and
 *  2. pulls the newest yt-dlp release (the site extractors).
 * Together they cover both "a site changed" and "our options need tuning" cases.
 */
object UpdateManager {

    private const val TAG = "UnicaUpdate"
    private const val RETRY_UPDATE_MIN_GAP_MS = 2 * 60 * 60 * 1000L
    private const val CATCH_UP_AFTER_MS = 36 * 60 * 60 * 1000L
    private const val CATCH_UP_MIN_GAP_MS = 6 * 60 * 60 * 1000L

    enum class Outcome { UPDATED, UP_TO_DATE, FAILED, DEFERRED }

    /**
     * Blocking; call from a background thread.
     * @param force run even while a download is active (the swap is then the caller's risk)
     */
    @Synchronized
    fun refreshAll(ctx: Context, force: Boolean = false): Outcome {
        val app = ctx.applicationContext
        val prefs = Prefs.get(app)

        // Replacing the yt-dlp binary under a running download would corrupt it.
        if (!force && DownloadRepo.all().any { it.status == DlStatus.RUNNING }) return Outcome.DEFERRED

        App.instance.ensureInit(app)
        if (!App.instance.libReady) return Outcome.FAILED

        prefs.lastUpdateAttempt = System.currentTimeMillis()
        Profiles.refreshRemote(app)

        val channel = when (Profiles.current(app).channel) {
            "stable" -> YoutubeDL.UpdateChannel.STABLE
            "master" -> YoutubeDL.UpdateChannel.MASTER
            else -> YoutubeDL.UpdateChannel.NIGHTLY
        }

        return try {
            val status = YoutubeDL.getInstance().updateYoutubeDL(app, channel)
            prefs.lastUpdateCheck = System.currentTimeMillis()
            prefs.lastUpdateResult = "ok"
            App.saveYtdlpVersion(app)
            if (status == YoutubeDL.UpdateStatus.DONE) {
                // A newer yt-dlp may understand options the old one rejected.
                Engine.forgetUnsupported(app)
                Outcome.UPDATED
            } else {
                Outcome.UP_TO_DATE
            }
        } catch (e: Exception) {
            Log.w(TAG, "yt-dlp update failed", e)
            prefs.lastUpdateResult = ("failed: " + (e.message ?: e.javaClass.simpleName)).take(120)
            Outcome.FAILED
        }
    }

    /** For the recovery chain of a failed download: rate-limited so GitHub is not hammered. */
    fun refreshIfStale(ctx: Context): Boolean {
        val prefs = Prefs.get(ctx)
        if (System.currentTimeMillis() - prefs.lastUpdateAttempt < RETRY_UPDATE_MIN_GAP_MS) return false
        return refreshAll(ctx, force = true) == Outcome.UPDATED
    }

    /**
     * Safety net for a missed midnight (phone off, no network): when the app process starts
     * and the last good check is old, refresh once in the background.
     */
    fun catchUpIfNeeded(ctx: Context) {
        val prefs = Prefs.get(ctx)
        if (!prefs.autoUpdate) return
        val now = System.currentTimeMillis()
        val stale = now - prefs.lastUpdateCheck > CATCH_UP_AFTER_MS
        val recentlyTried = now - prefs.lastUpdateAttempt < CATCH_UP_MIN_GAP_MS
        if (stale && !recentlyTried) refreshAll(ctx)
    }
}
