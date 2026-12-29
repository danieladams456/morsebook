package com.github.danieladams456.morsebook.app.catalog

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CoverCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun putAndPeekUseSha256KeyCleanStrayTmpAndRefreshLastModified() {
        val dir = temp.newFolder("covers")
        val stray = dir.resolve("stray.1234.tmp").apply { writeText("partial") }
        val now = AtomicLong(1_000_000L)
        val payload = "webp-bytes".toByteArray()
        val url = "https://example.com/a/cover.jpg"
        val cache = CoverCache(directory = dir, clock = now::get)

        assertNull(cache.peek(url))
        assertNull(cache.put(url, byteArrayOf()))

        val written = assertNotNull(cache.put(url, payload))
        assertEquals(coverCacheKey(url), written.name)
        assertEquals(64, written.name.length)
        assertTrue(written.name.all { it in '0'..'9' || it in 'a'..'f' })
        assertContentEquals(payload, written.readBytes())
        assertFalse(stray.exists())
        assertEquals(1_000_000L, Files.getLastModifiedTime(written.toPath()).toMillis())

        // Empty put does not overwrite an existing valid cache file
        assertNull(cache.put(url, byteArrayOf()))
        assertContentEquals(payload, written.readBytes())

        now.set(2_000_000L)
        val peeked = assertNotNull(cache.peek(url))
        assertEquals(written, peeked)
        assertEquals(2_000_000L, Files.getLastModifiedTime(peeked.toPath()).toMillis())

        // 0-byte file on disk is deleted and treated as a miss
        written.writeBytes(byteArrayOf())
        assertNull(cache.peek(url))
        assertFalse(written.exists())
    }

    @Test fun lruEvictionHonorsByteCapAndTouchesLastModifiedOnHit() {
        val dir = temp.newFolder("covers")
        val now = AtomicLong(1_000_000L)
        val cache = CoverCache(directory = dir, maxBytes = 250L, clock = now::get)
        val urlA = "https://example.com/a"
        val urlB = "https://example.com/b"
        val urlC = "https://example.com/c"

        val fileA = assertNotNull(cache.put(urlA, ByteArray(100) { 'a'.code.toByte() }))
        now.addAndGet(1_000L)
        val fileB = assertNotNull(cache.put(urlB, ByteArray(100) { 'b'.code.toByte() }))
        assertTrue(fileA.exists() && fileB.exists())

        // Touch A so B becomes the least-recently-used entry.
        now.addAndGet(1_000L)
        assertNotNull(cache.peek(urlA))

        now.addAndGet(1_000L)
        val fileC = assertNotNull(cache.put(urlC, ByteArray(100) { 'c'.code.toByte() }))
        assertTrue(fileA.exists(), "Recently touched A should be retained")
        assertFalse(fileB.exists(), "Oldest untouched B should be evicted")
        assertTrue(fileC.exists(), "Newly written C should be retained")

        // Even if clock moves backward, the just-written entry is not evicted before existing entries.
        now.set(500_000L)
        val urlD = "https://example.com/d"
        val fileD = assertNotNull(cache.put(urlD, ByteArray(100) { 'd'.code.toByte() }))
        assertTrue(fileD.exists(), "Just-written entry should never be evicted while older entries can be removed")

        // An entry larger than maxBytes alone is evicted after clearing other entries.
        assertNull(cache.put("https://example.com/huge", ByteArray(300)))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun ttlExpiryDeletesExpiredEntriesOnPeekAndPut() {
        val dir = temp.newFolder("covers")
        val now = AtomicLong(10_000_000L)
        val ttl = 14L * 24 * 60 * 60 * 1000
        val cache = CoverCache(directory = dir, ttlMillis = ttl, clock = now::get)
        val urlA = "https://example.com/a"
        val urlB = "https://example.com/b"

        val fileA = assertNotNull(cache.put(urlA, "v1".toByteArray()))
        assertEquals("v1", fileA.readText())

        // Still fresh just before 14 days
        now.addAndGet(ttl - 1L)
        assertNotNull(cache.peek(urlA))

        // Expire A after another 14 days
        now.addAndGet(ttl)
        assertNull(cache.peek(urlA))
        assertFalse(fileA.exists())

        // Re-populating succeeds cleanly
        val refreshed = assertNotNull(cache.put(urlA, "v2".toByteArray()))
        assertEquals("v2", refreshed.readText())

        // Writing B also sweeps expired A
        now.addAndGet(ttl)
        assertNotNull(cache.put(urlB, "v3".toByteArray()))
        assertFalse(refreshed.exists())
    }

    @Test fun rejectsNonPositiveLimits() {
        val dir = temp.newFolder("covers")
        assertFailsWith<IllegalArgumentException> { CoverCache(dir, maxBytes = 0L) }
        assertFailsWith<IllegalArgumentException> { CoverCache(dir, maxBytes = -1L) }
        assertFailsWith<IllegalArgumentException> { CoverCache(dir, ttlMillis = 0L) }
        assertFailsWith<IllegalArgumentException> { CoverCache(dir, ttlMillis = -1L) }
    }
}
