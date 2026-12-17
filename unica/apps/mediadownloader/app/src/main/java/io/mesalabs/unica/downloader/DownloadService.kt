package io.mesalabs.unica.downloader

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val working = AtomicBoolean(false)
    private lateinit var nm: NotificationManager

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                intent.getStringExtra(EXTRA_ID)?.let { id ->
                    try { YoutubeDL.getInstance().destroyProcessById(id) }
                    catch (e: Exception) { Log.w(App.TAG, "cancel failed", e) }
                    DownloadRepo.update(id) { it.status = DlStatus.CANCELLED }
                    nm.cancel(id.hashCode())
                }
            }
            else -> {
                startForeground(FG_ID, baseNotification(getString(R.string.notif_preparing)))
                pump()
            }
        }
        return START_NOT_STICKY
    }

    private fun pump() {
        if (!working.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (true) {
                    val item = DownloadRepo.nextQueued() ?: break
                    runDownload(item)
                }
            } finally {
                working.set(false)
                // Detach so any "done"/"failed" notification posted just before
                // this call is still visible to the user.
                stopForeground(STOP_FOREGROUND_DETACH)
                // The detached foreground notification has ongoing=true so the
                // user CANNOT swipe it away. Cancel it explicitly so it vanishes
                // the moment all downloads are finished.
                nm.cancel(FG_ID)
                stopSelf()
            }
        }
    }

    /** Load thumbnail bitmap via Coil — best-effort, null on any failure. */
    private suspend fun loadThumbnail(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        return try {
            val loader = ImageLoader(this@DownloadService)
            val req = ImageRequest.Builder(this@DownloadService)
                .data(url)
                .allowHardware(false)
                .size(256, 256)
                .build()
            when (val result = loader.execute(req)) {
                is SuccessResult -> result.drawable.toBitmap()
                is ErrorResult  -> null
            }
        } catch (e: Exception) {
            Log.w(App.TAG, "thumbnail load failed", e)
            null
        }
    }

    /** Notify MediaScanner so the file appears in Gallery / Studio immediately. */
    private fun scanFile(path: String?) {
        if (path == null) return
        MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null) { p, _ ->
            Log.d(App.TAG, "MediaScanner scanned: $p")
        }
    }

    /** Scan multiple files at once — used after playlist downloads. */
    private fun scanFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        MediaScannerConnection.scanFile(applicationContext, paths.toTypedArray(), null) { p, _ ->
            Log.d(App.TAG, "MediaScanner scanned: $p")
        }
    }

    private fun runDownload(item: DownloadItem) {
        DownloadRepo.update(item.id) { it.status = DlStatus.RUNNING }
        notifyProgress(item.id, item.title, 0f, "", null)

        // Load thumbnail asynchronously — doesn't block the download
        var thumb: Bitmap? = null
        scope.launch {
            thumb = loadThumbnail(item.thumbnail)
            if (thumb != null) notifyProgress(item.id, item.title, 0f, "", thumb)
        }

        // Snapshot existing files before download so we can diff afterwards
        val prefs = Prefs.get(this)
        val dlDir = File(prefs.downloadDir).also { it.mkdirs() }
        val before: Set<String> = dlDir.walkTopDown()
            .filter { it.isFile }
            .map { it.absolutePath }
            .toHashSet()

        val isPlaylist = item.playlistTitle != null || DownloadRepo.isPlaylistUrl(item.url)
        val strategies = Profiles.current(this).strategies
        var reason: String? = null

        for ((index, strategy) in strategies.withIndex()) {
            if (strategy.updateFirst) {
                val updated = UpdateManager.refreshIfStale(this)
                // Nothing new to try: repeating the previous attempt unchanged only wastes time.
                if (!updated && strategy.options.isEmpty() && !strategy.relaxFormat) continue
            }
            if (index > 0) {
                val status = getString(R.string.notif_retrying, index + 1, strategies.size)
                DownloadRepo.update(item.id) { it.progress = 0f; it.line = status }
                notifyProgress(item.id, item.title, 0f, status, thumb)
            }

            var failure: String? = null
            var response: com.yausername.youtubedl_android.YoutubeDLResponse? = null
            try {
                response = Engine.execute(
                    this, item.url, DownloadRepo.buildOptions(this, item, strategy), item.id
                ) { progress, etaSec, line ->
                    DownloadRepo.update(item.id) {
                        it.progress = progress
                        it.etaSeconds = etaSec
                        it.line = line
                    }
                    notifyProgress(item.id, item.title, progress, line, thumb)
                }
                Log.i(App.TAG, "done ${item.id} via ${strategy.name}: ${response.elapsedTime}ms")
            } catch (e: YoutubeDL.CanceledException) {
                DownloadRepo.update(item.id) { it.status = DlStatus.CANCELLED }
                nm.cancel(item.id.hashCode())
                return
            } catch (e: Exception) {
                failure = Engine.cleanError(e.message)
                Log.e(App.TAG, "download failed via ${strategy.name}: $failure", e)
            }

            val outputs = collectOutputs(dlDir, before, response?.out)

            if (failure != null) {
                // A playlist where some items succeeded is still a (partial) success.
                if (!(isPlaylist && outputs.isNotEmpty())) {
                    reason = failure
                    if (Engine.isFatal(this, failure)) break
                    continue
                }
            }

            val problem = verify(item, outputs)
            if (problem != null) {
                Log.w(App.TAG, "result rejected via ${strategy.name}: $problem")
                reason = problem
                if (problem == Engine.MARK_NO_VIDEO) outputs.forEach { it.delete() }
                continue
            }

            finishSuccess(item, outputs, thumb)
            return
        }

        DownloadRepo.update(item.id) {
            it.status = DlStatus.FAILED
            it.error = reason
        }
        nm.cancel(item.id.hashCode())
        notifyFailed(item, Engine.friendlyError(this, reason, item.audioOnly))
    }

    /** Files this run produced, including ones yt-dlp reported as already present. */
    private fun collectOutputs(dlDir: File, before: Set<String>, stdout: String?): List<File> {
        val fresh = dlDir.walkTopDown()
            .filter { it.isFile && it.absolutePath !in before && MediaCheck.isFinalOutput(it) }
            .toMutableList()
        if (stdout != null) {
            val already = Regex("""\[download\]\s+(.+?)\s+has already been downloaded""")
            stdout.lineSequence()
                .mapNotNull { already.find(it)?.groupValues?.get(1) }
                .map { File(it) }
                .filter { it.isFile && MediaCheck.isFinalOutput(it) && fresh.none { f -> f.path == it.path } }
                .forEach { fresh.add(it) }
        }
        return fresh
    }

    /** Returns null when the result is acceptable, otherwise a short reason. */
    private fun verify(item: DownloadItem, outputs: List<File>): String? {
        if (outputs.isEmpty()) return "no output file was produced"
        if (item.audioOnly) return null
        // "null" (could not tell) counts as fine; only a definite "no picture" is rejected.
        val hasPicture = outputs.any { MediaCheck.hasVideo(it.absolutePath) != false }
        return if (hasPicture) null else Engine.MARK_NO_VIDEO
    }

    private fun finishSuccess(item: DownloadItem, outputs: List<File>, thumb: Bitmap?) {
        val paths = outputs.map { it.absolutePath }
        val filePath = paths.firstOrNull()
        val resolvedTitle = if (item.title == item.url || item.title.startsWith("http")) {
            filePath?.let {
                File(it).nameWithoutExtension.replace(Regex("""\s*\[\d+p\]$"""), "")
            } ?: item.title
        } else item.title

        DownloadRepo.update(item.id) {
            it.title = resolvedTitle
            it.status = DlStatus.DONE
            it.progress = 100f
            it.filePath = filePath
            it.fileSize = filePath?.let { p -> File(p).length() } ?: 0L
        }
        // Cancel the "in-progress" notification first
        nm.cancel(item.id.hashCode())
        // Scan all new files so Gallery/Studio see them immediately
        scanFiles(paths)
        val finalItem = if (paths.size > 1) {
            item.copy(title = "$resolvedTitle (${paths.size} items)")
        } else {
            item.copy(title = resolvedTitle)
        }
        notifyDone(finalItem, thumb)
    }

    private fun baseNotification(text: String): Notification =
        NotificationCompat.Builder(this, App.CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun notifyProgress(id: String, title: String, progress: Float, line: String, thumb: Bitmap?) {
        val cancelIntent = PendingIntent.getService(
            this, id.hashCode(),
            Intent(this, DownloadService::class.java)
                .setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, App.CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(line.take(60))
            .setProgress(100, progress.toInt().coerceIn(0, 100), progress < 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.cancel), cancelIntent)
        if (thumb != null) builder.setLargeIcon(thumb)
        nm.notify(id.hashCode(), builder.build())
    }

    private fun notifyDone(item: DownloadItem, thumb: Bitmap?) {
        val open = PendingIntent.getActivity(
            this, item.id.hashCode(),
            Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, App.CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.notif_done))
            .setContentText(item.title)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (thumb != null) builder.setLargeIcon(thumb)
        nm.notify(item.id.hashCode(), builder.build())
    }

    private fun notifyFailed(item: DownloadItem, reason: String) {
        val open = PendingIntent.getActivity(
            this, item.id.hashCode(),
            Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(item.id.hashCode(),
            NotificationCompat.Builder(this, App.CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(getString(R.string.notif_failed))
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
    }

    companion object {
        private const val FG_ID = 1001
        const val ACTION_CANCEL = "io.mesalabs.unica.downloader.CANCEL"
        const val EXTRA_ID = "id"

        fun enqueue(ctx: Context, item: DownloadItem) {
            DownloadRepo.add(item)
            ctx.startForegroundService(Intent(ctx, DownloadService::class.java))
        }
    }
}
