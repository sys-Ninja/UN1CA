package io.mesalabs.unica.downloader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs.get(context)
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                if (prefs.enabled && prefs.clipboardMonitor) {
                    ClipboardMonitorService.start(context)
                }
            }
            // "Midnight" moved: restart the countdown in the new local time.
            Intent.ACTION_TIMEZONE_CHANGED -> {
                if (prefs.autoUpdate) UpdateScheduler.schedule(context, replace = true)
            }
        }
    }
}
