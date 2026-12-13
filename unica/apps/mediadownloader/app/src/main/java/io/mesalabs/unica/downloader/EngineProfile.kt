package io.mesalabs.unica.downloader

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** One yt-dlp command line option: a flag with an optional value. */
data class Opt(val flag: String, val value: String? = null)

/**
 * One attempt in the recovery chain. When an attempt fails the next strategy is
 * tried automatically, so a single broken extractor client never kills a download.
 */
data class Strategy(
    val name: String,
    val options: List<Opt> = emptyList(),
    /** Refresh yt-dlp from the update channel before running this attempt. */
    val updateFirst: Boolean = false,
    /** Ignore the exact format picked in the sheet and use a permissive selector. */
    val relaxFormat: Boolean = false,
)

/**
 * Engine rules that decide HOW yt-dlp is driven. They ship built in, and a newer copy
 * is pulled from the repository every midnight together with the yt-dlp update. That
 * lets a regression be fixed by editing one JSON file instead of rebuilding the ROM.
 */
data class EngineProfile(
    val version: Int,
    val channel: String,
    val commonOptions: List<Opt>,
    val strategies: List<Strategy>,
    val fatal: List<String>,
)

object Profiles {

    private const val TAG = "UnicaProfiles"
    private const val FILE_NAME = "engine-profile.json"
    private const val MAX_BYTES = 64 * 1024

    /** Only these flags may come from a profile; anything else is dropped. */
    private val ALLOWED_FLAGS = setOf(
        "--extractor-args", "--remote-components", "--use-extractors",
        "--no-check-certificates", "--legacy-server-connect",
        "--force-ipv4", "--force-ipv6",
        "--geo-bypass", "--no-geo-bypass", "--geo-bypass-country",
        "--socket-timeout", "--retries", "--fragment-retries", "--extractor-retries",
        "-N", "--concurrent-fragments", "--http-chunk-size", "--buffer-size",
        "--throttled-rate", "--sleep-requests", "--sleep-interval",
        "--user-agent", "--referer", "--add-header",
    )

    private val CHANNELS = setOf("stable", "nightly", "master")

    private const val BUILTIN_JSON = """
{
  "schema": 1,
  "version": 1,
  "channel": "nightly",
  "commonOptions": [
    ["--remote-components", "ejs:github"],
    ["--socket-timeout", "20"],
    ["--extractor-retries", "3"],
    ["--geo-bypass"]
  ],
  "strategies": [
    { "name": "default" },
    { "name": "refresh", "updateFirst": true },
    { "name": "alt-clients",
      "options": [["--extractor-args", "youtube:player_client=tv,web_safari,mweb"]] },
    { "name": "compat", "relaxFormat": true,
      "options": [
        ["--extractor-args", "youtube:player_client=android_vr,web_embedded,tv_simply"],
        ["--no-check-certificates"],
        ["--force-ipv4"]
      ] }
  ],
  "fatal": [
    "private video", "video is private", "members-only", "join this channel",
    "has been removed", "copyright", "unsupported url", "not available in your country"
  ]
}
"""

    val builtin: EngineProfile by lazy { parse(JSONObject(BUILTIN_JSON), null) }

    @Volatile
    private var cached: EngineProfile? = null

    /** Best known profile: the last valid remote copy, else the built-in one. */
    fun current(ctx: Context): EngineProfile {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = try {
                val f = File(ctx.applicationContext.filesDir, FILE_NAME)
                if (f.isFile && f.length() in 1..MAX_BYTES) parse(JSONObject(f.readText()), builtin) else null
            } catch (e: Exception) {
                Log.w(TAG, "cached profile unreadable, using built-in", e)
                null
            }
            return (loaded ?: builtin).also { cached = it }
        }
    }

    /** Downloads the remote profile. Returns true when a valid copy was stored. */
    fun refreshRemote(ctx: Context): Boolean {
        val url = Prefs.get(ctx).profileUrl
        if (url.isBlank()) return false
        return try {
            val body = httpGet(url) ?: return false
            val parsed = parse(JSONObject(body), builtin)
            val dir = ctx.applicationContext.filesDir
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.writeText(body)
            if (!tmp.renameTo(File(dir, FILE_NAME))) {
                tmp.delete()
                return false
            }
            cached = parsed
            Log.i(TAG, "engine profile v${parsed.version} installed")
            true
        } catch (e: Exception) {
            Log.w(TAG, "remote profile ignored", e)
            false
        }
    }

    internal fun parse(j: JSONObject, base: EngineProfile?): EngineProfile {
        require(j.optInt("schema", 0) == 1) { "unsupported profile schema" }

        val channel = j.optString("channel", "").lowercase().takeIf { it in CHANNELS }
            ?: base?.channel ?: "nightly"

        val common = if (j.has("commonOptions")) parseOpts(j.getJSONArray("commonOptions"))
        else base?.commonOptions ?: emptyList()

        val strategies = if (j.has("strategies")) parseStrategies(j.getJSONArray("strategies"))
        else base?.strategies ?: emptyList()
        require(strategies.isNotEmpty()) { "profile has no strategies" }

        val fatal = if (j.has("fatal")) parseStrings(j.getJSONArray("fatal"))
        else base?.fatal ?: emptyList()

        return EngineProfile(j.optInt("version", 1), channel, common, strategies, fatal)
    }

    private fun parseOpts(arr: JSONArray): List<Opt> {
        val out = ArrayList<Opt>()
        for (i in 0 until minOf(arr.length(), 16)) {
            val pair = arr.optJSONArray(i) ?: continue
            val flag = pair.optString(0, "")
            if (flag !in ALLOWED_FLAGS) {
                Log.w(TAG, "profile option not allowed: $flag")
                continue
            }
            val value = if (pair.length() > 1) pair.optString(1, "").take(300) else null
            out.add(Opt(flag, value))
        }
        return out
    }

    private fun parseStrategies(arr: JSONArray): List<Strategy> {
        val out = ArrayList<Strategy>()
        for (i in 0 until minOf(arr.length(), 8)) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Strategy(
                    name = o.optString("name", "step$i").take(40),
                    options = o.optJSONArray("options")?.let { parseOpts(it) } ?: emptyList(),
                    updateFirst = o.optBoolean("updateFirst", false),
                    relaxFormat = o.optBoolean("relaxFormat", false),
                )
            )
        }
        return out
    }

    private fun parseStrings(arr: JSONArray): List<String> {
        val out = ArrayList<String>()
        for (i in 0 until minOf(arr.length(), 64)) {
            arr.optString(i, "").trim().lowercase().takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "UnicaDownloader/engine")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) null else String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "profile fetch failed", e)
            null
        } finally {
            conn?.disconnect()
        }
    }
}
