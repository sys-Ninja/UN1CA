package io.mesalabs.unica.downloader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Patterns
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.mesalabs.unica.downloader.databinding.ItemQualityRowBinding
import io.mesalabs.unica.downloader.databinding.SheetQuickDownloadBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

class QuickDownloadActivity : AppCompatActivity() {

    /** One line of the quality list: either a probed format or a generic preset. */
    private data class Row(
        val key: String,
        val title: String,
        val subtitle: String,
        val best: Boolean,
        val video: VideoOption?,
        val height: Int?,
    )

    private lateinit var binding: SheetQuickDownloadBinding
    private lateinit var dialog: BottomSheetDialog
    private var url: String? = null
    private var fastMeta: FastMeta? = null
    private var probe: ProbeResult? = null
    private var probeFailed = false
    private var probeJob: Job? = null
    private val checkboxes = mutableListOf<CheckBox>()

    private var audioOnly = false
    private var selectedKey: String? = null
    private var selectedTrack: AudioTrack? = null
    private var audioContainer = "mp3"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = Prefs.get(this)
        if (!prefs.enabled) {
            finish()
            return
        }

        url = extractUrl(intent)
        if (url == null) {
            Toast.makeText(this, R.string.no_link_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding = SheetQuickDownloadBinding.inflate(layoutInflater)
        dialog = BottomSheetDialog(this)
        dialog.setContentView(binding.root)
        dialog.setOnDismissListener { finish() }
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

        // Open the sheet immediately; details stream in afterwards.
        dialog.show()

        audioOnly = prefs.defaultType == "audio"
        audioContainer = prefs.lastAudioFormat.takeIf { it == "m4a" } ?: "mp3"

        binding.modeToggle.check(if (audioOnly) R.id.btnModeAudio else R.id.btnModeVideo)
        binding.modeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                audioOnly = checkedId == R.id.btnModeAudio
                render()
            }
        }

        binding.chipMp3.setOnClickListener { audioContainer = "mp3"; updateDownloadButton() }
        binding.chipM4a.setOnClickListener { audioContainer = "m4a"; updateDownloadButton() }
        if (audioContainer == "m4a") binding.chipM4a.isChecked = true else binding.chipMp3.isChecked = true

        binding.audioTrackRow.setOnClickListener { pickAudioTrack() }
        binding.btnDownload.setOnClickListener { start() }
        binding.btnDownloads.setOnClickListener {
            startActivity(Intent(this, DownloadsActivity::class.java))
            dialog.dismiss()
        }

