package com.github.danieladams456.morsebook.app.catalog

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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

internal const val DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS = 15_000L
internal const val DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES = 500
internal const val DEFAULT_MAX_CONCURRENT_COVER_FETCHES = 3

internal sealed interface CoverLoadResult {
    data class Ready(val file: File) : CoverLoadResult
    data object Unavailable : CoverLoadResult
    data object Failed : CoverLoadResult
    data object Disabled : CoverLoadResult
}

internal class CoverLoader(
    private val cache: CoverCache,
    private val fetcher: CoverFetcher?,
    private val failureCooldownMillis: Long = DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS,
    private val maxUnavailableEntries: Int = DEFAULT_MAX_UNAVAILABLE_CACHE_ENTRIES,
    private val maxConcurrentFetches: Int = DEFAULT_MAX_CONCURRENT_COVER_FETCHES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val transcode: (ByteArray) -> ByteArray? = ::transcodeCoverImage,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) {
    init {
        require(failureCooldownMillis >= 0L) { "failureCooldownMillis must be non-negative" }
        require(maxUnavailableEntries > 0) { "maxUnavailableEntries must be positive" }
        require(maxConcurrentFetches > 0) { "maxConcurrentFetches must be positive" }
    }

    val isFetchingEnabled: Boolean get() = fetcher != null

    private val fetchPermits = Semaphore(maxConcurrentFetches)

    private class InFlight(
        val job: Job,
        val result: CompletableDeferred<CoverLoadResult>,
        var waiters: Int,
    )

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

    fun peek(url: String): File? = cache.peek(url)

    suspend fun load(url: String): CoverLoadResult {
        // Join an existing in-flight fetch synchronously before suspending so callers handing off
        // across UI transitions increment the waiter count before the previous waiter cancels.
        val joined = synchronized(stateLock) {
            inFlight[url]?.also { it.waiters++ }
        }
        if (joined != null) {
            return awaitInFlight(url, joined)
        }

        withContext(ioDispatcher) { cache.peek(url) }?.let { return CoverLoadResult.Ready(it) }
        val activeFetcher = fetcher ?: return CoverLoadResult.Disabled

        val entry: InFlight = synchronized(stateLock) {
            inFlight[url]?.let { existing ->
                existing.waiters++
                return@synchronized existing
            }
            if (unavailableUrls[url] != null) {
                return CoverLoadResult.Unavailable
            }
            val now = clock()
            val retryAfter = failedCooldowns[url]
            if (retryAfter != null) {
                if (now < retryAfter) {
                    return CoverLoadResult.Failed
                }
                failedCooldowns.remove(url)
            }
            val deferred = CompletableDeferred<CoverLoadResult>()
            lateinit var created: InFlight
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val outcome = try {
                    fetchAndStore(url, activeFetcher)
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    CoverLoadResult.Failed
                } catch (_: Exception) {
                    CoverLoadResult.Failed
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
                        CoverLoadResult.Unavailable -> {
                            failedCooldowns.remove(url)
                            unavailableUrls[url] = Unit
                        }
                        CoverLoadResult.Failed -> {
                            failedCooldowns[url] = clock() + failureCooldownMillis
                        }
                        is CoverLoadResult.Ready, CoverLoadResult.Disabled -> {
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

    private suspend fun awaitInFlight(url: String, entry: InFlight): CoverLoadResult {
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

    private suspend fun fetchAndStore(url: String, activeFetcher: CoverFetcher): CoverLoadResult {
        withContext(ioDispatcher) { cache.peek(url) }?.let { return CoverLoadResult.Ready(it) }
        return fetchPermits.withPermit {
            withContext(ioDispatcher) { cache.peek(url) }?.let { return@withPermit CoverLoadResult.Ready(it) }
            when (val fetched = activeFetcher.fetch(url)) {
                CoverFetchResult.Unavailable -> CoverLoadResult.Unavailable
                CoverFetchResult.Failed -> CoverLoadResult.Failed
                is CoverFetchResult.Bytes -> withContext(ioDispatcher) {
                    val encoded = transcode(fetched.data) ?: return@withContext CoverLoadResult.Unavailable
                    val file = cache.put(url, encoded) ?: return@withContext CoverLoadResult.Failed
                    CoverLoadResult.Ready(file)
                }
            }
        }
    }
}
