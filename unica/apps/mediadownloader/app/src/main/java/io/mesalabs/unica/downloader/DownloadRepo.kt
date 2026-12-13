package io.mesalabs.unica.downloader

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class DlStatus {
    QUEUED, RUNNING, DONE, FAILED, CANCELLED
}

data class DownloadItem(
    val id: String,
    val url: String,
    var title: String,
    val audioOnly: Boolean,
    val quality: String,
    val thumbnail: String? = null,
    val playlistTitle: String? = null,
    val playlistItems: String? = null,
    var status: DlStatus = DlStatus.QUEUED,
    var progress: Float = 0f,
    var etaSeconds: Long = 0,
    var line: String = "",
    var filePath: String? = null,
    var error: String? = null,
    var fileSize: Long = 0L,
    var dateAdded: Long = System.currentTimeMillis(),
    // Exact choices made in the sheet (all optional, see FormatPlanner).
    val videoFormatId: String? = null,
    val videoMuxed: Boolean = false,
    val audioFormatId: String? = null,
    val audioLang: String? = null,
    val heightCap: Int? = null,
    /** "mp3" or "m4a", only used when [audioOnly]. */
    val audioContainer: String = "mp3",
)

data class VideoMeta(
    val url: String,
    val title: String,
    val thumbnail: String?,
    val isPlaylist: Boolean,
    val playlistTitle: String?,
    val entries: List<Pair<Int, String>>,
)

object DownloadRepo {

    private val items = LinkedHashMap<String, DownloadItem>()
    private val _flow = MutableStateFlow<List<DownloadItem>>(emptyList())
    val flow: StateFlow<List<DownloadItem>> = _flow

    @Synchronized fun add(item: DownloadItem) {
        items[item.id] = item
        publish()
    }

    @Synchronized
    fun update(id: String, block: (DownloadItem) -> Unit) {
        items[id]?.let { block(it) }
        publish()
    }

    @Synchronized fun get(id: String): DownloadItem? = items[id]
    @Synchronized fun all(): List<DownloadItem> = items.values.toList()
    @Synchronized fun nextQueued(): DownloadItem? = items.values.firstOrNull { it.status == DlStatus.QUEUED }
    @Synchronized fun remove(id: String) {
        items.remove(id)
        publish()
    }

