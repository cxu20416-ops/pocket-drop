package com.pocketdrop.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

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

    private val io = Executors.newSingleThreadExecutor()
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        readClipboard()
    }

    private fun readClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        if (clip == null || clip.itemCount == 0) {
            Toast.makeText(this, "剪贴板是空的", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val uris = mutableListOf<Uri>()
        var text: String? = null
        for (i in 0 until clip.itemCount) {
            val ci = clip.getItemAt(i)
            val u = ci.uri
            if (u != null) {
                uris.add(u)
            } else if (text.isNullOrBlank()) {
                text = ci.coerceToText(this)?.toString()
            }
        }

        io.execute {
            val count = when {
                uris.isNotEmpty() -> StashRepository.addFromUris(this, uris)
                !text.isNullOrBlank() -> if (StashRepository.addText(this, text)) 1 else 0
                else -> 0
            }
            runOnUiThread {
                if (count > 0) {
                    Toast.makeText(this, "已从剪贴板放入 ($count 项)", Toast.LENGTH_SHORT).show()
                    if (Settings.canDrawOverlays(this)) {
                        val svc = Intent(this, OverlayService::class.java).apply {
                            action = OverlayService.ACTION_EXPAND
                        }
                        ContextCompat.startForegroundService(this, svc)
                    }
                } else {
                    Toast.makeText(this, "剪贴板中没有可暂存的内容", Toast.LENGTH_SHORT).show()
                }
                finish()
            }
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
