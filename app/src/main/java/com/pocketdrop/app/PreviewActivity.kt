package com.pocketdrop.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class PreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ITEM_ID = "item_id"

        fun launch(context: Context, itemId: String) {
            val intent = Intent(context, PreviewActivity::class.java).apply {
                putExtra(EXTRA_ITEM_ID, itemId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private var videoView: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preview)

        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)
        val item = StashRepository.list(this).firstOrNull { it.id == itemId }
        if (item == null) {
            Toast.makeText(this, "文件已不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        findViewById<TextView>(R.id.previewTitle).text = item.displayName
        findViewById<TextView>(R.id.previewMeta).text = "${item.formattedSize()} · ${item.mimeType}"
        findViewById<View>(R.id.btnPreviewClose).setOnClickListener { finish() }

        val btnPrimary = findViewById<Button>(R.id.btnPreviewPrimary)
        findViewById<Button>(R.id.btnPreviewShare).setOnClickListener {
            DragHelper.shareItems(this, listOf(item))
        }
        findViewById<Button>(R.id.btnPreviewDelete).setOnClickListener {
            StashRepository.remove(this, item.id)
            Toast.makeText(this, "已从暂存区移除", Toast.LENGTH_SHORT).show()
            finish()
        }

        when {
            item.isText -> {
                val scroll = findViewById<ScrollView>(R.id.previewTextScroll)
                val tv = findViewById<TextView>(R.id.previewText)
                scroll.visibility = View.VISIBLE
                tv.text = item.textContent.orEmpty()
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = "复制文本"
                btnPrimary.setOnClickListener {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("PocketDrop", item.textContent.orEmpty()))
                    Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                }
            }

            item.isImage -> {
                val iv = findViewById<ImageView>(R.id.previewImage)
                iv.visibility = View.VISIBLE
                val file = StashRepository.fileFor(this, item)
                if (file != null) {
                    io.execute {
                        val bmp = runCatching {
                            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, b)
                            var sample = 1
                            while (b.outWidth / sample > 1280 || b.outHeight / sample > 1280) sample *= 2
                            BitmapFactory.decodeFile(
                                file.absolutePath,
                                BitmapFactory.Options().apply { inSampleSize = sample }
                            )
                        }.getOrNull()
                        runOnUiThread {
                            if (bmp != null) iv.setImageBitmap(bmp)
                        }
                    }
                }
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = "外部打开"
                btnPrimary.setOnClickListener { openExternal(item) }
            }

            item.isVideo -> {
                val vv = findViewById<VideoView>(R.id.previewVideo)
                videoView = vv
                vv.visibility = View.VISIBLE
                val uri = StashRepository.contentUriFor(this, item)
                if (uri != null) {
                    val controller = MediaController(this)
                    controller.setAnchorView(vv)
                    vv.setMediaController(controller)
                    vv.setVideoURI(uri)
                    vv.setOnPreparedListener { mp ->
                        mp.isLooping = false
                        vv.start()
                    }
                    vv.setOnErrorListener { _, _, _ ->
                        Toast.makeText(this, "无法内置播放，请点外部打开", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = "外部打开"
                btnPrimary.setOnClickListener { openExternal(item) }
            }

            else -> {
                val other = findViewById<View>(R.id.previewOther)
                other.visibility = View.VISIBLE
                findViewById<TextView>(R.id.previewOtherBadge).text = item.shortBadge()
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = "打开"
                btnPrimary.setOnClickListener { openExternal(item) }
            }
        }
    }

    private fun openExternal(item: StashItem) {
        val uri = StashRepository.contentUriFor(this, item) ?: run {
            Toast.makeText(this, "找不到文件", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(intent, "选择应用打开"))
        }.onFailure {
            Toast.makeText(this, "没有找到可打开该格式的应用", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        runCatching { videoView?.stopPlayback() }
        io.shutdownNow()
        super.onDestroy()
    }
}