    @Synchronized
    fun delete(item: DownloadItem) {
        item.filePath?.let { path ->
            try {
                val f = File(path)
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        items.remove(item.id)
        publish()
    }

    private fun publish() {
        _flow.value = items.values.toList()
    }

    /**
     * Scans storage folder to ensure any downloaded file on disk is properly indexed and displayed!
     */
    suspend fun syncFromStorage(context: Context) = withContext(Dispatchers.IO) {
        val prefs = Prefs.get(context)
        val baseDir = File(prefs.downloadDir)
        if (!baseDir.exists()) return@withContext

        val foundFiles = mutableListOf<File>()
        fun scan(dir: File) {
            val list = dir.listFiles() ?: return
            for (f in list) {
                if (f.isDirectory) {
                    scan(f)
                } else {
                    val ext = f.extension.lowercase()
                    if (ext in listOf("mp4", "mp3", "m4a", "webm", "mkv", "mov", "flv")) {
                        foundFiles.add(f)
                    }
                }
            }
        }
        scan(baseDir)

        synchronized(DownloadRepo) {
            for (f in foundFiles) {
                val path = f.absolutePath
                val alreadyTracked = items.values.any { it.filePath == path }
                if (!alreadyTracked) {
                    val isAudio = f.extension.lowercase() in listOf("mp3", "m4a", "aac", "wav")
                    val item = DownloadItem(
                        id = "disk_${f.name}_${f.lastModified()}",
                        url = "",
                        title = f.nameWithoutExtension.replace('_', ' '),
                        audioOnly = isAudio,
                        quality = if (isAudio) "MP3" else "Video",
                        status = DlStatus.DONE,
                        progress = 100f,
                        filePath = path,
                        fileSize = f.length(),
                        dateAdded = f.lastModified()
                    )
                    items[item.id] = item
                }
            }
            publish()
        }
    }

    fun isTikTok(url: String): Boolean {
        val host = try { Uri.parse(url).host?.lowercase() ?: "" } catch (e: Exception) { "" }
        return host == "tiktok.com" || host.endsWith(".tiktok.com")
    }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("list=") || lower.contains("/playlist") || lower.contains("/sets/")
    }

    fun getQuickThumbnail(url: String): String? {
        val ytRegex = Regex("(?:youtu\\.be/|youtube\\.com/(?:embed/|v/|watch\\?v=|watch\\?.+&v=))([\\w-]{11})")
        val match = ytRegex.find(url)
        if (match != null) {
            val id = match.groupValues[1]
            return "https://i.ytimg.com/vi/${id}/hqdefault.jpg"
        }
        return null
    }

    /** Lightweight view of [ProbeResult] kept for callers that only need title/playlist data. */
    fun fetchMeta(url: String): VideoMeta {
        val r = MediaProbe.probe(App.instance, url)
        return VideoMeta(
            url = url,
            title = r.title,
            thumbnail = r.thumbnail,
            isPlaylist = r.isPlaylist,
            playlistTitle = r.playlistTitle,
            entries = r.entries,
        )
    }

    fun sanitize(name: String): String =
        name.replace(Regex("[\\/:*?\"<>|]"), "_").trim().take(120).ifBlank { "playlist" }

    /**
     * Builds the complete yt-dlp option list for one download attempt.
     * [strategy] decides which recovery variant (client set, relaxed format...) is used.
     */
    fun buildOptions(ctx: Context, item: DownloadItem, strategy: Strategy): List<Opt> {
        val prefs = Prefs.get(ctx)
        val baseDir = File(prefs.downloadDir)
        val isPl = item.playlistTitle != null || isPlaylistUrl(item.url)

        // Keep the quality in the file name so two qualities of one video never collide
        // (yt-dlp would otherwise report "already downloaded" for the second one).
        val qualityTag = if (item.audioOnly) "" else "%(height& [{}p]|)s"
        val outTemplate = if (isPl && prefs.organizePlaylists) {
            val dir = File(baseDir, sanitize(item.playlistTitle ?: "Playlist"))
            "${dir.absolutePath}/%(playlist_index|0)02d - %(title).120B$qualityTag.%(ext)s"
        } else {
            "${baseDir.absolutePath}/%(title).120B$qualityTag.%(ext)s"
        }

        return buildList {
            addAll(Engine.commonOptions(ctx, item.url))
            addAll(strategy.options)

            add(Opt("-o", outTemplate))
            add(Opt("--no-mtime"))
            // Keeps Arabic and other non-Latin titles readable; only characters the
            // storage layer rejects are replaced (--restrict-filenames turned them into "_").
            add(Opt("--windows-filenames"))
            add(Opt("--embed-metadata"))

            // Anti-freeze, multi-threaded and anti-throttling.
            add(Opt("-N", "4"))
            add(Opt("--http-chunk-size", "10M"))
            add(Opt("--buffer-size", "64K"))
            add(Opt("--retries", "10"))
            add(Opt("--fragment-retries", "10"))
            add(Opt("--file-access-retries", "5"))
            add(Opt("--retry-sleep", "fragment:exp=1:10"))

            if (isPl) {
                add(Opt("--yes-playlist"))
                add(Opt("--ignore-errors"))
                add(Opt("--no-abort-on-error"))
                item.playlistItems?.let { add(Opt("--playlist-items", it)) }
            } else {
                add(Opt("--no-playlist"))
            }

            add(Opt("-f", FormatPlanner.selector(item, strategy.relaxFormat)))

            if (item.audioOnly) {
                add(Opt("-x"))
                add(Opt("--audio-format", item.audioContainer))
                add(Opt("--audio-quality", "0"))
            } else {
                if (item.videoFormatId == null || strategy.relaxFormat) {
                    add(Opt("-S", FormatPlanner.SORT_ORDER))
                }
                // mp4 whenever the streams allow it (best compatibility), mkv otherwise.
                // No muxer-specific ffmpeg flags here: mkv would reject "-movflags".
                add(Opt("--merge-output-format", "mp4/mkv"))
            }
        }
    }

    fun hasSpace(ctx: Context): Boolean {
        return try {
            File(Prefs.get(ctx).downloadDir).apply { mkdirs() }.usableSpace > 500L * 1024 * 1024
        } catch (e: Exception) {
            Log.w(App.TAG, "space check failed", e)
            true
        }
    }
}
