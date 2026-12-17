package io.mesalabs.unica.downloader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar

class EngineLogicTest {

    private fun item(
        audioOnly: Boolean = false,
        quality: String = "best",
        videoId: String? = null,
        muxed: Boolean = false,
        audioId: String? = null,
        lang: String? = null,
        cap: Int? = null,
    ) = DownloadItem(
        id = "t", url = "https://example.com/v", title = "t",
        audioOnly = audioOnly, quality = quality,
        videoFormatId = videoId, videoMuxed = muxed, audioFormatId = audioId,
        audioLang = lang, heightCap = cap,
    )

    // ---------------------------------------------------------------- FormatPlanner

    @Test
    fun exactPickKeepsEveryFallbackInOrder() {
        val sel = FormatPlanner.selector(
            item(videoId = "313", audioId = "251-9", lang = "ar", cap = 2160), relaxed = false
        )
        assertEquals(
            "313+251-9/313+ba[language^=ar]/313+ba/" +
                "bv*[height<=2160]+ba[language^=ar]/bv*[height<=2160]+ba/b[height<=2160]/bv*+ba",
            sel
        )
    }

    @Test
    fun bestWithNoProbeUsesPlainSelector() {
        assertEquals("bv*+ba/b[vcodec!=?none]", FormatPlanner.selector(item(), relaxed = false))
    }

    @Test
    fun legacyQualityStringStillCapsHeight() {
        assertEquals(
            "bv*[height<=720]+ba/b[height<=720]/bv*+ba",
            FormatPlanner.selector(item(quality = "720"), relaxed = false)
        )
    }

    @Test
    fun mutedPickUsesSingleMuxedFormat() {
        assertEquals(
            "18/bv*[height<=360]+ba/b[height<=360]/bv*+ba",
            FormatPlanner.selector(item(videoId = "18", muxed = true, cap = 360), relaxed = false)
        )
    }

    @Test
    fun audioOnlyPrefersTheChosenLanguage() {
        assertEquals(
            "251-9/ba[language^=ar]/ba/b",
            FormatPlanner.selector(item(audioOnly = true, audioId = "251-9", lang = "ar-EG"), relaxed = false)
        )
    }

    @Test
    fun relaxedDropsExactIdsAndLanguage() {
        assertEquals(
            "bv*[height<=720]+ba/b[height<=720]/bv*+ba",
            FormatPlanner.selector(
                item(videoId = "313", audioId = "251-9", lang = "ar", cap = 720), relaxed = true
            )
        )
    }

    @Test
    fun videoSelectorNeverEndsInABareBestThatCouldBeAudioOnly() {
        val sel = FormatPlanner.selector(item(videoId = "137", audioId = "140-0", cap = 1080), relaxed = false)
        // every alternative either names a video id, uses bv*, or is the height-capped muxed "b"
        sel.split('/').forEach { alt ->
            assertTrue(alt, alt.startsWith("137") || alt.startsWith("bv*") || alt.startsWith("b["))
        }
    }

    @Test
    fun videoRequestNeverFallsBackToABareBestOrBareAudio() {
        // A bare "b" is answered with an audio file when the site lists only audio formats.
        val items = listOf(
            item(),
            item(quality = "720"),
            item(cap = 1080, videoId = "137", audioId = "140-0"),
            item(videoId = "18", muxed = true, cap = 360),
            item(videoId = "313", audioId = "251-9", lang = "ar"),
        )
        for (planned in items) for (relaxed in listOf(false, true)) {
            FormatPlanner.selector(planned, relaxed).split('/').forEach { alt ->
                assertFalse("bare '$alt' can pick audio only", alt == "b" || alt == "ba" || alt.startsWith("ba["))
            }
        }
    }

    @Test
    fun uncappedMuxedFallbackMustCarryAPicture() {
        assertTrue(FormatPlanner.selector(item(), relaxed = false).endsWith("/b[vcodec!=?none]"))
        assertTrue(FormatPlanner.selector(item(videoId = "313", audioId = "251-9"), relaxed = true)
            .endsWith("/b[vcodec!=?none]"))
    }

    // ---------------------------------------------------------------- MediaProbe

