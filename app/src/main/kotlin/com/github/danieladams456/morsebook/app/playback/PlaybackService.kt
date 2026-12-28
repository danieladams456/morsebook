package com.github.danieladams456.morsebook.app.playback

import android.app.*
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.data.PlaybackPreferences
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import com.github.danieladams456.morsebook.app.catalog.LibraryPlayback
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
    fun select(chapter: ChapterKey)
    fun requestPlay(chapter: ChapterKey)
    fun pause()
    fun next(source: ChapterKey)
    fun seek(chapter: ChapterKey, sourceOffset: Int): Long
    fun seekBy(offset: Duration)
    fun restart()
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
    internal val media by lazy { PlaybackMedia(context, this) { id -> books.find { it.id == id } } }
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
    private val request = AtomicLong()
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
            val selected = controller.state.selected?.book == id
            synchronized(request) {
                reserved = id
                if (selected) request.incrementAndGet()
            }
            // Leave the paused selection and audible bookmark intact until deletion commits.
            if (selected) controller.pause()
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

    override fun select(chapter: ChapterKey) {
        if (nextRequest(chapter.book) < 0) return
        execute { if (available(chapter.book)) controller.select(chapter) }
    }

    override fun setRead(chapter: ChapterKey, read: Boolean) {
        val ticket = request.get()
        execute {
            if (!available(chapter.book)) {
                reportStatusFailure("Chapter status unchanged. Try again when the book is available.")
                return@execute
            }
            if (controller.state.selected == chapter) {
                // Cancel a pending Play for this selection while preserving a later explicit Play.
                request.compareAndSet(ticket, ticket + 1)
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
    fun nextRequest(book: String? = state.value.selected?.book): Long = synchronized(request) {
        if (book != null && book == reserved) -1L else request.incrementAndGet()
    }

    override fun requestPlay(chapter: ChapterKey) {
        val ticket = nextRequest(chapter.book)
        if (ticket < 0) return
        execute { if (available(chapter.book)) controller.select(chapter) }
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

    override fun pause() {
        request.incrementAndGet()
        execute { controller.pause() }
    }

    override fun next(source: ChapterKey) {
        val ticket = request.get()
        execute {
            if (available(source.book) && controller.state.selected == source) {
                tickSession = controller.next(source)
                if (controller.state.selected != source) request.compareAndSet(ticket, ticket + 1)
            }
        }
    }

    override fun restart() {
        if (nextRequest() < 0) return
        execute { if (controller.state.selected?.book != reserved) tickSession = controller.restart() }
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

    override fun seekBy(offset: Duration) {
        execute {
            val chapter = controller.state.selected
            if (chapter != null && available(chapter.book)) tickSession = controller.seekBy(offset)
        }
    }

    fun start(ticket: Long, chapter: ChapterKey?, owner: PlaybackService, stopped: () -> Unit) {
        execute(rejected = stopped) {
            // A notification Play has no chapter. Restoration runs first on this worker.
            val selected = controller.state.selected
            if (request.get() != ticket || selected == null || !available(selected.book) || (chapter != null && selected != chapter)) {
                // stopSelf must use the latest start ID when this session eventually finishes.
                if (activeOwner === owner) stopActiveService = stopped else stopped()
                return@execute
            }
            ticks?.cancel(false)
            tickSession = controller.play()
            if (controller.state.phase == Phase.Paused) {
                activeOwner = null
                stopActiveService = null
                stopped()
                return@execute
            }
            activeOwner = owner
            stopActiveService = stopped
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
        val key = if (book != null && chapter != null) ChapterKey(book, chapter) else state.selected
        if (key == null && intent?.action != PlaybackMedia.PLAY && intent?.action != PlaybackMedia.PAUSE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startForeground(PlaybackMedia.ID, playback.media.notification(state.selected ?: key, state.phase))
        if (intent?.action == PlaybackMedia.PAUSE) {
            playback.pause()
            finishStart(startId)
        } else {
            val ticket = if (intent?.action == PlaybackMedia.PLAY) playback.nextRequest(key?.book)
                else intent?.getLongExtra("request", -1) ?: -1
            playback.start(ticket, key, this) { mainHandler.post { finishStart(startId) } }
        }
        return START_NOT_STICKY
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun finishStart(startId: Int) {
        if (latestStart == startId) {
            stopForeground(if (playback.state.value.selected == null) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
            stopSelf(startId)
        }
    }

    override fun onDestroy() {
        playback.destroyed(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
