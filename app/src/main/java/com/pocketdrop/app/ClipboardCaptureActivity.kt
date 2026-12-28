package com.pocketdrop.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity

/**
 * Invisible focus-grabbing trampoline so clipboard reading works reliably
 * on Android 10–15 even when triggered from the floating overlay window.
 */
class ClipboardCaptureActivity : AppCompatActivity() {

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, ClipboardCaptureActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    private var handled = false
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        receiveAndFinish(runCatching {
            Incoming.fromClip(getSystemService(ClipboardManager::class.java).primaryClip)
        }.getOrNull())
    }
}