    private val sampleJson = """
    {
      "title": "Dubbed show", "uploader": "Studio", "duration": 600,
      "thumbnail": "https://img/x.jpg",
      "formats": [
        {"format_id":"sb0","ext":"mhtml","protocol":"mhtml","format_note":"storyboard","vcodec":"none","acodec":"none"},
        {"format_id":"140-0","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":130,"language":"en-US","language_preference":10,"format_note":"English (US) original (default), medium","filesize":9000000},
        {"format_id":"251-0","ext":"webm","vcodec":"none","acodec":"opus","abr":140,"language":"en-US","language_preference":10,"format_note":"English (US) original (default), medium","filesize":10000000},
        {"format_id":"140-9","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":130,"language":"ar","language_preference":-10,"format_note":"Arabic dubbed-auto, medium","filesize":9000000},
        {"format_id":"251-9","ext":"webm","vcodec":"none","acodec":"opus","abr":140,"language":"ar","language_preference":-10,"format_note":"Arabic dubbed-auto, medium","filesize":10000000},
        {"format_id":"18","ext":"mp4","vcodec":"avc1.42001E","acodec":"mp4a.40.2","width":640,"height":360,"fps":30,"tbr":500,"filesize":null},
        {"format_id":"134","ext":"mp4","vcodec":"avc1.4d401e","acodec":"none","width":640,"height":360,"fps":30,"tbr":300},
        {"format_id":"136","ext":"mp4","vcodec":"avc1.4d401f","acodec":"none","width":1280,"height":720,"fps":30,"tbr":1200},
        {"format_id":"247","ext":"webm","vcodec":"vp9","acodec":"none","width":1280,"height":720,"fps":30,"tbr":900},
        {"format_id":"137","ext":"mp4","vcodec":"avc1.640028","acodec":"none","width":1920,"height":1080,"fps":30,"tbr":2500},
        {"format_id":"248","ext":"webm","vcodec":"vp9","acodec":"none","width":1920,"height":1080,"fps":30,"tbr":1800},
        {"format_id":"303","ext":"webm","vcodec":"vp9","acodec":"none","width":1920,"height":1080,"fps":60,"tbr":3000},
        {"format_id":"617","ext":"mp4","vcodec":"avc1.640028","acodec":"none","width":1920,"height":1080,"fps":30,"tbr":4000,"format_note":"1080p Premium"},
        {"format_id":"313","ext":"webm","vcodec":"vp9","acodec":"none","width":3840,"height":2160,"fps":30,"tbr":9000},
        {"format_id":"401","ext":"mp4","vcodec":"av01.0.12M.08","acodec":"none","width":3840,"height":2160,"fps":30,"tbr":7000}
      ]
    }
    """.trimIndent()

    @Test
    fun probeListsEveryResolutionWithBestCodecForThePhone() {
        val r = MediaProbe.parse("https://example.com/v", sampleJson)
        assertEquals(listOf("2160p", "1080p60", "1080p", "720p", "360p"), r.videoOptions.map { it.label })
        val byLabel = r.videoOptions.associateBy { it.label }
        // VP9 beats AV1 (no hardware AV1 decoder), H.264 beats VP9 where both exist.
        assertEquals("313", byLabel.getValue("2160p").formatId)
        assertEquals("137", byLabel.getValue("1080p").formatId)
        assertEquals("136", byLabel.getValue("720p").formatId)
        // A video-only stream is chosen over the muxed one so any dub can be merged in.
        assertEquals("134", byLabel.getValue("360p").formatId)
        assertFalse(byLabel.getValue("360p").muxed)
    }

    @Test
    fun probeSkipsStoryboardsAndPremiumFormats() {
        val r = MediaProbe.parse("https://example.com/v", sampleJson)
        assertTrue(r.videoOptions.none { it.formatId == "617" || it.formatId == "sb0" })
    }

    @Test
    fun probeExposesOriginalAndDubbedAudioTracks() {
        val r = MediaProbe.parse("https://example.com/v", sampleJson)
        assertEquals(2, r.audioTracks.size)

        val original = r.audioTracks[0]
        assertEquals("en-US", original.langTag)
        assertEquals(TrackKind.ORIGINAL, original.kind)
        assertEquals("251-0", original.bestId)
        assertEquals("140-0", original.m4aId)

        val arabic = r.audioTracks[1]
        assertEquals("ar", arabic.langTag)
        assertEquals(TrackKind.AI_DUBBED, arabic.kind)
        assertEquals("251-9", arabic.bestId)
        assertEquals("140-9", arabic.m4aId)
    }

