package com.pocketdrop.app

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.view.View
import java.lang.ref.WeakReference

/** The overlay has no Activity token. Only borrow the current host during a drop. */
object DropTarget {
    private var host = WeakReference<Activity>(null)
    val session = "PocketDrop-" + java.util.UUID.randomUUID()

    fun attach(activity: Activity) { host = WeakReference(activity) }

    fun bind(view: View, bubble: Boolean = false, onDrag: (Boolean) -> Unit = {}, finishDrag: (Boolean) -> Unit = {}) {
        val app = view.context.applicationContext
        var own = false
        view.setOnDragListener { v, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_STARTED -> {
                    own = e.clipDescription?.label == session
                    if (!own && bubble) onDrag(true)
                    true
                }
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (!own) {
                        if (bubble) BubbleMotion.highlight(v, true) else v.alpha = .84f
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (!own) {
                        if (bubble) BubbleMotion.highlight(v, false) else v.alpha = 1f
                    }
                    true
                }
                DragEvent.ACTION_DROP -> !own && accept(app, v, e)
                DragEvent.ACTION_DRAG_ENDED -> {
                    v.alpha = 1f
                    if (bubble) onDrag(false)
                    if (own) finishDrag(e.result)
                    own = false
                    true
                }
                else -> true
            }
        }
    }

    private fun accept(app: Context, view: View, event: DragEvent): Boolean {
        val data = Incoming.fromClip(event.clipData)
        if (data.empty) return false
        val activity = host.get()?.takeUnless { it.isDestroyed || it.isFinishing }
        val grant = if (Build.VERSION.SDK_INT >= 24 && data.files.isNotEmpty()) {
            runCatching { activity?.requestDragAndDropPermissions(event) }.getOrNull()
        } else null
        if (data.files.any { app.checkUriPermission(it, android.os.Process.myPid(),
                android.os.Process.myUid(), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED } && grant == null) {
            app.tip(if (activity == null) "请先打开随手传主界面，按主页键返回后再拖入" else "来源未授予读取权限，请改用分享")
            return false
        }
        Imports.receive(app, data, release = {
            if (Build.VERSION.SDK_INT >= 24) grant?.release()
        }) { count ->
            if (count > 0) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        return true
    }
}

object BubbleMotion {
    private fun icon(v: View) = (v as android.view.ViewGroup).getChildAt(0)
    private fun scale(v: View, size: Float) {
        icon(v).animate().scaleX(size).scaleY(size).setDuration(140).start()
    }

    fun highlight(v: View, inside: Boolean) {
        scale(v, if (inside) 1.48f else 1.2f)
        icon(v).rotation = if (inside) -12f else 0f
        if (inside) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun reveal(v: View) {
        v.animate().translationX(0f).alpha(1f).setDuration(150).start()
        highlight(v, false)
    }

    fun rest(v: View) {
        icon(v).rotation = 0f
        scale(v, 1f)
        v.animate().alpha(if (AppPrefs.edge(v.context)) .58f else 1f)
            .setDuration(240).start()
    }
}
