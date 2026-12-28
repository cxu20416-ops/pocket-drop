package com.pocketdrop.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat

class ShareReceiverActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val data = runCatching { Incoming.fromShare(intent) }.getOrNull()
        receiveAndFinish(data)
    }
}

fun Activity.receiveAndFinish(data: Incoming?) {
    if (data == null || data.empty) {
        tip("没有可暂存的内容")
        finish()
        return
    }
    Imports.receive(this, data) { count ->
        if (count > 0 && !isDestroyed && !isFinishing) {
            if (Settings.canDrawOverlays(this)) {
                runCatching {
                    ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_EXPAND))
                }.onFailure { tip("已暂存，请手动打开悬浮窗") }
            } else startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
