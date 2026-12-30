package com.github.danieladams456.morsebook.app.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.github.danieladams456.morsebook.app.catalog.COVER_IMAGE_FILENAME
import com.github.danieladams456.morsebook.app.catalog.CoverCache
import com.github.danieladams456.morsebook.app.catalog.CoverLoader
import com.github.danieladams456.morsebook.app.catalog.CoverRepository
import com.github.danieladams456.morsebook.app.catalog.LibraryCoordinator
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.app.catalog.coverUrlFor
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import morsebook.v1.Book as Metadata
import morsebook.v1.CoverArt
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverBitmapCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private fun encodeCover(
        w: Int,
        h: Int,
        color: Int,
        accent: Int? = null,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { drawColor(color) }
        if (accent != null) canvas.drawRect(w * 0.15f, h * 0.15f, w * 0.85f, h * 0.85f, Paint().apply { this.color = accent })
        return try {
            ByteArrayOutputStream().also { assertTrue(bmp.compress(format, 90, it)) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private fun padPng(png: ByteArray, targetSize: Int): ByteArray {
        val dataLen = targetSize - png.size - 12
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val payload = ByteArray(dataLen) { 'p'.code.toByte() }
        val crc = CRC32().apply { update(type); update(payload) }.value.toInt()
        return ByteArrayOutputStream(targetSize).apply {
            write(png, 0, png.size - 12)
            write(ByteBuffer.allocate(4).putInt(dataLen).array())
            write(type)
            write(payload)
            write(ByteBuffer.allocate(4).putInt(crc).array())
            write(png, png.size - 12, 12)
        }.toByteArray()
    }

    private fun pngWithDimensions(w: Int, h: Int): ByteArray = encodeCover(1, 1, AndroidColor.DKGRAY).also { png ->
        ByteBuffer.wrap(png, 16, 8).putInt(w).putInt(h)
        val crc = CRC32().apply { update(png, 12, 17) }.value.toInt()
        ByteBuffer.wrap(png, 29, 4).putInt(crc)
    }

    private fun meta(id: String = "pg-1342", ext: String = "1342", thumb: ByteArray? = null): Metadata =
        Metadata.newBuilder().setId(id).setTitle(id)
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId(ext))
            .apply { if (thumb != null) setCoverArt(CoverArt.newBuilder().setThumbnailWebp(ByteString.copyFrom(thumb))) }
            .build()

    private fun centerPixel(bmp: Bitmap) = bmp.getPixel(bmp.width / 2, bmp.height / 2)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun decodesAndResolvesStrictlyOnInjectedDispatcher() = runTest {
        val delegate = StandardTestDispatcher(testScheduler)
        val onIo = ThreadLocal.withInitial { false }
        val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = delegate.dispatch(context) {
                onIo.set(true); try { block.run() } finally { onIo.set(false) }
            }
        }
        val file = temp.newFile("c.webp").apply { writeBytes(encodeCover(300, 450, AndroidColor.BLUE, format = Bitmap.CompressFormat.WEBP_LOSSY)) }
        val resolvedOnIo = AtomicBoolean()
        val decodedOnIo = AtomicBoolean()
        val cache = CoverBitmapCache(ioDispatcher = io, decodeFile = { f, w, h -> decodedOnIo.set(onIo.get() == true); decodeCoverFile(f, w, h) })

        val job = async { cache.loadCoverBitmap(meta(), targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = { _, _ -> resolvedOnIo.set(onIo.get() == true); file }) }
        assertFalse(resolvedOnIo.get() || decodedOnIo.get())
        advanceUntilIdle()
        val bmp = assertNotNull(job.await())
        assertTrue(resolvedOnIo.get() && decodedOnIo.get())
        assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun downsamples600x900ForThumbnailVsHeroWithoutKeyCollision() = runTest {
        val cache = CoverBitmapCache(ioDispatcher = StandardTestDispatcher(testScheduler))
        val file = temp.newFile("full.webp").apply { writeBytes(encodeCover(600, 900, AndroidColor.BLUE, format = Bitmap.CompressFormat.WEBP_LOSSY)) }

        val thumb = assertNotNull(cache.loadFile(file, 96, 144))
        val hero = assertNotNull(cache.loadFile(file, 480, 720))
        assertEquals(150 to 225, thumb.width to thumb.height)
        assertEquals(600 to 900, hero.width to hero.height)
        assertTrue(thumb.allocationByteCount < hero.allocationByteCount)
        assertEquals(2, cache.entryCount)
        assertSame(thumb, cache.peekFile(file, 96, 144))
        assertSame(hero, cache.peekFile(file, 480, 720))
    }

    @Suppress("DEPRECATION")
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lruEvictsLeastRecentlyUsedWithoutRecyclingAndHandlesTrimAndOversized() = runTest {
        val decodes = AtomicInteger()
        // 64x96 ARGB_8888 = 24,576 B; 52,000 B holds 2 entries.
        val cache = CoverBitmapCache(maxBytes = 52_000, ioDispatcher = StandardTestDispatcher(testScheduler), decodeBytes = { b, w, h -> decodes.incrementAndGet(); decodeCoverBytes(b, w, h) })
        val a = ByteString.copyFrom(encodeCover(64, 96, AndroidColor.RED))
        val b = ByteString.copyFrom(encodeCover(64, 96, AndroidColor.GREEN))
        val c = ByteString.copyFrom(encodeCover(64, 96, AndroidColor.BLUE))

        val bmpA = assertNotNull(cache.loadBytes(a, 64, 96))
        assertSame(bmpA, cache.loadBytes(a, 64, 96))
        assertEquals(1, decodes.get())

        val bmpB = assertNotNull(cache.loadBytes(b, 64, 96))
        assertSame(bmpA, cache.peekBytes(a, 64, 96)) // touch A -> B is LRU
        val bmpC = assertNotNull(cache.loadBytes(c, 64, 96))
        assertNull(cache.peekBytes(b, 64, 96))
        assertSame(bmpA, cache.peekBytes(a, 64, 96))
        assertSame(bmpC, cache.peekBytes(c, 64, 96))
        assertFalse(bmpB.isRecycled)

        // Trim levels + oversized entry preservation
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(1, cache.entryCount)
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(0, cache.entryCount)

        val kept = assertNotNull(cache.loadBytes(a, 64, 96))
        val giant = ByteString.copyFrom(encodeCover(200, 300, AndroidColor.YELLOW))
        assertNotNull(cache.loadBytes(giant, 200, 300))
        assertSame(kept, cache.peekBytes(a, 64, 96))
        assertNull(cache.peekBytes(giant, 200, 300))
        assertFalse(bmpA.isRecycled || bmpC.isRecycled)

        // Default budget clamping + MorseApplication memory hooks
        assertEquals(4 * 1024 * 1024, defaultCoverBitmapCacheBytes(16L * 1024 * 1024))
        assertEquals(16 * 1024 * 1024, defaultCoverBitmapCacheBytes(128L * 1024 * 1024))
        assertEquals(24 * 1024 * 1024, defaultCoverBitmapCacheBytes(512L * 1024 * 1024))

        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val key = CoverBitmapKey(CoverSourceKey.BytesSource(a), 64, 96)
        app.coverBitmaps.put(key, bmpA)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0, app.coverBitmaps.entryCount)
        app.coverBitmaps.put(key, bmpA)
        app.onLowMemory()
        assertEquals(0, app.coverBitmaps.entryCount)
        assertFalse(bmpA.isRecycled)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun repeatLayer1LoadsWithAdvancingClockReuseBitmapsWhileDetectingSameLengthAndLengthChangeReplacements() = runTest {
        val clock = { 1_700_000_000_000L + testScheduler.currentTime }
        val io = StandardTestDispatcher(testScheduler)
        val decodes = AtomicInteger()
        val cache = CoverBitmapCache(ioDispatcher = io, decodeFile = { f, w, h -> decodes.incrementAndGet(); decodeCoverFile(f, w, h) })

        val book = meta()
        val url = assertNotNull(coverUrlFor(book))
        val rawRed = encodeCover(300, 450, AndroidColor.rgb(200, 30, 30))
        val rawGreen = encodeCover(300, 450, AndroidColor.rgb(30, 180, 50))
        val paddedSize = maxOf(rawRed.size, rawGreen.size) + 16
        val red = padPng(rawRed, paddedSize)
        val green = padPng(rawGreen, paddedSize)
        assertEquals(red.size, green.size)

        val diskCache = CoverCache(temp.newFolder("layer1"), clock = clock)
        val diskFile = assertNotNull(diskCache.put(url, red))
        val repo = CoverRepository(CoverLoader(diskCache, null, clock = clock, ioDispatcher = io), LibraryCoordinator(LocalLibrary(temp.newFolder("books")), ioDispatcher = io), ioDispatcher = io)
        val resolver = CoverFileResolver(repo::resolveCoverFile)

        val thumb1 = assertNotNull(cache.loadCoverBitmap(book, targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = resolver))
        val hero1 = assertNotNull(cache.loadCoverBitmap(book, targetWidthPx = 480, targetHeightPx = 720, resolveCachedFile = resolver))
        assertEquals(2, decodes.get())

        // Advancing clock causes CoverCache.peek() to bump mtime; unchanged content must reuse BOTH sizes.
        val mtimeBefore = Files.getLastModifiedTime(diskFile.toPath()).toMillis()
        advanceTimeBy(60_000L)
        assertSame(thumb1, cache.peekBook(book, targetWidthPx = 96, targetHeightPx = 144))
        assertSame(thumb1, cache.loadCoverBitmap(book, targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = resolver))
        assertTrue(Files.getLastModifiedTime(diskFile.toPath()).toMillis() > mtimeBefore)
        assertEquals(2, decodes.get())
        assertEquals(2, cache.entryCount)
        assertSame(hero1, cache.peekFile(diskFile, 480, 720))

        advanceTimeBy(60_000L)
        assertSame(hero1, cache.loadCoverBitmap(book, targetWidthPx = 480, targetHeightPx = 720, resolveCachedFile = resolver))
        assertEquals(2, decodes.get())

        // Genuine same-length content replacement invalidates all sizes and re-decodes without recycling.
        advanceTimeBy(60_000L)
        assertNotNull(diskCache.put(url, green))
        val thumb2 = assertNotNull(cache.loadCoverBitmap(book, targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = resolver))
        assertEquals(3, decodes.get())
        assertTrue(AndroidColor.green(centerPixel(thumb2)) > 150)
        assertNull(cache.peekFile(diskFile, 480, 720))

        // Different-length overwrite with identical mtime + deletion also invalidate cleanly.
        val mtime = diskFile.lastModified()
        val blue = encodeCover(96, 144, AndroidColor.rgb(10, 20, 40), accent = AndroidColor.rgb(30, 80, 220))
        assertNotEquals(green.size, blue.size)
        diskFile.writeBytes(blue)
        diskFile.setLastModified(mtime)
        val thumb3 = assertNotNull(cache.loadFile(diskFile, 96, 144))
        assertTrue(AndroidColor.blue(centerPixel(thumb3)) > 150)

        assertTrue(diskFile.delete())
        assertNull(cache.loadFile(diskFile, 96, 144))
        assertNull(cache.peekFile(diskFile, 96, 144))
        assertFalse(thumb1.isRecycled || hero1.isRecycled || thumb2.isRecycled || thumb3.isRecycled)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun coalescesOverlappingFileAndByteDecodesAcrossTwoWorkerThreadsWithCancellationSafety() {
        val executor = Executors.newFixedThreadPool(2)
        val workers = executor.asCoroutineDispatcher()
        try {
            runBlocking {
                // 1. Overlapping loadFile requests on two real worker threads decode once.
                val fileDecodes = AtomicInteger()
                val fileDecodeEntered = CountDownLatch(1)
                val releaseFileDecode = CountDownLatch(1)
                val file = temp.newFile("shared.png").apply { writeBytes(encodeCover(96, 144, AndroidColor.RED)) }

                val bytesDecodes = AtomicInteger()
                val bytesDecodeEntered = CountDownLatch(1)
                val releaseBytesDecode = CountDownLatch(1)
                val sharedBytes = ByteString.copyFrom(encodeCover(48, 72, AndroidColor.BLUE))

                val cache = CoverBitmapCache(
                    ioDispatcher = workers,
                    decodeFile = { f, w, h ->
                        fileDecodes.incrementAndGet()
                        fileDecodeEntered.countDown()
                        assertTrue(releaseFileDecode.await(5, TimeUnit.SECONDS))
                        decodeCoverFile(f, w, h)
                    },
                    decodeBytes = { b, w, h ->
                        bytesDecodes.incrementAndGet()
                        bytesDecodeEntered.countDown()
                        assertTrue(releaseBytesDecode.await(5, TimeUnit.SECONDS))
                        decodeCoverBytes(b, w, h)
                    },
                )

                val f1 = async(start = CoroutineStart.UNDISPATCHED) { cache.loadFile(file, 96, 144) }
                assertTrue(fileDecodeEntered.await(5, TimeUnit.SECONDS))
                val fCancelled = async(start = CoroutineStart.UNDISPATCHED) { cache.loadFile(file, 96, 144) }
                val f2 = async(start = CoroutineStart.UNDISPATCHED) { cache.loadFile(file, 96, 144) }
                // Thread 1 is blocked in decodeFile, so draining thread 2 proves fCancelled and f2 both passed
                // the fast-path cache check and are suspended waiting on the per-key gate.
                executor.submit {}.get(5, TimeUnit.SECONDS)
                fCancelled.cancelAndJoin()
                releaseFileDecode.countDown()
                val bmpF1 = assertNotNull(f1.await())
                val bmpF2 = assertNotNull(f2.await())
                assertSame(bmpF1, bmpF2)
                assertEquals(1, fileDecodes.get())

                // 2. Overlapping loadBytes requests on two real worker threads decode once.
                val b1 = async(start = CoroutineStart.UNDISPATCHED) { cache.loadBytes(sharedBytes, 48, 72) }
                assertTrue(bytesDecodeEntered.await(5, TimeUnit.SECONDS))
                val bCancelled = async(start = CoroutineStart.UNDISPATCHED) { cache.loadBytes(sharedBytes, 48, 72) }
                val b2 = async(start = CoroutineStart.UNDISPATCHED) { cache.loadBytes(sharedBytes, 48, 72) }
                executor.submit {}.get(5, TimeUnit.SECONDS)
                bCancelled.cancelAndJoin()
                releaseBytesDecode.countDown()
                val bmpB1 = assertNotNull(b1.await())
                val bmpB2 = assertNotNull(b2.await())
                assertSame(bmpB1, bmpB2)
                assertEquals(1, bytesDecodes.get())
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rejectsInvalidFilesUnsupportedMimesAndBombsWithoutThrowing() = runTest {
        val cache = CoverBitmapCache(ioDispatcher = StandardTestDispatcher(testScheduler))
        val gif = byteArrayOf(71, 73, 70, 56, 57, 97, 1, 0, 1, 0, -128, 0, 0, 0, 0, 0, -1, -1, -1, 44, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 68, 1, 0, 59)
        val badPayloads = listOf(
            "empty" to byteArrayOf(),
            "text" to "<html>nope</html>".toByteArray(),
            "trunc.jpg" to byteArrayOf(-1, -40, 0, 1),
            "gif" to gif,
            "bomb-pixels.png" to pngWithDimensions(8_000, 12_000),
            "bomb-dim.png" to pngWithDimensions(12_000, 18_000),
        )
        assertNull(cache.loadFile(File(temp.root, "missing.img"), 96, 144))
        assertNull(cache.loadFile(temp.newFolder("dir"), 96, 144))
        for ((name, data) in badPayloads) {
            val f = temp.newFile(name).apply { writeBytes(data) }
            assertNull(cache.loadFile(f, 96, 144), name)
            assertNull(cache.loadBytes(ByteString.copyFrom(data), 96, 144), name)
        }
        assertEquals(0, cache.entryCount)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun priorityFallthroughCancellationPropagationAndPaletteInterop() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val cache = CoverBitmapCache(ioDispatcher = io)
        val thumb = encodeCover(48, 72, AndroidColor.rgb(30, 60, 210), format = Bitmap.CompressFormat.WEBP_LOSSY)
        val layer1 = encodeCover(300, 450, AndroidColor.rgb(245, 240, 225), accent = AndroidColor.rgb(30, 170, 60), format = Bitmap.CompressFormat.WEBP_LOSSY)
        val installed = encodeCover(300, 450, AndroidColor.rgb(245, 240, 225), accent = AndroidColor.rgb(180, 30, 40), format = Bitmap.CompressFormat.WEBP_LOSSY)

        val bookMeta = meta(thumb = thumb)
        val url = assertNotNull(coverUrlFor(bookMeta))
        val diskCache = CoverCache(temp.newFolder("l1"))
        assertNotNull(diskCache.put(url, layer1))
        val repo = CoverRepository(CoverLoader(diskCache, null, ioDispatcher = io), LibraryCoordinator(LocalLibrary(temp.newFolder("books")), ioDispatcher = io), ioDispatcher = io)
        val resolver = CoverFileResolver(repo::resolveCoverFile)
        val coverImg = temp.newFolder("book").resolve(COVER_IMAGE_FILENAME).apply { writeBytes(installed) }
        val domainBook = Book(bookMeta, coverFile = coverImg)

        // 1. Installed wins + feeds straight into AndroidX Palette extractCoverTint
        val fromInstalled = assertNotNull(cache.loadCoverBitmap(bookMeta, domainBook, coverImg, 160, 240, resolver))
        assertTrue(AndroidColor.red(centerPixel(fromInstalled)) > 150)
        val tint = extractCoverTint(fromInstalled, dispatcher = io)
        assertNotEquals(DefaultCoverTint, tint)
        assertTrue(tint.red > tint.blue)
        assertTrue(ColorUtils.calculateContrast(MorsebookPalette.MutedText.toArgb(), tint.toArgb()) >= 4.5)

        // 2. Corrupt installed -> falls through to Layer 1; cancellation propagates without clearing hint
        coverImg.writeText("bad"); coverImg.setLastModified(coverImg.lastModified() + 5_000L)
        val fromLayer1 = assertNotNull(cache.loadCoverBitmap(bookMeta, domainBook, coverImg, 96, 144, resolver))
        assertTrue(AndroidColor.green(centerPixel(fromLayer1)) > 140)
        assertFailsWith<CancellationException> {
            cache.loadCoverBitmap(bookMeta, targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = { _, _ -> throw CancellationException("cancelled") })
        }
        assertSame(fromLayer1, cache.peekBook(bookMeta, targetWidthPx = 96, targetHeightPx = 144))

        // 3. Corrupt Layer 1 -> thumbnail; corrupt thumbnail -> null
        val l1File = assertNotNull(diskCache.peek(url))
        l1File.writeText("bad"); l1File.setLastModified(l1File.lastModified() + 5_000L)
        val fromThumb = assertNotNull(cache.loadCoverBitmap(bookMeta, domainBook, coverImg, 96, 144, resolver))
        assertTrue(AndroidColor.blue(centerPixel(fromThumb)) > 150)
        assertNull(cache.loadCoverBitmap(meta(thumb = "bad".toByteArray()), coverFile = coverImg, targetWidthPx = 96, targetHeightPx = 144, resolveCachedFile = resolver))
    }
}
