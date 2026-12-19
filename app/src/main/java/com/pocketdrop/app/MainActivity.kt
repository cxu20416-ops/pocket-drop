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
        val contentRoot = findViewById<View>(android.R.id.content)
        contentRoot.setOnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (!isSelfDragging) v.alpha = 0.9f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    v.alpha = 1f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.alpha = 1f
                    if (isSelfDragging) return@setOnDragListener false
                    val (uris, text) = DragHelper.extractDropPayload(this, event.clipData)
                    if (uris.isEmpty() && text.isNullOrBlank()) return@setOnDragListener false

                    val mime = event.clipDescription?.let { d ->
                        if (d.mimeTypeCount > 0) d.getMimeType(0) else null
                    }
                    // Official Android 7.0+ permission grant for cross-app drag-and-drop URIs.
                    val dropPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && uris.isNotEmpty()) {
                        requestDragAndDropPermissions(event)
                    } else {
                        null
                    }
                    ioExecutor.execute {
                        var added = 0
                        try {
                            if (uris.isNotEmpty()) {
                                added += StashRepository.addFromUris(applicationContext, uris, mime)
                            }
                            if (!text.isNullOrBlank()) {
                                if (StashRepository.looksLikeImageUrl(text) &&
                                    StashRepository.addFromImageUrl(applicationContext, text)
                                ) {
                                    added += 1
                                } else if (StashRepository.addText(applicationContext, text)) {
                                    added += 1
                                }
                            }
                        } finally {
                            runCatching { dropPerms?.release() }
                        }
                        runOnUiThread {
                            if (added > 0) {
                                Toast.makeText(this, "已接住 $added 项内容", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this, "未读取到可保存的内容", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    v.alpha = 1f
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
        btnOpenAppInfo.setOnClickListener { openAppManagementSettings() }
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
            Uri.fromParts("package", packageName, null)
        ).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching {
            overlayPermissionLauncher.launch(intent)
        }.onFailure {
            Toast.makeText(this, "无法直达悬浮窗页，已为你打开应用管理列表", Toast.LENGTH_LONG).show()
            openAppManagementSettings()
        }
    }

    /** Official broad jump: opens system App Management list so user can pick this app manually. */
    private fun openAppManagementSettings() {
        val listIntent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(listIntent)
            Toast.makeText(this, "请在列表中找到「随手传」点进去设置", Toast.LENGTH_LONG).show()
        }.onFailure {
            // Final fallback: system Settings root.
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(this, "请打开「应用管理 → 随手传」", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(this, "无法打开系统设置，请手动前往设置 → 应用管理 → 随手传", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openAppInfoSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            startActivity(intent)
        }.onFailure {
            openAppManagementSettings()
        }
    }

    private fun showRestrictedSettingsDialog() {
        val tip = buildString {
            append("检测到悬浮窗权限仍未开启。如果开关呈灰色、被拦截或跳转页面不对，建议直接打开「应用管理」手动找到「随手传」：\n\n")
            append("1. 进入「应用管理 → 随手传」（应用详情 / 应用信息）\n")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                append("2. 点右上角「⋮」→「允许受限制的设置」（如有）\n")
            } else {
                append("2. 打开「权限管理」→ 允许「悬浮窗 / 后台弹出界面」\n")
            }
            append("3. 返回随手传，再点「授权悬浮窗」开启即可")
        }
        AlertDialog.Builder(this)
            .setTitle("悬浮窗权限受限？")
            .setMessage(tip)
            .setPositiveButton("打开应用管理") { _, _ -> openAppManagementSettings() }
            .setNeutralButton("直达应用详情") { _, _ -> openAppInfoSettings() }
            .setNegativeButton("重试悬浮窗") { _, _ -> openOverlaySettings() }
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
