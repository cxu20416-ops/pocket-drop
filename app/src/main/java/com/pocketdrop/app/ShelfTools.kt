package com.pocketdrop.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged

class ShelfTools(private val a: MainActivity, refresh: () -> Unit) {
    private val category = a.findViewById<Spinner>(R.id.category)
    private val search = a.findViewById<EditText>(R.id.search)
    private val undo = a.findViewById<View>(R.id.undo)
    private val labels = listOf("全部", "收藏", "图片", "视频", "文件", "文本", "链接")
    private val durations = listOf(0L, 3600000L, 86400000L, 604800000L)

    init {
        val options = a.findViewById<ScrollView>(R.id.options)
        options.layoutParams.height = minOf((200 * a.resources.displayMetrics.density).toInt(),
            a.resources.displayMetrics.heightPixels / 4)
        options.visibility = if (Settings.canDrawOverlays(a)) View.GONE else View.VISIBLE
        a.findViewById<View>(R.id.settings).setOnClickListener {
            val choices = arrayOf("浮窗权限与开关", "悬浮球与自动清理", "隐藏浮窗的应用")
            AlertDialog.Builder(a).setTitle("设置").setItems(choices) { _, i ->
                when (i) {
                    0 -> options.visibility = if (options.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    1 -> preferences()
                    2 -> exclusions()
                }
            }.show()
        }
        undo.setOnClickListener { StashRepository.undo(a) }
        category.adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, labels)
        category.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, v: View?, position: Int, id: Long) = refresh()
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
        search.doAfterTextChanged { refresh() }
    }

    fun filter(items: List<StashItem>): List<StashItem> {
        undo.visibility = if (StashRepository.canUndo()) View.VISIBLE else View.GONE
        val term = search.text.toString().trim()
        return items.filter { ShelfRules.matches(it, term, category.selectedItemPosition) }
    }

    private fun save(edge: Boolean, ttl: Long, hidden: Set<String>) {
        AppPrefs.update(a, edge, ttl, hidden)
        if (OverlayService.isRunning) a.startService(Intent(a, OverlayService::class.java)
            .setAction(OverlayService.ACTION_SYNC_WATCHER))
    }

    private fun preferences() {
        val edge = CheckBox(a).apply { text = "闲置时悬浮球贴边半隐藏"; isChecked = AppPrefs.edge(a) }
        var index = durations.indexOf(AppPrefs.ttl(a)).coerceAtLeast(0)
        AlertDialog.Builder(a).setTitle("自动清理 · 收藏除外").setView(edge)
            .setSingleChoiceItems(arrayOf("不清理", "1 小时后", "1 天后", "7 天后"), index) { _, i -> index = i }
            .setPositiveButton("保存") { _, _ -> save(edge.isChecked, durations[index], AppPrefs.hidden(a)) }
            .setNegativeButton("取消", null).show()
    }

    private fun exclusions() {
        if (!VisibilityPolicy.allowed(a)) {
            AlertDialog.Builder(a).setTitle("需要使用情况访问权限")
                .setMessage("仅在启用名单且小窗运行时，在本机判断当前应用。授权后再回来选择应用。")
                .setPositiveButton("去授权") { _, _ ->
                    runCatching { a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                        .onFailure { a.tip("请在系统设置中搜索使用情况访问权限") }
                }.setNegativeButton("取消", null).show()
            return
        }
        val pm = a.packageManager
        Thread {
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != a.packageName }.distinctBy { it.activityInfo.packageName }
                .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.sortedBy { it.first }
            val selected = AppPrefs.hidden(a).toMutableSet()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(a).setTitle("在这些应用中隐藏")
                    .setMultiChoiceItems(apps.map { it.first }.toTypedArray(),
                        BooleanArray(apps.size) { apps[it].second in selected }) { _, index, checked ->
                        if (checked) selected.add(apps[index].second) else selected.remove(apps[index].second)
                    }.setPositiveButton("保存") { _, _ -> save(AppPrefs.edge(a), AppPrefs.ttl(a), selected) }
                    .setNegativeButton("取消", null).show()
            }
        }.start()
    }
}

class VisibilityPolicy(private val c: Context, private val hide: (Boolean) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var since = 0L
    private var foreground: String? = null
    private val check = object : Runnable {
        override fun run() {
            if (!allowed(c)) { hide(false); return }
            val now = System.currentTimeMillis()
            runCatching {
                val events = c.getSystemService(UsageStatsManager::class.java).queryEvents(since, now)
                val event = UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) foreground = event.packageName
                }
                since = now
                hide(foreground in AppPrefs.hidden(c))
            }.onFailure { hide(false) }
            handler.postDelayed(this, 1000)
        }
    }
    fun start() {
        stop()
        since = System.currentTimeMillis() - 300000
        if (AppPrefs.hidden(c).isEmpty()) hide(false) else handler.post(check)
    }
    fun stop() = handler.removeCallbacks(check)
    companion object {
        fun allowed(c: Context) = c.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
    }
}
