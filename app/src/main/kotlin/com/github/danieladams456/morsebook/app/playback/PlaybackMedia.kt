package com.github.danieladams456.morsebook.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState as SystemState
import android.os.Bundle
import android.util.Log
import com.github.danieladams456.morsebook.app.MainActivity
import com.github.danieladams456.morsebook.app.R
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.ui.CoverBitmapCache
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.MEDIA_COVER_TARGET_HEIGHT_PX
import com.github.danieladams456.morsebook.app.ui.MEDIA_COVER_TARGET_WIDTH_PX
import com.github.danieladams456.morsebook.app.ui.decodeCoverBytes
import com.github.danieladams456.morsebook.app.ui.decodeCoverFile
import com.github.danieladams456.morsebook.app.ui.renderMediaArtworkBitmap
import com.google.protobuf.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import morsebook.v1.Book as Metadata

/**
 * Non-exported receiver for background notification actions (`Pause` and `Replay 15s`) so pausing
 * or rewinding from the shade/lock screen never triggers Android 12+ background-service start
 * restrictions or foreground-service flicker.
 */
class PlaybackMediaReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val playback = (context.applicationContext as? MorseApplication)?.playback ?: return
        when (action) {
            PlaybackMedia.PAUSE -> dispatchAsync { finish -> playback.pause(onComplete = finish) }
            PlaybackMedia.REPLAY_15 -> dispatchAsync { finish ->
                playback.seekCurrentBy(
                    offset = (-PlaybackMedia.REPLAY_SECONDS).seconds,
                    onComplete = finish,
                )
            }
        }
    }

    private inline fun dispatchAsync(block: (finish: () -> Unit) -> Unit) {
        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val finishOnce = {
            if (finished.compareAndSet(false, true)) {
                pending?.finish()
            }
        }
        try {
            block(finishOnce)
        } catch (t: Throwable) {
            finishOnce()
            throw t
        }
    }
}

internal data class MediaArtworkRequest(
    val bookId: String,
    val title: String,
    val coverFilePath: String?,
    val thumbnail: ByteString,
)

private fun mediaArtworkRequest(book: Book): MediaArtworkRequest = MediaArtworkRequest(
    bookId = book.id,
    title = book.title,
    coverFilePath = book.coverFile?.absolutePath,
    thumbnail = book.metadata.coverArt.thumbnailWebp,
)

