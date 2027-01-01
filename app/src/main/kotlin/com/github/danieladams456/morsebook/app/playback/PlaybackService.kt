package com.github.danieladams456.morsebook.app.playback

import android.app.*
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.data.PlaybackPreferences
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.app.catalog.LibraryPlayback
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import java.io.IOException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import com.github.danieladams456.morsebook.app.BuildConfig
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

interface PlaybackControls {
    suspend fun preview(chapter: ChapterKey, offset: Int): ChapterPassage
    fun setRead(chapter: ChapterKey, read: Boolean)
    val state: StateFlow<PlaybackState>
    fun requestPlay(chapter: ChapterKey)
    fun pause()
    fun pauseIfNot(chapter: ChapterKey) {
        if (state.value.phase != Phase.Paused && state.value.activeChapter != chapter) pause()
    }
    fun seek(chapter: ChapterKey, sourceOffset: Int): Long
    fun seekBy(chapter: ChapterKey, offset: Duration)
    fun seekCurrentBy(offset: Duration) {
        val target = state.value.activeChapter ?: state.value.lastPlayed ?: return
        seekBy(target, offset)
    }
    fun resetBookProgress(bookId: String) = Unit
    fun adjustSettings(wpmDelta: Int = 0, toneDelta: Int = 0)
    fun setTextMode(mode: PlaybackTextMode)
}

internal enum class Recovery { Loading, Ready, Failed }

