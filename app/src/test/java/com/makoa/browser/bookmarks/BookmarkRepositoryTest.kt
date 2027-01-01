package com.makoa.browser.bookmarks

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory DAO fake: repository logic without Room/Android. */
private class FakeBookmarkDao : BookmarkDao {
    val items = mutableListOf<Bookmark>()
    private var nextId = 1L
    override fun observeAll(): Flow<List<Bookmark>> =
        MutableStateFlow(items.toList())
    override suspend fun all(): List<Bookmark> = items.toList()
    override suspend fun insert(bookmark: Bookmark): Long {
        val saved = bookmark.copy(id = nextId++)
        items.add(0, saved)
        return saved.id
    }
    override suspend fun delete(id: Long) {
        items.removeAll { it.id == id }
    }
    override suspend fun countForUrl(url: String): Int =
        items.count { it.url == url }
}

class BookmarkRepositoryTest {

    @Test
    fun `only http and https urls are bookmarkable`() {
        assertTrue(BookmarkRepository.isBookmarkable("https://example.com/"))
        assertTrue(BookmarkRepository.isBookmarkable("http://example.onion/"))
        assertFalse(BookmarkRepository.isBookmarkable("about:blank"))
        assertFalse(BookmarkRepository.isBookmarkable(""))
        assertFalse(BookmarkRepository.isBookmarkable("javascript:alert(1)"))
    }

    @Test
    fun `add rejects blank and about urls`() = runBlocking {
        val repo = BookmarkRepository(FakeBookmarkDao())
        assertEquals(-1L, repo.add("x", "about:blank"))
        assertEquals(-1L, repo.add("x", "  "))
    }

    @Test
    fun `add falls back to host title and delete works`() = runBlocking {
        val dao = FakeBookmarkDao()
        val repo = BookmarkRepository(dao)
        val id = repo.add("", "https://example.com/path?q=1")
        assertTrue(id > 0)
        assertEquals("example.com", dao.items[0].title)
        assertTrue(repo.isBookmarked("https://example.com/path?q=1"))
        repo.delete(dao.items[0])
        assertFalse(repo.isBookmarked("https://example.com/path?q=1"))
    }
}
