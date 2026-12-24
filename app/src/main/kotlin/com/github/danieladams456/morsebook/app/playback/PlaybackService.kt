package com.github.danieladams456.morsebook.app.playback

import android.app.*
import com.github.danieladams456.morsebook.app.data.PlaybackSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import androidx.room.Room
import com.github.danieladams456.morsebook.app.BuildConfig
import com.github.danieladams456.morsebook.app.data.loadReading
import com.github.danieladams456.morsebook.app.data.ReadingDatabase
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.SynthesisOptions
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

open class MorseApplication : Application() {
    internal val reading by lazy { Room.databaseBuilder(this, ReadingDatabase::class.java, "reading.db").build().reading() }
    internal val library by lazy { LocalLibrary(filesDir.resolve("books"), repairHistory = { book, reset, text ->
        reading.repairBook(book, reset, text)
    }) }
    val playback by lazy { PlaybackRuntime(this) }
}

interface PlaybackControls {
    suspend fun preview(chapter: ChapterKey, offset: Int): ChapterPassage
    fun setRead(chapter: ChapterKey, read: Boolean)
    val state: StateFlow<PlaybackState>
    fun select(chapter: ChapterKey)
    fun requestPlay(chapter: ChapterKey)
    fun pause()
    fun next(source: ChapterKey)
    fun seek(chapter: ChapterKey, sourceOffset: Int): Long
    fun restart()
    fun adjustSettings(wpmDelta: Int = 0, toneDelta: Int = 0)
}

class PlaybackRuntime internal constructor(
    private val context: Context,
    private val worker: ScheduledExecutorService,
    private val settings: PlaybackSettings,
    audioDevice: AudioDevice? = null
) : PlaybackControls {
    constructor(
        context: Context,
        worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    ) : this(context, worker, PlaybackSettings(context))

    private val mutableState = MutableStateFlow(PlaybackState(historyStatus = HistoryStatus.Loading))
    override val state: StateFlow<PlaybackState> = mutableState
    internal val media by lazy { PlaybackMedia(context, this) }
    private val catalog get() = (context.applicationContext as MorseApplication).library
    private val books get() = catalog.books.value
    private var tickSession = 0L
    private val audio = AndroidAudio(context, ::focusLost)
    private val playbackDispatcher = worker.asCoroutineDispatcher()
    private val pendingSettings = Channel<SynthesisOptions>(Channel.CONFLATED)
    private val reading = (context.applicationContext as MorseApplication).reading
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
            for (pair in pendingSettings) {
                try {
                    settings.save(pair)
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
        worker.execute {
            // A service-first launch must also construct the library (including Room recovery) here.
            catalog.prepareRepair = { book, text ->
                val history = loadReading(listOf(book), reading) { text(it.chapter) }
                check(history.historyStatus == HistoryStatus.Loaded) { "Reading history unavailable" }
                fun() { worker.execute { controller.restoreRepaired(history) } }
            }
            try {
                catalog.finishPendingDeletes(reading::deleteBook)
            } catch (e: Exception) {
                Log.w("PlaybackRuntime", "Couldn’t finish pending book deletion", e)
            }
            controller.restore(loadReading(books, reading) {
                catalog.loadChapterText(it.book, it.chapter)
            }, settings = runBlocking { settings.load() })
        }
    }

    private fun focusLost(focus: android.media.AudioFocusRequest) {
        worker.execute { if (audio.owns(focus)) controller.pause() }
    }

    override suspend fun preview(chapter: ChapterKey, offset: Int): ChapterPassage =
        withContext(playbackDispatcher) { controller.preview(chapter, offset) }

    override fun select(chapter: ChapterKey) {
        request.incrementAndGet()
        worker.execute { if (books.any { it.id == chapter.book }) controller.select(chapter) }
    }

    override fun setRead(chapter: ChapterKey, read: Boolean) {
        val ticket = request.get()
        worker.execute {
            if (books.none { it.id == chapter.book }) return@execute
            if (controller.state.selected == chapter) {
                // Cancel a pending Play for this selection while preserving a later explicit Play.
                request.compareAndSet(ticket, ticket + 1)
            }
            try {
                controller.setRead(chapter, read)
            } catch (error: RuntimeException) {
                Log.w("PlaybackRuntime", "Couldn’t save chapter status", error)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Chapter status couldn’t be saved", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    suspend fun deleteBook(id: String) = withContext(playbackDispatcher) {
        if (controller.state.selected?.book == id) controller.pause()
        try {
            catalog.delete(id) { reading.deleteBook(id) }
        } catch (error: Exception) {
            if (catalog.contains(id)) throw error
            Log.w("PlaybackRuntime", "Book deletion pending recovery", error)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, "Deletion incomplete. Will retry at startup.", Toast.LENGTH_LONG).show()
            }
        }
        controller.forgetBook(id)
    }

    fun nextRequest() = request.incrementAndGet()

    override fun requestPlay(chapter: ChapterKey) {
        val ticket = nextRequest()
        worker.execute { if (books.any { it.id == chapter.book }) controller.select(chapter) }
        context.startForegroundService(Intent(context, PlaybackService::class.java)
            .putExtra("request", ticket)
            .putExtra("book", chapter.book).putExtra("chapter", chapter.chapter))
    }

    override fun adjustSettings(wpmDelta: Int, toneDelta: Int) {
        worker.execute {
            val old = controller.state.settings
            val updated = old.copy(wpm = (old.wpm + wpmDelta).coerceIn(5, 100),
                toneHz = (old.toneHz + toneDelta).coerceIn(300, 1200))
            if (updated != old) {
                controller.changeSettings(updated)
                pendingSettings.trySend(updated)
            }
        }
    }

    override fun pause() {
        request.incrementAndGet()
        worker.execute { controller.pause() }
    }

    override fun next(source: ChapterKey) {
        val ticket = request.get()
        worker.execute {
            if (controller.state.selected == source) {
                tickSession = controller.next(source)
                if (controller.state.selected != source) request.compareAndSet(ticket, ticket + 1)
            }
        }
    }

    override fun restart() {
        request.incrementAndGet()
        worker.execute { tickSession = controller.restart() }
    }

    @Synchronized
    override fun seek(chapter: ChapterKey, sourceOffset: Int): Long {
        val id = ++nextSeekId
        worker.execute { tickSession = controller.seek(chapter, sourceOffset, id) }
        return id
    }

    fun start(ticket: Long, chapter: ChapterKey?, owner: PlaybackService, stopped: () -> Unit) {
        worker.execute {
            // A notification Play has no chapter. Restoration runs first on this worker.
            val selected = controller.state.selected
            if (request.get() != ticket || selected == null || (chapter != null && selected != chapter)) {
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
        worker.execute {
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
            val ticket = if (intent?.action == PlaybackMedia.PLAY) playback.nextRequest()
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
