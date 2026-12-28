package com.pocketdrop.app

import org.junit.Assert.*
import org.junit.Test

class ShelfRulesTest {
    private val photo = StashItem("1", "file", "Test.JPG", "image/jpeg")
    private val note = StashItem("2", "text", "草稿", "text/plain", textContent = "正文 Hello")
    private val link = note.copy(textContent = "https://example.org")
    @Test fun searchesFullText() = assertTrue(ShelfRules.matches(note, "hello", 5))
    @Test fun searchesFilename() = assertTrue(ShelfRules.matches(photo, "test", 2))
    @Test fun hidesUnpinned() = assertFalse(ShelfRules.matches(photo, "", 1))
    @Test fun findsPinned() = assertTrue(ShelfRules.matches(photo.copy(pinned = true), "", 1))
    @Test fun excludesLinksFromNotes() = assertFalse(ShelfRules.matches(link, "", 5))
    @Test fun findsLinks() = assertTrue(ShelfRules.matches(link, "", 6))
    @Test fun excludesPhotoFromFiles() = assertFalse(ShelfRules.matches(photo, "", 4))
    @Test fun handlesQuery() = assertTrue(ShelfRules.imageCandidate("https://example.org/A.JPG?v=2", false))
    @Test fun leavesNormalLinksAlone() = assertFalse(ShelfRules.imageCandidate("https://example.org/token", false))
    @Test fun explicitFetch() = assertTrue(ShelfRules.imageCandidate("https://example.org/token", true))
    @Test fun blocksLocalFiles() = assertFalse(ShelfRules.imageCandidate("file:///data/example.jpg", true))
    @Test fun rejectsSentences() = assertFalse(ShelfRules.imageCandidate("https://example.org 带文字", true))
}
