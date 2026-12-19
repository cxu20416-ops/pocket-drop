package com.pocketdrop.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.DragEvent
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUBBLE = "com.pocketdrop.app.action.SHOW_BUBBLE"
        const val ACTION_EXPAND = "com.pocketdrop.app.action.EXPAND"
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
    private lateinit var panelEmpty: TextView
    private lateinit var btnPanelSelectAll: TextView
    private lateinit var btnPanelShare: Button
    private lateinit var adapter: StashAdapter

    private var bubbleAdded = false
    private var panelAdded = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val restoreAlphaRunnable = Runnable {
        if (panelAdded) panelView.alpha = 1f
    }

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

        initBubbleView()
        initPanelView()
        StashRepository.addListener(stashListener)
        refreshData()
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

    private fun startForegroundCompat() {
        val openIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_EXPAND }
        val openPending = PendingIntent.getService(
            this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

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
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    private fun baseLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    private fun initBubbleView() {
        val inflater = LayoutInflater.from(this)
        bubbleView = inflater.inflate(R.layout.overlay_bubble, null)
        bubbleBadge = bubbleView.findViewById(R.id.bubbleBadge)

        val dm = resources.displayMetrics
        bubbleParams = baseLayoutParams().apply {
            x = dm.widthPixels - (64 * dm.density).toInt()
            y = (dm.heightPixels * 0.35f).toInt()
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
                        bubbleParams.x = (startX + dx).coerceIn(0, dm.widthPixels - (52 * dm.density).toInt())
                        bubbleParams.y = (startY + dy).coerceIn(0, dm.heightPixels - (60 * dm.density).toInt())
                        if (bubbleAdded) windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        showPanel()
                    } else {
                        val center = bubbleParams.x + (30 * dm.density).toInt()
                        bubbleParams.x = if (center < dm.widthPixels / 2) {
                            (8 * dm.density).toInt()
                        } else {
                            dm.widthPixels - (68 * dm.density).toInt()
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
        val inflater = LayoutInflater.from(this)
        panelView = inflater.inflate(R.layout.overlay_panel, null)
        panelTitle = panelView.findViewById(R.id.panelTitle)
        panelEmpty = panelView.findViewById(R.id.panelEmpty)
        btnPanelSelectAll = panelView.findViewById(R.id.btnPanelSelectAll)
        btnPanelShare = panelView.findViewById(R.id.btnPanelShare)

        val dm = resources.displayMetrics
        val panelWidthPx = (290 * dm.density).toInt()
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
                val started = DragHelper.startCrossAppDrag(view, batch)
                if (started) {
                    panelView.alpha = 0.22f
                    mainHandler.removeCallbacks(restoreAlphaRunnable)
                    mainHandler.postDelayed(restoreAlphaRunnable, 8_000L)
                }
            }
        )
        recycler.adapter = adapter

        // Restore opacity once drag completes.
        panelView.setOnDragListener { _, event ->
            if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                mainHandler.removeCallbacks(restoreAlphaRunnable)
                panelView.alpha = 1f
            }
            true
        }

        // Allow dragging the mini-window by its title bar.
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
