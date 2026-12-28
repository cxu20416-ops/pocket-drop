package com.pocketdrop.app

import android.content.*
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

fun Context.tip(message: String) {
    val app = applicationContext
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }
}

data class Incoming(val files: List<Uri> = emptyList(), val texts: List<String> = emptyList(), val mime: String? = null, val fetch: Boolean = false) {
    val empty get() = files.isEmpty() && texts.isEmpty()

    companion object {
        fun fromClip(clip: ClipData?): Incoming {
            if (clip == null) return Incoming()
            val files = linkedSetOf<Uri>()
            val texts = linkedSetOf<String>()
            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i)
                val u = item.uri
                when (u?.scheme) {
                    "content" -> files += u
                    "http", "https" -> texts += u.toString()
                    else -> item.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { texts += it }
                }
            }
            return Incoming(files.toList(), texts.toList(), clip.description.filterMimeTypes("*/*")?.firstOrNull())
        }

        fun fromShare(intent: Intent): Incoming {
            val clip = fromClip(intent.clipData)
            val files = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            val text = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
                intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.map { it.toString() }
            else null
            return Incoming((clip.files + files).filter { it.scheme == "content" }.distinct(),
                (clip.texts + (text ?: listOfNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())))
                    .filter { it.isNotBlank() }.distinct(), intent.type)
        }
    }
}

object Imports {
    private const val IMAGE_LIMIT = 25L * 1024 * 1024

    fun receive(c: Context, data: Incoming, release: () -> Unit = {}, silent: Boolean = false,
                complete: (Int) -> Unit = {}) {
        var count = 0
        var duplicates = 0
        val app = c.applicationContext
        StashRepository.execute(app, done = { ok ->
            runCatching { release() }
            val failed = data.files.size + data.texts.size - count
            if (ok && !silent) app.tip(when {
                count == 0 -> "未能读取内容，请尝试系统分享"
                failed > 0 -> "已接收 $count 项，另有 $failed 项读取失败"
                duplicates > 0 -> "已接收 $count 项，合并重复 $duplicates 项"
                else -> "已放入随手传 · $count 项"
            })
            complete(count)
        }) {
            data.files.forEach { uri ->
                try {
                    if (uri.scheme != "content") return@forEach
                    val cr = app.contentResolver
                    val mime = cr.getType(uri) ?: data.mime ?: "application/octet-stream"
                    val name = runCatching {
                        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull()
                    val stream = cr.openInputStream(uri) ?: return@forEach
                    if (!save(app, stream, name, mime, Long.MAX_VALUE)) duplicates++
                    count++
                } catch (e: Exception) {
                    android.util.Log.w("PocketDrop", "Cannot read shared item: " + e.javaClass.simpleName)
                }
            }
            for (raw in data.texts) {
                val text = raw.trim()
                if (text.isEmpty()) continue
                val downloaded = if (!silent && ShelfRules.imageCandidate(text, data.fetch))
                    image(app, text) else null
                val added = downloaded ?: StashRepository.insert(StashItem(UUID.randomUUID().toString(),
                    StashItem.KIND_TEXT, text.lineSequence().first().take(36), "text/plain",
                    textContent = text, sizeBytes = text.toByteArray().size.toLong()))
                if (!added) duplicates++
                count++
            }
        }
    }

    private fun image(c: Context, text: String): Boolean? {
        val conn = runCatching { URL(text).openConnection() as HttpURLConnection }.getOrNull() ?: return null
        return try {
            conn.connectTimeout = 4000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = false
            if (conn.responseCode !in 200..299 || conn.contentLength > IMAGE_LIMIT) return null
            val type = conn.contentType?.substringBefore(';')?.lowercase() ?: return null
            if (!type.startsWith("image/")) return null
            save(c, conn.inputStream, null, type, IMAGE_LIMIT)
        } catch (_: IOException) {
            null
        } finally { conn.disconnect() }
    }

    /** Keep partial writes out of the index and remove them on every failure path. */
    private fun save(c: Context, input: InputStream, name: String?, mime: String, limit: Long): Boolean = input.use { src ->
        val id = UUID.randomUUID().toString()
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
        val title = name?.takeIf { it.isNotBlank() } ?: "file.$ext"
        val safe = title.replace(Regex("[^A-Za-z0-9._一-龥-]"), "_").takeLast(68)
        val file = File(StashRepository.dir(c), id + "_" + safe)
        val tmp = File(file.parentFile, "$id.partial")
        var saved = false
        try {
            val md = MessageDigest.getInstance("SHA-256")
            tmp.outputStream().buffered().use { out ->
                val buf = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("Size limit")
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
                if (total == 0L) throw IOException("Empty stream")
            }
            if (!tmp.renameTo(file)) throw IOException("Rename failed")
            saved = StashRepository.insert(StashItem(id, StashItem.KIND_FILE, title, mime, file.name,
                sizeBytes = file.length()), StashRepository.hex(md.digest()))
            saved
        } finally {
            tmp.delete()
            if (!saved) file.delete()
        }
    }
}
