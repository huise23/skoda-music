package com.skodamusic.app.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.skodamusic.app.MainActivity
import com.skodamusic.app.R
import com.skodamusic.app.observability.PostHogTracker
import com.skodamusic.app.overlay.OverlayController

class PlaybackService : Service(), OverlayController.Listener {
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var overlayController: OverlayController
    private lateinit var remoteControlBridge: RemoteControlClientBridge
    private var audioManager: AudioManager? = null
    private var hasAudioFocus: Boolean = false

    private var appInForeground: Boolean = true
    private var pausedByMute: Boolean = false
    private var lastExternalPauseAtMs: Long = 0L
    private var snapshot: PlaybackStateStore.Snapshot = PlaybackStateStore.Snapshot(
        trackTitle = "",
        trackId = "",
        isPlaying = false,
        hasActiveTrack = false,
        positionMs = 0L,
        durationMs = 0L
    )

    private val carWakeupReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            Log.i(LOG_TAG, "Car wakeup broadcast received in PlaybackService: $action")
            if (action == "com.yunos.action.accstat" && intent.getIntExtra("state", -1) == 0) {
                return
            }
            stateStore.setOverlayDismissedByUser(false)
            appInForeground = false
            updatePresentation()
            com.skodamusic.app.bridge.CarBridgeManager.start(applicationContext)
            com.skodamusic.app.net.CarWifiAutoReconnectManager.onWakeup(applicationContext)
        }
    }
    private val muteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PlaybackActions.ACTION_YECON_VOLUME_MUTE) {
                return
            }
            val muted = intent.getBooleanExtra(PlaybackActions.EXTRA_YECON_MUTE, false)
            handleCarMuteChanged(muted)
        }
    }
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.i(LOG_TAG, "audio focus loss ignored in service focusChange=$focusChange")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(LOG_TAG, "audio focus transient loss ignored in service focusChange=$focusChange")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(applicationContext)
        overlayController = OverlayController(applicationContext, this)
        remoteControlBridge = RemoteControlClientBridge(applicationContext)
        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        remoteControlBridge.register()
        snapshot = stateStore.readSnapshot()
        ensureNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        com.skodamusic.app.bridge.CarBridgeManager.start(applicationContext)
        com.skodamusic.app.bridge.CarBridgeHeartbeatManager.start(applicationContext)

        val wakeupFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction("autochips.intent.action.QB_POWERON")
            addAction("autochips.intent.action.QB_PREPOWERON")
            addAction("com.autochips.quickboot.poweron")
            addAction("com.yecon.action.ACC_ON")
            addAction("com.yecon.action.RESUME_APPS")
            addAction("com.yecon.action.YECON_BOOT_COMPLETED")
            addAction(PlaybackActions.ACTION_YECON_MCU_STARTUP_DONE)
            addAction(PlaybackActions.ACTION_YECON_SYSTEM_READY)
            addAction("com.yunos.action.accstat")
        }
        registerReceiver(carWakeupReceiver, wakeupFilter)
        registerReceiver(muteReceiver, IntentFilter(PlaybackActions.ACTION_YECON_VOLUME_MUTE))
        com.skodamusic.app.net.CarWifiAutoReconnectManager.onNetworkStateChanged = { isConnected ->
            overlayController.updateWifiState(isConnected)
        }
        com.skodamusic.app.net.CarWifiAutoReconnectManager.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null,
            PlaybackActions.ACTION_SERVICE_INIT -> {
                if (intent?.getBooleanExtra(PlaybackActions.EXTRA_START_IN_BACKGROUND, false) == true) {
                    appInForeground = false
                    overlayController.setCollapsed(false)
                }
                updatePresentation()
            }
            PlaybackActions.ACTION_APP_FOREGROUND -> {
                appInForeground = true
                stateStore.setOverlayDismissedByUser(false)
                overlayController.setCollapsed(true)
                overlayController.hide()
                updatePresentation()
            }
            PlaybackActions.ACTION_APP_BACKGROUND -> {
                appInForeground = false
                overlayController.setCollapsed(false)
                updatePresentation()
            }
            PlaybackActions.ACTION_STATE_UPDATE -> {
                val title = intent.getStringExtra(PlaybackActions.EXTRA_TRACK_TITLE).orEmpty()
                val lyric = intent.getStringExtra(PlaybackActions.EXTRA_CURRENT_LYRIC).orEmpty()
                val artist = intent.getStringExtra(PlaybackActions.EXTRA_ARTIST).orEmpty()
                val newIsPlaying = intent.getBooleanExtra(PlaybackActions.EXTRA_IS_PLAYING, false)
                val wasPlaying = snapshot.isPlaying
                if (newIsPlaying) {
                    pausedByMute = false
                    lastExternalPauseAtMs = 0L
                } else if (wasPlaying && !stateStore.isUserPaused()) {
                    lastExternalPauseAtMs = SystemClock.elapsedRealtime()
                }
                snapshot = PlaybackStateStore.Snapshot(
                    trackTitle = title,
                    trackId = intent.getStringExtra(PlaybackActions.EXTRA_TRACK_ID).orEmpty(),
                    isPlaying = newIsPlaying,
                    hasActiveTrack = intent.getBooleanExtra(PlaybackActions.EXTRA_HAS_ACTIVE_TRACK, false),
                    positionMs = intent.getLongExtra(PlaybackActions.EXTRA_POSITION_MS, 0L).coerceAtLeast(0L),
                    durationMs = intent.getLongExtra(PlaybackActions.EXTRA_DURATION_MS, 0L).coerceAtLeast(0L),
                    currentLyric = lyric,
                    artist = artist
                )
                stateStore.saveSnapshot(snapshot)
                updatePresentation()
            }
            PlaybackActions.ACTION_CMD_PLAY_PAUSE,
            PlaybackActions.ACTION_CMD_PLAY,
            PlaybackActions.ACTION_CMD_PAUSE,
            PlaybackActions.ACTION_CMD_NEXT,
            PlaybackActions.ACTION_CMD_PREV -> {
                dispatchCommand(intent)
                updatePresentation()
            }
            else -> {
                updatePresentation()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        abandonAudioFocusIfHeld()
        overlayController.destroy()
        remoteControlBridge.release()
        runCatching { unregisterReceiver(carWakeupReceiver) }
        runCatching { unregisterReceiver(muteReceiver) }
        com.skodamusic.app.net.CarWifiAutoReconnectManager.onNetworkStateChanged = null
        com.skodamusic.app.net.CarWifiAutoReconnectManager.release()
        com.skodamusic.app.bridge.CarBridgeHeartbeatManager.stop()
        com.skodamusic.app.bridge.CarBridgeManager.stop()
        super.onDestroy()
    }

    override fun onCommand(action: String) {
        val cmdIntent = Intent(this, PlaybackService::class.java)
            .setAction(action)
            .putExtra(PlaybackActions.EXTRA_CMD_SOURCE, PlaybackActions.CMD_SOURCE_OVERLAY)
        startService(cmdIntent)
    }

    override fun onDismissByUser() {
        stateStore.setOverlayDismissedByUser(true)
    }

    override fun onTrackTitleClicked() {
        appInForeground = true
        overlayController.setCollapsed(true)
        overlayController.hide()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching {
            startActivity(intent)
        }
    }

    private fun updatePresentation() {
        remoteControlBridge.updatePlaybackState(snapshot.isPlaying)
        remoteControlBridge.updateMetadata(snapshot.trackTitle)
        updateAudioFocus(snapshot.isPlaying && snapshot.hasActiveTrack)
        startForeground(NOTIFICATION_ID, buildNotification())
        if (appInForeground) {
            overlayController.setCollapsed(true)
            overlayController.hide()
            return
        }
        // Always show the floating window whenever the app is not in the foreground,
        // ensuring the driver has a constant single-click portal to enter the app
        // regardless of whether music is playing or a playlist has finished loading.
        if (!overlayController.show(snapshot)) {
            overlayController.hide()
        } else {
            overlayController.update(snapshot)
        }
    }

    private fun dispatchCommand(intent: Intent) {
        val action = intent.action.orEmpty()
        if (action.isBlank()) {
            return
        }
        val source = intent.getStringExtra(PlaybackActions.EXTRA_CMD_SOURCE)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: PlaybackActions.CMD_SOURCE_SERVICE
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "background_command_received",
            properties = mapOf(
                "action" to action,
                "source" to source
            )
        )
        val result = PlaybackControlBus.dispatchWithResult(
            action = action,
            source = source,
            allowToast = false
        )
        stateStore.saveCommandTrace(
            action = action,
            source = source,
            handled = result.handled,
            detail = result.detail
        )
        Log.i(
            LOG_TAG,
            "dispatch action=$action source=$source handled=${result.handled} detail=${result.detail}"
        )
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "background_command_result",
            properties = mapOf(
                "action" to action,
                "source" to source,
                "handled" to result.handled,
                "detail" to result.detail
            ),
            priority = if (result.handled) {
                PostHogTracker.Priority.NORMAL
            } else {
                PostHogTracker.Priority.HIGH
            }
        )
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_CONTENT,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            pendingIntentFlags()
        )
        val title = snapshot.trackTitle.ifBlank { getString(R.string.notification_playback_idle) }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.notification_playback_title))
            .setContentText(title)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_media_previous,
                getString(R.string.action_prev),
                commandPendingIntent(REQ_PREV, PlaybackActions.ACTION_CMD_PREV)
            )
            .addAction(
                if (snapshot.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (snapshot.isPlaying) getString(R.string.action_pause) else getString(R.string.action_play),
                commandPendingIntent(REQ_PLAY_PAUSE, PlaybackActions.ACTION_CMD_PLAY_PAUSE)
            )
            .addAction(
                android.R.drawable.ic_media_next,
                getString(R.string.action_next),
                commandPendingIntent(REQ_NEXT, PlaybackActions.ACTION_CMD_NEXT)
            )
            .build()
    }

    private fun commandPendingIntent(requestCode: Int, action: String): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java)
            .setAction(action)
            .putExtra(PlaybackActions.EXTRA_CMD_SOURCE, PlaybackActions.CMD_SOURCE_NOTIFICATION)
        return PendingIntent.getService(this, requestCode, intent, pendingIntentFlags())
    }

    private fun pendingIntentFlags(): Int {
        val base = PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= 23) {
            base or PendingIntent.FLAG_IMMUTABLE
        } else {
            base
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return
        }
        val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            val channelClass = Class.forName("android.app.NotificationChannel")
            val getChannelMethod = NotificationManager::class.java.getMethod(
                "getNotificationChannel",
                String::class.java
            )
            val existing = getChannelMethod.invoke(manager, NOTIFICATION_CHANNEL_ID)
            if (existing != null) {
                return@runCatching
            }
            val ctor = channelClass.getConstructor(
                String::class.java,
                CharSequence::class.java,
                Int::class.javaPrimitiveType
            )
            val channel = ctor.newInstance(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_playback),
                NotificationManager.IMPORTANCE_LOW
            )
            val createChannelMethod = NotificationManager::class.java.getMethod(
                "createNotificationChannel",
                channelClass
            )
            createChannelMethod.invoke(manager, channel)
        }
    }

    private fun updateAudioFocus(shouldHoldFocus: Boolean) {
        // Playback is still activity/ExoPlayer-owned. Service-side focus arbitration can conflict with
        // in-app player on head-unit ROMs, causing silent/background stuck states after HOME.
        // Keep service focus-neutral until playback ownership is fully migrated into the service.
        if (shouldHoldFocus || appInForeground) {
            abandonAudioFocusIfHeld()
            return
        }
        abandonAudioFocusIfHeld()
    }

    private fun abandonAudioFocusIfHeld() {
        if (!hasAudioFocus) {
            return
        }
        val manager = audioManager ?: return
        try {
            manager.abandonAudioFocus(audioFocusListener)
        } catch (_: Exception) {
        }
        hasAudioFocus = false
    }

    private fun handleCarMuteChanged(muted: Boolean) {
        Log.i(LOG_TAG, "Car mute changed: muted=$muted snapshotPlaying=${snapshot.isPlaying} pausedByMute=$pausedByMute")
        if (muted) {
            val recentlyPausedExternally = lastExternalPauseAtMs > 0L &&
                (SystemClock.elapsedRealtime() - lastExternalPauseAtMs) < MUTE_EXTERNAL_PAUSE_WINDOW_MS
            val shouldPause = snapshot.isPlaying
            if (shouldPause || recentlyPausedExternally) {
                pausedByMute = true
            }
            if (shouldPause) {
                val result = PlaybackControlBus.dispatchWithResult(
                    action = PlaybackActions.ACTION_CMD_PAUSE,
                    source = PlaybackActions.CMD_SOURCE_MUTE,
                    allowToast = false
                )
                stateStore.saveCommandTrace(
                    action = PlaybackActions.ACTION_CMD_PAUSE,
                    source = PlaybackActions.CMD_SOURCE_MUTE,
                    handled = result.handled,
                    detail = result.detail
                )
                if (!result.handled) {
                    snapshot = snapshot.copy(isPlaying = false)
                    stateStore.saveSnapshot(snapshot)
                } else {
                    snapshot = snapshot.copy(isPlaying = false)
                }
                updatePresentation()
            }
        } else {
            val shouldResume = pausedByMute && !stateStore.isUserPaused()
            pausedByMute = false
            lastExternalPauseAtMs = 0L
            if (shouldResume) {
                val result = PlaybackControlBus.dispatchWithResult(
                    action = PlaybackActions.ACTION_CMD_PLAY,
                    source = PlaybackActions.CMD_SOURCE_MUTE,
                    allowToast = false
                )
                stateStore.saveCommandTrace(
                    action = PlaybackActions.ACTION_CMD_PLAY,
                    source = PlaybackActions.CMD_SOURCE_MUTE,
                    handled = result.handled,
                    detail = result.detail
                )
                updatePresentation()
            }
        }
    }

    private companion object {
        const val LOG_TAG = "SkodaPlaybackService"
        const val NOTIFICATION_CHANNEL_ID = "playback_service_channel"
        const val NOTIFICATION_ID = 8201
        const val REQ_CONTENT = 1
        const val REQ_PREV = 2
        const val REQ_PLAY_PAUSE = 3
        const val REQ_NEXT = 4
        const val MUTE_EXTERNAL_PAUSE_WINDOW_MS = 2_500L
    }
}
