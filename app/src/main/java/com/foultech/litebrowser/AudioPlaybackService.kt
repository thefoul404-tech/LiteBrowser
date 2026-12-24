package com.foultech.litebrowser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

class AudioPlaybackService : Service() {
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private val queue = mutableListOf<Uri>()
    private var currentIndex = 0
    private var currentTitle = "LiteBrowser Music"
    private var isPreparing = false
    private var isPlaying = false

    companion object {
        const val ACTION_SET_QUEUE = "com.foultech.litebrowser.SET_AUDIO_QUEUE"
        const val ACTION_ADD_QUEUE = "com.foultech.litebrowser.ADD_AUDIO_QUEUE"
        const val ACTION_PLAY_URI = "com.foultech.litebrowser.PLAY_AUDIO_URI"
        const val EXTRA_URI = "audio_uri"
        const val EXTRA_INDEX = "audio_index"
        const val ACTION_PLAY = "com.foultech.litebrowser.AUDIO_PLAY"
        const val ACTION_PAUSE = "com.foultech.litebrowser.AUDIO_PAUSE"
        const val ACTION_NEXT = "com.foultech.litebrowser.AUDIO_NEXT"
        const val ACTION_PREVIOUS = "com.foultech.litebrowser.AUDIO_PREVIOUS"
        const val ACTION_STOP = "com.foultech.litebrowser.AUDIO_STOP"
        const val EXTRA_URIS = "audio_uris"
        private const val CHANNEL_ID = "litebrowser_audio"
        private const val NOTIFICATION_ID = 2401
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val playlistPrefs = getSharedPreferences("audio_playlist", MODE_PRIVATE)
        val savedQueue = playlistPrefs.getString("queue_json", null)
        if (!savedQueue.isNullOrBlank()) {
            try {
                val array = org.json.JSONArray(savedQueue)
                for (i in 0 until array.length()) {
                    val value = array.optString(i)
                    if (value.isNotBlank()) queue.add(Uri.parse(value))
                }
            } catch (_: Exception) { }
        } else {
            playlistPrefs.getStringSet("queue", emptySet())?.forEach { raw ->
                try { queue.add(Uri.parse(raw)) } catch (_: Exception) { }
            }
        }
        currentIndex = getSharedPreferences("audio_playlist", MODE_PRIVATE)
            .getInt("current_index", 0).coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        session = MediaSession(this, "LiteBrowserAudio").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = stopPlayback()
                override fun onSkipToNext() = playNext()
                override fun onSkipToPrevious() = playPrevious()
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incomingAction = intent?.action
        if (incomingAction != ACTION_STOP && incomingAction != null) {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        when (incomingAction) {
            ACTION_SET_QUEUE -> {
                val items = intent.getParcelableArrayListExtra<Uri>(EXTRA_URIS)
                if (!items.isNullOrEmpty()) {
                    queue.clear()
                    queue.addAll(items)
                    currentIndex = 0
                    startForeground(NOTIFICATION_ID, buildNotification())
                    prepareCurrent()
                }
            }
            ACTION_PLAY_URI -> {
                val items = intent?.getParcelableArrayListExtra<Uri>(EXTRA_URIS)
                if (!items.isNullOrEmpty()) {
                    queue.clear()
                    queue.addAll(items)
                    currentIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, queue.lastIndex)
                    persistQueue()
                    prepareCurrent()
                } else {
                    val rawUri = intent?.getStringExtra(EXTRA_URI)
                    val uri = rawUri?.let { Uri.parse(it) }
                    if (uri != null) {
                        queue.clear()
                        queue.add(uri)
                        currentIndex = 0
                        persistQueue()
                        prepareCurrent()
                    }
                }
            }
            ACTION_ADD_QUEUE -> {
                val items = intent.getParcelableArrayListExtra<Uri>(EXTRA_URIS)
                if (!items.isNullOrEmpty()) {
                    val wasEmpty = queue.isEmpty()
                    queue.addAll(items)
                    persistQueue()
                    if (wasEmpty) {
                        currentIndex = 0
                        startForeground(NOTIFICATION_ID, buildNotification())
                        prepareCurrent()
                    } else {
                        updateNotification()
                    }
                }
            }
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_NEXT -> playNext()
            ACTION_PREVIOUS -> playPrevious()
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun prepareCurrent() {
        if (queue.isEmpty() || currentIndex !in queue.indices) return
        releasePlayer()
        val uri = queue[currentIndex]
        currentTitle = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() } ?: ("Audio " + (currentIndex + 1))
        isPreparing = true
        isPlaying = false
        updateSessionState(PlaybackState.STATE_BUFFERING)
        updateNotification()
        player = MediaPlayer().apply {
            try {
                setWakeMode(this@AudioPlaybackService, PowerManager.PARTIAL_WAKE_LOCK)
            } catch (_: SecurityException) {
                // Playback remains available even if the device denies wake-lock access.
            }
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            setOnPreparedListener { preparedPlayer ->
                isPreparing = false
                try {
                    preparedPlayer.start()
                    this@AudioPlaybackService.isPlaying = true
                    updateMetadata()
                    updateSessionState(PlaybackState.STATE_PLAYING)
                    updateNotification()
                } catch (error: Exception) {
                    this@AudioPlaybackService.isPlaying = false
                    updateSessionState(PlaybackState.STATE_ERROR)
                    android.util.Log.e("LiteBrowserAudio", "Unable to start selected audio", error)
                    updateNotification()
                }
            }
            setOnCompletionListener { playNext() }
            setOnErrorListener { _, _, _ ->
                isPreparing = false
                this@AudioPlaybackService.isPlaying = false
                updateSessionState(PlaybackState.STATE_ERROR)
                updateNotification()
                true
            }
            try {
                setDataSource(this@AudioPlaybackService, uri)
                prepareAsync()
            } catch (error: Exception) {
                isPreparing = false
                this@AudioPlaybackService.isPlaying = false
                updateSessionState(PlaybackState.STATE_ERROR)
                android.util.Log.e("LiteBrowserAudio", "Unable to prepare selected audio: $uri", error)
                updateNotification()
            }
        }
    }

    private fun play() {
        if (player == null) {
            if (queue.isNotEmpty()) prepareCurrent()
            return
        }
        if (isPreparing) return
        try {
            player?.start()
            isPlaying = true
            updateSessionState(PlaybackState.STATE_PLAYING)
            updateNotification()
        } catch (_: Exception) { prepareCurrent() }
    }

    private fun pause() {
        try { if (player?.isPlaying == true) player?.pause() } catch (_: Exception) {}
        isPlaying = false
        updateSessionState(PlaybackState.STATE_PAUSED)
        updateNotification()
    }

    private fun playNext() {
        if (queue.isEmpty()) return
        if (currentIndex < queue.lastIndex) {
            currentIndex++
            prepareCurrent()
        } else {
            when (getPlaybackMode()) {
                1 -> prepareCurrent()
                2 -> {
                    currentIndex = 0
                    prepareCurrent()
                }
                else -> {
                    pause()
                    try { player?.seekTo(0) } catch (_: Exception) {}
                }
            }
        }
    }

    private fun getPlaybackMode(): Int =
        getSharedPreferences("audio_playlist", MODE_PRIVATE)
            .getInt("play_mode", 0).coerceIn(0, 2)

    private fun playPrevious() {
        if (queue.isEmpty()) return
        val position = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        if (position > 3000) {
            try { player?.seekTo(0) } catch (_: Exception) {}
        } else if (currentIndex > 0) {
            currentIndex--
            prepareCurrent()
        } else {
            try { player?.seekTo(0) } catch (_: Exception) {}
        }
    }

    private fun stopPlayback() {
        releasePlayer()
        queue.clear()
        persistQueue()
        isPlaying = false
        updateSessionState(PlaybackState.STATE_STOPPED)
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun updateMetadata() {
        session?.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "LiteBrowser").build()
        )
    }

