package io.mesalabs.unica.downloader

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Runs the extractor refresh every day at 00:00 local time, in the background. */
object UpdateScheduler {

    private const val WORK_NAME = "ytdlp_midnight_update"
    private const val LEGACY_WORK_NAME = "ytdlp_update"

    /** Spreads devices over a few minutes so they do not all hit GitHub at 00:00:00. */
    private const val JITTER_MINUTES = 10

    /** Milliseconds from [now] until the next local midnight. */
    fun delayUntilMidnightMs(now: Calendar = Calendar.getInstance()): Long {
        val next = (now.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return next.timeInMillis - now.timeInMillis
    }

    /**
     * @param replace restart the countdown (time zone or clock changed, user re-enabled it);
     * otherwise an already scheduled run is left alone so process restarts never push it back.
     */
    fun schedule(ctx: Context, replace: Boolean = false) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        wm.cancelUniqueWork(LEGACY_WORK_NAME)

        val delayMs = delayUntilMidnightMs() +
            TimeUnit.MINUTES.toMillis(Random.nextInt(JITTER_MINUTES).toLong())

        val request = PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()

        wm.enqueueUniquePeriodicWork(
            WORK_NAME,
            if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
            else ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun cancel(ctx: Context) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        wm.cancelUniqueWork(WORK_NAME)
        wm.cancelUniqueWork(LEGACY_WORK_NAME)
    }
}