    @Test
    fun probeReadsMetadataAndSizes() {
        val r = MediaProbe.parse("https://example.com/v", sampleJson)
        assertEquals("Dubbed show", r.title)
        assertEquals("Studio", r.uploader)
        assertEquals(600L, r.durationSec)
        assertNotNull(r.videoOptions.first().sizeBytes)
        assertEquals(10_000_000L, r.bestAudioSize)
    }

    @Test
    fun portraitVideoIsLabelledByItsShortSide() {
        val json = """{"title":"Short","formats":[
            {"format_id":"a","ext":"mp4","vcodec":"avc1","acodec":"none","width":1080,"height":1920,"tbr":2000},
            {"format_id":"b","ext":"m4a","vcodec":"none","acodec":"mp4a","abr":128}
        ]}"""
        val r = MediaProbe.parse("https://example.com/s", json)
        assertEquals("1080p", r.videoOptions.single().label)
        assertEquals(1920, r.videoOptions.single().height)
    }

    @Test
    fun playlistsCarryEntriesButNoFormats() {
        val json = """{"_type":"playlist","title":"Mix","entries":[{"title":"One"},{"title":"Two"}]}"""
        val r = MediaProbe.parse("https://example.com/list", json)
        assertTrue(r.isPlaylist)
        assertEquals(listOf(1 to "One", 2 to "Two"), r.entries)
        assertTrue(r.videoOptions.isEmpty())
    }

    // ---------------------------------------------------------------- profiles

    @Test
    fun builtInProfileIsValid() {
        val p = Profiles.builtin
        assertTrue(p.strategies.size >= 3)
        assertEquals("default", p.strategies.first().name)
        assertTrue(p.strategies.any { it.updateFirst })
    }

    @Test
    fun remoteProfileCannotInjectUnsafeFlags() {
        val json = JSONObject(
            """{"schema":1,"strategies":[{"name":"x","options":[
                ["--exec","rm -rf /"],["--output","/system/x"],["--force-ipv4"]]}]}"""
        )
        val p = Profiles.parse(json, Profiles.builtin)
        assertEquals(listOf(Opt("--force-ipv4")), p.strategies.single().options)
        // fields the remote file does not mention keep the built-in value
        assertEquals(Profiles.builtin.fatal, p.fatal)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownSchemaIsRejected() {
        Profiles.parse(JSONObject("""{"schema":2}"""), Profiles.builtin)
    }

    // ---------------------------------------------------------------- scheduler / checks

    @Test
    fun midnightDelayIsMeasuredToTheNextLocalMidnight() {
        val evening = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, 10, 23, 30, 0); set(Calendar.MILLISECOND, 0)
        }
        assertEquals(30 * 60 * 1000L, UpdateScheduler.delayUntilMidnightMs(evening))

        val exactlyMidnight = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, 10, 0, 0, 0); set(Calendar.MILLISECOND, 0)
        }
        // already at 00:00: the next run is tomorrow's, never "now"
        assertTrue(UpdateScheduler.delayUntilMidnightMs(exactlyMidnight) > 23 * 60 * 60 * 1000L)
    }

    @Test
    fun intermediateAndTempFilesAreNotFinalOutputs() {
        assertFalse(MediaCheck.isFinalOutput(File("/d/Title [1080p].f137.mp4")))
        assertFalse(MediaCheck.isFinalOutput(File("/d/Title.fhls-720.mp4")))
        assertFalse(MediaCheck.isFinalOutput(File("/d/Title.mp4.part")))
        assertTrue(MediaCheck.isFinalOutput(File("/d/Title [1080p].mp4")))
        // a title that merely contains ".f..." must not be mistaken for an intermediate file
        assertTrue(MediaCheck.isFinalOutput(File("/d/Vol.final cut.mp4")))
        assertTrue(MediaCheck.isFinalOutput(File("/d/عنوان عربي [720p].mkv")))
    }

    @Test
    fun errorLineIsExtractedFromYtDlpStderr() {
        val raw = "WARNING: something\nERROR: [youtube] abc: Video unavailable\n"
        assertEquals("[youtube] abc: Video unavailable", Engine.cleanError(raw))
        assertEquals("", Engine.cleanError(null))
    }
}