    private fun updateSessionState(state: Int) {
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP
        val position = try { player?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
        session?.setPlaybackState(
            PlaybackState.Builder().setActions(actions)
                .setState(state, position, if (isPlaying) 1f else 0f, SystemClock.elapsedRealtime())
                .build()
        )
    }

    private fun updateNotification() {
        updateMetadata()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
            else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(currentTitle)
            .setContentText(if (isPreparing) "Menyiapkan audio…" else if (isPlaying) "Sedang diputar" else "Dijeda")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying || isPreparing)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_previous, "Sebelumnya", actionPendingIntent(ACTION_PREVIOUS, 1)).build())
            .addAction(Notification.Action.Builder(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Jeda" else "Putar", actionPendingIntent(if (isPlaying) ACTION_PAUSE else ACTION_PLAY, 2)
            ).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Berikutnya", actionPendingIntent(ACTION_NEXT, 3)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, AudioPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Pemutar Musik", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Kontrol pemutaran audio LiteBrowser"
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun persistQueue() {
        val array = org.json.JSONArray()
        queue.forEach { array.put(it.toString()) }
        getSharedPreferences("audio_playlist", MODE_PRIVATE).edit()
            .putString("queue_json", array.toString()).apply()
    }

    private fun releasePlayer() {
        try { player?.reset() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    override fun onDestroy() {
        persistQueue()
        releasePlayer()
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
