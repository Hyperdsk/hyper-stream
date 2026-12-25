package com.lagradost.cloudstream4.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.player.MediaCommands
import com.lagradost.cloudstream4.desktop.player.MediaControls
import com.lagradost.cloudstream4.desktop.player.NowPlaying

/**
 * Headset buttons, Bluetooth and car controls, Google Assistant, and on phones the controls on the
 * lock screen and in the notifications. All of them go through one media session.
 */
class PlaybackControls(private val application: CloudStreamApplication) : MediaControls.Host {
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var commands: MediaCommands? = null
    private var artwork: Pair<String, Bitmap>? = null
    private var loading: String? = null
    internal var now: NowPlaying? = null
        private set
    /** Told of every change while it runs. */
    internal var service: PlaybackService? = null

    /**
     * Play, from outside the app. In the background the sound goes on, as with music; not on a TV,
     * where leaving the app means you're done.
     */
    private fun play() {
        if (Platform.isTv && !application.engine.inForeground) return
        application.engine.wakeUp()
        commands?.play()
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = play()
        override fun onPause() { commands?.pause() }
        override fun onStop() { commands?.pause() }
        override fun onSkipToNext() { commands?.next() }
        override fun onSkipToPrevious() { commands?.previous() }
        override fun onSeekTo(pos: Long) { commands?.seekTo(pos) }
        override fun onFastForward() { commands?.seekBy(now?.seekMs ?: 10_000) }
        override fun onRewind() { commands?.seekBy(-(now?.seekMs ?: 10_000)) }
    }

    override fun show(now: NowPlaying, commands: MediaCommands) {
        main.post {
            this.commands = commands
            this.now = now
            val session = session ?: MediaSession(application, "Hyper Stream").also {
                it.setCallback(callback, main)
                it.setSessionActivity(openApp(application))
                session = it
            }
            describe(session, now)
            if (!session.isActive) session.isActive = true
            loadArtwork(now)
            if (service != null) service?.update()
            else if (now.playing && !Platform.isTv && application.engine.inForeground) {
                // Started while the app is in front, as Android asks, so playing on from the lock screen works
                runCatching { ContextCompat.startForegroundService(application, Intent(application, PlaybackService::class.java)) }
            }
        }
    }

    private fun describe(session: MediaSession, now: NowPlaying) {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.subtitle)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (now.lengthMs > 0) now.lengthMs else -1)
                .apply { artwork?.takeIf { it.first == now.posterUrl }?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it.second) } }
                .build()
        )
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
        if (now.lengthMs > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (now.hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (now.hasPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(if (now.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, now.positionMs, if (now.playing) now.rate else 0f)
                .build()
        )
    }

    override fun hide() {
        main.post {
            now = null
            commands = null
            session?.release()
            session = null
            service?.finish()
        }
    }

    private fun loadArtwork(now: NowPlaying) {
        val url = now.posterUrl ?: return
        if (artwork?.first == url || loading == url) return
        loading = url
        Thread {
            val bitmap = runCatching {
                val bytes = MediaControls.poster(now) ?: return@runCatching null
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
                val scale = generateSequence(1) { it * 2 }.first { maxOf(size.outWidth, size.outHeight) / it <= 800 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = scale })
            }.getOrNull() ?: return@Thread
            main.post {
                artwork = url to bitmap
                val current = this.now ?: return@post
                session?.let { describe(it, current) }
                service?.update()
            }
        }.apply { isDaemon = true; name = "now-playing-poster" }.start()
    }

    internal fun notification(context: Context): Notification {
        val now = now
        fun action(icon: Int, label: String, id: String) = Notification.Action.Builder(
            Icon.createWithResource(context, icon), label,
            PendingIntent.getService(context, id.hashCode(), Intent(context, PlaybackService::class.java).setAction(id), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        val buttons = buildList {
            if (now?.hasPrevious == true) add(action(android.R.drawable.ic_media_previous, "Previous episode", PREVIOUS))
            add(if (now?.playing == true) action(android.R.drawable.ic_media_pause, "Pause", PAUSE) else action(android.R.drawable.ic_media_play, "Play", PLAY))
            if (now?.hasNext == true) add(action(android.R.drawable.ic_media_next, "Next episode", NEXT))
        }
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(now?.title ?: "Hyper Stream")
            .setContentText(now?.subtitle)
            .setLargeIcon(artwork?.takeIf { it.first == now?.posterUrl }?.second)
            .setContentIntent(openApp(context))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(now?.playing == true)
            .setShowWhen(false)
            .apply { buttons.forEach { addAction(it) } }
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(*buttons.indices.toList().toIntArray()).apply { session?.let { setMediaSession(it.sessionToken) } })
            .build()
    }

    internal fun perform(action: String?) {
        when (action) {
            PLAY -> play()
            PAUSE -> commands?.pause()
            NEXT -> commands?.next()
            PREVIOUS -> commands?.previous()
        }
    }

    internal companion object {
        const val CHANNEL = "playback"
        const val PLAY = "com.lagradost.cloudstream4.android.PLAY"
        const val PAUSE = "com.lagradost.cloudstream4.android.PAUSE"
        const val NEXT = "com.lagradost.cloudstream4.android.NEXT"
        const val PREVIOUS = "com.lagradost.cloudstream4.android.PREVIOUS"

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * Runs while a video is open on a phone or tablet, with its controls as a notification, so Android
 * lets the sound go on when Play is pressed on the lock screen. Ends with the player, or after a
 * while paused in the background.
 */
class PlaybackService : Service() {
    private val controls get() = (application as CloudStreamApplication).controls
    private val main = Handler(Looper.getMainLooper())
    private val idle = Runnable { if (!(application as CloudStreamApplication).engine.inForeground && controls.now?.playing != true) finish() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(PlaybackControls.CHANNEL, "Playing now", NotificationManager.IMPORTANCE_LOW))
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION, controls.notification(this),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
        } catch (e: Exception) {
            stopSelf()
            return
        }
        controls.service = this
        // The player closed in the moment this took to start
        if (controls.now == null) finish()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        controls.perform(intent?.action)
        return START_NOT_STICKY
    }

    fun update() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, controls.notification(this))
        main.removeCallbacks(idle)
        if (controls.now?.playing != true) main.postDelayed(idle, IDLE_MS)
    }

    /** Swiped away from Recents: nothing goes on playing unseen. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        controls.perform(PlaybackControls.PAUSE)
        finish()
    }

    fun finish() {
        controls.service = null
        main.removeCallbacks(idle)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        controls.service = null
        main.removeCallbacks(idle)
        super.onDestroy()
    }

    private companion object {
        const val NOTIFICATION = 1002
        const val IDLE_MS = 10 * 60_000L
    }
}
