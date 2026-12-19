package com.pocketdrop.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.DragEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private lateinit var tvOverlayTip: TextView
    private lateinit var btnGrantOverlay: Button
    private lateinit var btnOpenAppInfo: Button
    private lateinit var btnToggleOverlay: Button
    private lateinit var btnSelectAll: Button
    private lateinit var btnShareSelected: Button
    private lateinit var tvCount: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var adapter: StashAdapter

    private lateinit var checkAutoCapture: CheckBox
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val stashListener: () -> Unit = { refreshList() }
    private var lastDraggedIds: List<String> = emptyList()
    private var isSelfDragging = false

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionUi()
        if (!Settings.canDrawOverlays(this)) {
            showRestrictedSettingsDialog()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startOverlayIfPermitted()
    }

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AppPrefs.setAutoCapturePhotosEnabled(this, true)
            checkAutoCapture.isChecked = true
            notifyOverlayWatcherChanged()
            Toast.makeText(this, "已开启相册新图自动收入", Toast.LENGTH_SHORT).show()
        } else {
            AppPrefs.setAutoCapturePhotosEnabled(this, false)
            checkAutoCapture.isChecked = false
            Toast.makeText(this, "需要相册权限才能自动收入新保存的图片", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        ioExecutor.execute {
            val added = StashRepository.addFromUris(this, uris)
            runOnUiThread {
                Toast.makeText(this, "已添加 $added 个文件", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        tvOverlayTip = findViewById(R.id.tvOverlayTip)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
        btnOpenAppInfo = findViewById(R.id.btnOpenAppInfo)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        btnSelectAll = findViewById(R.id.btnSelectAll)
        btnShareSelected = findViewById(R.id.btnShareSelected)
        tvCount = findViewById(R.id.tvCount)
        tvEmpty = findViewById(R.id.tvEmpty)

        val recycler = findViewById<RecyclerView>(R.id.recyclerStash)
        recycler.layoutManager = LinearLayoutManager(this)
        adapter = StashAdapter(
            context = this,
            onSelectionChanged = { selected ->
                btnShareSelected.text = if (selected > 0) "分享($selected)" else "分享"
                val total = adapter.itemCount
                btnSelectAll.text = if (total > 0 && selected == total) "取消全选" else "全选"
            },
            onDelete = { item -> StashRepository.remove(this, item.id) },
            onDragInitiated = { view, batch ->
                isSelfDragging = true
                if (DragHelper.startCrossAppDrag(view, batch)) {
                    lastDraggedIds = batch.map { it.id }
                } else {
                    isSelfDragging = false
                }
            }
        )
        recycler.adapter = adapter
        findViewById<View>(android.R.id.content).setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DROP -> {
                    if (!isSelfDragging) {
                        val (uris, text) = DragHelper.extractDropPayload(this, event.clipData)
                        if (uris.isNotEmpty() || !text.isNullOrBlank()) {
                            val mime = event.clipDescription?.let { d ->
                                if (d.mimeTypeCount > 0) d.getMimeType(0) else null
                            }
                            val added = runCatching {
                                ioExecutor.submit<Int> {
                                    var c = 0
                                    if (uris.isNotEmpty()) c += StashRepository.addFromUris(this, uris, mime)
                                    if (!text.isNullOrBlank()) {
                                        if (StashRepository.looksLikeImageUrl(text) && StashRepository.addFromImageUrl(this, text)) {
                                            c += 1
                                        } else if (StashRepository.addText(this, text)) {
                                            c += 1
                                        }
                                    }
                                    c
                                }.get(1_800L, java.util.concurrent.TimeUnit.MILLISECONDS)
                            }.getOrDefault(0)
                            if (added > 0) {
                                Toast.makeText(this, "已接住 $added 项内容", Toast.LENGTH_SHORT).show()
                                return@setOnDragListener true
                            }
                        }
                    }
                    false
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    if (isSelfDragging) {
                        val ids = lastDraggedIds
                        lastDraggedIds = emptyList()
                        isSelfDragging = false
                        if (event.result && ids.isNotEmpty() && AppPrefs.isConfirmRemoveEnabled(this)) {
                            ConfirmRemoveActivity.launch(this, ids)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        val checkConfirmRemove = findViewById<CheckBox>(R.id.checkConfirmRemove)
        checkConfirmRemove.isChecked = AppPrefs.isConfirmRemoveEnabled(this)
        checkConfirmRemove.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setConfirmRemoveEnabled(this, checked)
        }

        checkAutoCapture = findViewById(R.id.checkAutoCapturePhotos)
        checkAutoCapture.isChecked = AppPrefs.isAutoCapturePhotosEnabled(this) &&
            MediaWatcher.hasReadMediaPermission(this)
        checkAutoCapture.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                AppPrefs.setAutoCapturePhotosEnabled(this, false)
                notifyOverlayWatcherChanged()
            } else if (MediaWatcher.hasReadMediaPermission(this)) {
                AppPrefs.setAutoCapturePhotosEnabled(this, true)
                notifyOverlayWatcherChanged()
            } else {
                checkAutoCapture.isChecked = false
                mediaPermissionLauncher.launch(MediaWatcher.requiredPermission())
            }
        }

        findViewById<Button>(R.id.btnClipboard).setOnClickListener {
            ClipboardCaptureActivity.launch(this)
        }

        btnGrantOverlay.setOnClickListener { openOverlaySettings() }
        btnOpenAppInfo.setOnClickListener { openAppInfoSettings() }
        btnToggleOverlay.setOnClickListener {
            if (OverlayService.isRunning) {
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_STOP
                })
                btnToggleOverlay.postDelayed({ updatePermissionUi() }, 250L)
            } else {
                requestStartOverlay()
            }
        }

        findViewById<Button>(R.id.btnAddFiles).setOnClickListener {
            pickFilesLauncher.launch(arrayOf("*/*"))
        }
        btnSelectAll.setOnClickListener { adapter.toggleSelectAll() }
        btnShareSelected.setOnClickListener {
            val chosen = adapter.getSelectedItems().ifEmpty { adapter.getAllItems() }
            DragHelper.shareItems(this, chosen)
        }
        findViewById<Button>(R.id.btnClearAll).setOnClickListener {
            StashRepository.clear(this)
        }

        StashRepository.addListener(stashListener)
        updatePermissionUi()
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
        refreshList()
    }

    override fun onDestroy() {
        StashRepository.removeListener(stashListener)
        adapter.release()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching {
            overlayPermissionLauncher.launch(intent)
        }.onFailure {
            Toast.makeText(this, "当前系统不支持直接打开悬浮窗开关，已为你跳转应用信息", Toast.LENGTH_LONG).show()
            openAppInfoSettings()
        }
    }

    private fun openAppInfoSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        runCatching {
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, "无法打开应用信息，请手动在系统设置中找到「随手传」", Toast.LENGTH_LONG).show()
        }
    }

    private fun showRestrictedSettingsDialog() {
        val tip = buildString {
            append("检测到悬浮窗权限仍未开启。如果刚才看到开关呈灰色或提示「受限制的设置 / 不被允许」，请按以下步骤解除：\n\n")
            append("1. 点击下方「去应用信息」\n")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                append("2. 点右上角「⋮」→ 选择「允许受限制的设置」\n")
            } else {
                append("2. 打开「权限管理」→ 允许「悬浮窗 / 后台弹出界面」\n")
            }
            append("3. 返回随手传，再点「授权悬浮窗」开启即可\n\n")
            append("注：部分国产系统（小米 / OPPO / vivo / 荣耀）还需在应用信息里关闭省电限制。")
        }
        AlertDialog.Builder(this)
            .setTitle("悬浮窗权限受限？")
            .setMessage(tip)
            .setPositiveButton("去应用信息") { _, _ -> openAppInfoSettings() }
            .setNeutralButton("重试授权") { _, _ -> openOverlaySettings() }
            .setNegativeButton("稍后再说", null)
            .show()
    }

    private fun requestStartOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先授予「悬浮窗」权限", Toast.LENGTH_SHORT).show()
            openOverlaySettings()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startOverlayIfPermitted()
    }

    private fun startOverlayIfPermitted() {
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_EXPAND
        }
        ContextCompat.startForegroundService(this, intent)
        btnToggleOverlay.postDelayed({ updatePermissionUi() }, 300L)
    }

    private fun notifyOverlayWatcherChanged() {
        if (!OverlayService.isRunning) return
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_SYNC_WATCHER
        }
        startService(intent)
    }

    private fun updatePermissionUi() {
        val granted = Settings.canDrawOverlays(this)
        tvPermissionStatus.text = if (granted) {
            if (OverlayService.isRunning) {
                "悬浮窗权限：已授权（小窗运行中）"
            } else {
                "悬浮窗权限：已授权"
            }
        } else {
            "悬浮窗权限：未授权（开启后可从分享自动弹出小窗）"
        }
        btnGrantOverlay.visibility = if (granted) View.GONE else View.VISIBLE
        btnOpenAppInfo.visibility = if (granted) View.GONE else View.VISIBLE
        tvOverlayTip.visibility = if (granted) View.GONE else View.VISIBLE
        btnToggleOverlay.text = if (OverlayService.isRunning) "关闭悬浮小窗" else "打开悬浮小窗"
    }

    private fun refreshList() {
        val items = StashRepository.list(this)
        tvCount.text = "暂存区（${items.size} 项）"
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(items)
    }
}
