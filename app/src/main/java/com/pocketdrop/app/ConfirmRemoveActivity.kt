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

        fun launch(context: Context, itemIds: List<String>) {
            if (itemIds.isEmpty()) return
            val intent = Intent(context, ConfirmRemoveActivity::class.java).apply {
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
            addView(dontAsk)
        }

        AlertDialog.Builder(this)
            .setTitle("拖出完成")
            .setMessage("已成功拖出 ${ids.size} 项内容，是否从暂存区移除？")
            .setView(box)
            .setPositiveButton("移除") { _, _ ->
                if (dontAsk.isChecked) AppPrefs.setConfirmRemoveEnabled(this, false)
                for (id in ids) StashRepository.remove(this, id)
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
