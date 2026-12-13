package io.mesalabs.unica.downloader

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!Prefs.get(applicationContext).autoUpdate) return@withContext Result.success()

        when (UpdateManager.refreshAll(applicationContext)) {
            // A download is running: try again later instead of swapping yt-dlp under it.
            UpdateManager.Outcome.DEFERRED -> Result.retry()
            UpdateManager.Outcome.FAILED ->
                if (runAttemptCount < 4) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}
