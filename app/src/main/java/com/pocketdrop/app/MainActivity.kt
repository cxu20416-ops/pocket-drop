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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private lateinit var btnGrantOverlay: Button
    private lateinit var btnToggleOverlay: Button
    private lateinit var btnSelectAll: Button
    private lateinit var btnShareSelected: Button
    private lateinit var tvCount: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var adapter: StashAdapter

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val stashListener: () -> Unit = { refreshList() }
    private var lastDraggedIds: List<String> = emptyList()

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionUi()
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startOverlayIfPermitted()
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
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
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
                if (DragHelper.startCrossAppDrag(view, batch)) {
                    lastDraggedIds = batch.map { it.id }
                }
            }
        )
        recycler.adapter = adapter
        findViewById<View>(android.R.id.content).setOnDragListener { _, event ->
            if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                val ids = lastDraggedIds
                lastDraggedIds = emptyList()
                if (event.result && ids.isNotEmpty() && AppPrefs.isConfirmRemoveEnabled(this)) {
                    ConfirmRemoveActivity.launch(this, ids)
                }
            }
            true
        }

        val checkConfirmRemove = findViewById<CheckBox>(R.id.checkConfirmRemove)
        checkConfirmRemove.isChecked = AppPrefs.isConfirmRemoveEnabled(this)
        checkConfirmRemove.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setConfirmRemoveEnabled(this, checked)
        }

        findViewById<Button>(R.id.btnClipboard).setOnClickListener {
            ClipboardCaptureActivity.launch(this)
        }

        btnGrantOverlay.setOnClickListener { openOverlaySettings() }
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
        overlayPermissionLauncher.launch(intent)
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
        btnToggleOverlay.text = if (OverlayService.isRunning) "关闭悬浮小窗" else "打开悬浮小窗"
    }

    private fun refreshList() {
        val items = StashRepository.list(this)
        tvCount.text = "暂存区（${items.size} 项）"
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(items)
    }
}
