package com.pocketdrop.app

object ShelfRules {
    fun matches(item: StashItem, term: String, category: Int): Boolean {
        val link = item.textContent?.let {
            it.startsWith("https://", true) || it.startsWith("http://", true)
        } == true
        val matches = when (category) {
            1 -> item.pinned
            2 -> item.isImage
            3 -> item.isVideo
            4 -> !item.isText && !item.isImage && !item.isVideo
            5 -> item.isText && !link
            6 -> link
            else -> true
        }
        return matches && (item.displayName.contains(term, true) || item.textContent?.contains(term, true) == true)
    }

    fun imageCandidate(text: String, explicit: Boolean): Boolean {
        if (!text.startsWith("https://", true) || text.any { it.isWhitespace() }) return false
        val extension = text.substringBefore("?").substringBefore("#").substringAfterLast(".").lowercase()
        return explicit || extension in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }
}
