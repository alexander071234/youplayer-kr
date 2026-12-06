package com.youplayer.kr.service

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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.youplayer.kr.MainActivity
import com.youplayer.kr.R
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * YouPlayer KR v5 포그라운드 미디어 서비스:
 * 1) 영상을 일시정지하고 홈/다른 앱으로 나가도 상단 '미디어 출력' 패널에 흔적(세션)이 계속 유지됩니다.
 * 2) 현재 재생 중인 유튜브 영상의 고화질 썸네일(hqdefault.jpg)을 자동으로 받아와 미디어 출력 배경/아이콘에 표시합니다.
 * 3) 미디어 출력 창 및 블루투스 기기에서 [이전 영상(⏮)] · [재생/멈춤(⏯)] · [다음 영상(⏭)]을 완벽 지원합니다.
 * 4) 초저지연(WIFI_MODE_FULL_LOW_LATENCY) 와이파이 락으로 버퍼링 속도를 극대화합니다.
 */
class PlaybackForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var mediaSession: MediaSessionCompat? = null

    private var currentTitle: String = "YouPlayer 미디어"
    private var currentChannel: String = "YouPlayer KR"
    private var currentVideoUrl: String = ""
    private var currentVideoId: String = ""
    private var currentThumbnailBitmap: Bitmap? = null
    private var isPlaying: Boolean = true
    private var currentPositionMs: Long = 0L
    private var currentDurationMs: Long = 0L

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OR_UPDATE -> {
                currentTitle = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: currentTitle
                currentChannel = intent.getStringExtra(EXTRA_CHANNEL)?.takeIf { it.isNotBlank() } ?: currentChannel
                val newUrl = intent.getStringExtra(EXTRA_VIDEO_URL) ?: currentVideoUrl
                isPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, true)
                val posMs = intent.getLongExtra(EXTRA_POSITION_MS, -1L)
                val durMs = intent.getLongExtra(EXTRA_DURATION_MS, -1L)
                if (posMs >= 0L) currentPositionMs = posMs
                if (durMs >= 0L) currentDurationMs = durMs

                val newVideoId = extractYoutubeVideoId(newUrl)
                val videoIdChanged = newVideoId.isNotBlank() && newVideoId != currentVideoId
                currentVideoUrl = newUrl
                if (newVideoId.isNotBlank()) {
                    currentVideoId = newVideoId
                }

                syncLocksForPlayback(isPlaying)
                updateMediaSessionState()
                startForegroundCompat(buildNotification())

                if (videoIdChanged || (currentThumbnailBitmap == null && currentVideoId.isNotBlank())) {
                    fetchVideoThumbnailAsync(currentVideoId)
                }
            }
            ACTION_TOGGLE_PLAY -> {
                sendCommandToActivity(CMD_TOGGLE_PLAY)
            }
            ACTION_PREV_VIDEO -> {
                sendCommandToActivity(CMD_PREV_VIDEO)
            }
            ACTION_NEXT_VIDEO -> {
                sendCommandToActivity(CMD_NEXT_VIDEO)
            }
            ACTION_STOP -> {
                sendCommandToActivity(CMD_PAUSE_ONLY)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "YouPlayerKRMediaSessionV5").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    sendCommandToActivity(CMD_TOGGLE_PLAY)
                }

                override fun onPause() {
                    sendCommandToActivity(CMD_TOGGLE_PLAY)
                }

                override fun onSkipToPrevious() {
                    sendCommandToActivity(CMD_PREV_VIDEO)
                }

                override fun onSkipToNext() {
                    sendCommandToActivity(CMD_NEXT_VIDEO)
                }

                override fun onStop() {
                    sendCommandToActivity(CMD_PAUSE_ONLY)
                }

                override fun onSeekTo(pos: Long) {
                    currentPositionMs = pos.coerceAtLeast(0L)
                    updateMediaSessionState()
                    val broadcast = Intent(BROADCAST_MEDIA_CONTROL).apply {
                        setPackage(packageName)
                        putExtra(EXTRA_COMMAND, CMD_SEEK_TO)
                        putExtra(EXTRA_SEEK_POSITION_MS, currentPositionMs)
                    }
                    sendBroadcast(broadcast)
                }
            })
            isActive = true
        }
    }

    private fun updateMediaSessionState() {
        val state = if (isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            // 일시정지 상태에서도 미디어 출력 패널에 계속 남아 있도록 STATE_PAUSED 유지 & isActive = true 유지
            PlaybackStateCompat.STATE_PAUSED
        }

        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SEEK_TO or
                        PlaybackStateCompat.ACTION_STOP
            )
            .setState(
                state,
                if (currentDurationMs > 0L) currentPositionMs else PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN,
                if (isPlaying) 1.0f else 0f
            )
            .build()

        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentChannel)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "YouPlayer KR")

        if (currentDurationMs > 0L) {
            metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs)
        }

        currentThumbnailBitmap?.let { bmp ->
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bmp)
            metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp)
        }

        mediaSession?.isActive = true
        mediaSession?.setPlaybackState(playbackState)
        mediaSession?.setMetadata(metadataBuilder.build())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPending = buildServiceActionPendingIntent(ACTION_PREV_VIDEO, 101)
        val playPausePending = buildServiceActionPendingIntent(ACTION_TOGGLE_PLAY, 102)
        val nextPending = buildServiceActionPendingIntent(ACTION_NEXT_VIDEO, 103)
        val stopPending = buildServiceActionPendingIntent(ACTION_STOP, 104)

        val playPauseIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseLabel = if (isPlaying) "일시정지" else "재생"
        val statusSuffix = if (isPlaying) "재생 중" else "일시정지됨"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(currentTitle)
            .setContentText("$currentChannel · $statusSuffix")
            .setSubText("YouPlayer KR")
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(stopPending)
            // 영상을 멈추고 나와도 미디어 출력에 계속 남아 있도록 ongoing 유지
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_skip_previous, "이전 영상", prevPending)
            .addAction(playPauseIcon, playPauseLabel, playPausePending)
            .addAction(R.drawable.ic_skip_next, "다음 영상", nextPending)
            .addAction(R.drawable.ic_close, "닫기", stopPending)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        currentThumbnailBitmap?.let { bmp ->
            builder.setLargeIcon(bmp)
        }

        return builder.build()
    }

    /**
     * 유튜브 영상 ID로부터 고화질 썸네일(hqdefault.jpg)을 비동기로 다운로드하여
     * 안드로이드 미디어 출력(Media Output) 카드에 앨범 아트로 즉시 반영합니다.
     */
    private fun fetchVideoThumbnailAsync(videoId: String) {
        if (videoId.isBlank()) return
        bgExecutor.execute {
            try {
                val thumbUrl = URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
                val conn = (thumbUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    doInput = true
                    connect()
                }
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (bmp != null && videoId == currentVideoId) {
                        currentThumbnailBitmap = bmp
                        mainHandler.post {
                            updateMediaSessionState()
                            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            nm.notify(NOTIFICATION_ID, buildNotification())
                        }
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun extractYoutubeVideoId(url: String): String {
        if (url.isBlank()) return ""
        val vMatch = Regex("""[?&]v=([a-zA-Z0-9_-]{11})""").find(url)
        if (vMatch != null) return vMatch.groupValues[1]

        val shortMatch = Regex("""(?:youtu\.be/|/shorts/|/embed/)([a-zA-Z0-9_-]{11})""").find(url)
        if (shortMatch != null) return shortMatch.groupValues[1]

        return ""
    }

    private fun buildServiceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackForegroundService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun sendCommandToActivity(command: String) {
        val broadcast = Intent(BROADCAST_MEDIA_CONTROL).apply {
            setPackage(packageName)
            putExtra(EXTRA_COMMAND, command)
        }
        sendBroadcast(broadcast)
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun syncLocksForPlayback(playing: Boolean) {
        if (playing) {
            acquireLocksForFastBuffering()
        } else {
            releaseLocks()
        }
    }

    private fun acquireLocksForFastBuffering() {
        try {
            if (wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "YouPlayerKR::BackgroundPlaybackWakeLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(
                    lockMode,
                    "YouPlayerKR::LowLatencyBufferingWifiLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseLocks()
        currentThumbnailBitmap = null
        bgExecutor.shutdownNow()
        mediaSession?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "youplayer_kr_media_channel"
        private const val NOTIFICATION_ID = 2026

        const val ACTION_START_OR_UPDATE = "com.youplayer.kr.action.START_OR_UPDATE"
        const val ACTION_TOGGLE_PLAY = "com.youplayer.kr.action.TOGGLE_PLAY"
        const val ACTION_PREV_VIDEO = "com.youplayer.kr.action.PREV_VIDEO"
        const val ACTION_NEXT_VIDEO = "com.youplayer.kr.action.NEXT_VIDEO"
        const val ACTION_STOP = "com.youplayer.kr.action.STOP"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CHANNEL = "extra_channel"
        const val EXTRA_VIDEO_URL = "extra_video_url"
        const val EXTRA_IS_PLAYING = "extra_is_playing"
        const val EXTRA_POSITION_MS = "extra_position_ms"
        const val EXTRA_DURATION_MS = "extra_duration_ms"
        const val EXTRA_SEEK_POSITION_MS = "extra_seek_position_ms"

        const val BROADCAST_MEDIA_CONTROL = "com.youplayer.kr.broadcast.MEDIA_CONTROL"
        const val EXTRA_COMMAND = "extra_command"
        const val CMD_TOGGLE_PLAY = "cmd_toggle_play"
        const val CMD_PAUSE_ONLY = "cmd_pause_only"
        const val CMD_PREV_VIDEO = "cmd_prev_video"
        const val CMD_NEXT_VIDEO = "cmd_next_video"
        const val CMD_AUDIO_ONLY_BG = "cmd_audio_only_bg"
        const val CMD_SEEK_TO = "cmd_seek_to"
    }
}