        beginLoading(url!!)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val newUrl = extractUrl(intent) ?: return
        if (newUrl == url) return
        url = newUrl
        beginLoading(newUrl)
    }

    private fun beginLoading(targetUrl: String) {
        probeJob?.cancel()
        probe = null
        probeFailed = false
        fastMeta = null
        selectedKey = null
        selectedTrack = null
        checkboxes.clear()

        binding.playlistGroup.visibility = View.GONE
        binding.progress.visibility = View.VISIBLE
        binding.durationBadge.visibility = View.GONE
        binding.thumbnail.setImageDrawable(null)

        val host = hostOf(targetUrl)
        binding.title.text = if (host.isNotBlank()) host.uppercase() else targetUrl
        binding.subtitle.text = targetUrl

        showHint(loading = true, text = getString(R.string.loading_formats))
        render()

        fastExtract(targetUrl)
        loadProbe(targetUrl)
    }

    // ------------------------------------------------------------ data loading

    /** Title and thumbnail within ~200 ms, long before the full format list is ready. */
    private fun fastExtract(targetUrl: String) {
        lifecycleScope.launch {
            FastMetaExtractor.getQuickThumbnail(targetUrl)?.let {
                binding.thumbnail.load(it) { crossfade(200) }
            }
            val fMeta = FastMetaExtractor.extract(targetUrl)
            if (fMeta != null && !isFinishing && probe == null && targetUrl == url) {
                fastMeta = fMeta
                binding.title.text = fMeta.title
                binding.subtitle.text = fMeta.siteName
                if (!fMeta.thumbnail.isNullOrBlank()) {
                    binding.thumbnail.load(fMeta.thumbnail) { crossfade(200) }
                }
                binding.progress.visibility = View.GONE
            }
        }
    }

    private fun loadProbe(targetUrl: String) {
        probeJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                var waited = 0
                while (!App.instance.libReady && waited < 200) {
                    delay(50)
                    waited++
                }
                val result = MediaProbe.probe(App.instance, targetUrl)
                withContext(Dispatchers.Main) {
                    if (isFinishing || targetUrl != url) return@withContext
                    probe = result
                    onProbeReady(result)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isFinishing || targetUrl != url) return@withContext
                    probeFailed = true
                    binding.progress.visibility = View.GONE
                    showHint(loading = false, text = getString(R.string.formats_failed))
                    render()
                }
            }
        }
    }

    private fun onProbeReady(p: ProbeResult) {
        binding.progress.visibility = View.GONE
        binding.title.text = p.title
        binding.subtitle.text = listOfNotNull(hostOf(p.url).uppercase().ifBlank { null }, p.uploader)
            .joinToString(" · ")
        if (p.durationSec > 0) {
            binding.durationBadge.text = DateUtils.formatElapsedTime(p.durationSec)
            binding.durationBadge.visibility = View.VISIBLE
        }
        if (!p.thumbnail.isNullOrBlank()) {
            binding.thumbnail.load(p.thumbnail) { crossfade(300) }
        }
        if (p.isPlaylist) setupPlaylistUi(p)

        selectedTrack = chooseDefaultTrack(p.audioTracks)
        showHint(loading = false, text = "")
        render()
    }

    /** Last language the user picked wins; otherwise the first (original) track. */
    private fun chooseDefaultTrack(tracks: List<AudioTrack>): AudioTrack? {
        if (tracks.isEmpty()) return null
        val remembered = Prefs.get(this).lastAudioLang
        if (remembered.isNotBlank()) {
            tracks.firstOrNull { it.langTag?.substringBefore('-').equals(remembered, ignoreCase = true) }
                ?.let { return it }
        }
        return tracks.first()
    }

    // ------------------------------------------------------------ rendering

    private fun showHint(loading: Boolean, text: String) {
        binding.formatsHint.visibility = if (text.isBlank() && !loading) View.GONE else View.VISIBLE
        binding.formatsSpinner.visibility = if (loading) View.VISIBLE else View.GONE
        binding.formatsHintText.text = text
    }

    private fun render() {
        val p = probe
        val videoMode = !audioOnly

        binding.qualityHeader.visibility = if (videoMode) View.VISIBLE else View.GONE
        binding.qualityList.visibility = if (videoMode) View.VISIBLE else View.GONE
        binding.audioFormatGroup.visibility = if (videoMode) View.GONE else View.VISIBLE
        binding.audioTrackRow.visibility =
            if (p != null && !p.isPlaylist && p.audioTracks.size > 1) View.VISIBLE else View.GONE

        if (videoMode) buildQualityRows()
        updateTrackValue()
        updateDownloadButton()
    }

    private fun buildRows(): List<Row> {
        val p = probe
        if (p != null && !p.isPlaylist && p.videoOptions.isNotEmpty()) {
            return p.videoOptions.mapIndexed { i, v ->
                Row("v:${v.formatId}", v.label, optionSubtitle(v), i == 0, v, null)
            }
        }
        return listOf(
            Row("p:0", getString(R.string.quality_best), "", true, null, null),
            Row("p:1080", "1080p", "", false, null, 1080),
            Row("p:720", "720p", "", false, null, 720),
            Row("p:480", "480p", "", false, null, 480),
            Row("p:360", "360p", "", false, null, 360),
        )
    }

    private fun optionSubtitle(v: VideoOption): String {
        val parts = ArrayList<String>()
        if (v.codec.isNotBlank()) parts.add(v.codec)
        v.sizeBytes?.takeIf { it > 0 }?.let { parts.add("~" + Formatter.formatShortFileSize(this, it)) }
        return parts.joinToString(" · ")
    }

    private fun defaultRow(rows: List<Row>): Row {
        val cap = Prefs.get(this).defaultQuality.toIntOrNull()
        if (cap == null) return rows.first()
        return rows.firstOrNull { (it.video?.res ?: it.height ?: Int.MAX_VALUE) <= cap } ?: rows.last()
    }

    private fun currentRow(): Row {
        val rows = buildRows()
        return rows.firstOrNull { it.key == selectedKey } ?: defaultRow(rows)
    }

    private fun buildQualityRows() {
        val rows = buildRows()
        val selected = rows.firstOrNull { it.key == selectedKey } ?: defaultRow(rows)
        selectedKey = selected.key

        binding.qualityList.removeAllViews()
        for (row in rows) {
            val rb = ItemQualityRowBinding.inflate(layoutInflater, binding.qualityList, false)
            rb.rowTitle.text = row.title
            rb.rowSubtitle.text = row.subtitle
            rb.rowSubtitle.visibility = if (row.subtitle.isBlank()) View.GONE else View.VISIBLE
            rb.rowBadge.visibility = if (row.best) View.VISIBLE else View.GONE
            val isSelected = row.key == selected.key
            rb.root.isSelected = isSelected
            rb.rowCheck.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            rb.root.setOnClickListener {
                selectedKey = row.key
                buildQualityRows()
                updateDownloadButton()
            }
            binding.qualityList.addView(rb.root)
        }
    }

    private fun trackTitle(t: AudioTrack): String {
        val name = t.langTag
            ?.let { Locale.forLanguageTag(it).getDisplayName(Locale.getDefault()) }
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.track_default)
        val suffix = when (t.kind) {
            TrackKind.ORIGINAL -> getString(R.string.track_original)
            TrackKind.DUBBED -> getString(R.string.track_dubbed)
            TrackKind.AI_DUBBED -> getString(R.string.track_ai_dubbed)
            TrackKind.NONE -> null
        }
        return if (suffix != null) "$name · $suffix" else name
    }

    private fun updateTrackValue() {
        binding.audioTrackValue.text = selectedTrack?.let { trackTitle(it) } ?: ""
    }

    private fun pickAudioTrack() {
        val tracks = probe?.audioTracks ?: return
        if (tracks.size < 2) return
        val checked = tracks.indexOfFirst { it.key == selectedTrack?.key }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pick_audio_title)
            .setSingleChoiceItems(tracks.map { trackTitle(it) }.toTypedArray(), checked) { d, which ->
                selectedTrack = tracks[which]
                Prefs.get(this).lastAudioLang = tracks[which].langTag?.substringBefore('-') ?: ""
                updateTrackValue()
                updateDownloadButton()
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateDownloadButton() {
        val label: String
        val size: Long?
        if (audioOnly) {
            label = audioContainer.uppercase()
            size = selectedTrack?.sizeBytes ?: probe?.bestAudioSize
        } else {
            val row = currentRow()
            label = row.title
            size = row.video?.sizeBytes
        }
        val sizeText = size?.takeIf { it > 0 }?.let { "~" + Formatter.formatShortFileSize(this, it) }
        binding.btnDownload.text = if (sizeText != null) {
            getString(R.string.btn_download_fmt_size, label, sizeText)
        } else {
            getString(R.string.btn_download_fmt, label)
        }
    }

    // ------------------------------------------------------------ playlist

    private fun setupPlaylistUi(p: ProbeResult) {
        binding.playlistGroup.visibility = View.VISIBLE
        binding.playlistLabel.text = getString(R.string.playlist_detected, p.entries.size)
        binding.optSelect.setOnCheckedChangeListener { _, checked ->
            binding.itemsContainer.visibility = if (checked) View.VISIBLE else View.GONE
        }
        checkboxes.clear()
        binding.itemsContainer.removeAllViews()
        p.entries.forEach { (idx, title) ->
            val cb = CheckBox(this).apply {
                text = "$idx - $title"
                isChecked = true
                tag = idx
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            checkboxes.add(cb)
            binding.itemsContainer.addView(cb)
        }
    }

    // ------------------------------------------------------------ start

    private fun start() {
        val u = url ?: return
        if (!DownloadRepo.hasSpace(this)) {
            Toast.makeText(this, R.string.low_space, Toast.LENGTH_LONG).show()
            return
        }
        val p = probe
        var playlistTitle: String? = null
        var playlistItems: String? = null

        if (p?.isPlaylist == true) {
            when {
                binding.optAll.isChecked -> playlistTitle = p.playlistTitle
                binding.optRange.isChecked -> {
                    playlistTitle = p.playlistTitle
                    val from = binding.rangeFrom.text.toString().toIntOrNull() ?: 1
                    val to = binding.rangeTo.text.toString().toIntOrNull() ?: p.entries.size
                    playlistItems = "$from:$to"
                }
                binding.optSelect.isChecked -> {
                    playlistTitle = p.playlistTitle
                    val sel = checkboxes.filter { it.isChecked }.map { it.tag as Int }
                    if (sel.isEmpty()) {
                        Toast.makeText(this, R.string.select_at_least_one, Toast.LENGTH_SHORT).show()
                        return
                    }
                    playlistItems = sel.joinToString(",")
                }
            }
        }

        val prefs = Prefs.get(this)
        val row = currentRow()
        val video = if (audioOnly) null else row.video
        val tracks = p?.audioTracks.orEmpty()
        val track = if (p?.isPlaylist == true) null else selectedTrack
        // A language is only forced when the video really offers a choice.
        val forcedLang = if (tracks.size > 1) track?.langTag else null
        val audioId = track?.let { t ->
            if (!audioOnly && video?.ext == "mp4" && t.m4aId != null) t.m4aId else t.bestId
        }

        if (audioOnly) prefs.lastAudioFormat = audioContainer

        val item = DownloadItem(
            id = UUID.randomUUID().toString(),
            url = u,
            title = p?.title ?: fastMeta?.title ?: u,
            audioOnly = audioOnly,
            quality = if (audioOnly) audioContainer else row.title,
            thumbnail = p?.thumbnail ?: fastMeta?.thumbnail ?: FastMetaExtractor.getQuickThumbnail(u),
            playlistTitle = playlistTitle,
            playlistItems = playlistItems,
            videoFormatId = video?.formatId,
            videoMuxed = video?.muxed ?: false,
            audioFormatId = if (video?.muxed == true) null else audioId,
            audioLang = forcedLang,
            heightCap = if (audioOnly) null else (video?.height ?: row.height),
            audioContainer = audioContainer,
        )
        DownloadService.enqueue(this, item)
        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
        dialog.dismiss()
    }

    // ------------------------------------------------------------ helpers

    private fun hostOf(link: String): String = try {
        Uri.parse(link).host?.removePrefix("www.")?.removePrefix("m.") ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun extractUrl(intent: Intent): String? {
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.dataString
        } ?: return null
        val m = Patterns.WEB_URL.matcher(text)
        while (m.find()) {
            val u = m.group() ?: continue
            if (u.startsWith("http")) return u
        }
        return null
    }
}
