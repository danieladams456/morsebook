package com.github.danieladams456.morsebook.app.catalog

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val DEFAULT_COVER_CACHE_MAX_BYTES = 20L * 1024 * 1024
internal const val DEFAULT_COVER_CACHE_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000
internal const val DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS = 15_000L
internal const val DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES = 500
internal const val DEFAULT_MAX_CONCURRENT_COVER_FETCHES = 3

private const val HEX_DIGITS = "0123456789abcdef"

internal fun coverCacheKey(url: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0f])
        }
    }
}

internal fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

internal sealed interface CoverCacheResult {
    data class Ready(val file: File) : CoverCacheResult
    data object Unavailable : CoverCacheResult
    data object Failed : CoverCacheResult
    data object Disabled : CoverCacheResult
}

internal class CoverCache(
    private val directory: File,
    private val fetcher: CoverFetcher?,
    private val maxBytes: Long = DEFAULT_COVER_CACHE_MAX_BYTES,
    private val ttlMillis: Long = DEFAULT_COVER_CACHE_TTL_MILLIS,
    private val failureCooldownMillis: Long = DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS,
    private val maxUnavailableEntries: Int = DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES,
    private val maxConcurrentFetches: Int = DEFAULT_MAX_CONCURRENT_COVER_FETCHES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val transcode: (ByteArray) -> ByteArray? = ::transcodeCoverImage,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    init {
        require(maxConcurrentFetches > 0) { "maxConcurrentFetches must be positive" }
    }

    val isFetchingEnabled: Boolean get() = fetcher != null

    private val fetchPermits = Semaphore(maxConcurrentFetches)

    private class InFlight(
        val job: Job,
        val result: CompletableDeferred<CoverCacheResult>,
        var waiters: Int,
    )

    private val diskLock = Any()
    private val stateLock = Any()
    private val inFlight = mutableMapOf<String, InFlight>()
    private val unavailableUrls = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>): Boolean =
            size > maxUnavailableEntries
    }
    private val failedCooldowns = object : LinkedHashMap<String, Long>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean =
            size > maxUnavailableEntries
    }

    fun peek(url: String): File? = synchronized(diskLock) {
        if (!directory.isDirectory) return null
        val file = directory.resolve(coverCacheKey(url))
        if (!file.isFile) return null
        if (file.length() <= 0L) {
            file.delete()
            return null
        }
        val now = clock()
        val modified = fileLastModifiedMillis(file)
        if (now - modified >= ttlMillis) {
            file.delete()
            return null
        }
        touchFile(file, now)
        file
    }

    suspend fun get(url: String): CoverCacheResult {
        // Join an existing in-flight fetch synchronously before suspending so callers handing off
        // across UI transitions increment the waiter count before the previous waiter cancels.
        val joined = synchronized(stateLock) {
            inFlight[url]?.also { it.waiters++ }
        }
        if (joined != null) {
            return awaitInFlight(url, joined)
        }

        withContext(Dispatchers.IO) { peek(url) }?.let { return CoverCacheResult.Ready(it) }
        val activeFetcher = fetcher ?: return CoverCacheResult.Disabled

        val entry: InFlight = synchronized(stateLock) {
            inFlight[url]?.let { existing ->
                existing.waiters++
                return@synchronized existing
            }
            if (unavailableUrls[url] != null) {
                return CoverCacheResult.Unavailable
            }
            val now = clock()
            val retryAfter = failedCooldowns[url]
            if (retryAfter != null) {
                if (now < retryAfter) {
                    return CoverCacheResult.Failed
                }
                failedCooldowns.remove(url)
            }
            val deferred = CompletableDeferred<CoverCacheResult>()
            lateinit var created: InFlight
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val outcome = try {
                    fetchAndStore(url, activeFetcher)
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    CoverCacheResult.Failed
                } catch (_: Exception) {
                    CoverCacheResult.Failed
                } catch (error: Throwable) {
                    synchronized(stateLock) {
                        if (inFlight[url] === created) {
                            inFlight.remove(url)
                        }
                        if (!deferred.isCompleted) {
                            deferred.completeExceptionally(error)
                        }
                    }
                    return@launch
                }
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Cover download cancelled")
                }
                synchronized(stateLock) {
                    if (inFlight[url] === created) {
                        inFlight.remove(url)
                    }
                    when (outcome) {
                        CoverCacheResult.Unavailable -> {
                            failedCooldowns.remove(url)
                            unavailableUrls[url] = Unit
                        }
                        CoverCacheResult.Failed -> {
                            failedCooldowns[url] = clock() + failureCooldownMillis
                        }
                        is CoverCacheResult.Ready, CoverCacheResult.Disabled -> {
                            failedCooldowns.remove(url)
                        }
                    }
                    deferred.complete(outcome)
                }
            }
            created = InFlight(job, deferred, waiters = 1)
            inFlight[url] = created
            // Guarantee inFlight cleanup and waiter wakeup on any abnormal exit (including external
            // scope cancellation, already-cancelled scope, or non-Exception Throwables like OOM).
            job.invokeOnCompletion { cause ->
                synchronized(stateLock) {
                    if (inFlight[url] === created) {
                        inFlight.remove(url)
                    }
                    if (!deferred.isCompleted) {
                        when (cause) {
                            is CancellationException -> deferred.cancel(cause)
                            null -> deferred.cancel(CancellationException("Cover download aborted"))
                            else -> deferred.completeExceptionally(cause)
                        }
                    }
                }
            }
            created
        }
        return awaitInFlight(url, entry)
    }

    private suspend fun awaitInFlight(url: String, entry: InFlight): CoverCacheResult {
        try {
            entry.job.start()
            return entry.result.await()
        } finally {
            var toCancel: Job? = null
            synchronized(stateLock) {
                entry.waiters--
                if (entry.waiters == 0 && !entry.result.isCompleted) {
                    if (inFlight[url] === entry) {
                        inFlight.remove(url)
                    }
                    toCancel = entry.job
                }
            }
            toCancel?.cancel()
        }
    }

    private suspend fun fetchAndStore(url: String, activeFetcher: CoverFetcher): CoverCacheResult {
        withContext(Dispatchers.IO) { peek(url) }?.let { return CoverCacheResult.Ready(it) }
        return fetchPermits.withPermit {
            withContext(Dispatchers.IO) { peek(url) }?.let { return@withPermit CoverCacheResult.Ready(it) }
            when (val fetched = activeFetcher.fetch(url)) {
                CoverFetchResult.Unavailable -> CoverCacheResult.Unavailable
                CoverFetchResult.Failed -> CoverCacheResult.Failed
                is CoverFetchResult.Bytes -> withContext(Dispatchers.IO) {
                    val encoded = transcode(fetched.data) ?: return@withContext CoverCacheResult.Unavailable
                    val file = writeAndPrune(url, encoded) ?: return@withContext CoverCacheResult.Failed
                    CoverCacheResult.Ready(file)
                }
            }
        }
    }

    private fun writeAndPrune(url: String, bytes: ByteArray): File? = synchronized(diskLock) {
        if (!directory.isDirectory && !directory.mkdirs()) return null
        val key = coverCacheKey(url)
        val target = directory.resolve(key)
        val temp = directory.resolve("$key.${UUID.randomUUID()}.tmp")
        val now = clock()
        try {
            temp.writeBytes(bytes)
            touchFile(temp, now)
            moveFileAtomically(temp, target)
            touchFile(target, now)
        } catch (_: IOException) {
            temp.delete()
            return null
        }
        pruneLocked(now, justWrittenName = key)
        target.takeIf { it.isFile && it.length() > 0L }
    }

    private fun pruneLocked(now: Long, justWrittenName: String) {
        val files = directory.listFiles() ?: return
        val evictable = mutableListOf<Pair<File, Long>>()
        var totalBytes = 0L
        var justWritten: File? = null
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.endsWith(".tmp")) {
                file.delete()
                continue
            }
            val length = file.length()
            if (length <= 0L) {
                file.delete()
                continue
            }
            if (file.name == justWrittenName) {
                justWritten = file
                totalBytes += length
                continue
            }
            val modified = fileLastModifiedMillis(file)
            if (now - modified >= ttlMillis) {
                file.delete()
                continue
            }
            evictable += file to modified
            totalBytes += length
        }
        if (totalBytes > maxBytes) {
            evictable.sortWith(compareBy<Pair<File, Long>>({ it.second }, { it.first.name }))
            for ((file, _) in evictable) {
                if (totalBytes <= maxBytes) break
                val length = file.length()
                if (file.delete()) {
                    totalBytes -= length
                }
            }
            if (totalBytes > maxBytes && justWritten != null) {
                justWritten.delete()
            }
        }
    }

    private fun fileLastModifiedMillis(file: File): Long = try {
        Files.getLastModifiedTime(file.toPath()).toMillis()
    } catch (_: IOException) {
        file.lastModified()
    }

    private fun touchFile(file: File, timestampMillis: Long) {
        try {
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(timestampMillis))
        } catch (_: IOException) {
            file.setLastModified(timestampMillis)
        }
    }
}
