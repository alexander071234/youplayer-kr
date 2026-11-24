package com.youplayer.kr.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.youplayer.kr.MainActivity
import com.youplayer.kr.R

/**
 * 화면을 끄거나 다른 앱을 사용할 때도 오디오/미디어 스트림이 끊기지 않도록 유지하는
 * Android ForegroundService (미디어 재생 알림바 컨트롤러 & WakeLock 연동).
 */
class PlaybackForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var mediaSession: MediaSessionCompat? = null

    private var currentTitle: String = "YouPlayer 백그라운드 재생"
    private var currentChannel: String = "화면 꺼짐 재생 활성화됨"
    private var isPlaying: Boolean = true

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initMediaSession()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OR_UPDATE -> {
                currentTitle = intent.getStringExtra(EXTRA_TITLE) ?: currentTitle
                currentChannel = intent.getStringExtra(EXTRA_CHANNEL) ?: currentChannel
                isPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, true)
                updateMediaSessionState()
                startForegroundCompat(buildNotification())
            }
            ACTION_TOGGLE_PLAY -> {
                sendCommandToActivity(CMD_TOGGLE_PLAY)
            }
            ACTION_REWIND -> {
                sendCommandToActivity(CMD_REWIND_10)
            }
            ACTION_FAST_FORWARD -> {
                sendCommandToActivity(CMD_FORWARD_10)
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
        mediaSession = MediaSessionCompat(this, "YouPlayerKRMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    sendCommandToActivity(CMD_TOGGLE_PLAY)
                }

                override fun onPause() {
                    sendCommandToActivity(CMD_TOGGLE_PLAY)
                }

                override fun onSkipToPrevious() {
                    sendCommandToActivity(CMD_REWIND_10)
                }

                override fun onSkipToNext() {
                    sendCommandToActivity(CMD_FORWARD_10)
                }
            })
            isActive = true
        }
    }

    private fun updateMediaSessionState() {
        val state = if (isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }

        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT
            )
            .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
            .build()

        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentChannel)
            .build()

        mediaSession?.setPlaybackState(playbackState)
        mediaSession?.setMetadata(metadata)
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

        val rewindPending = buildServiceActionPendingIntent(ACTION_REWIND, 101)
        val playPausePending = buildServiceActionPendingIntent(ACTION_TOGGLE_PLAY, 102)
        val forwardPending = buildServiceActionPendingIntent(ACTION_FAST_FORWARD, 103)
        val stopPending = buildServiceActionPendingIntent(ACTION_STOP, 104)

        val playPauseIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseLabel = if (isPlaying) "일시정지" else "재생"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(currentTitle)
            .setContentText("$currentChannel · 백그라운드 재생 중")
            .setSubText("YouPlayer KR")
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(stopPending)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_back, "-10초", rewindPending)
            .addAction(playPauseIcon, playPauseLabel, playPausePending)
            .addAction(R.drawable.ic_play, "+10초", forwardPending)
            .addAction(R.drawable.ic_close, "종료", stopPending)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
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

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "YouPlayerKR::BackgroundPlaybackWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L) // 최대 6시간 연속 백그라운드 스트리밍 보호
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "YouPlayerKR::BackgroundWifiLock"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        }
        mediaSession?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "youplayer_kr_media_channel"
        private const val NOTIFICATION_ID = 2026

        const val ACTION_START_OR_UPDATE = "com.youplayer.kr.action.START_OR_UPDATE"
        const val ACTION_TOGGLE_PLAY = "com.youplayer.kr.action.TOGGLE_PLAY"
        const val ACTION_REWIND = "com.youplayer.kr.action.REWIND"
        const val ACTION_FAST_FORWARD = "com.youplayer.kr.action.FAST_FORWARD"
        const val ACTION_STOP = "com.youplayer.kr.action.STOP"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CHANNEL = "extra_channel"
        const val EXTRA_IS_PLAYING = "extra_is_playing"

        const val BROADCAST_MEDIA_CONTROL = "com.youplayer.kr.broadcast.MEDIA_CONTROL"
        const val EXTRA_COMMAND = "extra_command"
        const val CMD_TOGGLE_PLAY = "cmd_toggle_play"
        const val CMD_PAUSE_ONLY = "cmd_pause_only"
        const val CMD_REWIND_10 = "cmd_rewind_10"
        const val CMD_FORWARD_10 = "cmd_forward_10"
    }
}
