package com.pocketdrop.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

object StashRepository {
    private const val STASH_DIR = "stash"
    private const val INDEX_FILE = "index.json"

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var loaded = false
    private val items = mutableListOf<StashItem>()

    private fun stashDir(context: Context): File =
        File(context.applicationContext.filesDir, STASH_DIR).apply {
            if (!exists()) mkdirs()
        }

    private fun indexFile(context: Context): File =
        File(stashDir(context), INDEX_FILE)

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        mainHandler.post {
            for (l in listeners) l()
        }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (loaded) return
        loaded = true
        val file = indexFile(context)
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val dir = stashDir(context)
            for (i in 0 until arr.length()) {
                val item = StashItem.fromJson(arr.getJSONObject(i))
                if (item.isText || (item.storedFileName != null && File(dir, item.storedFileName).exists())) {
                    items.add(item)
                }
            }
        } catch (_: Exception) {
            items.clear()
        }
    }

    private fun saveLocked(context: Context) {
        val dir = stashDir(context)
        val tmp = File(dir, "$INDEX_FILE.tmp")
        val target = File(dir, INDEX_FILE)
        val arr = JSONArray()
        for (item in items) arr.put(item.toJson())
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun list(context: Context): List<StashItem> = synchronized(lock) {
        ensureLoadedLocked(context)
        items.toList()
    }

    fun fileFor(context: Context, item: StashItem): File? {
        val name = item.storedFileName ?: return null
        val file = File(stashDir(context), name)
        return if (file.exists()) file else null
    }

    fun contentUriFor(context: Context, item: StashItem): Uri? {
        val file = fileFor(context, item) ?: return null
        val authority = "${context.applicationContext.packageName}.fileprovider"
        return FileProvider.getUriForFile(context.applicationContext, authority, file)
    }

    fun addFromUris(context: Context, uris: List<Uri>, fallbackMime: String? = null): Int {
        val app = context.applicationContext
        val dir = stashDir(app)
        val added = mutableListOf<StashItem>()

        for (uri in uris) {
            try {
                val resolvedMime = app.contentResolver.getType(uri)
                    ?.takeIf { it.isNotBlank() }
                    ?: fallbackMime?.takeIf { it.isNotBlank() && it != "*/*" }
                    ?: "application/octet-stream"

                var displayName = queryDisplayName(app, uri)
                if (displayName.isNullOrBlank()) {
                    val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolvedMime)
                    displayName = if (!ext.isNullOrBlank()) {
                        "file_${System.currentTimeMillis()}.$ext"
                    } else {
                        "file_${System.currentTimeMillis()}"
                    }
                }

                val safeName = displayName.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
                    .takeLast(80)
                    .ifBlank { "file" }
                val id = UUID.randomUUID().toString()
                val storedName = "${id}_$safeName"
                val dest = File(dir, storedName)

                var totalBytes = 0L
                val input = app.contentResolver.openInputStream(uri) ?: continue
                input.use { src ->
                    FileOutputStream(dest).use { dst ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = src.read(buf)
                            if (read <= 0) break
                            dst.write(buf, 0, read)
                            totalBytes += read
                        }
                    }
                }

                if (totalBytes == 0L) {
                    dest.delete()
                    continue
                }

                added.add(
                    StashItem(
                        id = id,
                        kind = StashItem.KIND_FILE,
                        displayName = displayName,
                        mimeType = resolvedMime,
                        storedFileName = storedName,
                        sizeBytes = totalBytes
                    )
                )
            } catch (_: Exception) {
                // Skip unreadable URI and continue processing remaining items.
            }
        }

        if (added.isNotEmpty()) {
            synchronized(lock) {
                ensureLoadedLocked(app)
                items.addAll(0, added.reversed())
                saveLocked(app)
            }
            notifyListeners()
        }
        return added.size
    }

    fun looksLikeImageUrl(raw: String): Boolean {
        val text = raw.trim()
        if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) {
            return false
        }
        if (text.contains('\n') || text.contains(' ')) return false
        val path = text.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") ||
            path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".bmp")
    }

    fun addFromImageUrl(context: Context, rawUrl: String): Boolean {
        val app = context.applicationContext
        val dir = stashDir(app)
        val maxBytes = 25L * 1024L * 1024L
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(rawUrl.trim())
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "PocketDrop/1.3")
            }
            if (conn.responseCode !in 200..299) return false
            val rawType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (!rawType.startsWith("image/")) return false

            val urlName = rawUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(rawType) ?: "jpg"
            val displayName = if (urlName.contains('.') && urlName.length <= 80) {
                urlName
            } else {
                "img_${System.currentTimeMillis()}.$ext"
            }
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
                .takeLast(80)
                .ifBlank { "img.$ext" }
            val id = UUID.randomUUID().toString()
            val storedName = "${id}_$safeName"
            val dest = File(dir, storedName)

            var totalBytes = 0L
            conn.inputStream.use { src ->
                FileOutputStream(dest).use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = src.read(buf)
                        if (read <= 0) break
                        totalBytes += read
                        if (totalBytes > maxBytes) {
                            dest.delete()
                            return false
                        }
                        dst.write(buf, 0, read)
                    }
                }
            }
            if (totalBytes == 0L) {
                dest.delete()
                return false
            }

            val item = StashItem(
                id = id,
                kind = StashItem.KIND_FILE,
                displayName = displayName,
                mimeType = rawType,
                storedFileName = storedName,
                sizeBytes = totalBytes
            )
            synchronized(lock) {
                ensureLoadedLocked(app)
                items.add(0, item)
                saveLocked(app)
            }
            notifyListeners()
            true
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    fun addText(context: Context, text: String): Boolean {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return false
        val title = cleaned.lineSequence().firstOrNull()?.take(36) ?: "文本片段"
        val item = StashItem(
            id = UUID.randomUUID().toString(),
            kind = StashItem.KIND_TEXT,
            displayName = title,
            mimeType = "text/plain",
            textContent = cleaned,
            sizeBytes = cleaned.toByteArray(Charsets.UTF_8).size.toLong()
        )
        synchronized(lock) {
            ensureLoadedLocked(context)
            items.add(0, item)
            saveLocked(context)
        }
        notifyListeners()
        return true
    }

    fun remove(context: Context, id: String) {
        val app = context.applicationContext
        val dir = stashDir(app)
        var removed = false
        synchronized(lock) {
            ensureLoadedLocked(app)
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val target = items.removeAt(idx)
                target.storedFileName?.let { File(dir, it).delete() }
                saveLocked(app)
                removed = true
            }
        }
        if (removed) notifyListeners()
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        val dir = stashDir(app)
        synchronized(lock) {
            ensureLoadedLocked(app)
            for (item in items) {
                item.storedFileName?.let { File(dir, it).delete() }
            }
            items.clear()
            saveLocked(app)
        }
        notifyListeners()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
