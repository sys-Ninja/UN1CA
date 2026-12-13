package io.mesalabs.unica.downloader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manual trigger used by the Settings entry "Check for extractor updates now". */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UPDATE) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val outcome = try {
                UpdateManager.refreshAll(context, force = true)
            } catch (e: Exception) {
                UpdateManager.Outcome.FAILED
            }
            withContext(Dispatchers.Main) {
                val msg = if (outcome == UpdateManager.Outcome.FAILED) R.string.update_failed else R.string.update_ok
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_UPDATE = "io.mesalabs.unica.downloader.UPDATE_YTDLP"
    }
}