class PlaybackRuntime internal constructor(
    private val context: Context,
    private val worker: ScheduledExecutorService,
    private val settings: PlaybackSettings,
    audioDevice: AudioDevice? = null,
    private val clearHistory: ((String) -> Unit)? = null
) : PlaybackControls {
    constructor(
        context: Context,
        worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    ) : this(context, worker, PlaybackSettings(context))

    private val mutableState = MutableStateFlow(PlaybackState(historyStatus = HistoryStatus.Loading))
    override val state: StateFlow<PlaybackState> = mutableState
    private val mediaLazy = lazy {
        PlaybackMedia(
            context = context,
            controls = this,
            lookupBook = { id -> books.find { it.id == id } },
            booksFlow = { catalog.books },
            coverBitmaps = app.coverBitmaps,
            resolveCoverFile = CoverFileResolver { meta, installed -> app.covers.resolveCoverFile(meta, installed) },
        )
    }
    internal val media: PlaybackMedia get() = mediaLazy.value

    internal fun closeMedia() {
        if (mediaLazy.isInitialized()) {
            media.close()
        }
    }
    private val app = context.applicationContext as MorseApplication
    private val catalog get() = app.library
    private val books get() = catalog.books.value
    private var tickSession = 0L
    private val audio = AndroidAudio(context, ::focusLost)
    private val playbackDispatcher = worker.asCoroutineDispatcher()
    private val pendingSettings = Channel<PlaybackPreferences>(Channel.CONFLATED)
    private val reading = app.reading
    private val controller = PlaybackController({ catalog.loadChapterText(it.book, it.chapter) }, audioDevice ?: audio, reading,
        lookupBook = { id -> books.find { it.id == id } },
        onCommit = { kind, session, head, offset ->
            if (BuildConfig.DEBUG) Log.d("MorseCheckpoint", "$kind session=$session head=$head offset=$offset")
        }) {
        mutableState.value = it
    }
    private var ticks: ScheduledFuture<*>? = null
    private var activeOwner: PlaybackService? = null
    private var stopActiveService: (() -> Unit)? = null
    private sealed interface PendingPlay {
        data class Chapter(val key: ChapterKey) : PendingPlay
        data object Chapterless : PendingPlay
    }

    private val request = AtomicLong()
    private var pendingPlay: PendingPlay? = null
    private var nextSeekId = 0L

    init {
        // The runtime belongs to the application, so service teardown cannot cancel a save.
        CoroutineScope(Dispatchers.IO).launch {
            for (preferences in pendingSettings) {
                try {
                    settings.save(preferences)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("PlaybackRuntime", "Couldn’t save playback settings", error)
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(context, "Settings couldn’t be saved", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // Submit each command as its own worker task. A failed command cannot fail recovery
    // or prevent later commands from running. Serialize submission across the startup boundary.
    private class PendingCommand(val run: () -> Unit, val reject: () -> Unit)
    private val deferredCommands = ArrayDeque<PendingCommand>()
    private val mutableRecovery = MutableStateFlow(Recovery.Loading)
    internal val recovery: StateFlow<Recovery> = mutableRecovery

    @Synchronized
    private fun execute(rejected: () -> Unit = {}, command: () -> Unit) {
        when (recovery.value) {
            Recovery.Loading -> deferredCommands.addLast(PendingCommand(command, rejected))
            Recovery.Ready -> worker.execute(command)
            Recovery.Failed -> worker.execute(rejected)
        }
    }

    @Synchronized
    private fun finishRecovery(failure: Throwable?) {
        if (failure != null) Log.e("PlaybackRuntime", "Library recovery failed", failure)
        while (deferredCommands.isNotEmpty()) {
            val pending = deferredCommands.removeFirst()
            worker.execute(if (failure == null) pending.run else pending.reject)
        }
        mutableRecovery.value = if (failure == null) Recovery.Ready else Recovery.Failed
    }

    @Volatile private var reserved: String? = null
    private fun available(id: String) = reserved != id && books.any { it.id == id }

    private val libraryPlayback = object : LibraryPlayback {
        override suspend fun reserve(id: String) = withContext(playbackDispatcher) {
            val active = controller.state.activeChapter?.book == id
            val fallbackBook = (controller.state.activeChapter ?: controller.state.lastPlayed)?.book
            synchronized(request) {
                reserved = id
                val invalidatesPending = when (val pending = pendingPlay) {
                    is PendingPlay.Chapter -> pending.key.book == id
                    PendingPlay.Chapterless -> fallbackBook == id
                    null -> false
                }
                if (invalidatesPending) {
                    request.incrementAndGet()
                    pendingPlay = null
                }
            }
            // Leave the paused lastPlayed and audible bookmark intact until deletion commits.
            if (active) controller.pause()
        }

        override suspend fun release(id: String, removed: Boolean) = withContext(playbackDispatcher) {
            if (removed) controller.forgetBook(id)
            reserved = null
        }
    }

    private fun createCoordinator() = app.createCoordinator(libraryPlayback, clearHistory ?: reading::deleteBook,
        repaired = { snapshot -> worker.execute { controller.restoreRepaired(snapshot) } }
    ) { history ->
        val preferences = settings.load()
        withContext(playbackDispatcher) {
            controller.restore(history, settings = preferences.synthesis, textMode = preferences.textMode)
        }
    }
    @Volatile internal var coordinator = createCoordinator()
        private set
    internal val ready get() = coordinator.ready

    init {
        ready.invokeOnCompletion(::finishRecovery)
    }

    @Synchronized
    internal fun retryRecovery() {
        if (recovery.value != Recovery.Failed) return
        mutableRecovery.value = Recovery.Loading
        coordinator = createCoordinator()
        ready.invokeOnCompletion(::finishRecovery)
    }

    internal fun focusLost(focus: android.media.AudioFocusRequest? = null) {
        worker.execute { if (focus == null || audio.owns(focus)) controller.pause() }
    }

    override suspend fun preview(chapter: ChapterKey, offset: Int): ChapterPassage {
        ready.await()
        return withContext(playbackDispatcher) {
            if (!available(chapter.book)) throw IOException("Book unavailable")
            controller.preview(chapter, offset)
        }
    }

    override fun setRead(chapter: ChapterKey, read: Boolean) {
        val ticket = request.get()
        execute {
            if (!available(chapter.book)) {
                reportStatusFailure("Chapter status unchanged. Try again when the book is available.")
                return@execute
            }
            val fallback = controller.state.activeChapter ?: controller.state.lastPlayed
            synchronized(request) {
                val targetsChapter = when (val pending = pendingPlay) {
                    is PendingPlay.Chapter -> pending.key == chapter
                    PendingPlay.Chapterless -> fallback == chapter
                    null -> false
                }
                if (targetsChapter && request.compareAndSet(ticket, ticket + 1)) {
                    // Cancel a pending Play for this chapter while preserving a later explicit Play.
                    pendingPlay = null
                }
            }
            try {
                controller.setRead(chapter, read)
            } catch (error: RuntimeException) {
                Log.w("PlaybackRuntime", "Couldn’t save chapter status", error)
                reportStatusFailure("Chapter status couldn’t be saved")
            }
        }
    }

    private fun reportStatusFailure(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    // Ticket issuance and invalidation must be atomic even when service delivery is delayed.
    fun nextRequest(book: String? = state.value.activeChapter?.book ?: state.value.lastPlayed?.book): Long =
        nextRequestFor(book, PendingPlay.Chapterless)

    internal fun nextRequestFor(chapter: ChapterKey?): Long =
        nextRequestFor(chapter?.book, if (chapter != null) PendingPlay.Chapter(chapter) else PendingPlay.Chapterless)

    private fun nextRequestFor(book: String?, pending: PendingPlay): Long = synchronized(request) {
        if (book != null && book == reserved) -1L else {
            pendingPlay = pending
            request.incrementAndGet()
        }
    }

    override fun requestPlay(chapter: ChapterKey) {
        val ticket = nextRequestFor(chapter.book, PendingPlay.Chapter(chapter))
        if (ticket < 0) return
        context.startForegroundService(Intent(context, PlaybackService::class.java)
            .putExtra("request", ticket)
            .putExtra("book", chapter.book).putExtra("chapter", chapter.chapter))
    }

    override fun adjustSettings(wpmDelta: Int, toneDelta: Int) {
        execute {
            val old = controller.state.settings
            val updated = old.copy(wpm = (old.wpm + wpmDelta).coerceIn(WPM_RANGE),
                toneHz = (old.toneHz + toneDelta).coerceIn(TONE_HZ_RANGE))
            if (updated != old) {
                controller.changeSettings(updated)
                pendingSettings.trySend(PlaybackPreferences(updated, controller.state.textMode))
            }
        }
    }

    override fun setTextMode(mode: PlaybackTextMode) {
        execute {
            if (controller.state.textMode != mode) {
                controller.changeTextMode(mode)
                pendingSettings.trySend(PlaybackPreferences(controller.state.settings, mode))
            }
        }
    }

    override fun pause() = pause(onComplete = null)

    internal fun pause(onComplete: (() -> Unit)?) {
        synchronized(request) {
            pendingPlay = null
            request.incrementAndGet()
        }
        execute(rejected = { onComplete?.invoke() }) {
            try {
                controller.pause()
            } finally {
                onComplete?.invoke()
            }
        }
    }

    override fun pauseIfNot(chapter: ChapterKey) {
        val ticket = synchronized(request) {
            val cancelsPending = when (val pending = pendingPlay) {
                is PendingPlay.Chapter -> pending.key != chapter
                PendingPlay.Chapterless -> (state.value.activeChapter ?: state.value.lastPlayed) != chapter
                null -> false
            }
            if (cancelsPending) {
                pendingPlay = null
                request.incrementAndGet()
            } else {
                request.get()
            }
        }
        execute {
            val fallback = controller.state.activeChapter ?: controller.state.lastPlayed
            synchronized(request) {
                if (pendingPlay == PendingPlay.Chapterless && fallback != chapter &&
                    request.compareAndSet(ticket, ticket + 1)) {
                    pendingPlay = null
                }
            }
            if (controller.state.phase != Phase.Paused && controller.state.activeChapter != chapter) {
                controller.pause()
            }
        }
    }

    @Synchronized
    override fun seek(chapter: ChapterKey, sourceOffset: Int): Long {
        val id = ++nextSeekId
        execute {
            if (available(chapter.book)) tickSession = controller.seek(chapter, sourceOffset, id)
            else controller.completeSeek(id)
        }
        return id
    }

    override fun seekBy(chapter: ChapterKey, offset: Duration) {
        execute {
            if (available(chapter.book)) tickSession = controller.seekBy(chapter, offset)
        }
    }

    override fun seekCurrentBy(offset: Duration) = seekCurrentBy(offset, onComplete = null)

    internal fun seekCurrentBy(offset: Duration, onComplete: (() -> Unit)?) {
        execute(rejected = { onComplete?.invoke() }) {
            try {
                val target = controller.state.activeChapter ?: controller.state.lastPlayed ?: return@execute
                if (available(target.book)) tickSession = controller.seekBy(target, offset)
            } finally {
                onComplete?.invoke()
            }
        }
    }

    override fun resetBookProgress(bookId: String) {
        val ticket = request.get()
        execute {
            if (!available(bookId)) {
                reportStatusFailure("Reading progress unchanged. Try again when the book is available.")
                return@execute
            }
            val fallbackBook = (controller.state.activeChapter ?: controller.state.lastPlayed)?.book
            synchronized(request) {
                val targetsBook = when (val pending = pendingPlay) {
                    is PendingPlay.Chapter -> pending.key.book == bookId
                    PendingPlay.Chapterless -> fallbackBook == bookId
                    null -> false
                }
                if (targetsBook && request.compareAndSet(ticket, ticket + 1)) {
                    pendingPlay = null
                }
            }
            try {
                controller.resetBookProgress(bookId)
            } catch (error: RuntimeException) {
                Log.w("PlaybackRuntime", "Couldn’t reset reading progress", error)
                reportStatusFailure("Reading progress couldn’t be reset")
            }
        }
    }

    fun start(
        ticket: Long,
        chapter: ChapterKey?,
        owner: PlaybackService,
        rejectedWhileActive: () -> Unit = {},
        stopped: () -> Unit,
    ) {
        execute(rejected = stopped) {
            // A notification Play has no chapter. Restoration runs first on this worker.
            val target = chapter ?: controller.state.activeChapter ?: controller.state.lastPlayed
            if (request.get() != ticket || target == null || !available(target.book)) {
                synchronized(request) {
                    if (request.get() == ticket) pendingPlay = null
                }
                // stopSelf must use the latest start ID when this session eventually finishes.
                if (activeOwner === owner) {
                    stopActiveService = stopped
                    rejectedWhileActive()
                } else {
                    stopped()
                }
                return@execute
            }
            synchronized(request) {
                if (request.get() == ticket) pendingPlay = null
            }
            val alreadyActiveSame = controller.state.phase != Phase.Paused && controller.state.activeChapter == target
            ticks?.cancel(false)
            tickSession = controller.play(target)
            if (controller.state.phase == Phase.Paused) {
                activeOwner = null
                stopActiveService = null
                stopped()
                return@execute
            }
            activeOwner = owner
            stopActiveService = stopped
            if (alreadyActiveSame) {
                // controller.play() is a no-op when target is already active, so PlaybackState
                // does not re-emit; resync media to clear the foreground-start override and keep
                // artwork/reactive cover observation active.
                rejectedWhileActive()
            }
            ticks = worker.scheduleWithFixedDelay({
                try {
                    tickSession = controller.tick(tickSession)
                } finally {
                    if (controller.state.phase == Phase.Paused) {
                        ticks?.cancel(false)
                        activeOwner = null
                        stopActiveService?.invoke()
                        stopActiveService = null
                    }
                }
            }, 0, 10, TimeUnit.MILLISECONDS)
        }
    }

    fun destroyed(owner: PlaybackService) {
        execute {
            if (activeOwner === owner) {
                activeOwner = null
                stopActiveService = null
                ticks?.cancel(false)
                controller.pause()
            }
        }
    }
}

class PlaybackService : Service() {
    private val playback get() = (application as MorseApplication).playback

    private var latestStart = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        val state = playback.state.value
        val book = intent?.getStringExtra("book")
        val chapter = intent?.getStringExtra("chapter")
        val fallback = state.activeChapter ?: state.lastPlayed
        val key = if (book != null && chapter != null) ChapterKey(book, chapter) else fallback
        if (key == null && intent?.action != PlaybackMedia.PLAY && intent?.action != PlaybackMedia.PAUSE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val displayKey = if (intent?.action == PlaybackMedia.PAUSE) fallback else key ?: fallback
        val displayPhase = if (intent?.action == PlaybackMedia.PAUSE) Phase.Paused else Phase.Starting
        startForeground(PlaybackMedia.ID, playback.media.notification(displayKey, displayPhase))
        if (intent?.action == PlaybackMedia.PAUSE) {
            playback.pause()
            finishStart(startId)
        } else {
            val ticket = if (intent?.action == PlaybackMedia.PLAY) playback.nextRequestFor(key)
                else intent?.getLongExtra("request", -1) ?: -1
            playback.start(
                ticket = ticket,
                chapter = key,
                owner = this,
                rejectedWhileActive = {
                    mainHandler.post {
                        if (latestStart == startId) playback.media.sync()
                    }
                },
            ) { mainHandler.post { finishStart(startId) } }
        }
        return START_NOT_STICKY
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun finishStart(startId: Int) {
        if (latestStart == startId) {
            val current = playback.state.value
            val hasSession = (current.activeChapter ?: current.lastPlayed) != null
            stopForeground(if (!hasSession) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
            if (current.phase == Phase.Paused) {
                playback.media.sync()
            }
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        playback.destroyed(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
