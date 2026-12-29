package com.pocketdrop.app

import org.json.JSONObject

data class StashItem(
    val id: String,
    val kind: String,
    val displayName: String,
    val mimeType: String,
    val storedFileName: String? = null,
    val textContent: String? = null,
    val sizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false
) {
    val isText: Boolean get() = kind == KIND_TEXT
    val isImage: Boolean get() = !isText && mimeType.startsWith("image/", ignoreCase = true)
    val isVideo: Boolean get() = !isText && mimeType.startsWith("video/", ignoreCase = true)
    val isAudio: Boolean get() = !isText && mimeType.startsWith("audio/", ignoreCase = true)

    fun badgeColors(): Pair<Int, Int> {
        val ext = shortBadge().uppercase()
        return when {
            isText -> 0xFFECFDF5.toInt() to 0xFF047857.toInt()
            isVideo -> 0xFFFEF2F2.toInt() to 0xFFB91C1C.toInt()
            isAudio -> 0xFFF5F3FF.toInt() to 0xFF6D28D9.toInt()
            ext == "PDF" -> 0xFFFEF2F2.toInt() to 0xFFDC2626.toInt()
            ext in setOf("ZIP", "RAR", "7Z", "TAR", "GZ") -> 0xFFFFFBEB.toInt() to 0xFFB45309.toInt()
            ext in setOf("DOC", "DOCX", "PPT", "PPTX", "XLS", "XLSX") -> 0xFFEFF6FF.toInt() to 0xFF1D4ED8.toInt()
            ext == "APK" -> 0xFFECFDF5.toInt() to 0xFF059669.toInt()
            else -> 0xFFF1F5F9.toInt() to 0xFF334155.toInt()
        }
    }

    fun shortBadge(): String {
        if (isText) return "TXT"
        val dot = displayName.lastIndexOf('.')
        if (dot in 1 until displayName.length - 1) {
            return displayName.substring(dot + 1).uppercase().take(4)
        }
        return mimeType.substringAfter('/', "FILE").uppercase().take(4)
    }

    fun formattedSize(): String {
        if (isText) {
            val len = textContent?.length ?: 0
            return "$len 字"
        }
        val b = sizeBytes.toDouble()
        return when {
            sizeBytes < 1024L -> "$sizeBytes B"
            sizeBytes < 1024L * 1024L -> String.format(java.util.Locale.getDefault(), "%.1f KB", b / 1024.0)
            sizeBytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.getDefault(), "%.1f MB", b / (1024.0 * 1024.0))
            else -> String.format(java.util.Locale.getDefault(), "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("kind", kind)
        put("displayName", displayName)
        put("mimeType", mimeType)
        put("storedFileName", storedFileName ?: JSONObject.NULL)
        put("textContent", textContent ?: JSONObject.NULL)
        put("sizeBytes", sizeBytes)
        put("createdAt", createdAt)
    }

    companion object {
        const val KIND_FILE = "file"
        const val KIND_TEXT = "text"

        fun fromJson(obj: JSONObject): StashItem = StashItem(
            id = obj.getString("id"),
            kind = obj.optString("kind", KIND_FILE),
            displayName = obj.optString("displayName", "未命名文件"),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            storedFileName = if (obj.isNull("storedFileName")) null else obj.optString("storedFileName"),
            textContent = if (obj.isNull("textContent")) null else obj.optString("textContent"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            createdAt = obj.optLong("createdAt", 0L)
        )
    }
}
