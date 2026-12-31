package com.github.danieladams456.morsebook.app.playback

import android.app.Notification
import com.github.danieladams456.morsebook.app.data.Book
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState as SystemState
import com.github.danieladams456.morsebook.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Lock-screen controls follow `lastPlayed`, reflecting an in-flight `activeChapter` during startup. */
internal class PlaybackMedia(
    private val context: Context,
    private val controls: PlaybackControls,
    private val lookupBook: (String) -> Book?
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val activity = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE)
    private val session = MediaSession(context, "MorseBook").apply {
        setSessionActivity(activity)
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                controls.state.value.let { (it.activeChapter ?: it.lastPlayed)?.let(controls::requestPlay) }
            }
            override fun onPause() = controls.pause()
        })
        isActive = true
    }

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW))
        CoroutineScope(Dispatchers.Main.immediate).launch {
            controls.state.map { (it.activeChapter ?: it.lastPlayed) to it.phase }.distinctUntilChanged().collect { (key, phase) ->
                applyState(key, phase)
            }
        }
    }

    /** Re-aligns the notification and MediaSession with live playback state after a foreground start ends. */
    fun sync() {
        val state = controls.state.value
        applyState(state.activeChapter ?: state.lastPlayed, state.phase)
    }

    private fun applyState(key: ChapterKey?, phase: Phase) {
        if (key != null) {
            post(key, phase)
        } else {
            manager.cancel(ID)
            session.setMetadata(null)
            session.setPlaybackState(null)
        }
    }

    // MediaSession notifications are exempt from Android 13 notification permission.
    @android.annotation.SuppressLint("NotificationPermission")
    private fun post(key: ChapterKey, phase: Phase) = manager.notify(ID, notification(key, phase))

    fun notification(key: ChapterKey?, phase: Phase): Notification {
        // The foreground notification can precede library recovery on a cold start.
        val book = if (controls.state.value.historyStatus == HistoryStatus.Loading) null
            else key?.book?.let(lookupBook)
        val chapter = book?.chapters?.firstOrNull { it.id == key?.chapter }
        val title = chapter?.title ?: context.applicationInfo.loadLabel(context.packageManager).toString()
        val album = book?.title
        val artist = formatMediaArtist(book)
        val active = phase != Phase.Paused
        val icon = if (active) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val label = if (active) "Pause" else "Play"
        val intent = Intent(context, PlaybackService::class.java).setAction(if (active) PAUSE else PLAY)
        val action = if (active) PendingIntent.getService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            else PendingIntent.getForegroundService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, album).build())
        session.setPlaybackState(SystemState.Builder()
            .setActions(SystemState.ACTION_PLAY or SystemState.ACTION_PAUSE or SystemState.ACTION_PLAY_PAUSE)
            .setState(if (active) SystemState.STATE_PLAYING else SystemState.STATE_PAUSED,
                SystemState.PLAYBACK_POSITION_UNKNOWN, if (active) 1f else 0f).build())
        return Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title).setContentText(artist).setContentIntent(activity)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0))
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, icon), label, action).build())
            .setOnlyAlertOnce(true).setOngoing(active).build()
    }

    companion object {
        const val ID = 1
        const val PLAY = "morsebook.play"
        const val PAUSE = "morsebook.pause"
        private const val CHANNEL = "playback"
    }
}

internal fun formatMediaArtist(book: Book?): String? {
    if (book == null) return null
    val author = book.compactAuthors
    return if (author.isNotBlank()) "${book.title} · $author" else book.title
}
