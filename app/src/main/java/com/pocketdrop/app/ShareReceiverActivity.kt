package com.pocketdrop.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.Executors

class ShareReceiverActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) {
            finish()
            return
        }

        val action = intent.action
        val mime = intent.type
        val uris = LinkedHashSet<Uri>()

        when (action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
                    uris.add(it)
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { list -> uris.addAll(list) }
            }
        }

        // Also grab clipData URIs if a source app only populates clipData.
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        }

        val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

        if (uris.isEmpty() && sharedText.isNullOrBlank()) {
            Toast.makeText(this, "没有收到可暂存的文件或文本", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        executor.execute {
            var count = 0
            var downloadedImg = false
            if (uris.isNotEmpty()) {
                count += StashRepository.addFromUris(applicationContext, uris.toList(), mime)
            } else if (!sharedText.isNullOrBlank()) {
                if (StashRepository.looksLikeImageUrl(sharedText) &&
                    StashRepository.addFromImageUrl(applicationContext, sharedText)
                ) {
                    count += 1
                    downloadedImg = true
                } else if (StashRepository.addText(applicationContext, sharedText)) {
                    count += 1
                }
            }

            runOnUiThread {
                if (count > 0) {
                    val msg = if (downloadedImg) "已下载图片到随手传" else "已放入随手传 ($count 项)"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    if (Settings.canDrawOverlays(this)) {
                        val svc = Intent(this, OverlayService::class.java).apply {
                            this.action = OverlayService.ACTION_EXPAND
                        }
                        ContextCompat.startForegroundService(this, svc)
                    } else {
                        val main = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        startActivity(main)
                    }
                } else {
                    Toast.makeText(this, "读取分享内容失败", Toast.LENGTH_SHORT).show()
                }
                finish()
            }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
