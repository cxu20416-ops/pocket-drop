package com.pocketdrop.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Toast

object DragHelper {

    fun startCrossAppDrag(sourceView: View, items: List<StashItem>): Boolean {
        if (items.isEmpty()) return false
        val context = sourceView.context
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Toast.makeText(context, "Android 6.0 不支持跨应用直拖，已切换为系统分享", Toast.LENGTH_SHORT).show()
            shareItems(context, items)
            return false
        }
        val clip = buildClipData(context, items) ?: run {
            Toast.makeText(context, "找不到可拖出的文件", Toast.LENGTH_SHORT).show()
            return false
        }

        val label = if (items.size == 1) items[0].displayName else "${items.size} 个文件"
        val shadow = BadgeDragShadowBuilder(sourceView, label, items.size)
        val flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ

        val started = sourceView.startDragAndDrop(clip, shadow, null, flags)
        if (!started) {
            Toast.makeText(context, "当前系统限制悬浮窗直拖，请点「分享」或分屏拖出", Toast.LENGTH_LONG).show()
        }
        return started
    }

    fun shareItems(context: Context, items: List<StashItem>) {
        if (items.isEmpty()) {
            Toast.makeText(context, "没有可分享的内容", Toast.LENGTH_SHORT).show()
            return
        }

        val fileUris = ArrayList<Uri>()
        val mimeTypes = mutableListOf<String>()
        val texts = mutableListOf<String>()

        for (item in items) {
            if (item.isText) {
                item.textContent?.let { texts.add(it) }
            } else {
                val uri = StashRepository.contentUriFor(context, item) ?: continue
                fileUris.add(uri)
                mimeTypes.add(item.mimeType)
            }
        }

        val intent = when {
            fileUris.isEmpty() && texts.isNotEmpty() -> {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n\n"))
                }
            }

            fileUris.size == 1 -> {
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeTypes.firstOrNull() ?: "*/*"
                    putExtra(Intent.EXTRA_STREAM, fileUris[0])
                    if (texts.isNotEmpty()) {
                        putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n\n"))
                    }
                    clipData = ClipData.newUri(context.contentResolver, "PocketDrop", fileUris[0])
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            fileUris.size > 1 -> {
                val commonMime = commonMimeType(mimeTypes)
                val clip = ClipData(
                    ClipDescription("PocketDrop", arrayOf(commonMime)),
                    ClipData.Item(fileUris[0])
                )
                for (i in 1 until fileUris.size) {
                    clip.addItem(ClipData.Item(fileUris[i]))
                }
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = commonMime
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, fileUris)
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            else -> null
        } ?: run {
            Toast.makeText(context, "找不到可分享的文件", Toast.LENGTH_SHORT).show()
            return
        }

        val chooser = Intent.createChooser(intent, "发送到目标应用").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }

    /**
     * Save items dropped onto PocketDrop from another app.
     * Must be called on a background thread (except reading clipData items on caller).
     */
    fun extractDropPayload(context: Context, clipData: ClipData?): Pair<List<Uri>, String?> {
        if (clipData == null || clipData.itemCount == 0) return emptyList<Uri>() to null
        val uris = LinkedHashSet<Uri>()
        val texts = mutableListOf<String>()
        for (i in 0 until clipData.itemCount) {
            val ci = clipData.getItemAt(i)
            val uri = ci.uri
            if (uri != null) {
                uris.add(uri)
            } else {
                val t = ci.coerceToText(context)?.toString()?.trim()
                if (!t.isNullOrEmpty()) texts.add(t)
            }
        }
        return uris.toList() to texts.joinToString("\n").takeIf { it.isNotBlank() }
    }

    private fun buildClipData(context: Context, items: List<StashItem>): ClipData? {
        val clipItems = mutableListOf<ClipData.Item>()
        val mimeTypes = mutableListOf<String>()

        for (item in items) {
            if (item.isText) {
                val text = item.textContent ?: continue
                clipItems.add(ClipData.Item(text))
                mimeTypes.add("text/plain")
            } else {
                val uri = StashRepository.contentUriFor(context, item) ?: continue
                clipItems.add(ClipData.Item(uri))
                mimeTypes.add(item.mimeType)
            }
        }

        if (clipItems.isEmpty()) return null
        val commonMime = commonMimeType(mimeTypes)
        val desc = ClipDescription("PocketDrop", arrayOf(commonMime))
        val clip = ClipData(desc, clipItems[0])
        for (i in 1 until clipItems.size) {
            clip.addItem(clipItems[i])
        }
        return clip
    }

    private fun commonMimeType(types: List<String>): String {
        if (types.isEmpty()) return "*/*"
        val first = types[0]
        if (types.all { it == first }) return first
        val firstPrefix = first.substringBefore('/')
        return if (firstPrefix.isNotEmpty() && types.all { it.substringBefore('/') == firstPrefix }) {
            "$firstPrefix/*"
        } else {
            "*/*"
        }
    }

    private class BadgeDragShadowBuilder(
        view: View,
        private val rawLabel: String,
        private val count: Int
    ) : View.DragShadowBuilder(view) {

        private val density = view.resources.displayMetrics.density
        private val widthPx = (180 * density).toInt()
        private val heightPx = (52 * density).toInt()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D93E33")
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * density
            isFakeBoldText = true
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9F231A")
        }

        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            outShadowSize.set(widthPx, heightPx)
            outShadowTouchPoint.set(widthPx / 2, heightPx / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())
            val radius = 16f * density
            canvas.drawRoundRect(rect, radius, radius, bgPaint)

            val badgeR = 14f * density
            val badgeCx = 24f * density
            val badgeCy = heightPx / 2f
            canvas.drawCircle(badgeCx, badgeCy, badgeR, badgePaint)

            val countText = count.toString()
            val cWidth = textPaint.measureText(countText)
            val fm = textPaint.fontMetrics
            val baseline = badgeCy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(countText, badgeCx - cWidth / 2f, baseline, textPaint)

            val label = if (rawLabel.length > 10) rawLabel.take(9) + "…" else rawLabel
            canvas.drawText(label, 46f * density, baseline, textPaint)
        }
    }
}
