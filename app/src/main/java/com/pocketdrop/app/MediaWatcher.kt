package com.pocketdrop.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Lightweight optional watcher that captures newly saved images/screenshots
 * while OverlayService is running and the user enabled the toggle.
 */
class MediaWatcher(
    private val context: Context,
    private val onCaptured: (Int) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var registered = false
    private var startSec = 0L
    private var lastId = -1L

    private val checkRunnable = Runnable {
        io.execute { queryNewImages() }
    }

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            mainHandler.removeCallbacks(checkRunnable)
            mainHandler.postDelayed(checkRunnable, 800L)
        }
    }

    fun start() {
        if (registered || !hasReadMediaPermission(context)) return
        startSec = System.currentTimeMillis() / 1000L
        lastId = queryLatestId()
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                observer
            )
            registered = true
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(checkRunnable)
        if (registered) {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
            registered = false
        }
    }

    fun release() {
        stop()
        io.shutdownNow()
    }

    private fun queryLatestId(): Long {
        return try {
            val proj = arrayOf(MediaStore.Images.Media._ID)
            val sort = "${MediaStore.Images.Media._ID} DESC"
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                null,
                null,
                sort
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun queryNewImages() {
        try {
            val proj = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.MIME_TYPE
            )
            val sel = "${MediaStore.Images.Media._ID} > ? AND ${MediaStore.Images.Media.DATE_ADDED} >= ?"
            val args = arrayOf(lastId.toString(), (startSec - 2).toString())
            val sort = "${MediaStore.Images.Media._ID} ASC"
            val uris = mutableListOf<Uri>()
            var maxSeen = lastId

            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                sel,
                args,
                sort
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    if (id > maxSeen) maxSeen = id
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    uris.add(contentUri)
                }
            }

            if (maxSeen > lastId) lastId = maxSeen
            if (uris.isNotEmpty()) {
                val added = StashRepository.addFromUris(context, uris, "image/*")
                if (added > 0) {
                    mainHandler.post { onCaptured(added) }
                }
            }
        } catch (_: Exception) {
            // Ignore transient MediaStore errors on older ROMs.
        }
    }

    companion object {
        fun requiredPermission(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

        fun hasReadMediaPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, requiredPermission()) ==
                PackageManager.PERMISSION_GRANTED
    }
}
