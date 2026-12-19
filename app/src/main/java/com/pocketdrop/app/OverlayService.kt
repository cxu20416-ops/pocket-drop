package com.pocketdrop.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.DragEvent
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUBBLE = "com.pocketdrop.app.action.SHOW_BUBBLE"
        const val ACTION_EXPAND = "com.pocketdrop.app.action.EXPAND"
        const val ACTION_SYNC_WATCHER = "com.pocketdrop.app.action.SYNC_WATCHER"
        const val ACTION_STOP = "com.pocketdrop.app.action.STOP"

        private const val CHANNEL_ID = "pocketdrop_overlay"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var panelView: View
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private lateinit var bubbleBadge: TextView
    private lateinit var panelTitle: TextView
    private lateinit var panelEmpty: View
    private lateinit var btnPanelSelectAll: TextView
    private lateinit var btnPanelShare: Button
    private lateinit var adapter: StashAdapter
    private lateinit var mediaWatcher: MediaWatcher

    private var bubbleAdded = false
    private var panelAdded = false
    private var isSelfDragging = false
    private var lastNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED
    private var lastDraggedIds: List<String> = emptyList()

    private val dropExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val restoreAlphaRunnable = Runnable {
        if (panelAdded) panelView.alpha = 1f
        isSelfDragging = false
        lastDraggedIds = emptyList()
    }

    private val stashListener: () -> Unit = { refreshData() }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForegroundCompat()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        mediaWatcher = MediaWatcher(this) { count ->
            Toast.makeText(this, "已自动收入 $count 张新图片", Toast.LENGTH_SHORT).show()
        }
        syncMediaWatcher()

        initBubbleView()
        initPanelView()
        StashRepository.addListener(stashListener)
        refreshData()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightMode == lastNightMode || !Settings.canDrawOverlays(this)) return
        lastNightMode = nightMode

        val wasPanel = panelAdded
        val wasBubble = bubbleAdded
        val oldBubbleX = if (::bubbleParams.isInitialized) bubbleParams.x else null
        val oldBubbleY = if (::bubbleParams.isInitialized) bubbleParams.y else null
        val oldPanelX = if (::panelParams.isInitialized) panelParams.x else null
        val oldPanelY = if (::panelParams.isInitialized) panelParams.y else null

        if (bubbleAdded) {
            runCatching { windowManager.removeView(bubbleView) }
            bubbleAdded = false
        }
        if (panelAdded) {
            runCatching { windowManager.removeView(panelView) }
            panelAdded = false
        }
        if (::adapter.isInitialized) adapter.release()

        initBubbleView()
        initPanelView()
        if (oldBubbleX != null && oldBubbleY != null) {
            bubbleParams.x = oldBubbleX
            bubbleParams.y = oldBubbleY
        }
        if (oldPanelX != null && oldPanelY != null) {
            panelParams.x = oldPanelX
            panelParams.y = oldPanelY
        }
        if (wasPanel) showPanel() else if (wasBubble) showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SYNC_WATCHER -> syncMediaWatcher()
            ACTION_EXPAND -> showPanel()
            else -> showBubble()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(restoreAlphaRunnable)
        StashRepository.removeListener(stashListener)
        if (::mediaWatcher.isInitialized) mediaWatcher.release()
        if (::adapter.isInitialized) adapter.release()
        dropExecutor.shutdownNow()
        if (bubbleAdded) {
            runCatching { windowManager.removeView(bubbleView) }
            bubbleAdded = false
        }
        if (panelAdded) {
            runCatching { windowManager.removeView(panelView) }
            panelAdded = false
        }
        super.onDestroy()
    }

    private fun syncMediaWatcher() {
        if (!::mediaWatcher.isInitialized) return
        if (AppPrefs.isAutoCapturePhotosEnabled(this) && MediaWatcher.hasReadMediaPermission(this)) {
            mediaWatcher.start()
        } else {
            mediaWatcher.stop()
        }
    }

    private fun themedInflater(): LayoutInflater {
        val themed = ContextThemeWrapper(this, R.style.Theme_PocketDrop)
        return LayoutInflater.from(themed)
    }

    private fun startForegroundCompat() {
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_EXPAND }
        val openPending = PendingIntent.getService(this, 1, openIntent, pendingFlags)
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 2, stopIntent, pendingFlags)

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.notif_action_open), openPending)
            .addAction(0, getString(R.string.notif_action_stop), stopPending)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun baseLayoutParams(): WindowManager.LayoutParams {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    private fun handleExternalDrop(event: DragEvent): Boolean {
        val (uris, text) = DragHelper.extractDropPayload(this, event.clipData)
        if (uris.isEmpty() && text.isNullOrBlank()) return false

        val mime = event.clipDescription?.let { desc ->
            if (desc.mimeTypeCount > 0) desc.getMimeType(0) else null
        }

        val added = runCatching {
            dropExecutor.submit<Int> {
                var count = 0
                if (uris.isNotEmpty()) {
                    count += StashRepository.addFromUris(this, uris, mime)
                }
                if (!text.isNullOrBlank()) {
                    if (StashRepository.looksLikeImageUrl(text) && StashRepository.addFromImageUrl(this, text)) {
                        count += 1
                    } else if (StashRepository.addText(this, text)) {
                        count += 1
                    }
                }
                count
            }.get(1_800L, TimeUnit.MILLISECONDS)
        }.getOrDefault(0)

        if (added > 0) {
            Toast.makeText(this, "已接住 $added 项内容", Toast.LENGTH_SHORT).show()
            return true
        }
        Toast.makeText(this, "未读取到可保存的内容", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun initBubbleView() {
        bubbleView = themedInflater().inflate(R.layout.overlay_bubble, null)
        bubbleBadge = bubbleView.findViewById(R.id.bubbleBadge)

        val dm = resources.displayMetrics
        bubbleParams = baseLayoutParams().apply {
            x = dm.widthPixels - (68 * dm.density).toInt()
            y = (dm.heightPixels * 0.35f).toInt()
        }

        // Accept external images/files/text dragged directly onto the floating bubble.
        bubbleView.setOnDragListener { v, event ->
            if (isSelfDragging) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    v.animate().scaleX(1.18f).scaleY(1.18f).setDuration(120).start()
                    true
                }
                DragEvent.ACTION_DRAG_EXITED,
                DragEvent.ACTION_DRAG_ENDED -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    handleExternalDrop(event)
                }
                else -> false
            }
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragged = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragged = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        bubbleParams.x = (startX + dx).coerceIn(0, dm.widthPixels - (56 * dm.density).toInt())
                        bubbleParams.y = (startY + dy).coerceIn(0, dm.heightPixels - (64 * dm.density).toInt())
                        if (bubbleAdded) windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        showPanel()
                    } else {
                        val center = bubbleParams.x + (32 * dm.density).toInt()
                        bubbleParams.x = if (center < dm.widthPixels / 2) {
                            (8 * dm.density).toInt()
                        } else {
                            dm.widthPixels - (72 * dm.density).toInt()
                        }
                        if (bubbleAdded) windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun initPanelView() {
        panelView = themedInflater().inflate(R.layout.overlay_panel, null)
        panelTitle = panelView.findViewById(R.id.panelTitle)
        panelEmpty = panelView.findViewById(R.id.panelEmpty)
        btnPanelSelectAll = panelView.findViewById(R.id.btnPanelSelectAll)
        btnPanelShare = panelView.findViewById(R.id.btnPanelShare)

        val dm = resources.displayMetrics
        val panelWidthPx = (304 * dm.density).toInt()
        panelParams = baseLayoutParams().apply {
            width = panelWidthPx
            x = ((dm.widthPixels - panelWidthPx) / 2).coerceAtLeast(0)
            y = (dm.heightPixels * 0.2f).toInt()
        }

        val recycler = panelView.findViewById<RecyclerView>(R.id.panelRecycler)
        recycler.layoutManager = LinearLayoutManager(this)
        adapter = StashAdapter(
            context = this,
            onSelectionChanged = { selectedCount ->
                btnPanelShare.text = if (selectedCount > 0) "分享($selectedCount)" else "分享"
                val total = adapter.itemCount
                btnPanelSelectAll.text = if (total > 0 && selectedCount == total) "取消" else "全选"
            },
            onDelete = { item -> StashRepository.remove(this, item.id) },
            onDragInitiated = { view, batch ->
                isSelfDragging = true
                val started = DragHelper.startCrossAppDrag(view, batch)
                if (started) {
                    lastDraggedIds = batch.map { it.id }
                    panelView.alpha = 0.22f
                    mainHandler.removeCallbacks(restoreAlphaRunnable)
                    mainHandler.postDelayed(restoreAlphaRunnable, 8_000L)
                } else {
                    isSelfDragging = false
                }
            }
        )
        recycler.adapter = adapter

        // Handle BOTH outgoing drag completion AND incoming external drops cleanly.
        panelView.setOnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (!isSelfDragging) v.alpha = 0.88f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (!isSelfDragging) v.alpha = 1f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    if (!isSelfDragging) {
                        v.alpha = 1f
                        handleExternalDrop(event)
                    } else {
                        false
                    }
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    if (isSelfDragging) {
                        mainHandler.removeCallbacks(restoreAlphaRunnable)
                        panelView.alpha = 1f
                        val ids = lastDraggedIds
                        lastDraggedIds = emptyList()
                        isSelfDragging = false
                        if (event.result && ids.isNotEmpty() && AppPrefs.isConfirmRemoveEnabled(this)) {
                            ConfirmRemoveActivity.launch(this, ids)
                        }
                    } else {
                        v.alpha = 1f
                    }
                    true
                }
                else -> false
            }
        }

        val header = panelView.findViewById<View>(R.id.panelHeader)
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        header.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = panelParams.x
                    startY = panelParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    panelParams.x = (startX + (event.rawX - downRawX).toInt())
                        .coerceIn(0, (dm.widthPixels - panelWidthPx).coerceAtLeast(0))
                    panelParams.y = (startY + (event.rawY - downRawY).toInt())
                        .coerceIn(0, (dm.heightPixels - (160 * dm.density).toInt()).coerceAtLeast(0))
                    if (panelAdded) windowManager.updateViewLayout(panelView, panelParams)
                    true
                }

                else -> false
            }
        }

        btnPanelSelectAll.setOnClickListener { adapter.toggleSelectAll() }
        panelView.findViewById<View>(R.id.btnPanelCollapse).setOnClickListener { showBubble() }
        panelView.findViewById<View>(R.id.btnPanelClose).setOnClickListener { stopSelf() }
        panelView.findViewById<View>(R.id.btnPanelClipboard).setOnClickListener {
            ClipboardCaptureActivity.launch(this)
        }
        panelView.findViewById<View>(R.id.btnPanelOpenApp).setOnClickListener {
            showBubble()
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
        }
        btnPanelShare.setOnClickListener {
            val chosen = adapter.getSelectedItems().ifEmpty { adapter.getAllItems() }
            DragHelper.shareItems(this, chosen)
        }
        panelView.findViewById<View>(R.id.btnPanelClear).setOnClickListener {
            StashRepository.clear(this)
        }
    }

    private fun showBubble() {
        if (panelAdded) {
            runCatching { windowManager.removeView(panelView) }
            panelAdded = false
        }
        if (!bubbleAdded) {
            runCatching {
                windowManager.addView(bubbleView, bubbleParams)
                bubbleAdded = true
            }
        }
        refreshData()
    }

    private fun showPanel() {
        if (bubbleAdded) {
            runCatching { windowManager.removeView(bubbleView) }
            bubbleAdded = false
        }
        panelView.alpha = 1f
        if (!panelAdded) {
            runCatching {
                windowManager.addView(panelView, panelParams)
                panelAdded = true
            }
        }
        refreshData()
    }

    private fun refreshData() {
        val items = StashRepository.list(this)
        val count = items.size
        if (::bubbleBadge.isInitialized) {
            bubbleBadge.visibility = if (count > 0) View.VISIBLE else View.GONE
            bubbleBadge.text = if (count > 99) "99+" else count.toString()
        }
        if (::panelTitle.isInitialized) {
            panelTitle.text = "随手传 ($count)"
        }
        if (::panelEmpty.isInitialized) {
            panelEmpty.visibility = if (count == 0) View.VISIBLE else View.GONE
        }
        if (::adapter.isInitialized) {
            adapter.submitList(items)
        }
    }
}