/** Lock-screen controls follow `lastPlayed`, reflecting an in-flight `activeChapter` during startup. */
internal class PlaybackMedia(
    private val context: Context,
    private val controls: PlaybackControls,
    private val lookupBook: (String) -> Book?,
    private val booksFlow: (() -> StateFlow<List<Book>>)? = null,
    private val coverBitmaps: CoverBitmapCache? = null,
    private val resolveCoverFile: CoverFileResolver? = null,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val artworkDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val renderArtwork: (Metadata, Bitmap?) -> Bitmap = { book, cover ->
        renderMediaArtworkBitmap(book, cover)
    },
) {
    constructor(
        context: Context,
        controls: PlaybackControls,
        lookupBook: (String) -> Book?,
    ) : this(context, controls, lookupBook, booksFlow = null)

    private data class MediaTrigger(
        val key: ChapterKey?,
        val phase: Phase,
        val historyStatus: HistoryStatus,
    )

    private data class DisplayTarget(
        val key: ChapterKey,
        val phase: Phase,
        val book: Book?,
    )

    private data class RenderedArtwork(
        val request: MediaArtworkRequest,
        val bitmap: Bitmap,
    )

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val activity = PendingIntent.getActivity(
        context,
        REQUEST_ACTIVITY,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
    private val playPendingIntent = PendingIntent.getForegroundService(
        context,
        REQUEST_PLAY,
        Intent(context, PlaybackService::class.java).setAction(PLAY),
        PendingIntent.FLAG_IMMUTABLE,
    )
    private val pausePendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_PAUSE,
        Intent(context, PlaybackMediaReceiver::class.java).setAction(PAUSE),
        PendingIntent.FLAG_IMMUTABLE,
    )
    private val replay15PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_REPLAY_15,
        Intent(context, PlaybackMediaReceiver::class.java).setAction(REPLAY_15),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private val session = MediaSession(context, "MorseBook").apply {
        setSessionActivity(activity)
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                controls.state.value.let { (it.activeChapter ?: it.lastPlayed)?.let(controls::requestPlay) }
            }

            override fun onPause() = controls.pause()

            override fun onRewind() = controls.seekCurrentBy((-REPLAY_SECONDS).seconds)

            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == REPLAY_15) controls.seekCurrentBy((-REPLAY_SECONDS).seconds)
            }
        })
        isActive = true
    }

    private var cachedArtwork: RenderedArtwork? = null
    private var artworkJob: Job? = null
    private var inFlightArtworkRequest: MediaArtworkRequest? = null
    private var renderGeneration: Long = 0L
    private var currentDisplay: DisplayTarget? = null
    private var foregroundOverrideActive: Boolean = false
    private var booksJob: Job? = null
    private var observedBookId: String? = null
    private var lastObservedBook: Book? = null
    private val renderLock = ReentrantLock()
    private val rendersDrained = renderLock.newCondition()
    private var activeRenders: Int = 0
    private var closingThread: Thread? = null
    private var closeCompleted: Boolean = false
    @Volatile private var closed: Boolean = false

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW),
        )
        scope.launch {
            controls.state
                .map { MediaTrigger(it.activeChapter ?: it.lastPlayed, it.phase, it.historyStatus) }
                .distinctUntilChanged()
                .collect(::applyTrigger)
        }
    }

    /** Re-aligns the notification and MediaSession with live playback state after a foreground start ends. */
    fun sync() {
        if (closed) return
        val state = controls.state.value
        applyTrigger(MediaTrigger(state.activeChapter ?: state.lastPlayed, state.phase, state.historyStatus))
    }

    /** Cancels background artwork/book observers, waits for in-flight renders, and releases the MediaSession. */
    fun close() {
        val currentThread = Thread.currentThread()
        val isOwner = renderLock.withLock {
            when {
                closeCompleted || closingThread === currentThread -> return
                closed -> false
                else -> {
                    closed = true
                    closingThread = currentThread
                    true
                }
            }
        }
        if (!isOwner) {
            awaitCloseCondition { closeCompleted }
            return
        }
        try {
            cancelBooksObservation()
            cancelArtworkRender()
            currentDisplay = null
            cachedArtwork = null
            scope.coroutineContext[Job]?.cancel()
            awaitCloseCondition { activeRenders == 0 }
            session.isActive = false
            session.release()
        } finally {
            renderLock.withLock {
                closingThread = null
                closeCompleted = true
                rendersDrained.signalAll()
            }
        }
    }

    private inline fun awaitCloseCondition(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLOSE_RENDER_TIMEOUT_SECONDS)
        var interrupted = false
        renderLock.withLock {
            while (!condition()) {
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) break
                try {
                    rendersDrained.awaitNanos(remainingNanos)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun applyTrigger(trigger: MediaTrigger) {
        if (closed) return
        foregroundOverrideActive = false
        val key = trigger.key
        if (key == null) {
            cancelBooksObservation()
            cancelArtworkRender()
            currentDisplay = null
            cachedArtwork = null
            manager.cancel(ID)
            session.setMetadata(null)
            session.setPlaybackState(null)
            return
        }
        val loading = trigger.historyStatus == HistoryStatus.Loading
        val book = if (loading) null else lookupBook(key.book)
        postAndScheduleArtwork(key, trigger.phase, book)
        if (!loading && booksFlow != null) {
            observeBookUpdates(key.book, book)
        } else {
            cancelBooksObservation()
        }
    }

    private fun observeBookUpdates(bookId: String, currentBook: Book?) {
        if (observedBookId == bookId && booksJob?.isActive == true) {
            lastObservedBook = currentBook
            return
        }
        cancelBooksObservation()
        observedBookId = bookId
        lastObservedBook = currentBook
        val flow = booksFlow?.invoke() ?: return
        booksJob = scope.launch {
            flow.map { list -> list.find { it.id == bookId } }
                .distinctUntilChanged()
                .collect { updatedBook ->
                    if (updatedBook != lastObservedBook) {
                        lastObservedBook = updatedBook
                        if (closed || foregroundOverrideActive) return@collect
                        val liveState = controls.state.value
                        val liveKey = liveState.activeChapter ?: liveState.lastPlayed
                        if (liveState.historyStatus != HistoryStatus.Loading && liveKey?.book == bookId) {
                            postAndScheduleArtwork(liveKey, liveState.phase, updatedBook)
                        }
                    }
                }
        }
    }

    private fun cancelBooksObservation() {
        booksJob?.cancel()
        booksJob = null
        observedBookId = null
        lastObservedBook = null
    }

    private fun cancelArtworkRender() {
        artworkJob?.cancel()
        artworkJob = null
        inFlightArtworkRequest = null
        renderGeneration++
    }

    private fun postAndScheduleArtwork(key: ChapterKey, phase: Phase, book: Book?) {
        if (closed) return
        currentDisplay = DisplayTarget(key, phase, book)
        val request = book?.let(::mediaArtworkRequest)
        val exactArtwork = cachedArtwork?.takeIf { it.request == request }?.bitmap
        // Keep the same book's previously rendered artwork on screen while upgrading e.g.
        // procedural -> downloaded cover so the lock-screen card never flashes blank artwork.
        val displayArtwork = exactArtwork ?: cachedArtwork?.takeIf { it.request.bookId == request?.bookId }?.bitmap
        post(key, phase, book, displayArtwork)

        if (book == null || request == null) {
            cancelArtworkRender()
            cachedArtwork = null
            return
        }
        if (exactArtwork != null) {
            cancelArtworkRender()
            return
        }
        if (inFlightArtworkRequest == request && artworkJob?.isActive == true) {
            return
        }
        artworkJob?.cancel()
        val gen = ++renderGeneration
        inFlightArtworkRequest = request
        artworkJob = scope.launch(artworkDispatcher) {
            val entered = renderLock.withLock {
                if (closed || !isActive) false else {
                    activeRenders++
                    true
                }
            }
            if (!entered) return@launch
            val bitmap = try {
                val source = decodeBookCover(book)
                if (closed || !isActive) return@launch
                renderArtwork(book.metadata, source)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Skipping media artwork render due to low memory", e)
                null
            } finally {
                renderLock.withLock {
                    activeRenders--
                    if (activeRenders == 0) rendersDrained.signalAll()
                }
            } ?: return@launch
            if (closed || !isActive) return@launch
            withContext(mainDispatcher) {
                if (!closed && gen == renderGeneration) {
                    inFlightArtworkRequest = null
                    cachedArtwork = RenderedArtwork(request, bitmap)
                    val latest = currentDisplay
                    if (latest != null && latest.book?.let(::mediaArtworkRequest) == request) {
                        post(latest.key, latest.phase, latest.book, bitmap)
                    }
                }
            }
        }
    }

    private suspend fun decodeBookCover(book: Book): Bitmap? {
        val cache = coverBitmaps
        if (cache != null) {
            return cache.loadCoverBitmap(
                book = book.metadata,
                installed = book,
                coverFile = book.coverFile,
                targetWidthPx = MEDIA_COVER_TARGET_WIDTH_PX,
                targetHeightPx = MEDIA_COVER_TARGET_HEIGHT_PX,
                resolveCachedFile = resolveCoverFile,
            )
        }
        book.coverFile?.let { file ->
            decodeCoverFile(file, MEDIA_COVER_TARGET_WIDTH_PX, MEDIA_COVER_TARGET_HEIGHT_PX)?.let { return it }
        }
        val thumb = book.metadata.coverArt.thumbnailWebp
        return if (!thumb.isEmpty) {
            decodeCoverBytes(thumb.toByteArray(), MEDIA_COVER_TARGET_WIDTH_PX, MEDIA_COVER_TARGET_HEIGHT_PX)
        } else {
            null
        }
    }

    // MediaSession notifications are exempt from Android 13 notification permission.
    @android.annotation.SuppressLint("NotificationPermission")
    private fun post(key: ChapterKey, phase: Phase, book: Book?, artwork: Bitmap?) {
        if (closed) return
        manager.notify(ID, buildNotification(key, phase, book, artwork))
    }

    /**
     * Synchronously builds a foreground-ready notification without main-thread disk I/O or library
     * initialization, reusing any already-rendered artwork matching the target book.
     */
    fun notification(key: ChapterKey?, phase: Phase): Notification {
        foregroundOverrideActive = true
        cancelArtworkRender()
        // The foreground notification can precede library recovery on a cold start.
        val book = if (controls.state.value.historyStatus == HistoryStatus.Loading) null
            else key?.book?.let(lookupBook)
        val request = book?.let(::mediaArtworkRequest)
        val artwork = cachedArtwork?.takeIf { it.request == request }?.bitmap
            ?: cachedArtwork?.takeIf { it.request.bookId == request?.bookId }?.bitmap
        return buildNotification(key, phase, book, artwork)
    }

    private fun buildNotification(
        key: ChapterKey?,
        phase: Phase,
        book: Book?,
        artwork: Bitmap?,
    ): Notification {
        val chapter = book?.chapters?.firstOrNull { it.id == key?.chapter }
        val title = chapter?.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.applicationInfo.loadLabel(context.packageManager).toString()
        val album = book?.title?.trim()?.takeIf { it.isNotEmpty() }
        val author = book?.authors?.takeIf { it.isNotBlank() }
        val artist = formatMediaArtist(book)
        val active = phase != Phase.Paused
        val playPauseIcon = if (active) R.drawable.ic_notification_pause else R.drawable.ic_notification_play
        val playPauseLabel = if (active) "Pause" else "Play"
        val playPauseIntent = if (active) pausePendingIntent else playPendingIntent

        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
            .apply {
                if (artist != null) {
                    putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                    putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                }
                if (album != null) {
                    putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                    putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, album)
                }
                if (author != null) {
                    putString(MediaMetadata.METADATA_KEY_AUTHOR, author)
                    putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, author)
                }
                if (artwork != null) {
                    putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                    putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
                }
            }
            .build()
        if (!closed) {
            session.setMetadata(metadata)
        }

        val playbackState = SystemState.Builder()
            .setActions(
                SystemState.ACTION_PLAY or
                    SystemState.ACTION_PAUSE or
                    SystemState.ACTION_PLAY_PAUSE or
                    SystemState.ACTION_REWIND,
            )
            .addCustomAction(
                SystemState.CustomAction.Builder(
                    REPLAY_15,
                    "Replay 15s",
                    R.drawable.ic_notification_replay_15,
                ).build(),
            )
            .setState(
                if (active) SystemState.STATE_PLAYING else SystemState.STATE_PAUSED,
                SystemState.PLAYBACK_POSITION_UNKNOWN,
                if (active) 1f else 0f,
            )
            .build()
        if (!closed) {
            session.setPlaybackState(playbackState)
        }

        val replayAction = Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_notification_replay_15),
            "Replay 15s",
            replay15PendingIntent,
        ).build()
        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(context, playPauseIcon),
            playPauseLabel,
            playPauseIntent,
        ).build()

        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_morsebook)
            .setContentTitle(title)
            .setContentText(artist)
            .setLargeIcon(artwork)
            .setContentIntent(activity)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1),
            )
            .addAction(replayAction)
            .addAction(playPauseAction)
            .setOnlyAlertOnce(true)
            .setOngoing(active)
            .build()
    }

    companion object {
        const val ID = 1
        const val PLAY = "morsebook.play"
        const val PAUSE = "morsebook.pause"
        const val REPLAY_15 = "morsebook.replay15"
        const val REPLAY_SECONDS = 15
        private const val CHANNEL = "playback"
        private const val REQUEST_ACTIVITY = 0
        private const val REQUEST_PLAY = 1
        private const val REQUEST_PAUSE = 2
        private const val REQUEST_REPLAY_15 = 3
        private const val TAG = "PlaybackMedia"
        private const val CLOSE_RENDER_TIMEOUT_SECONDS = 5L
    }
}

internal fun formatMediaArtist(book: Book?): String? {
    if (book == null) return null
    val title = book.title.trim()
    val author = book.compactAuthors
    return when {
        title.isNotEmpty() && author.isNotBlank() -> "$title · $author"
        title.isNotEmpty() -> title
        author.isNotBlank() -> author
        else -> null
    }
}
