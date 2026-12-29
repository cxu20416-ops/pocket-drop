package com.pocketdrop.app

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.scale
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

class StashAdapter(
    private val context: Context,
    private val onSelectionChanged: (Int) -> Unit,
    private val onDelete: (StashItem) -> Unit,
    private val onDragInitiated: ((View, List<StashItem>) -> Unit)? = null
) : RecyclerView.Adapter<StashAdapter.VH>() {

    private var data: List<StashItem> = emptyList()
    private val selectedIds = LinkedHashSet<String>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newFixedThreadPool(2)
    private val thumbCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun submitList(items: List<StashItem>) {
        val previous = data
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize() = previous.size
            override fun getNewListSize() = items.size
            override fun areItemsTheSame(i: Int, j: Int) = previous[i].id == items[j].id
            override fun areContentsTheSame(i: Int, j: Int) = previous[i] == items[j]
        })
        data = items
        val validIds = items.mapTo(HashSet()) { it.id }
        val removed = selectedIds.retainAll(validIds)
        diff.dispatchUpdatesTo(this)
        if (removed) notifyItemRangeChanged(0, itemCount, "selection")
        onSelectionChanged(selectedIds.size)
    }

    fun getSelectedItems(): List<StashItem> = data.filter { selectedIds.contains(it.id) }

    fun getAllItems(): List<StashItem> = data

    fun toggleSelectAll(): Boolean {
        if (data.isEmpty()) return false
        val selectAll = selectedIds.size < data.size
        selectedIds.clear()
        if (selectAll) selectedIds.addAll(data.map { it.id })
        updateSelection()
        return selectAll
    }

    private var pendingId: String? = null
    private var pending: Runnable? = null
    private fun cancelClick() {
        pending?.let { mainHandler.removeCallbacks(it) }
        pendingId = null
        pending = null
    }

    private fun updateSelection() {
        onSelectionChanged(selectedIds.size)
        notifyItemRangeChanged(0, itemCount, "selection")
    }

    private fun copy(item: StashItem) {
        runCatching {
            val clip = if (item.isText) android.content.ClipData.newPlainText("随手传", item.textContent)
            else android.content.ClipData.newUri(context.contentResolver, item.displayName,
                requireNotNull(StashRepository.contentUriFor(context, item)))
            context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
            context.tip("已复制到剪贴板")
        }.onFailure { context.tip("无法复制，请尝试分享") }
    }

    fun release() {
        cancelClick()
        thumbExecutor.shutdownNow()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_stash, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = data[position]
        val isSelected = selectedIds.contains(item.id)

        holder.root.setBackgroundResource(
            if (isSelected) R.drawable.bg_item_selected else R.drawable.bg_item
        )
        holder.name.text = if (item.pinned) holder.itemView.context.getString(R.string.pinned_name, item.displayName) else item.displayName
        holder.meta.text = if (isSelected && selectedIds.size > 1) {
            "${item.formattedSize()} · 长按批量拖出 (${selectedIds.size})"
        } else {
            "${item.formattedSize()} · 长按拖出"
        }

        holder.check.setOnCheckedChangeListener(null)
        holder.check.isChecked = isSelected
        holder.check.setOnCheckedChangeListener { _, checked ->
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnCheckedChangeListener
            val target = data[pos]
            if (checked) selectedIds.add(target.id) else selectedIds.remove(target.id)
            updateSelection()
        }

        holder.root.setOnClickListener {
            if (pendingId == item.id) {
                cancelClick()
                copy(item)
            } else {
                val previous = pending
                cancelClick()
                previous?.run()
                pendingId = item.id
                pending = Runnable {
                    pendingId = null
                    pending = null
                    if (data.any { it.id == item.id }) {
                        if (!selectedIds.add(item.id)) selectedIds.remove(item.id)
                        updateSelection()
                    }
                }
                mainHandler.postDelayed(pending!!, android.view.ViewConfiguration.getDoubleTapTimeout().toLong())
            }
        }

        holder.root.setOnLongClickListener { view ->
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
            val target = data[pos]
            val dragBatch = if (selectedIds.contains(target.id) && selectedIds.size > 1) {
                getSelectedItems()
            } else {
                listOf(target)
            }
            if (onDragInitiated != null) {
                onDragInitiated.invoke(view, dragBatch)
            } else {
                DragHelper.startCrossAppDrag(view, dragBatch)
            }
            true
        }

        holder.delete.setOnClickListener {
            onDelete(item)
        }

        holder.thumbContainer.setOnClickListener {
            if (context is OverlayService) context.collapse()
            PreviewActivity.launch(context, item.id)
        }

        bindThumbnail(holder, item)
    }

    private fun bindThumbnail(holder: VH, item: StashItem) {
        holder.thumb.tag = item.id
        val (bgColor, fgColor) = item.badgeColors()
        val radiusPx = 10f * context.resources.displayMetrics.density
        holder.thumbContainer.background = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(bgColor)
        }
        holder.extBadge.setTextColor(fgColor)
        holder.videoPlay.visibility = View.GONE

        if (!item.isImage && !item.isVideo) {
            holder.thumb.visibility = View.GONE
            holder.extBadge.visibility = View.VISIBLE
            holder.extBadge.text = item.shortBadge()
            return
        }

        val cached = thumbCache.get(item.id)
        if (cached != null) {
            holder.thumb.setImageBitmap(cached)
            holder.thumb.visibility = View.VISIBLE
            holder.extBadge.visibility = View.GONE
            holder.videoPlay.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            return
        }

        holder.thumb.visibility = View.GONE
        holder.extBadge.visibility = View.VISIBLE
        holder.extBadge.text = if (item.isVideo) "VID" else "IMG"

        val file = StashRepository.fileFor(context, item) ?: return
        thumbExecutor.execute {
            val bmp = if (item.isVideo) decodeVideoFrame(file, 96) else decodeThumb(file, 96)
            if (bmp == null) return@execute
            thumbCache.put(item.id, bmp)
            mainHandler.post {
                if (holder.thumb.tag == item.id) {
                    holder.thumb.setImageBitmap(bmp)
                    holder.thumb.visibility = View.VISIBLE
                    holder.extBadge.visibility = View.GONE
                    holder.videoPlay.visibility = if (item.isVideo) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun decodeVideoFrame(file: File, targetPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val scale = targetPx.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)
            if (scale < 1f) {
                val scaled = raw.scale(
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled !== raw) raw.recycle()
                scaled
            } else {
                raw
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeThumb(file: File, targetPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > targetPx * 2 || bounds.outHeight / sample > targetPx * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Exception) {
            null
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: LinearLayout = v.findViewById(R.id.itemRoot)
        val check: CheckBox = v.findViewById(R.id.itemCheck)
        val thumbContainer = v.findViewById<FrameLayout>(R.id.itemThumbContainer).apply { clipToOutline = true }
        val thumb: ImageView = v.findViewById(R.id.itemThumb)
        val videoPlay: ImageView = v.findViewById(R.id.itemVideoPlay)
        val extBadge: TextView = v.findViewById(R.id.itemExtBadge)
        val name: TextView = v.findViewById(R.id.itemName)
        val meta: TextView = v.findViewById(R.id.itemMeta)
        val delete: TextView = v.findViewById(R.id.itemDelete)
    }
}
