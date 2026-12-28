package com.pocketdrop.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Shows a safe confirmation dialog after a cross-app drag succeeds,
 * avoiding BadTokenException when triggered from OverlayService.
 */
class ConfirmRemoveActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IDS = "item_ids"

        fun launch(context: Context, itemIds: List<String>, clearing: Boolean = false) {
            if (itemIds.isEmpty()) return
            val intent = Intent(context, ConfirmRemoveActivity::class.java).apply {
                putExtra("clear", clearing)
                putStringArrayListExtra(EXTRA_IDS, ArrayList(itemIds))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = intent.getStringArrayListExtra(EXTRA_IDS)
        if (ids.isNullOrEmpty()) {
            finish()
            return
        }

        val clear = intent.getBooleanExtra("clear", false)
        val dontAsk = CheckBox(this).apply {
            text = "以后拖出后不再询问"
            textSize = 13f
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad / 2, pad / 2, pad, 0)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            if (!clear) addView(dontAsk)
        }

        AlertDialog.Builder(this)
            .setTitle(if (clear) "清空列表" else "拖出完成")
            .setMessage(if (clear) "移除当前列表中 ${ids.size} 项内容？15 秒内可撤销。" else "目标应用已接收 ${ids.size} 项内容，是否从暂存区移除？")
            .setView(box)
            .setPositiveButton("移除") { _, _ ->
                if (dontAsk.isChecked) AppPrefs.setConfirmRemoveEnabled(this, false)
                StashRepository.removeMany(this, ids)
                Toast.makeText(this, "已移除 ${ids.size} 项", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("保留") { _, _ ->
                if (dontAsk.isChecked) AppPrefs.setConfirmRemoveEnabled(this, false)
                finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }
}
