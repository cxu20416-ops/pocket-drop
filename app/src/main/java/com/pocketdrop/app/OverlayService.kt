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
    private var lastDraggedIds: List<String> = emptyList()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val visibilityPolicy by lazy { VisibilityPolicy(this) { hide ->
        listOf(bubbleView, panelView).forEach { it.visibility = if (hide) View.INVISIBLE else View.VISIBLE }
    } }

    private val stashListener: () -> Unit = { refreshData() }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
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
        visibilityPolicy.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!Settings.canDrawOverlays(this) || !::adapter.isInitialized) return
        lastDraggedIds = emptyList()
        val wasPanel = panelAdded
        val wasBubble = bubbleAdded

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
        visibilityPolicy.start()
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

            ACTION_SYNC_WATCHER -> {
                syncMediaWatcher()
                visibilityPolicy.start()
                if (bubbleAdded) restBubble()
            }
            ACTION_EXPAND -> showPanel()
            else -> showBubble()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        visibilityPolicy.stop()
        StashRepository.removeListener(stashListener)
        if (::mediaWatcher.isInitialized) mediaWatcher.release()
        if (::adapter.isInitialized) adapter.release()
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

    private fun overlayLayout(layout: Int): View {
        val themed = ContextThemeWrapper(this, R.style.Theme_PocketDrop)
        return LayoutInflater.from(themed).inflate(layout, android.widget.FrameLayout(themed), false)
    }

    private fun startForegroundCompat() {
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val mainPending = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), pendingFlags)
        val openIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_EXPAND }
        val openPending = PendingIntent.getService(this, 1, openIntent, pendingFlags)
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 2, stopIntent, pendingFlags)

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setOngoing(true)
            .setContentIntent(mainPending)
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

    private fun move(view: View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: RuntimeException) {
            android.util.Log.w("PocketDrop", "Window unavailable", e)
            stopSelf()
        }
    }

    private fun revealBubble() {
        if (!bubbleAdded) return
        val max = (resources.displayMetrics.widthPixels - bubbleParams.width).coerceAtLeast(0)
        bubbleParams.x = bubbleParams.x.coerceIn(0, max)
        move(bubbleView, bubbleParams)
        BubbleMotion.reveal(bubbleView)
    }

    private fun restBubble() {
        if (!bubbleAdded) return
        val screen = resources.displayMetrics.widthPixels
        val offset = if (AppPrefs.edge(this)) bubbleParams.width / 2 else 0
        bubbleParams.x = if (bubbleParams.x < screen / 2 - bubbleParams.width / 2) -offset
            else screen - bubbleParams.width + offset
        move(bubbleView, bubbleParams)
        BubbleMotion.rest(bubbleView)
    }

    private fun initBubbleView() {
        bubbleView = overlayLayout(R.layout.overlay_bubble)
        bubbleBadge = bubbleView.findViewById(R.id.bubbleBadge)

        val dm = resources.displayMetrics
        bubbleParams = baseLayoutParams().apply {
            width = (84 * dm.density).toInt()
            height = width
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            x = dm.widthPixels - width
            y = (dm.heightPixels * 0.35f).toInt()
        }

        DropTarget.bind(bubbleView, bubble = true, onDrag = { active ->
            if (active) revealBubble() else restBubble()
        })
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragged = false

        bubbleView.setOnClickListener { showPanel() }
        bubbleView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    revealBubble()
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
                        bubbleParams.x = (startX + dx).coerceIn(0, (dm.widthPixels - bubbleParams.width).coerceAtLeast(0))
                        bubbleParams.y = (startY + dy).coerceIn(0, (dm.heightPixels - bubbleParams.height).coerceAtLeast(0))
                        if (bubbleAdded) move(bubbleView, bubbleParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        view.performClick()
                    } else {
                        val center = bubbleParams.x + (32 * dm.density).toInt()
                        bubbleParams.x = if (center < dm.widthPixels / 2) {
                            0
                        } else {
                            dm.widthPixels - bubbleParams.width
                        }
                        if (bubbleAdded) move(bubbleView, bubbleParams)
                    }
                    if (bubbleAdded) restBubble()
                    true
                }

                MotionEvent.ACTION_CANCEL -> { restBubble(); true }
                else -> false
            }
        }
    }

    private fun initPanelView() {
        panelView = overlayLayout(R.layout.overlay_panel)
        panelTitle = panelView.findViewById(R.id.panelTitle)
        panelEmpty = panelView.findViewById(R.id.panelEmpty)
        btnPanelSelectAll = panelView.findViewById(R.id.btnPanelSelectAll)
        btnPanelShare = panelView.findViewById(R.id.btnPanelShare)

        val dm = resources.displayMetrics
        val panelWidthPx = minOf(dm.widthPixels, (304 * dm.density).toInt())
        val box = panelView.findViewById<View>(R.id.panelListBox)
        box.layoutParams.height = minOf((244 * dm.density).toInt(),
            (dm.heightPixels - 222 * dm.density).toInt().coerceAtLeast(80))
        panelParams = baseLayoutParams().apply {
            width = panelWidthPx
            x = ((dm.widthPixels - panelWidthPx) / 2).coerceAtLeast(0)
            y = (dm.heightPixels * 0.2f).toInt().coerceAtMost((dm.heightPixels - box.layoutParams.height - 185 * dm.density).toInt().coerceAtLeast(0))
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
                val started = DragHelper.startCrossAppDrag(view, batch)
                if (started) {
                    lastDraggedIds = batch.map { it.id }
                    panelView.alpha = 0.22f
                }
            }
        )
        recycler.adapter = adapter
        DropTarget.bind(panelView) { accepted ->
            val ids = lastDraggedIds
            lastDraggedIds = emptyList()
            if (accepted && ids.isNotEmpty() && AppPrefs.isConfirmRemoveEnabled(this)) {
                mainHandler.post {
                    if (panelAdded) showBubble()
                    ConfirmRemoveActivity.launch(this, ids)
                }
            }
        }

        val header = panelView.findViewById<View>(R.id.panelHeader)
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var moving = false
        header.setOnClickListener { showBubble() }
        header.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moving = false
                    startX = panelParams.x
                    startY = panelParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!moving && abs(event.rawX - downRawX) <= slop && abs(event.rawY - downRawY) <= slop)
                        return@setOnTouchListener true
                    moving = true
                    panelParams.x = (startX + (event.rawX - downRawX).toInt())
                        .coerceIn(0, (dm.widthPixels - panelWidthPx).coerceAtLeast(0))
                    panelParams.y = (startY + (event.rawY - downRawY).toInt())
                        .coerceIn(0, (dm.heightPixels - panelView.height).coerceAtLeast(0))
                    if (panelAdded) move(panelView, panelParams)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moving) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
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
            showBubble()
            DragHelper.shareItems(this, chosen)
        }
        panelView.findViewById<View>(R.id.btnPanelClear).setOnClickListener {
            if (StashRepository.canUndo()) StashRepository.undo(this)
            else {
                val ids = adapter.getAllItems().map { it.id }
                showBubble()
                ConfirmRemoveActivity.launch(this, ids, true)
            }
        }
    }

    fun collapse() = showBubble()

    private fun showBubble() {
        if (panelAdded) {
            runCatching { windowManager.removeView(panelView) }
            panelAdded = false
        }
        if (!bubbleAdded) {
            runCatching {
                windowManager.addView(bubbleView, bubbleParams)
                bubbleAdded = true
                bubbleView.post { if (bubbleAdded) restBubble() }
            }.onFailure { tip("无法显示小窗，请检查悬浮窗权限"); stopSelf() }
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
            }.onFailure { tip("无法显示小窗，请检查悬浮窗权限"); stopSelf() }
        }
        refreshData()
    }

    private fun refreshData() {
        val items = StashRepository.list()
        panelView.findViewById<Button>(R.id.btnPanelClear).text = if (StashRepository.canUndo()) "撤销" else "清空"
        val count = items.size
        if (::bubbleBadge.isInitialized) {
            bubbleBadge.visibility = if (count > 0) View.VISIBLE else View.GONE
            bubbleBadge.text = if (count > 99) "99+" else count.toString()
        }
        if (::panelTitle.isInitialized) {
            panelTitle.text = getString(R.string.panel_count, count)
        }
        if (::panelEmpty.isInitialized) {
            panelEmpty.visibility = if (count == 0) View.VISIBLE else View.GONE
        }
        if (::adapter.isInitialized) {
            adapter.submitList(items)
        }
    }
}
