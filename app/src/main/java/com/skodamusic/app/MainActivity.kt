package com.skodamusic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.audiofx.AudioEffect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.skodamusic.app.audio.EqualizerManager
import com.skodamusic.app.bridge.BootCompletedReceiver
import com.skodamusic.app.core.concurrent.AppBackgroundExecutor
import com.skodamusic.app.core.network.WifiNetworkGate
import com.skodamusic.app.data.EmbySessionCache
import com.skodamusic.app.emby.EmbyApi
import com.skodamusic.app.kugou.KugouDirectContentClient
import com.skodamusic.app.kugou.KugouDirectUserClient
import com.skodamusic.app.kugou.KugouLyricClient
import com.skodamusic.app.kugou.KugouPlayUrlFailureKind
import com.skodamusic.app.kugou.KugouPlayUrlResult
import com.skodamusic.app.kugou.KugouSceneContentClient
import com.skodamusic.app.kugou.KugouWebApiClient
import com.skodamusic.app.like.LikeStatusItem
import com.skodamusic.app.like.LikeStatusStore
import com.skodamusic.app.model.AuthByNameResult
import com.skodamusic.app.model.DeleteTrackOutcome
import com.skodamusic.app.model.DownloadControlPhase
import com.skodamusic.app.model.EmbyCredentials
import com.skodamusic.app.model.EmbyLoadResult
import com.skodamusic.app.model.EmbyTrack
import com.skodamusic.app.model.HttpResult
import com.skodamusic.app.model.ListSource
import com.skodamusic.app.model.LrcApiCredentials
import com.skodamusic.app.model.LrcApiTestResult
import com.skodamusic.app.model.MusicSource
import com.skodamusic.app.model.PlaybackFailureCategory
import com.skodamusic.app.system.RootShellHelper
import com.skodamusic.app.system.SystemDiagnosticManager
import com.skodamusic.app.system.SystemRestoreManager
import com.skodamusic.app.system.SystemUpgradeManager
import com.skodamusic.app.model.SourcePlaybackRef
import com.skodamusic.app.model.SourceRadio
import com.skodamusic.app.model.SourceTrack
import com.skodamusic.app.model.TrackCodec
import com.skodamusic.app.model.TrackDownloadState
import com.skodamusic.app.model.UiState
import com.skodamusic.app.observability.PostHogTracker
import com.skodamusic.app.player.ExoPlaybackEngine
import com.skodamusic.app.player.PlaybackEngine
import com.skodamusic.app.player.PlaybackEngineCallback
import com.skodamusic.app.playback.PlaybackActions
import com.skodamusic.app.playback.PlaybackControlBus
import com.skodamusic.app.playback.PlaybackResumeStore
import com.skodamusic.app.playback.KugouResumeStore
import com.skodamusic.app.playback.PlaybackService
import com.skodamusic.app.playback.PlaybackStateStore
import com.skodamusic.app.playback.KugouPlaybackQueueManager
import com.skodamusic.app.playback.KugouRadioSessionManager
import com.skodamusic.app.playback.SourcePlaybackSnapshot
import com.skodamusic.app.playback.SourcePlaybackSession
import com.skodamusic.app.ui.KugouAuthConfigBinder
import com.skodamusic.app.ui.KugouContentBinder
import com.skodamusic.app.ui.KugouContentRenderer
import com.skodamusic.app.ui.DailyRecommendCoordinator
import com.skodamusic.app.ui.EqualizerPageBinder
import com.skodamusic.app.ui.HomeLyricsBinder
import com.skodamusic.app.ui.HomePlaybackActionsBinder
import com.skodamusic.app.ui.HomeQueuePanelBinder
import com.skodamusic.app.ui.HomeTabsBinder
import com.skodamusic.app.ui.KugouDailyVipCoordinator
import com.skodamusic.app.ui.KugouLoginRecoveryCoordinator
import com.skodamusic.app.ui.KugouSceneBinder
import com.skodamusic.app.ui.RemoteThumbnailLoader
import com.skodamusic.app.ui.RuntimeLogBinder
import com.skodamusic.app.ui.SourceRowRenderer
import com.skodamusic.app.ui.SystemDebloatPageBinder
import com.skodamusic.app.ui.CarVoiceAndAmapPageBinder
import com.google.android.exoplayer2.upstream.DefaultDataSource
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource
import com.skodamusic.app.update.AppUpdateCoordinator
import com.skodamusic.app.update.AppUpdateManager
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class MainActivity : AppCompatActivity(), PlaybackControlBus.Controller {
    private lateinit var embyBaseUrlInput: EditText
    private lateinit var cfRefDomainInput: EditText
    private lateinit var embyUsernameInput: EditText
    private lateinit var embyPasswordInput: EditText
    private lateinit var lrcApiBaseUrlInput: EditText
    private lateinit var embyStatusValue: TextView
    private lateinit var lrcApiStatusValue: TextView
    private lateinit var kugouRadioStatusValue: TextView
    private lateinit var kugouRadioList: LinearLayout
    private lateinit var kugouSceneStatusValue: TextView
    private lateinit var kugouSceneTabList: LinearLayout
    private lateinit var kugouSceneSongList: LinearLayout
    private lateinit var kugouDiscoverStatusValue: TextView
    private lateinit var kugouDiscoverTagList: LinearLayout
    private lateinit var kugouDiscoverPlaylistList: LinearLayout
    private lateinit var likeStatusList: LinearLayout
    private lateinit var likeStatusBadge: TextView
    private lateinit var downloadCacheSizeValue: TextView
    private lateinit var clearDownloadCacheButton: Button
    private lateinit var checkUpdateButton: Button
    private lateinit var updateStatusValue: TextView
    private lateinit var buildIdBadge: TextView
    private lateinit var trackValue: TextView
    private lateinit var trackArtistValue: TextView
    private lateinit var playbackValue: TextView
    private lateinit var playbackProgressValue: TextView
    private lateinit var playbackDurationValue: TextView
    private lateinit var playbackSeekBar: SeekBar
    private lateinit var downloadProgressValue: TextView
    private lateinit var queueTracksContainer: LinearLayout
    private lateinit var libraryTracksContainer: LinearLayout
    private lateinit var homeRecommendRefresh: SwipeRefreshLayout
    private lateinit var homeQueueScroll: ScrollView
    private lateinit var prevButton: ImageButton
    private lateinit var playPauseButton: ImageButton
    private lateinit var nextButton: ImageButton
    private var lastPlayButtonDspStateKey: String = ""
    private lateinit var likeCurrentTrackButton: ImageButton
    private lateinit var deleteCurrentTrackButton: ImageButton
    private lateinit var homeTabRecommendButton: Button
    private lateinit var homeTabLyricsButton: Button
    private lateinit var homeRecommendPanel: View
    private lateinit var homeLyricsPanel: View
    private lateinit var homeRecommendList: LinearLayout
    private lateinit var homeLyricsScroll: ScrollView
    private lateinit var homeLyricsText: TextView
    private lateinit var testEmbyButton: Button
    private lateinit var testLrcApiButton: Button
    private lateinit var eqPage: View
    private lateinit var debloatPage: View
    private lateinit var systemDebloatPageBinder: SystemDebloatPageBinder
    private lateinit var carVoiceAndAmapPageBinder: CarVoiceAndAmapPageBinder
    private lateinit var btnNavModeToggle: Button
    private lateinit var trackSourceBadge: TextView
    private lateinit var btnSettingsModeKugou: Button
    private lateinit var btnSettingsModeEmby: Button
    private lateinit var sourceModeDescription: TextView
    private lateinit var panelKugouSettings: View
    private lateinit var panelEmbySettings: View
    private var activeSourceMode: MusicSource = MusicSource.KUGOU
    private lateinit var navHomeButton: ImageButton
    private lateinit var navKugouDailyButton: ImageButton
    private lateinit var navKugouRadioButton: ImageButton
    private lateinit var navKugouSceneButton: ImageButton
    private lateinit var navKugouDiscoverButton: ImageButton
    private lateinit var navQueueButton: ImageButton
    private lateinit var navLikeStatusButton: ImageButton
    private lateinit var navLibraryButton: ImageButton
    private lateinit var navSettingsButton: ImageButton
    private lateinit var pageHome: View
    private lateinit var pageKugouRadio: View
    private lateinit var pageKugouScene: View
    private lateinit var pageKugouDiscover: View
    private lateinit var pageQueue: ScrollView
    private lateinit var pageLikeStatus: View
    private lateinit var pageLibrary: ScrollView
    private lateinit var pageSettings: View
    private lateinit var uiState: UiState

    private var loadedTracks: List<EmbyTrack> = emptyList()
    private val libraryTracks = mutableListOf<EmbyTrack>()
    private var libraryLoadInFlight: Boolean = false
    private var libraryNextStartIndex: Int = 0
    private var libraryTotalRecordCount: Int = Int.MAX_VALUE
    private var libraryPagingBound: Boolean = false
    private var embySessionBaseUrl: String? = null
    private var embySessionUserId: String? = null
    private var embyAccessToken: String? = null
    private var currentTrackIndex: Int = 0
    private val kugouQueueManager = KugouPlaybackQueueManager()
    private val kugouRadioSessionManager = KugouRadioSessionManager()
    private val sourcePlaybackSession = SourcePlaybackSession()
    private var playbackEngine: PlaybackEngine? = null
    private var playbackRequestId: Int = 0
    private var pauseRequestedRequestId: Int = -1
    private var selectedPage: Int = PAGE_HOME
    private var queueAutoRefreshInFlight: Boolean = false
    private var lastQueueAutoRefreshMs: Long = 0L
    private var queueTailRefillInFlight: Boolean = false
    private var explicitEmbyUserActivation: Boolean = false
    private var showingHomeRecommendTab: Boolean = true
    private var showingDailyRecommendListOnHome: Boolean = false
    private var lastRenderedHomeQueueKey: String = ""
    private var previewArtistOverride: String? = null
    private var isUserSeeking: Boolean = false
    private var pendingSeekPositionMs: Long = -1L
    private val playbackErrorHandleLock = Any()
    private var playbackErrorHandledRequestId: Int = -1
    private val downloadStateLock = Any()
    private val trackDownloadStates = LinkedHashMap<String, TrackDownloadState>()
    private val uiProgressHandler = Handler(Looper.getMainLooper())
    private var networkRecoveryRetryScheduled: Boolean = false
    private var networkRecoveryRetryTrackId: String = ""
    private val networkRecoveryRetryRunnable = object : Runnable {
        override fun run() {
            if (!networkRecoveryRetryScheduled) {
                return
            }
            val expectedTrackId = networkRecoveryRetryTrackId
            if (expectedTrackId.isEmpty()) {
                cancelNetworkRecoveryRetry()
                return
            }
            val current = loadedTracks.getOrNull(currentTrackIndex)
            if (current == null || current.id != expectedTrackId) {
                cancelNetworkRecoveryRetry()
                return
            }
            if (!hasPlaybackSession()) {
                uiProgressHandler.postDelayed(this, NETWORK_RECOVERY_RETRY_INTERVAL_MS)
                return
            }
            if (!ensureWifiConnectedForNetworkRequest(requestTag = "playback_network_retry", promptUser = false)) {
                uiProgressHandler.postDelayed(this, NETWORK_RECOVERY_RETRY_INTERVAL_MS)
                return
            }
            networkRecoveryRetryScheduled = false
            appendRuntimeLog("network retry start track=${current.title}")
            updateState {
                it.copy(
                    isPlaying = true,
                    playbackStatusRes = R.string.status_playing,
                    playPauseLabelRes = R.string.action_pause,
                    feedbackText = "动作反馈：网络恢复，重试当前歌曲"
                )
            }
            playTrackAtCurrentIndex("network_retry")
        }
    }
    private val uiProgressTicker = object : Runnable {
        override fun run() {
            refreshProgressMetrics()
            maybeCheckPendingAutoResume()
            uiProgressHandler.postDelayed(this, UI_PROGRESS_REFRESH_MS)
        }
    }

    private fun maybeCheckPendingAutoResume() {
        val pending = pendingAutoResumeTrack ?: return
        if (uiState.isPlaying) {
            pendingAutoResumeTrack = null
            return
        }
        if (wifiNetworkGate.ensureWifiConnectedForNetworkRequest(requestTag = "pending_auto_resume", promptUser = false)) {
            appendRuntimeLog("network available -> auto-resuming pending track=${pending.title}")
            pendingAutoResumeTrack = null
            playKugouTrack(pending)
        }
    }
    @Volatile private var lastKnownBitrateBps: Long = DEFAULT_ESTIMATED_BITRATE_BPS
    @Volatile private var downloadControllerRequestId: Int = -1
    @Volatile private var downloadControllerStop = false
    private var lastReportedServiceTrackId: String = ""
    private var lastReportedServiceTrackTitle: String = ""
    private var lastReportedServiceArtist: String = ""
    private var lastReportedServiceIsPlaying: Boolean = false
    private var lastReportedServiceHasTrack: Boolean = false
    private var lastReportedServicePositionMs: Long = -1L
    private var lastReportedServiceDurationMs: Long = -1L
    private var lastReportedServiceLyric: String = ""
    private var lastReportedServiceAtMs: Long = 0L
    private var resumeRestoreAttempted: Boolean = false
    private var lastResumePersistTrackId: String = ""
    private var lastResumePersistIndex: Int = -1
    private var lastResumePersistQueueSize: Int = -1
    private var lastResumePersistAtMs: Long = 0L
    private var downloadControllerThread: Thread? = null
    private lateinit var playbackResumeStore: PlaybackResumeStore
    private lateinit var kugouResumeStore: KugouResumeStore
    private var pendingAutoResumeTrack: SourceTrack? = null
    private lateinit var playbackStateStore: PlaybackStateStore
    private lateinit var appUpdateManager: AppUpdateManager
    private lateinit var appUpdateCoordinator: AppUpdateCoordinator
    private lateinit var backgroundExecutor: AppBackgroundExecutor
    private lateinit var wifiNetworkGate: WifiNetworkGate
    private lateinit var embySessionCache: EmbySessionCache
    private lateinit var embyApi: EmbyApi
    private lateinit var kugouAuthConfigBinder: KugouAuthConfigBinder
    private lateinit var kugouLoginRecoveryCoordinator: KugouLoginRecoveryCoordinator
    private lateinit var dailyRecommendCoordinator: DailyRecommendCoordinator
    private lateinit var kugouDailyVipCoordinator: KugouDailyVipCoordinator
    private lateinit var likeStatusStore: LikeStatusStore
    private lateinit var kugouContentBinder: KugouContentBinder
    private lateinit var kugouContentRenderer: KugouContentRenderer
    private lateinit var homeQueuePanelBinder: HomeQueuePanelBinder
    private lateinit var homeLyricsBinder: HomeLyricsBinder
    private lateinit var homePlaybackActionsBinder: HomePlaybackActionsBinder
    private lateinit var homeTabsBinder: HomeTabsBinder
    private lateinit var sourceRowRenderer: SourceRowRenderer
    private lateinit var thumbnailLoader: RemoteThumbnailLoader
    private lateinit var kugouSceneBinder: KugouSceneBinder
    private lateinit var equalizerManager: EqualizerManager
    private lateinit var runtimeLogBinder: RuntimeLogBinder
    private lateinit var equalizerPageBinder: EqualizerPageBinder
    private var postHogSessionId: String = ""
    private var lastObservedCommandTraceAtMs: Long = 0L
    private var lastObservedAudioSessionId: Int = -1
    private var systemEqSessionId: Int = -1
    private var lastSystemEqUnavailableToastAtMs: Long = 0L
    private var systemEqFallbackHintShown: Boolean = false
    private var eqEnabled: Boolean = false
    private var eqPresetIndex: Int = 0
    private var eqMode: EqualizerManager.EqMode = EqualizerManager.EqMode.PRESET
    private var eqCustomBandLevels: MutableList<Int> = mutableListOf(0, 0, 0, 0, 0)

    private val kugouWebApiClient: KugouWebApiClient
        get() = kugouAuthConfigBinder.webApiClient
    private lateinit var kugouDirectContentClient: KugouDirectContentClient
    private lateinit var kugouDirectUserClient: KugouDirectUserClient
    private lateinit var kugouSceneContentClient: KugouSceneContentClient
    private lateinit var kugouLyricClient: KugouLyricClient
    private var kugouSessionKey: String
        get() = kugouAuthConfigBinder.sessionKey
        set(value) {
            kugouAuthConfigBinder.updateSessionKey(value)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        val bootStartMs = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        PlaybackControlBus.attach(this)
        runtimeLogBinder = RuntimeLogBinder(this, LOG_TAG) { resId -> showToast(resId) }
        equalizerPageBinder = EqualizerPageBinder(
            activity = this,
            onToggleEnabled = { isChecked -> handleEqualizerToggle(isChecked) },
            onOpenPage = { switchPage(PAGE_EQ) },
            onBack = { switchPage(PAGE_SETTINGS) },
            onPresetSelected = { index -> applyPresetSelection(index) },
            onBandLevelChanged = { bandIndex, levelMb -> applyBandLevelChange(bandIndex, levelMb) },
            onOpenCarSystemSoundSetting = { openCarSystemSoundSettings() }
        )
        playbackResumeStore = PlaybackResumeStore(applicationContext)
        kugouResumeStore = KugouResumeStore(applicationContext)
        playbackStateStore = PlaybackStateStore(applicationContext)
        backgroundExecutor = AppBackgroundExecutor(ioThreads = 3)
        wifiNetworkGate = WifiNetworkGate(this) { message -> appendRuntimeLog(message) }
        com.skodamusic.app.net.CarWifiAutoReconnectManager.onWifiConnectedCallback = {
            uiProgressHandler.post {
                appendRuntimeLog("network: Wi-Fi connected callback received")
                maybeCheckPendingAutoResume()
                if (hasKugouSession()) {
                    triggerKugouDailyVip(reason = "wifi_reconnected")
                    val snapshot = if (this::kugouContentBinder.isInitialized) {
                        kugouContentBinder.recommendedTracksSnapshot()
                    } else emptyList()
                    if (snapshot.isEmpty() && sourcePlaybackSession.currentKugouTrack() == null && !playbackStateStore.isUserPaused()) {
                        appendRuntimeLog("network: recommend tracks empty -> requestDailyRecommendPlayback")
                        requestDailyRecommendPlayback(reason = "wifi_reconnected", force = false)
                    }
                }
            }
        }
        kugouLoginRecoveryCoordinator = KugouLoginRecoveryCoordinator(
            context = applicationContext,
            showLoginDialog = { reason ->
                kugouAuthConfigBinder.showLoginDialog(reason, captureDialogEvent = false)
            },
            appendRuntimeLog = { message -> appendRuntimeLog(message) }
        )
        dailyRecommendCoordinator = DailyRecommendCoordinator { message -> appendRuntimeLog(message) }
        kugouAuthConfigBinder = KugouAuthConfigBinder(
            activity = this,
            uiProgressHandler = uiProgressHandler,
            backgroundExecutor = backgroundExecutor,
            pollIntervalMs = KUGOU_QR_POLL_INTERVAL_MS,
            ensureWifiConnectedForNetworkRequest = { requestTag, promptUser ->
                ensureWifiConnectedForNetworkRequest(requestTag, promptUser)
            },
            setFeedbackText = { feedback ->
                if (this::uiState.isInitialized) {
                    updateState { it.copy(feedbackText = feedback) }
                }
            },
            showToast = { resId -> showToast(resId) },
            appendRuntimeLog = { message -> appendRuntimeLog(message) },
            onSessionCleared = {
                kugouLoginRecoveryCoordinator.clear()
                clearKugouContentState()
            },
            onLoginSucceeded = { handleKugouLoginSucceeded() }
        )
        likeStatusStore = LikeStatusStore(applicationContext)
        kugouDirectContentClient = KugouDirectContentClient(applicationContext) { message ->
            appendRuntimeLog(message)
        }
        kugouDirectUserClient = KugouDirectUserClient(applicationContext) { message ->
            appendRuntimeLog(message)
        }
        kugouDailyVipCoordinator = KugouDailyVipCoordinator(
            context = applicationContext,
            backgroundExecutor = backgroundExecutor,
            userClient = { kugouDirectUserClient },
            appendRuntimeLog = { message -> appendRuntimeLog(message) }
        )
        kugouSceneContentClient = KugouSceneContentClient(applicationContext) { message ->
            appendRuntimeLog(message)
        }
        kugouLyricClient = KugouLyricClient { message -> appendRuntimeLog(message) }
        sourceRowRenderer = SourceRowRenderer(this)
        thumbnailLoader = RemoteThumbnailLoader(backgroundExecutor) { message -> appendRuntimeLog(message) }
        kugouContentRenderer = KugouContentRenderer(this, sourceRowRenderer, thumbnailLoader)
        homeQueuePanelBinder = HomeQueuePanelBinder(this, sourceRowRenderer)
        homePlaybackActionsBinder = HomePlaybackActionsBinder(this)
        homeLyricsBinder = HomeLyricsBinder(
            lyricClient = kugouLyricClient,
            backgroundExecutor = backgroundExecutor,
            appendRuntimeLog = { message -> appendRuntimeLog(message) },
            switchToLyricsTab = { switchHomeTab(showRecommend = false) }
        )
        homeTabsBinder = HomeTabsBinder(
            homeLyricsBinder = homeLyricsBinder,
            currentPositionMs = { playbackEngine?.currentPositionMs() ?: 0L }
        )
        embySessionCache = EmbySessionCache(
            context = applicationContext,
            prefsName = PREFS_EMBY,
            keyAuthBaseUrl = KEY_AUTH_BASE_URL,
            keyAuthUsername = KEY_AUTH_USERNAME,
            keyAuthAccessToken = KEY_AUTH_ACCESS_TOKEN,
            keyAuthUserId = KEY_AUTH_USER_ID,
            keyAuthSavedAtMs = KEY_AUTH_SAVED_AT_MS,
            keyRecommendCacheDay = KEY_RECOMMEND_CACHE_DAY,
            keyRecommendCacheOwner = KEY_RECOMMEND_CACHE_OWNER,
            keyRecommendCacheJson = KEY_RECOMMEND_CACHE_JSON
        )
        embyApi = EmbyApi { message -> appendRuntimeLog(message) }
        equalizerManager = EqualizerManager { message -> appendRuntimeLog(message) }
        equalizerManager.updateConfig(
            enabled = false,
            presetIndex = 0,
            mode = EqualizerManager.EqMode.PRESET,
            customBandLevels = FIXED_EQ_FLAT_LEVELS.toList(),
            source = "init"
        )
        if (USE_SYSTEM_EQ_INHERIT_MODE) {
            appendRuntimeLog("eq mode=system-priority manual-app-eq-fallback-enabled")
        }
        postHogSessionId = PostHogTracker.startNewSession(
            context = applicationContext,
            launchSource = "cold_start"
        )
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "boot_stage",
            properties = mapOf(
                "stage" to "on_create_start",
                "elapsed_ms" to 0L
            )
        )
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "app_start",
            properties = mapOf(
                "cold_start" to true,
                "launch_source" to "launcher",
                "session_id_local" to postHogSessionId
            )
        )

        embyBaseUrlInput = findViewById(R.id.emby_base_url_input)
        cfRefDomainInput = findViewById(R.id.cf_ref_domain_input)
        embyUsernameInput = findViewById(R.id.emby_username_input)
        embyPasswordInput = findViewById(R.id.emby_password_input)
        lrcApiBaseUrlInput = findViewById(R.id.lrcapi_base_url_input)
        embyStatusValue = findViewById(R.id.emby_status_value)
        lrcApiStatusValue = findViewById(R.id.lrcapi_status_value)
        kugouAuthConfigBinder.bindViews()
        bindKugouContentViews()
        likeStatusList = findViewById(R.id.like_status_list)
        likeStatusBadge = findViewById(R.id.like_status_badge)
        downloadCacheSizeValue = findViewById(R.id.download_cache_size_value)
        clearDownloadCacheButton = findViewById(R.id.btn_clear_download_cache)
        checkUpdateButton = findViewById(R.id.btn_check_update)
        updateStatusValue = findViewById(R.id.update_status_value)
        buildIdBadge = findViewById(R.id.build_id_badge)
        btnNavModeToggle = findViewById(R.id.btn_nav_mode_toggle)
        trackSourceBadge = findViewById(R.id.track_source_badge)
        btnSettingsModeKugou = findViewById(R.id.btn_settings_mode_kugou)
        btnSettingsModeEmby = findViewById(R.id.btn_settings_mode_emby)
        sourceModeDescription = findViewById(R.id.source_mode_description)
        panelKugouSettings = findViewById(R.id.panel_kugou_settings)
        panelEmbySettings = findViewById(R.id.panel_emby_settings)
        trackValue = findViewById(R.id.track_value)
        trackArtistValue = findViewById(R.id.track_artist_value)
        playbackValue = findViewById(R.id.playback_value)
        playbackProgressValue = findViewById(R.id.playback_progress_value)
        playbackDurationValue = findViewById(R.id.playback_duration_value)
        playbackSeekBar = findViewById(R.id.playback_seek_bar)
        downloadProgressValue = findViewById(R.id.download_progress_value)
        runtimeLogBinder.bind(
            preview = findViewById(R.id.runtime_log_preview),
            label = findViewById(R.id.runtime_log_label)
        )
        homeRecommendRefresh = findViewById(R.id.home_recommend_refresh)
        homeQueueScroll = findViewById(R.id.home_recommend_preview)
        queueTracksContainer = findViewById(R.id.queue_tracks_container)
        libraryTracksContainer = findViewById(R.id.library_tracks_container)
        prevButton = findViewById(R.id.btn_prev)
        playPauseButton = findViewById(R.id.btn_play_pause)
        nextButton = findViewById(R.id.btn_next)
        likeCurrentTrackButton = findViewById(R.id.btn_like_current_track)
        homePlaybackActionsBinder.bind(likeCurrentTrackButton)
        deleteCurrentTrackButton = findViewById(R.id.btn_delete_current_track)
        homeTabRecommendButton = findViewById(R.id.btn_home_tab_recommend)
        homeTabLyricsButton = findViewById(R.id.btn_home_tab_lyrics)
        homeRecommendPanel = findViewById(R.id.home_recommend_panel)
        homeLyricsPanel = findViewById(R.id.home_lyrics_panel)
        homeRecommendList = findViewById(R.id.home_recommend_list)
        homeLyricsScroll = findViewById(R.id.home_lyrics_scroll)
        homeLyricsText = findViewById(R.id.home_lyrics_text)
        homeLyricsBinder.bind(homeLyricsScroll, homeLyricsText)
        homeTabsBinder.bind(homeRecommendPanel, homeLyricsPanel, homeTabRecommendButton, homeTabLyricsButton)
        testEmbyButton = findViewById(R.id.btn_test_emby)
        testLrcApiButton = findViewById(R.id.btn_test_lrcapi)
        eqPage = findViewById(R.id.page_eq)
        equalizerPageBinder.bindViews(
            enableSwitch = findViewById(R.id.eq_enable_switch),
            entryRow = findViewById(R.id.eq_entry_row),
            entryValue = findViewById(R.id.eq_entry_value),
            noteValue = findViewById(R.id.eq_note_value),
            pageStateValue = findViewById(R.id.eq_page_state_value),
            bandsContainer = findViewById(R.id.eq_bands_container),
            presetsContainer = findViewById(R.id.eq_presets_container),
            backButton = findViewById(R.id.btn_eq_back)
        )
        debloatPage = findViewById(R.id.page_debloat)
        systemDebloatPageBinder = SystemDebloatPageBinder(
            activity = this,
            backgroundExecutor = backgroundExecutor,
            onBack = { switchPage(PAGE_SETTINGS) }
        )
        systemDebloatPageBinder.bindViews(
            pageContainer = debloatPage,
            backButton = findViewById(R.id.btn_debloat_back),
            summaryBadge = findViewById(R.id.debloat_summary_badge),
            btnDisableAllDead = findViewById(R.id.btn_debloat_disable_dead),
            btnEnableAll = findViewById(R.id.btn_debloat_restore_all),
            listContainer = findViewById(R.id.debloat_list_container)
        )
        findViewById<Button>(R.id.btn_open_system_debloat)?.setOnClickListener {
            switchPage(PAGE_DEBLOAT)
        }
        carVoiceAndAmapPageBinder = CarVoiceAndAmapPageBinder(
            activity = this,
            log = { msg -> appendRuntimeLog(msg) }
        )
        carVoiceAndAmapPageBinder.bindViews(
            tvGateway = findViewById(R.id.car_voice_gateway_value),
            tvChannelStatus = findViewById(R.id.car_voice_channel_status),
            tvSpeechAdaptStatus = findViewById(R.id.tv_speech_adapt_status),
            btnRestoreSpeechAdapt = findViewById(R.id.btn_restore_speech_adapt),
            btnDisableSpeechAdapt = findViewById(R.id.btn_disable_speech_adapt),
            switchBeep = findViewById(R.id.switch_voice_beep),
            switchToast = findViewById(R.id.switch_voice_toast),
            btnFallbackPlayPause = findViewById(R.id.btn_voice_fallback_play_pause),
            btnFallbackNext = findViewById(R.id.btn_voice_fallback_next),
            btnFallbackNone = findViewById(R.id.btn_voice_fallback_none),
            tvRecentLog = findViewById(R.id.car_voice_recent_log),
            btnTestVoiceKey = findViewById(R.id.btn_test_voice_key),
            btnPingPhone = findViewById(R.id.btn_ping_phone_agent),
            switchWifiAutoReconnect = findViewById(R.id.switch_wifi_auto_reconnect),
            btnResetWifiCoexistence = findViewById(R.id.btn_reset_wifi_coexistence),
            tvWifiCoexistenceStatus = findViewById(R.id.wifi_coexistence_status),
            tvAmapStatus = findViewById(R.id.amap65_status_value),
            progressBarAmap = findViewById(R.id.amap65_progress_bar),
            tvProgressAmap = findViewById(R.id.amap65_progress_text),
            btnAmapDownload = findViewById(R.id.btn_amap65_download_install),
            btnAmapScan = findViewById(R.id.btn_amap65_scan_local),
            btnAmapLaunch = findViewById(R.id.btn_amap65_launch),
            btnAmapUninstall = findViewById(R.id.btn_amap65_uninstall)
        )
        navHomeButton = findViewById(R.id.nav_home)
        navKugouDailyButton = findViewById(R.id.nav_kugou_daily)
        navKugouRadioButton = findViewById(R.id.nav_kugou_radio)
        navKugouSceneButton = findViewById(R.id.nav_kugou_scene)
        navKugouDiscoverButton = findViewById(R.id.nav_kugou_discover)
        navQueueButton = findViewById(R.id.nav_queue)
        navLikeStatusButton = findViewById(R.id.nav_like_status)
        navLibraryButton = findViewById(R.id.nav_library)
        navSettingsButton = findViewById(R.id.nav_settings)
        pageHome = findViewById(R.id.page_home)
        pageKugouRadio = findViewById(R.id.page_kugou_radio)
        pageKugouScene = findViewById(R.id.page_kugou_scene)
        pageKugouDiscover = findViewById(R.id.page_kugou_discover)
        pageQueue = findViewById(R.id.page_queue)
        pageLikeStatus = findViewById(R.id.page_like_status)
        pageLibrary = findViewById(R.id.page_library)
        pageSettings = findViewById(R.id.page_settings)
        appUpdateManager = AppUpdateManager(
            context = applicationContext,
            owner = "huise23",
            repo = "skoda-music",
            log = { msg -> appendRuntimeLog(msg) }
        )
        appUpdateCoordinator = AppUpdateCoordinator(
            activity = this,
            appUpdateManager = appUpdateManager,
            checkUpdateButton = checkUpdateButton,
            updateStatusValue = updateStatusValue,
            ensureWifiConnectedForNetworkRequest = { requestTag, promptUser ->
                ensureWifiConnectedForNetworkRequest(requestTag, promptUser)
            },
            setFeedbackText = { feedback ->
                updateState { it.copy(feedbackText = feedback) }
            },
            showToast = { resId ->
                showToast(resId)
            },
            appendRuntimeLog = { message ->
                appendRuntimeLog(message)
            },
            pauseTrackDownloadController = {
                appendRuntimeLog("update flow pause track download controller")
                stopDownloadController()
            },
            resumeTrackDownloadControllerIfNeeded = {
                resumeDownloadControllerIfNeeded()
            }
        )
        buildIdBadge.text = resolveBuildVersionTag()
        buildIdBadge.visibility = View.VISIBLE
        appendRuntimeLog("boot stage=views_bound +${SystemClock.elapsedRealtime() - bootStartMs}ms")
        captureBootStage(stage = "views_bound", bootStartMs = bootStartMs)
        appUpdateCoordinator.restoreLastUpdateState()
        configureModernHomeShell()
        switchHomeTab(showRecommend = true)
        bindLibraryPaging()
        bindNavigation()
        switchPage(PAGE_HOME)
        loadSavedCredentials()
        restoreKugouSessionFromCache()
        appendRuntimeLog("boot stage=credentials_loaded +${SystemClock.elapsedRealtime() - bootStartMs}ms")
        captureBootStage(stage = "credentials_loaded", bootStartMs = bootStartMs)

        uiState = UiState(
            currentTrack = getString(R.string.track_not_loaded),
            playbackStatusRes = R.string.status_paused,
            playPauseLabelRes = R.string.action_play,
            feedbackText = getString(R.string.feedback_need_emby),
            embyStatusText = getString(R.string.emby_status_not_tested),
            lrcApiStatusText = getString(R.string.lrcapi_status_not_tested),
            isPlaying = false,
            playPauseEnabled = false,
            nextEnabled = false,
            testEmbyEnabled = true,
            testLrcApiEnabled = true
        )
        render(uiState)
        bindActions()
        window.decorView.post {
            appendRuntimeLog("boot first-frame +${SystemClock.elapsedRealtime() - bootStartMs}ms")
            captureBootStage(stage = "first_frame", bootStartMs = bootStartMs)
            restorePlaybackResumeStateIfNeeded()
            appendRuntimeLog("boot stage=resume_restore_done +${SystemClock.elapsedRealtime() - bootStartMs}ms")
            captureBootStage(stage = "resume_restore_done", bootStartMs = bootStartMs)
            rebuildTrackLists()
            val kugouRestored = restoreKugouPlaybackResumeState()
            if (hasKugouSession()) {
                triggerKugouDailyVip(reason = "cached_session")
                if (!kugouRestored) {
                    if (!playbackStateStore.isUserPaused()) {
                        requestDailyRecommendPlayback(reason = "cached_session", force = false)
                    }
                } else {
                    val current = sourcePlaybackSession.currentKugouTrack()
                    if (current != null && !playbackStateStore.isUserPaused()) {
                        appendRuntimeLog("startup: auto-resuming restored kugou track=${current.title}")
                        playKugouTrack(current)
                    }
                }
            }
            refreshDownloadCacheInfoUi()
            startUiProgressTicker()
            reportPlaybackStateToService(force = true)
            appendRuntimeLog("app boot completed +${SystemClock.elapsedRealtime() - bootStartMs}ms")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "app_ready",
                properties = mapOf(
                    "startup_ms" to (SystemClock.elapsedRealtime() - bootStartMs).coerceAtLeast(0L)
                )
            )
            appUpdateCoordinator.scheduleAutoUpdateCheck(uiProgressHandler, AUTO_UPDATE_CHECK_DELAY_MS)
            uiProgressHandler.postDelayed(
                { maybeAutoRefreshQueueRecommendations("app-startup") },
                APP_STARTUP_QUEUE_REFRESH_DELAY_MS
            )
            val isBootStart = intent?.getBooleanExtra(EXTRA_BOOT_START, false) == true
            if (isBootStart) {
                appendRuntimeLog("app started via boot wakeup intent")
                val bootPrefs = getSharedPreferences(BootCompletedReceiver.PREFS_BOOT, Context.MODE_PRIVATE)
                val mode = bootPrefs.getString(BootCompletedReceiver.KEY_BOOT_START_MODE, BootCompletedReceiver.BOOT_MODE_DOCK)
                if (mode == BootCompletedReceiver.BOOT_MODE_DOCK) {
                    uiProgressHandler.postDelayed({
                        appendRuntimeLog("boot auto-start: moving task to back to show dock overlay")
                        runCatching { moveTaskToBack(true) }
                    }, 800L)
                }
                val autoPlay = bootPrefs.getBoolean(BootCompletedReceiver.KEY_BOOT_AUTO_PLAY, true)
                if (autoPlay) {
                    uiProgressHandler.postDelayed({
                        triggerBootAutoResume()
                    }, 1800L)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val isBootStart = intent?.getBooleanExtra(EXTRA_BOOT_START, false) == true
        if (isBootStart) {
            val bootPrefs = getSharedPreferences(BootCompletedReceiver.PREFS_BOOT, Context.MODE_PRIVATE)
            val mode = bootPrefs.getString(BootCompletedReceiver.KEY_BOOT_START_MODE, BootCompletedReceiver.BOOT_MODE_DOCK)
            if (mode == BootCompletedReceiver.BOOT_MODE_DOCK) {
                uiProgressHandler.postDelayed({
                    runCatching { moveTaskToBack(true) }
                }, 500L)
            }
            val autoPlay = bootPrefs.getBoolean(BootCompletedReceiver.KEY_BOOT_AUTO_PLAY, true)
            if (autoPlay) {
                uiProgressHandler.postDelayed({
                    triggerBootAutoResume()
                }, 1500L)
            }
        } else {
            sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_FOREGROUND)
        }
    }

    private fun triggerBootAutoResume() {
        appendRuntimeLog("triggerBootAutoResume: checking state...")
        if (playbackStateStore.isUserPaused()) {
            appendRuntimeLog("triggerBootAutoResume: userPaused=true, skip auto-resume")
            return
        }
        if (uiState.isPlaying) {
            appendRuntimeLog("triggerBootAutoResume: already playing, skip")
            return
        }
        val snapshot = playbackStateStore.readSnapshot()
        if (activeSourceMode == MusicSource.KUGOU) {
            val current = sourcePlaybackSession.currentKugouTrack()
            val rtcReady = System.currentTimeMillis() > 1_700_000_000_000L
            if (rtcReady && current == null && !kugouResumeStore.isToday()) {
                appendRuntimeLog("triggerBootAutoResume: kugou session expired, requesting daily recommendation for new day")
                clearKugouContentState()
                requestDailyRecommendPlayback(reason = "boot_new_day_reset", force = true)
                return
            }
            if (current != null) {
                appendRuntimeLog("triggerBootAutoResume: resuming kugou track=${current.title}")
                playKugouTrack(current)
            } else if (snapshot.hasActiveTrack && snapshot.trackId.isNotBlank()) {
                appendRuntimeLog("triggerBootAutoResume: resuming kugou playback via service snapshot")
                performPlayPauseAction(forcePlay = true, source = PlaybackActions.CMD_SOURCE_SERVICE, allowToast = false)
            } else {
                appendRuntimeLog("triggerBootAutoResume: requesting daily recommendation")
                requestDailyRecommendPlayback(reason = "boot_autoplay", force = false)
            }
        } else {
            maybeStartResumePlayback("boot-auto-resume")
        }
    }

    override fun onStart() {
        super.onStart()
        sendPlaybackServiceIntent(PlaybackActions.ACTION_SERVICE_INIT)
        maybeRequestOverlayPermission()
        sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_FOREGROUND)
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "app_foreground"
        )
        reportPlaybackStateToService(force = true)
    }

    override fun onResume() {
        super.onResume()
        refreshSystemAppStatusUi()
        sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_FOREGROUND)
        reportPlaybackStateToService(force = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_FOREGROUND)
        }
    }

    override fun onPause() {
        sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_BACKGROUND)
        super.onPause()
    }

    override fun onStop() {
        maybePersistPlaybackResumeState(force = true)
        reportPlaybackStateToService(force = true)
        sendPlaybackServiceIntent(PlaybackActions.ACTION_APP_BACKGROUND)
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "app_background"
        )
        super.onStop()
    }

    override fun onDestroy() {
        appendRuntimeLog("activity destroyed")
        stopUiProgressTicker()
        stopKugouQrPolling()
        cancelNetworkRecoveryRetry()
        if (this::runtimeLogBinder.isInitialized) {
            runtimeLogBinder.destroy()
        }
        if (this::homeLyricsBinder.isInitialized) {
            homeLyricsBinder.destroy()
        }
        if (this::carVoiceAndAmapPageBinder.isInitialized) {
            carVoiceAndAmapPageBinder.unbind()
        }
        PlaybackControlBus.detach(this)
        maybePersistPlaybackResumeState(force = true)
        super.onDestroy()
        playbackRequestId += 1
        stopDownloadController()
        releasePlayer()
        backgroundExecutor.shutdown()
    }

    private fun bindKugouContentViews() {
        kugouRadioStatusValue = findViewById(R.id.kugou_radio_status_value)
        kugouRadioList = findViewById(R.id.kugou_radio_list)
        kugouSceneStatusValue = findViewById(R.id.kugou_scene_status_value)
        kugouSceneTabList = findViewById(R.id.kugou_scene_tab_list)
        kugouSceneSongList = findViewById(R.id.kugou_scene_song_list)
        kugouDiscoverStatusValue = findViewById(R.id.kugou_discover_status_value)
        kugouDiscoverTagList = findViewById(R.id.kugou_discover_tag_list)
        kugouDiscoverPlaylistList = findViewById(R.id.kugou_discover_playlist_list)
        kugouContentBinder = KugouContentBinder(
            activity = this,
            backgroundExecutor = backgroundExecutor,
            directContentClient = { kugouDirectContentClient },
            renderer = kugouContentRenderer,
            getSessionKey = { kugouSessionKey },
            hasSession = { hasKugouSession() },
            ensureWifiConnectedForNetworkRequest = { requestTag, promptUser ->
                ensureWifiConnectedForNetworkRequest(requestTag, promptUser)
            },
            setFeedbackText = { feedback -> updateState { it.copy(feedbackText = feedback) } },
            requestLogin = { reason, action -> requestKugouLogin(reason, action) },
            appendRuntimeLog = { message -> appendRuntimeLog(message) },
            onPlayQueuedTrack = { track, contextTracks, source ->
                playKugouTrackFromQueue(track, contextTracks, source)
            },
            onStartRadioTrack = { radio, radioTracks, track ->
                playKugouRadioTrack(radio, radioTracks, track)
            },
            onLikeTrack = { track -> requestLikeTrack(track) }
        )
        kugouSceneBinder = KugouSceneBinder(
            activity = this,
            backgroundExecutor = backgroundExecutor,
            sceneClient = { kugouSceneContentClient },
            renderer = kugouContentRenderer,
            getSessionKey = { kugouSessionKey },
            hasSession = { hasKugouSession() },
            ensureWifiConnectedForNetworkRequest = { requestTag, promptUser ->
                ensureWifiConnectedForNetworkRequest(requestTag, promptUser)
            },
            setFeedbackText = { feedback -> updateState { it.copy(feedbackText = feedback) } },
            requestLogin = { reason, action -> requestKugouLogin(reason, action) },
            appendRuntimeLog = { message -> appendRuntimeLog(message) },
            onPlayQueuedTrack = { track, contextTracks, source ->
                playKugouTrackFromQueue(track, contextTracks, source)
            },
            onLikeTrack = { track -> requestLikeTrack(track) }
        )
        kugouContentBinder.bindViews(
            radioStatusValue = kugouRadioStatusValue,
            radioList = kugouRadioList,
            discoverStatusValue = kugouDiscoverStatusValue,
            discoverTagList = kugouDiscoverTagList,
            discoverPlaylistList = kugouDiscoverPlaylistList
        )
        kugouSceneBinder.bindViews(
            statusView = kugouSceneStatusValue,
            tabList = kugouSceneTabList,
            songList = kugouSceneSongList
        )
    }

    private fun configureModernHomeShell() {
        trackValue.isSelected = true
        trackValue.textSize = 36f
        trackValue.setHorizontallyScrolling(true)
        trackValue.setSingleLine(true)
        trackValue.ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
        trackValue.marqueeRepeatLimit = -1

        if (android.os.Build.VERSION.SDK_INT >= 21) {
            playbackSeekBar.splitTrack = false
        }

        navHomeButton.setImageResource(android.R.drawable.ic_menu_view)
        navKugouDailyButton.setImageResource(android.R.drawable.ic_menu_today)
        navKugouRadioButton.setImageResource(android.R.drawable.ic_menu_upload)
        navKugouSceneButton.setImageResource(android.R.drawable.ic_menu_gallery)
        navKugouDiscoverButton.setImageResource(android.R.drawable.ic_menu_search)
        navQueueButton.setImageResource(android.R.drawable.ic_menu_sort_by_size)
        navLikeStatusButton.setImageResource(android.R.drawable.ic_menu_save)
        navLibraryButton.setImageResource(android.R.drawable.ic_menu_agenda)
        navSettingsButton.setImageResource(android.R.drawable.ic_menu_manage)
        navHomeButton.contentDescription = getString(R.string.nav_home)
        navKugouDailyButton.contentDescription = getString(R.string.nav_kugou_daily_recommend)
        navKugouRadioButton.contentDescription = getString(R.string.nav_kugou_recommended_radio)
        navKugouSceneButton.contentDescription = getString(R.string.nav_kugou_scene)
        navKugouDiscoverButton.contentDescription = getString(R.string.nav_kugou_discover_playlists)
        navQueueButton.contentDescription = getString(R.string.nav_playback_queue)
        navLikeStatusButton.contentDescription = getString(R.string.nav_like_status)
        navLibraryButton.contentDescription = getString(R.string.nav_library)
        navSettingsButton.contentDescription = getString(R.string.nav_settings)

        prevButton.setImageResource(android.R.drawable.ic_media_previous)
        prevButton.contentDescription = getString(R.string.action_prev)
        playPauseButton.setImageResource(android.R.drawable.ic_media_play)
        playPauseButton.contentDescription = getString(R.string.action_play)
        refreshPlayPauseButtonBackground()
        nextButton.setImageResource(android.R.drawable.ic_media_next)
        nextButton.contentDescription = getString(R.string.action_next)
        prevButton.setColorFilter(resources.getColor(R.color.white))
        playPauseButton.setColorFilter(resources.getColor(R.color.white))
        nextButton.setColorFilter(resources.getColor(R.color.white))

        playbackProgressValue.text = formatDurationClock(-1L)
        playbackDurationValue.text = formatDurationClock(-1L)
    }

    private fun bindActions() {
        homeRecommendRefresh.isEnabled = false
        homeRecommendRefresh.setOnRefreshListener {
            homeRecommendRefresh.isRefreshing = false
        }

        homeTabRecommendButton.setOnClickListener {
            showingDailyRecommendListOnHome = false
            switchHomeTab(showRecommend = true)
            renderHomeRecommendationPreview()
        }
        homeTabLyricsButton.setOnClickListener {
            switchHomeTab(showRecommend = false)
        }
        homeQueueScroll.setOnTouchListener { _, _ ->
            homeLyricsBinder.markQueueInteraction()
            false
        }
        playbackSeekBar.max = SEEK_BAR_MAX
        playbackSeekBar.progress = 0
        playbackSeekBar.setOnTouchListener { _, _ -> true }

        btnNavModeToggle.setOnClickListener {
            val nextMode = if (activeSourceMode == MusicSource.KUGOU) MusicSource.EMBY else MusicSource.KUGOU
            applySourceMode(nextMode, userInitiated = true)
        }
        btnSettingsModeKugou.setOnClickListener {
            applySourceMode(MusicSource.KUGOU, userInitiated = true)
        }
        btnSettingsModeEmby.setOnClickListener {
            applySourceMode(MusicSource.EMBY, userInitiated = true)
        }

        prevButton.setOnClickListener {
            performPrevAction(source = PlaybackActions.CMD_SOURCE_UI, allowToast = false)
        }

        playPauseButton.setOnClickListener {
            performPlayPauseAction(
                forcePlay = null,
                source = PlaybackActions.CMD_SOURCE_UI,
                allowToast = true
            )
        }

        nextButton.setOnClickListener {
            performNextAction(source = PlaybackActions.CMD_SOURCE_UI, allowToast = true)
        }
        likeCurrentTrackButton.setOnClickListener {
            val current = sourcePlaybackSession.currentKugouTrack()
            if (current == null) {
                updateState { it.copy(feedbackText = getString(R.string.feedback_need_kugou)) }
                return@setOnClickListener
            }
            requestLikeTrack(current)
        }
        deleteCurrentTrackButton.setOnClickListener {
            val current = loadedTracks.getOrNull(currentTrackIndex)
            if (current == null) {
                updateState { it.copy(feedbackText = getString(R.string.feedback_need_emby)) }
                showToast(R.string.toast_delete_source_failed)
                return@setOnClickListener
            }
            promptDeleteSourceTrack(current)
        }

        testEmbyButton.setOnClickListener {
            markExplicitEmbyUserActivation("test_emby_button")
            val credentials = EmbyCredentials(
                baseUrl = embyBaseUrlInput.text.toString().trim(),
                username = embyUsernameInput.text.toString().trim(),
                password = embyPasswordInput.text.toString().trim(),
                cfReferenceDomain = resolveCfReferenceDomain()
            )
            appendRuntimeLog("ui click test emby base=${credentials.baseUrl}")

            if (credentials.baseUrl.isEmpty()) {
                updateState {
                    it.copy(
                        embyStatusText = getString(R.string.emby_status_failed),
                        feedbackText = getString(R.string.feedback_emby_missing)
                    )
                }
                showToast(R.string.toast_emby_failed)
                return@setOnClickListener
            }

            if (credentials.username.isEmpty() || credentials.password.isEmpty()) {
                updateState {
                    it.copy(
                        embyStatusText = getString(R.string.emby_status_failed),
                        feedbackText = getString(R.string.feedback_emby_need_auth)
                    )
                }
                showToast(R.string.toast_emby_failed)
                return@setOnClickListener
            }

            requestTracksFromEmby(credentials, forceRefreshRecommendations = true)
        }

        testLrcApiButton.setOnClickListener {
            val credentials = LrcApiCredentials(
                baseUrl = lrcApiBaseUrlInput.text.toString().trim()
            )
            appendRuntimeLog("ui click test lrcapi base=${credentials.baseUrl}")
            if (credentials.baseUrl.isEmpty()) {
                updateState {
                    it.copy(
                        lrcApiStatusText = getString(R.string.lrcapi_status_failed),
                        feedbackText = getString(R.string.feedback_lrcapi_missing)
                    )
                }
                showToast(R.string.toast_lrcapi_failed)
                return@setOnClickListener
            }
            requestLrcApiConnectionTest(credentials)
        }

        clearDownloadCacheButton.setOnClickListener {
            val cleared = clearDownloadCacheFiles("manual-clear")
            refreshDownloadCacheInfoUi()
            showToast(
                if (cleared) R.string.toast_download_cache_cleared
                else R.string.toast_download_cache_clear_failed
            )
        }

        checkUpdateButton.setOnClickListener {
            appUpdateCoordinator.onCheckButtonClicked()
        }

        val inspectRootButton = findViewById<Button>(R.id.btn_inspect_root_status)
        inspectRootButton?.setOnClickListener {
            promptRootInspection()
        }

        val convertSystemAppButton = findViewById<Button>(R.id.btn_convert_to_system_app)
        convertSystemAppButton?.setOnClickListener {
            promptConvertToSystemApp()
        }

        val factoryRestoreButton = findViewById<Button>(R.id.btn_system_factory_restore)
        factoryRestoreButton?.setOnClickListener {
            promptFactoryRestore()
        }

        val firmwareUpgradeButton = findViewById<Button>(R.id.btn_trigger_system_firmware_upgrade)
        firmwareUpgradeButton?.setOnClickListener {
            promptSystemFirmwareUpgrade()
        }
    }

    private fun performPrevAction(source: String, allowToast: Boolean): Boolean {
        appendRuntimeLog("$source prev")
        if (sourcePlaybackSession.isKugouActive()) {
            if (kugouRadioSessionManager.isActive()) {
                val previousTrack = kugouRadioSessionManager.previous()
                if (previousTrack != null) {
                    updateKugouPlaybackUi(previousTrack, getString(R.string.feedback_prev_pressed))
                    playKugouTrack(previousTrack)
                    return true
                }
                updateState {
                    it.copy(
                        feedbackText = getString(R.string.feedback_prev_to_start),
                        nextEnabled = kugouRadioSessionManager.hasNext()
                    )
                }
                return true
            }
            val previousTrack = kugouQueueManager.getPrevious(sourcePlaybackSession.currentKugouTrack())
            if (previousTrack != null) {
                updateKugouPlaybackUi(previousTrack, getString(R.string.feedback_prev_pressed))
                playKugouTrack(previousTrack)
                return true
            }
            updateState {
                it.copy(
                    feedbackText = getString(R.string.feedback_prev_to_start),
                    nextEnabled = false
                )
            }
            return true
        }
        if (loadedTracks.isEmpty()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_emby)) }
            return false
        }
        if (currentTrackIndex <= 0) {
            currentTrackIndex = 0
            syncNativeQueueToCurrentIndex()
            updateState {
                it.copy(
                    currentTrack = loadedTracks.first().title,
                    feedbackText = getString(R.string.feedback_prev_to_start),
                    nextEnabled = hasNextTrack()
                )
            }
            rebuildTrackLists()
            playTrackAtCurrentIndex(source)
            return true
        }
        currentTrackIndex = (currentTrackIndex - 1).coerceAtLeast(0)
        syncNativeQueueToCurrentIndex()
        updateState {
            it.copy(
                currentTrack = loadedTracks[currentTrackIndex].title,
                feedbackText = getString(R.string.feedback_prev_pressed),
                nextEnabled = hasNextTrack(),
                isPlaying = true,
                playbackStatusRes = R.string.status_playing,
                playPauseLabelRes = R.string.action_pause
            )
        }
        rebuildTrackLists()
        playTrackAtCurrentIndex(source)
        if (allowToast) {
            showToast(R.string.toast_playing)
        }
        return true
    }

    private fun performPlayPauseAction(forcePlay: Boolean?, source: String, allowToast: Boolean): Boolean {
        if (sourcePlaybackSession.isKugouActive()) {
            return performKugouPlayPauseAction(forcePlay, source, allowToast)
        }
        if (activeSourceMode == MusicSource.KUGOU) {
            val restoredTrack = sourcePlaybackSession.currentKugouTrack()
            if (restoredTrack != null) {
                appendRuntimeLog("$source kugou resume from saved track=${restoredTrack.title}")
                playKugouTrack(restoredTrack)
                return true
            }
            if (hasKugouSession()) {
                appendRuntimeLog("$source kugou empty queue -> requesting daily recommendation")
                requestDailyRecommendPlayback(reason = "overlay_play_trigger", force = true)
                return true
            }
        }
        if (loadedTracks.isEmpty()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_emby)) }
            return false
        }
        val shouldPlay = forcePlay ?: !uiState.isPlaying
        if (shouldPlay == uiState.isPlaying) {
            return true
        }
        if (shouldPlay) {
            appendRuntimeLog("$source play/pause -> play")
            startOrResumePlayback(source)
            if (allowToast) {
                showToast(R.string.toast_playing)
            }
        } else {
            appendRuntimeLog("$source play/pause -> pause")
            pausePlayback(source)
            if (allowToast) {
                showToast(R.string.toast_paused)
            }
        }
        return true
    }

    private fun performKugouPlayPauseAction(forcePlay: Boolean?, source: String, allowToast: Boolean): Boolean {
        val activeTrack = sourcePlaybackSession.currentKugouTrack() ?: return false
        val shouldPlay = forcePlay ?: !uiState.isPlaying
        if (shouldPlay == uiState.isPlaying) {
            return true
        }
        if (shouldPlay) {
            playbackStateStore.setUserPaused(false)
            appendRuntimeLog("$source kugou play/pause -> play")
            val existing = playbackEngine
            if (existing != null && existing.play()) {
                pauseRequestedRequestId = -1
                PostHogTracker.capture(
                    context = applicationContext,
                    eventName = "resume",
                    properties = mapOf(
                        "track_id" to activeTrack.sourceTrackId,
                        "source" to source,
                        "music_source" to "kugou"
                    )
                )
                updateState {
                    it.copy(
                        isPlaying = true,
                        playbackStatusRes = R.string.status_playing,
                        playPauseLabelRes = R.string.action_pause,
                        feedbackText = getString(R.string.feedback_play_pressed)
                    )
                }
            } else {
                playKugouTrack(activeTrack)
            }
            if (allowToast) {
                showToast(R.string.toast_playing)
            }
        } else {
            pendingAutoResumeTrack = null
            if (source != PlaybackActions.CMD_SOURCE_MUTE && source != PlaybackActions.CMD_SOURCE_VOICE) {
                playbackStateStore.setUserPaused(true)
            }
            appendRuntimeLog("$source kugou play/pause -> pause")
            pauseRequestedRequestId = playbackRequestId
            playbackEngine?.pause()
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "pause",
                properties = mapOf(
                    "track_id" to activeTrack.sourceTrackId,
                    "source" to source,
                    "music_source" to "kugou"
                )
            )
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    feedbackText = getString(R.string.feedback_play_pressed)
                )
            }
            if (allowToast) {
                showToast(R.string.toast_paused)
            }
        }
        return true
    }

    private fun performNextAction(source: String, allowToast: Boolean): Boolean {
        appendRuntimeLog("$source next")
        if (sourcePlaybackSession.isKugouActive()) {
            if (kugouRadioSessionManager.isActive()) {
                val nextTrack = kugouRadioSessionManager.next()
                if (nextTrack != null) {
                    updateKugouPlaybackUi(nextTrack, getString(R.string.feedback_next_pressed))
                    refreshCurrentPlaybackViews("kugou_radio_next")
                    playKugouTrack(nextTrack)
                    return true
                }
                updateState {
                    it.copy(
                        feedbackText = getString(R.string.feedback_end_of_queue),
                        nextEnabled = false
                    )
                }
                if (allowToast) {
                    showToast(R.string.toast_end_of_queue)
                }
                return true
            }
            val nextTrack = kugouQueueManager.getNext(sourcePlaybackSession.currentKugouTrack())
            if (nextTrack != null) {
                updateKugouPlaybackUi(nextTrack, getString(R.string.feedback_next_pressed))
                refreshCurrentPlaybackViews("kugou_queue_next")
                playKugouTrack(nextTrack)
                return true
            }
            updateState {
                it.copy(
                    feedbackText = getString(R.string.feedback_end_of_queue),
                    nextEnabled = false
                )
            }
            if (allowToast) {
                showToast(R.string.toast_end_of_queue)
            }
            return true
        }
        if (loadedTracks.isEmpty()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_emby)) }
            return false
        }
        val nextTitle = moveToNextTrack()
        if (nextTitle == null) {
            updateState {
                it.copy(
                    feedbackText = getString(R.string.feedback_end_of_queue),
                    nextEnabled = false
                )
            }
            if (allowToast) {
                showToast(R.string.toast_end_of_queue)
            }
            rebuildTrackLists()
            return true
        }

        updateState {
            it.copy(
                currentTrack = nextTitle,
                feedbackText = getString(R.string.feedback_next_pressed),
                nextEnabled = hasNextTrack(),
                isPlaying = true,
                playbackStatusRes = R.string.status_playing,
                playPauseLabelRes = R.string.action_pause
            )
        }
        if (allowToast) {
            showToast(R.string.toast_next)
        }
        rebuildTrackLists()
        refreshCurrentPlaybackViews("emby_next")
        appendRuntimeLog("$source next -> play immediately index=$currentTrackIndex")
        playTrackAtCurrentIndex(source)
        return true
    }

    private fun bindNavigation() {
        navHomeButton.setOnClickListener {
            switchPage(PAGE_HOME)
        }
        navKugouDailyButton.setOnClickListener {
            switchPage(PAGE_HOME)
            showDailyRecommendList(reason = "nav_daily")
        }
        navKugouRadioButton.setOnClickListener {
            switchPage(PAGE_KUGOU_RADIO)
        }
        navKugouSceneButton.setOnClickListener {
            switchPage(PAGE_KUGOU_SCENE)
        }
        navKugouDiscoverButton.setOnClickListener {
            switchPage(PAGE_KUGOU_DISCOVER)
        }
        navQueueButton.setOnClickListener {
            switchPage(PAGE_QUEUE)
        }
        navLikeStatusButton.setOnClickListener {
            switchPage(PAGE_LIKE_STATUS)
        }
        navLibraryButton.setOnClickListener {
            markExplicitEmbyUserActivation("nav_library")
            switchPage(PAGE_LIBRARY)
        }
        navSettingsButton.setOnClickListener {
            switchPage(PAGE_SETTINGS)
        }
    }

    private fun switchPage(targetPage: Int) {
        if (targetPage != PAGE_HOME) {
            showingDailyRecommendListOnHome = false
        }
        selectedPage = targetPage
        pageHome.visibility = if (selectedPage == PAGE_HOME) View.VISIBLE else View.GONE
        pageKugouRadio.visibility = if (selectedPage == PAGE_KUGOU_RADIO) View.VISIBLE else View.GONE
        pageKugouScene.visibility = if (selectedPage == PAGE_KUGOU_SCENE) View.VISIBLE else View.GONE
        pageKugouDiscover.visibility = if (selectedPage == PAGE_KUGOU_DISCOVER) View.VISIBLE else View.GONE
        pageQueue.visibility = if (selectedPage == PAGE_QUEUE) View.VISIBLE else View.GONE
        pageLikeStatus.visibility = if (selectedPage == PAGE_LIKE_STATUS) View.VISIBLE else View.GONE
        pageLibrary.visibility = if (selectedPage == PAGE_LIBRARY) View.VISIBLE else View.GONE
        pageSettings.visibility = if (selectedPage == PAGE_SETTINGS) View.VISIBLE else View.GONE
        eqPage.visibility = if (selectedPage == PAGE_EQ) View.VISIBLE else View.GONE
        debloatPage.visibility = if (selectedPage == PAGE_DEBLOAT) View.VISIBLE else View.GONE
        updateNavigationVisualState()
        if (selectedPage == PAGE_QUEUE) {
            rebuildTrackLists()
        } else if (selectedPage == PAGE_LIKE_STATUS) {
            renderLikeStatusPage()
        } else if (selectedPage == PAGE_KUGOU_RADIO) {
            requestKugouRecommendedRadios()
        } else if (selectedPage == PAGE_KUGOU_SCENE) {
            requestKugouScenes()
        } else if (selectedPage == PAGE_KUGOU_DISCOVER) {
            requestKugouDiscoverTags()
        } else if (selectedPage == PAGE_LIBRARY) {
            ensureLibraryTracksLoaded("enter-library-page")
        } else if (selectedPage == PAGE_SETTINGS) {
            refreshEqualizerSettingsUi()
            refreshDownloadCacheInfoUi()
            refreshKugouLoginUi()
            if (this::carVoiceAndAmapPageBinder.isInitialized) {
                carVoiceAndAmapPageBinder.refreshAll()
            }
        } else if (selectedPage == PAGE_EQ) {
            refreshEqualizerSettingsUi()
            renderEqualizerFullscreenPage()
        } else if (selectedPage == PAGE_DEBLOAT) {
            systemDebloatPageBinder.loadAndRender()
        }
        if (selectedPage == PAGE_HOME || selectedPage == PAGE_KUGOU_RADIO || selectedPage == PAGE_KUGOU_SCENE || selectedPage == PAGE_KUGOU_DISCOVER) {
            refreshKugouLoginUi()
        }
    }

    private fun markExplicitEmbyUserActivation(source: String) {
        if (!explicitEmbyUserActivation) {
            appendRuntimeLog("emby explicit activation source=$source")
        }
        explicitEmbyUserActivation = true
    }

    private fun restoreKugouSessionFromCache() {
        kugouAuthConfigBinder.restoreFromCache()
    }

    private fun requestKugouLogin(
        reason: String,
        action: KugouLoginRecoveryCoordinator.PendingAction
    ) {
        kugouLoginRecoveryCoordinator.requestLogin(reason, action)
    }

    private fun handleKugouLoginSucceeded() {
        triggerKugouDailyVip(reason = "login_success")
        val action = kugouLoginRecoveryCoordinator.consumeLoginSuccessAction()
        when (action) {
            KugouLoginRecoveryCoordinator.PendingAction.RADIO_PAGE -> requestKugouRecommendedRadios()
            KugouLoginRecoveryCoordinator.PendingAction.SCENE_PAGE -> requestKugouScenes()
            KugouLoginRecoveryCoordinator.PendingAction.DISCOVER_PAGE -> requestKugouDiscoverTags()
            KugouLoginRecoveryCoordinator.PendingAction.DAILY_RECOMMEND_LIST -> showDailyRecommendList("login_recovery_daily_list")
            KugouLoginRecoveryCoordinator.PendingAction.LIKE_ACTION -> renderLikeStatusPage()
            KugouLoginRecoveryCoordinator.PendingAction.PLAY_TRACK -> {
                rebuildTrackLists()
                sourcePlaybackSession.currentKugouTrack()?.let { track ->
                    appendRuntimeLog("kugou auto-resume after qr login track=${track.title}")
                    playKugouTrack(track)
                } ?: requestDailyRecommendPlayback("login_recovery_play", force = true)
            }
            KugouLoginRecoveryCoordinator.PendingAction.HOME_RECOMMEND,
            KugouLoginRecoveryCoordinator.PendingAction.NONE -> requestDailyRecommendPlayback(action.eventValue, force = false)
        }
    }

    private fun requestKugouDefaultAutoLoad(stage: String) {
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "kugou_post_login_auto_load",
            properties = mapOf(
                "source" to "kugou",
                "feature" to "kugou_auth_recovery",
                "stage" to stage
            )
        )
        requestDailyRecommendPlayback(reason = stage, force = false)
    }

    private fun triggerKugouDailyVip(reason: String) {
        if (!this::kugouDailyVipCoordinator.isInitialized || !hasKugouSession()) {
            return
        }
        kugouDailyVipCoordinator.trigger(reason = reason, userId = kugouAuthConfigBinder.lastUserId)
    }

    private fun stopKugouQrPolling() {
        kugouAuthConfigBinder.stop()
    }

    private fun clearKugouSessionState(clearStored: Boolean) {
        kugouAuthConfigBinder.clearSessionState(clearStored)
    }

    private fun clearKugouContentState() {
        sourcePlaybackSession.clearKugouIfActive()
        kugouQueueManager.clear()
        kugouRadioSessionManager.clear()
        if (this::kugouResumeStore.isInitialized) {
            kugouResumeStore.clear()
            lastResumePersistTrackId = ""
            lastResumePersistQueueSize = -1
            lastResumePersistAtMs = 0L
        }
        if (this::dailyRecommendCoordinator.isInitialized) {
            dailyRecommendCoordinator.reset()
        }
        if (this::kugouDailyVipCoordinator.isInitialized) {
            kugouDailyVipCoordinator.reset()
        }
        if (this::kugouContentBinder.isInitialized) {
            kugouContentBinder.clearContentState()
        }
        if (this::kugouSceneBinder.isInitialized) {
            kugouSceneBinder.clearContentState()
        }
        renderHomeRecommendationPreview()
        renderKugouRadioPage()
        renderKugouScenePage()
        renderKugouDiscoverPage()
    }

    private fun requestKugouRecommendedSongs(onFinished: (() -> Unit)? = null) {
        kugouContentBinder.requestRecommendedSongs(
            onFinished = onFinished,
            renderHome = { renderHomeRecommendationPreview() },
            onLoaded = { tracks ->
                dailyRecommendCoordinator.onLoaded(
                    reason = "recommend_loaded",
                    tracks = tracks,
                    playFirst = { firstTrack, contextTracks, source ->
                        updateState { it.copy(feedbackText = getString(R.string.feedback_kugou_daily_autoplay)) }
                        playKugouTrackFromQueue(firstTrack, contextTracks, source)
                    }
                )
            }
        )
    }

    private fun showDailyRecommendList(reason: String) {
        showingDailyRecommendListOnHome = true
        dailyRecommendCoordinator.cancelPendingAutoPlay("manual_list")
        switchHomeTab(showRecommend = true)
        if (!hasKugouSession()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_kugou)) }
            requestKugouLogin(
                reason = "daily_recommend_list_missing_session",
                action = KugouLoginRecoveryCoordinator.PendingAction.DAILY_RECOMMEND_LIST
            )
            renderHomeRecommendationPreview()
            return
        }
        appendRuntimeLog("daily recommend list show reason=$reason")
        if (kugouContentBinder.recommendedTracksSnapshot().isEmpty()) {
            requestKugouRecommendedSongs()
        } else {
            renderHomeRecommendationPreview()
        }
    }

    private fun requestDailyRecommendPlayback(reason: String, force: Boolean) {
        if (!force && sourcePlaybackSession.currentKugouTrack() != null) {
            appendRuntimeLog("daily recommend skip reason=$reason state=active-track-present")
            return
        }
        dailyRecommendCoordinator.requestPlay(
            reason = reason,
            force = force,
            hasSession = hasKugouSession(),
            tracks = kugouContentBinder.recommendedTracksSnapshot(),
            requestLogin = {
                updateState { it.copy(feedbackText = getString(R.string.feedback_need_kugou)) }
                requestKugouLogin(
                    reason = "daily_recommend_missing_session",
                    action = KugouLoginRecoveryCoordinator.PendingAction.HOME_RECOMMEND
                )
            },
            requestLoad = { requestKugouRecommendedSongs() },
            playFirst = { firstTrack, contextTracks, source ->
                updateState { it.copy(feedbackText = getString(R.string.feedback_kugou_daily_autoplay)) }
                playKugouTrackFromQueue(firstTrack, contextTracks, source)
            }
        )
    }

    private fun requestKugouRecommendedRadios() {
        kugouContentBinder.requestRecommendedRadios()
    }

    private fun renderKugouRadioPage() {
        if (this::kugouContentBinder.isInitialized) {
            kugouContentBinder.renderRadioPage()
        }
    }

    private fun requestKugouScenes() {
        kugouSceneBinder.requestSceneList()
    }

    private fun renderKugouScenePage() {
        if (this::kugouSceneBinder.isInitialized) {
            kugouSceneBinder.renderScenePage()
        }
    }

    private fun requestKugouDiscoverTags() {
        kugouContentBinder.requestDiscoverTags()
    }

    private fun renderKugouDiscoverPage() {
        if (this::kugouContentBinder.isInitialized) {
            kugouContentBinder.renderDiscoverPage()
        }
    }

    private fun refreshKugouLoginUi() {
        kugouAuthConfigBinder.refreshLoginUi()
    }

    private fun resolveKugouBaseUrl(): String {
        return kugouAuthConfigBinder.resolveBaseUrl()
    }

    private fun hasKugouSession(): Boolean {
        return kugouAuthConfigBinder.hasSession()
    }

    private fun currentSourcePlaybackSnapshot(): SourcePlaybackSnapshot? {
        val embyTrack = loadedTracks.getOrNull(currentTrackIndex)
        val engineDurationMs = playbackEngine?.durationMs() ?: -1L
        val embyDurationMs = if (embyTrack != null) {
            resolveTrackDurationMs(embyTrack, engineDurationMs)
        } else {
            0L
        }
        return sourcePlaybackSession.snapshot(
            embyTrack = embyTrack,
            embyDurationMs = embyDurationMs,
            engineDurationMs = engineDurationMs
        )
    }

    private fun updateNavigationVisualState() {
        val onSettingsArea = selectedPage == PAGE_SETTINGS || selectedPage == PAGE_EQ || selectedPage == PAGE_DEBLOAT
        setNavButtonSelected(navHomeButton, selectedPage == PAGE_HOME, android.R.drawable.ic_menu_view)
        setNavButtonSelected(navKugouDailyButton, false, android.R.drawable.ic_menu_today)
        setNavButtonSelected(navKugouRadioButton, selectedPage == PAGE_KUGOU_RADIO, android.R.drawable.ic_menu_upload)
        setNavButtonSelected(navKugouSceneButton, selectedPage == PAGE_KUGOU_SCENE, android.R.drawable.ic_menu_gallery)
        setNavButtonSelected(navKugouDiscoverButton, selectedPage == PAGE_KUGOU_DISCOVER, android.R.drawable.ic_menu_search)
        setNavButtonSelected(navQueueButton, selectedPage == PAGE_QUEUE, android.R.drawable.ic_menu_sort_by_size)
        setNavButtonSelected(navLikeStatusButton, selectedPage == PAGE_LIKE_STATUS, android.R.drawable.ic_menu_save)
        setNavButtonSelected(navLibraryButton, selectedPage == PAGE_LIBRARY, android.R.drawable.ic_menu_agenda)
        setNavButtonSelected(navSettingsButton, onSettingsArea, android.R.drawable.ic_menu_manage)

        val isKugouMode = activeSourceMode == MusicSource.KUGOU
        navKugouDailyButton.visibility = if (isKugouMode) View.VISIBLE else View.GONE
        navKugouRadioButton.visibility = if (isKugouMode) View.VISIBLE else View.GONE
        navKugouDiscoverButton.visibility = if (isKugouMode) View.VISIBLE else View.GONE
        navLikeStatusButton.visibility = if (isKugouMode) View.VISIBLE else View.GONE
        navLibraryButton.visibility = if (!isKugouMode) View.VISIBLE else View.GONE
        navQueueButton.visibility = View.VISIBLE
    }

    private fun applySourceMode(mode: MusicSource, userInitiated: Boolean = false) {
        activeSourceMode = mode
        getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
            .edit()
            .putString(KEY_SOURCE_MODE, mode.name)
            .apply()
        if (mode == MusicSource.EMBY) {
            markExplicitEmbyUserActivation("source_mode_switch")
        }
        if (this::btnNavModeToggle.isInitialized) {
            btnNavModeToggle.text = if (mode == MusicSource.KUGOU) "酷狗" else "Emby"
        }
        if (this::sourceModeDescription.isInitialized) {
            sourceModeDescription.text = if (mode == MusicSource.KUGOU) {
                getString(R.string.btn_mode_kugou_desc)
            } else {
                getString(R.string.btn_mode_emby_desc)
            }
        }
        if (this::btnSettingsModeKugou.isInitialized && this::btnSettingsModeEmby.isInitialized) {
            btnSettingsModeKugou.setBackgroundResource(
                if (mode == MusicSource.KUGOU) R.drawable.button_primary else R.drawable.button_secondary
            )
            btnSettingsModeEmby.setBackgroundResource(
                if (mode == MusicSource.EMBY) R.drawable.button_primary else R.drawable.button_secondary
            )
        }
        if (this::panelKugouSettings.isInitialized && this::panelEmbySettings.isInitialized) {
            panelKugouSettings.visibility = if (mode == MusicSource.KUGOU) View.VISIBLE else View.GONE
            panelEmbySettings.visibility = if (mode == MusicSource.EMBY) View.VISIBLE else View.GONE
        }
        updateNavigationVisualState()
        if (userInitiated) {
            if (mode == MusicSource.EMBY && (selectedPage == PAGE_KUGOU_RADIO || selectedPage == PAGE_KUGOU_SCENE || selectedPage == PAGE_KUGOU_DISCOVER)) {
                switchPage(PAGE_HOME)
            } else if (mode == MusicSource.KUGOU && selectedPage == PAGE_LIBRARY) {
                switchPage(PAGE_HOME)
            }
        }
    }

    private fun setNavButtonSelected(button: ImageButton, selected: Boolean, iconRes: Int) {
        button.setImageResource(iconRes)
        button.setBackgroundResource(
            if (selected) R.drawable.button_nav_icon_active else R.drawable.button_nav_icon_inactive
        )
        button.setColorFilter(resources.getColor(if (selected) R.color.white else R.color.text_secondary))
    }

    private fun rebuildTrackLists() {
        val canDeleteCurrentEmbyTrack = loadedTracks.isNotEmpty() && !sourcePlaybackSession.isKugouActive()
        refreshHomeLikeButtonState()
        deleteCurrentTrackButton.isEnabled = canDeleteCurrentEmbyTrack
        deleteCurrentTrackButton.alpha = if (canDeleteCurrentEmbyTrack) 1f else 0.45f
        if (kugouRadioSessionManager.isActive() || sourcePlaybackSession.isKugouActive() || kugouQueueManager.snapshot().isNotEmpty()) {
            renderKugouQueueContainer(queueTracksContainer)
        } else {
            renderTrackContainer(
                container = queueTracksContainer,
                tracks = loadedTracks,
                highlightCurrent = true,
                emptyRes = R.string.queue_empty,
                source = ListSource.QUEUE
            )
            scrollContainerToChild(pageQueue, queueTracksContainer, currentTrackIndex)
        }
        renderTrackContainer(
            container = libraryTracksContainer,
            tracks = libraryTracks,
            highlightCurrent = false,
            emptyRes = R.string.library_empty,
            source = ListSource.LIBRARY
        )
        renderHomeRecommendationPreview()
    }

    private fun refreshHomeLikeButtonState() {
        homePlaybackActionsBinder.renderLikeState(sourcePlaybackSession.currentKugouTrack(), likeStatusStore)
    }

    private fun switchHomeTab(showRecommend: Boolean) {
        showingHomeRecommendTab = showRecommend
        homeTabsBinder.switch(showRecommend)
    }

    private fun bindLibraryPaging() {
        if (libraryPagingBound) {
            return
        }
        libraryPagingBound = true
        pageLibrary.viewTreeObserver.addOnScrollChangedListener {
            if (selectedPage != PAGE_LIBRARY) {
                return@addOnScrollChangedListener
            }
            if (isLibraryNearBottom()) {
                loadMoreLibraryTracks("library-scroll")
            }
        }
    }

    private fun isLibraryNearBottom(): Boolean {
        val child = pageLibrary.getChildAt(0) ?: return false
        val distanceToBottom = child.bottom - (pageLibrary.height + pageLibrary.scrollY)
        return distanceToBottom <= dpToPx(220)
    }

    private fun ensureLibraryTracksLoaded(trigger: String) {
        if (libraryTracks.isEmpty()) {
            resetAndLoadLibraryTracks(trigger)
            return
        }
        if (isLibraryNearBottom()) {
            loadMoreLibraryTracks("$trigger-near-bottom")
        }
    }

    private fun resetAndLoadLibraryTracks(trigger: String) {
        libraryTracks.clear()
        libraryNextStartIndex = 0
        libraryTotalRecordCount = Int.MAX_VALUE
        rebuildTrackLists()
        loadMoreLibraryTracks("$trigger-reset")
    }

    private fun loadMoreLibraryTracks(trigger: String) {
        if (libraryLoadInFlight) {
            return
        }
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "library_load", promptUser = true)) {
            return
        }
        if (libraryNextStartIndex >= libraryTotalRecordCount) {
            return
        }
        val base = embySessionBaseUrl
        val userId = embySessionUserId
        val token = embyAccessToken
        if (base.isNullOrBlank() || userId.isNullOrBlank() || token.isNullOrBlank()) {
            val credentials = EmbyCredentials(
                baseUrl = embyBaseUrlInput.text.toString().trim(),
                username = embyUsernameInput.text.toString().trim(),
                password = embyPasswordInput.text.toString().trim(),
                cfReferenceDomain = resolveCfReferenceDomain()
            )
            if (credentials.baseUrl.isEmpty() || credentials.username.isEmpty() || credentials.password.isEmpty()) {
                return
            }
            requestTracksFromEmby(
                credentials = credentials,
                onFinished = {
                    runOnUiThread {
                        if (!embySessionBaseUrl.isNullOrBlank() && !embySessionUserId.isNullOrBlank() && !embyAccessToken.isNullOrBlank()) {
                            loadMoreLibraryTracks("$trigger-auth-ready")
                        }
                    }
                }
            )
            return
        }
        val start = libraryNextStartIndex
        val limit = LIBRARY_PAGE_SIZE
        libraryLoadInFlight = true
        appendRuntimeLog("library load start trigger=$trigger start=$start limit=$limit")
        val embyClient = embyApi.buildHttpClient(base, resolveCfReferenceDomain())
        backgroundExecutor.execute {
            val endpoint = embyApi.buildLibraryItemsUrl(base, userId, token, start, limit)
            val response = embyApi.executeGet(
                endpoint = endpoint,
                token = token,
                requestLabel = "GET /Users/{id}/Items (Library Paging)",
                log = { message -> appendRuntimeLog("library $message") },
                httpClient = embyClient
            )
            val pageTracks = if (response.code in 200..299) TrackCodec.parseTrackItems(response.payload) else emptyList()
            val totalCount = TrackCodec.parseTotalRecordCount(response.payload, start + pageTracks.size)
            runOnUiThread {
                libraryLoadInFlight = false
                if (response.code !in 200..299) {
                    appendRuntimeLog("library load failed code=${response.code} trigger=$trigger")
                    return@runOnUiThread
                }
                val existingIds = HashSet<String>(libraryTracks.size * 2 + pageTracks.size)
                libraryTracks.forEach { existingIds.add(it.id) }
                pageTracks.forEach { track ->
                    if (!existingIds.contains(track.id)) {
                        libraryTracks.add(track)
                        existingIds.add(track.id)
                    }
                }
                libraryTracks.sortWith(TrackCodec.titleComparator())
                libraryNextStartIndex = (start + pageTracks.size).coerceAtLeast(libraryTracks.size)
                libraryTotalRecordCount = totalCount.coerceAtLeast(libraryTracks.size)
                appendRuntimeLog(
                    "library load success trigger=$trigger fetched=${pageTracks.size} list=${libraryTracks.size} next=$libraryNextStartIndex total=$libraryTotalRecordCount"
                )
                rebuildTrackLists()
                if (selectedPage == PAGE_LIBRARY && isLibraryNearBottom()) {
                    loadMoreLibraryTracks("$trigger-fill-viewport")
                }
            }
        }
    }

    private fun renderHomeRecommendationPreview() {
        if (showingDailyRecommendListOnHome) {
            homeRecommendList.removeAllViews()
            kugouContentBinder.renderRecommendedSongs(homeRecommendList, DEFAULT_HOME_QUEUE_SIZE)
            return
        }
        val queueState = buildHomeQueueState()
        homeQueuePanelBinder.render(
            scrollView = homeQueueScroll,
            container = homeRecommendList,
            state = queueState,
            onEmbyTrackClick = { index -> playFromList(index, ListSource.QUEUE) },
            onKugouTrackClick = { track, tracks -> playKugouTrackFromQueue(track, tracks, "home_queue_tap") },
            onRadioTrackClick = { track -> playKugouRadioQueueTrack(track) },
            onLike = { track -> requestLikeTrack(track) }
        )
    }

    private fun refreshCurrentPlaybackViews(reason: String) {
        if (showingDailyRecommendListOnHome && reason != "daily_recommend_list") {
            showingDailyRecommendListOnHome = false
        }
        val queueKey = buildHomeQueueRenderKey()
        if (queueKey != lastRenderedHomeQueueKey || reason != "progress_tick") {
            lastRenderedHomeQueueKey = queueKey
            renderHomeRecommendationPreview()
            if (selectedPage == PAGE_QUEUE) {
                rebuildTrackLists()
            }
            appendRuntimeLog("home queue sync reason=$reason key=${shortId(queueKey)}")
        }
    }

    private fun buildHomeQueueRenderKey(): String {
        return when {
            kugouRadioSessionManager.isActive() -> {
                val current = kugouRadioSessionManager.current()?.sourceTrackId.orEmpty()
                "radio:$current:${kugouRadioSessionManager.historySnapshot().size}:${kugouRadioSessionManager.upcomingSnapshot().size}"
            }
            sourcePlaybackSession.isKugouActive() || kugouQueueManager.snapshot().isNotEmpty() -> {
                val current = sourcePlaybackSession.currentKugouTrack()?.sourceTrackId.orEmpty()
                "kugou:$current:${kugouQueueManager.snapshot().size}"
            }
            loadedTracks.isNotEmpty() || explicitEmbyUserActivation -> {
                "emby:$currentTrackIndex:${loadedTracks.size}"
            }
            hasKugouSession() -> "kugou-empty"
            else -> "login-required"
        }
    }

    private fun buildHomeQueueState(): HomeQueuePanelBinder.QueueState {
        if (kugouRadioSessionManager.isActive()) {
            return HomeQueuePanelBinder.QueueState.Radio(
                history = kugouRadioSessionManager.historySnapshot(),
                current = kugouRadioSessionManager.current(),
                upcoming = kugouRadioSessionManager.upcomingSnapshot()
            )
        }
        if (sourcePlaybackSession.isKugouActive() || kugouQueueManager.snapshot().isNotEmpty()) {
            return HomeQueuePanelBinder.QueueState.Kugou(
                tracks = kugouQueueManager.snapshot(),
                currentTrackId = sourcePlaybackSession.currentKugouTrack()?.sourceTrackId
            )
        }
        if (loadedTracks.isNotEmpty() || explicitEmbyUserActivation) {
            return HomeQueuePanelBinder.QueueState.Emby(
                tracks = loadedTracks,
                currentIndex = currentTrackIndex
            )
        }
        if (hasKugouSession()) {
            return HomeQueuePanelBinder.QueueState.Kugou(
                tracks = emptyList(),
                currentTrackId = null
            )
        }
        return HomeQueuePanelBinder.QueueState.LoginRequired
    }

    private fun resolveCfReferenceDomain(): String {
        val input = cfRefDomainInput.text?.toString()?.trim().orEmpty()
        if (input.isNotEmpty()) {
            return input
        }
        return getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
            .getString(KEY_CF_REF_DOMAIN, "")
            .orEmpty()
            .trim()
    }

    private fun renderTrackContainer(
        container: LinearLayout,
        tracks: List<EmbyTrack>,
        highlightCurrent: Boolean,
        emptyRes: Int,
        source: ListSource
    ) {
        container.removeAllViews()
        if (tracks.isEmpty()) {
            container.addView(
                sourceRowRenderer.buildEmptyRow(
                    text = getString(emptyRes),
                    textSize = 14f
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            return
        }

        tracks.forEachIndexed { index, track ->
            val isCurrent = highlightCurrent && index == currentTrackIndex
            val row = sourceRowRenderer.buildEmbyTrackRow(
                track = track,
                isCurrent = isCurrent,
                source = source,
                onClick = {
                    playFromList(index, source)
                },
                onDelete = {
                    promptDeleteSourceTrack(track)
                }
            )
            sourceRowRenderer.addRow(container, row, index)
        }
    }

    private fun renderKugouQueueContainer(container: LinearLayout) {
        if (kugouRadioSessionManager.isActive()) {
            homeQueuePanelBinder.render(
                scrollView = pageQueue,
                container = container,
                state = HomeQueuePanelBinder.QueueState.Radio(
                    history = kugouRadioSessionManager.historySnapshot(),
                    current = kugouRadioSessionManager.current(),
                    upcoming = kugouRadioSessionManager.upcomingSnapshot()
                ),
                onEmbyTrackClick = { index -> playFromList(index, ListSource.QUEUE) },
                onKugouTrackClick = { track, tracks -> playKugouTrackFromQueue(track, tracks, "kugou_queue_tap") },
                onRadioTrackClick = { track -> playKugouRadioQueueTrack(track) },
                onLike = { track -> requestLikeTrack(track) }
            )
            return
        }
        val tracks = kugouQueueManager.snapshot()
        val current = sourcePlaybackSession.currentKugouTrack()
        homeQueuePanelBinder.render(
            scrollView = pageQueue,
            container = container,
            state = HomeQueuePanelBinder.QueueState.Kugou(
                tracks = tracks,
                currentTrackId = current?.sourceTrackId
            ),
            onEmbyTrackClick = { index -> playFromList(index, ListSource.QUEUE) },
            onKugouTrackClick = { track, contextTracks -> playKugouTrackFromQueue(track, contextTracks, "kugou_queue_tap") },
            onRadioTrackClick = { track -> playKugouRadioQueueTrack(track) },
            onLike = { track -> requestLikeTrack(track) }
        )
    }

    private fun scrollContainerToChild(scrollView: ScrollView, container: LinearLayout, childIndex: Int) {
        if (childIndex < 0) {
            return
        }
        scrollView.post {
            val child = container.getChildAt(childIndex) ?: return@post
            val target = (child.top - (scrollView.height - child.height) / 2).coerceAtLeast(0)
            scrollView.smoothScrollTo(0, target)
        }
    }

    private fun requestLikeTrack(track: SourceTrack) {
        if (track.source != MusicSource.KUGOU) {
            return
        }
        val session = kugouSessionKey.trim()
        if (session.isEmpty() || !hasKugouSession()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_kugou)) }
            requestKugouLogin(
                reason = "like_missing_session",
                action = KugouLoginRecoveryCoordinator.PendingAction.LIKE_ACTION
            )
            return
        }
        val pending = buildLikeStatusItem(track, LikeStatusStore.REMOTE_PENDING, LikeStatusStore.INGEST_BLOCKED, "")
        likeStatusStore.upsert(pending)
        renderLikeStatusPage()
        refreshHomeLikeButtonState()
        updateState { it.copy(feedbackText = getString(R.string.feedback_kugou_like_pending)) }
        captureKugouLikeEvent("kugou_like_request", "direct_add")
        backgroundExecutor.execute {
            val result = kugouDirectContentClient.addSongToLikeList(
                name = track.title,
                hash = track.playbackRef.hash,
                albumId = track.playbackRef.albumId,
                mixSongId = track.playbackRef.albumAudioId
            )
            runOnUiThread {
                if (result.sessionKey.isNotBlank()) {
                    kugouSessionKey = result.sessionKey
                }
                val success = result.httpCode in 200..299 && result.kgStatus == 1
                captureKugouLikeEvent(
                    eventName = if (success) "kugou_like_success" else "kugou_like_failed",
                    stage = "direct_add",
                    errorCode = if (success) null else "KUGOU_DIRECT_LIKE_FAILED"
                )
                if (!success) {
                    appendRuntimeLog("kugou direct like failed http=${result.httpCode} status=${result.kgStatus ?: -1}")
                }
                val item = buildLikeStatusItem(
                    track = track,
                    remoteStatus = if (success) LikeStatusStore.REMOTE_LIKED else LikeStatusStore.REMOTE_FAILED,
                    ingestStatus = LikeStatusStore.INGEST_BLOCKED,
                    failureReason = if (success) "" else "HTTP ${result.httpCode} status=${result.kgStatus ?: -1}"
                )
                likeStatusStore.upsert(item)
                renderLikeStatusPage()
                refreshHomeLikeButtonState()
                updateState {
                    it.copy(
                        feedbackText = if (success) {
                            getString(R.string.feedback_kugou_like_success)
                        } else {
                            getString(R.string.feedback_kugou_like_failed)
                        }
                    )
                }
            }
        }
    }

    private fun captureKugouLikeEvent(eventName: String, stage: String, errorCode: String? = null) {
        val properties = linkedMapOf<String, Any?>(
            "source" to "kugou",
            "feature" to "kugou_like",
            "stage" to stage
        )
        if (!errorCode.isNullOrBlank()) {
            properties["error_code"] = errorCode
        }
        PostHogTracker.capture(
            context = applicationContext,
            eventName = eventName,
            properties = properties,
            priority = if (errorCode.isNullOrBlank()) PostHogTracker.Priority.NORMAL else PostHogTracker.Priority.HIGH
        )
    }

    private fun currentKugouQueueSnapshot(): List<SourceTrack> {
        return if (kugouRadioSessionManager.isActive()) {
            kugouRadioSessionManager.queueSnapshot()
        } else {
            kugouQueueManager.snapshot()
        }
    }

    private fun restoreKugouPlaybackResumeState(): Boolean {
        val snapshot = kugouResumeStore.read() ?: return false
        if (snapshot.tracks.isEmpty()) {
            return false
        }
        val targetTrack = snapshot.currentTrack
        appendRuntimeLog("kugou resume hit: track=${targetTrack.title} index=${snapshot.currentIndex}/${snapshot.tracks.size} context=${snapshot.sourceContext}")

        dailyRecommendCoordinator.markManualQueueSelected("kugou_resume")
        kugouQueueManager.setupQueue(targetTrack, snapshot.tracks)
        sourcePlaybackSession.markKugouActive(targetTrack)
        previewArtistOverride = targetTrack.artist.ifBlank { null }

        updateState {
            it.copy(
                currentTrack = targetTrack.title,
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                playPauseEnabled = true,
                nextEnabled = resolveKugouNextEnabled(),
                feedbackText = "已恢复今日播放：${targetTrack.title}（第 ${snapshot.currentIndex + 1}/${snapshot.tracks.size} 首）"
            )
        }
        rebuildTrackLists()
        refreshCurrentPlaybackViews("kugou_resume_restored")
        reportPlaybackStateToService(force = true)
        return true
    }

    private fun playKugouTrackFromQueue(track: SourceTrack, contextTracks: List<SourceTrack>, source: String) {
        if (source != "daily_recommend" && source != "home_recommend") {
            dailyRecommendCoordinator.markManualQueueSelected(source)
        }
        kugouRadioSessionManager.clear()
        kugouQueueManager.setupQueue(track, contextTracks)
        appendRuntimeLog("kugou queue setup source=$source size=${kugouQueueManager.snapshot().size} track=${track.title}")
        rebuildTrackLists()
        refreshCurrentPlaybackViews("kugou_queue_setup")
        kugouResumeStore.save(
            tracks = kugouQueueManager.snapshot(),
            currentTrack = track,
            sourceContext = source
        )
        playKugouTrack(track)
    }

    private fun playKugouRadioTrack(radio: SourceRadio?, radioTracks: List<SourceTrack>, track: SourceTrack) {
        dailyRecommendCoordinator.markManualQueueSelected("radio")
        val started = kugouRadioSessionManager.start(radio, radioTracks, track)
        if (started == null) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_kugou_radio_empty)) }
            return
        }
        kugouQueueManager.clear()
        appendRuntimeLog(
            "kugou radio session start radio=${radio?.sourceRadioId.orEmpty()} title=${radio?.title.orEmpty()} size=${kugouRadioSessionManager.queueSnapshot().size} track=${started.title}"
        )
        rebuildTrackLists()
        refreshCurrentPlaybackViews("radio_session_start")
        playKugouTrack(started)
    }

    private fun playKugouRadioQueueTrack(track: SourceTrack) {
        dailyRecommendCoordinator.markManualQueueSelected("radio_queue")
        val selected = kugouRadioSessionManager.select(track)
        if (selected != null) {
            appendRuntimeLog("kugou radio queue select track=${selected.title}")
            rebuildTrackLists()
            refreshCurrentPlaybackViews("radio_queue_select")
            playKugouTrack(selected)
        }
    }

    private fun updateKugouPlaybackUi(track: SourceTrack, feedbackText: String) {
        updateState {
            it.copy(
                currentTrack = track.title,
                feedbackText = feedbackText,
                nextEnabled = resolveKugouNextEnabled(),
                isPlaying = true,
                playbackStatusRes = R.string.status_playing,
                playPauseLabelRes = R.string.action_pause
            )
        }
    }

    private fun resolveKugouNextEnabled(): Boolean {
        return if (kugouRadioSessionManager.isActive()) {
            kugouRadioSessionManager.hasNext()
        } else {
            kugouQueueManager.snapshot().isNotEmpty()
        }
    }

    private fun playKugouTrack(track: SourceTrack) {
        playbackStateStore.setUserPaused(false)
        val session = kugouSessionKey.trim()
        val ref = track.playbackRef
        if (session.isEmpty() || !hasKugouSession()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_kugou)) }
            requestKugouLogin(
                reason = "play_missing_session",
                action = KugouLoginRecoveryCoordinator.PendingAction.PLAY_TRACK
            )
            return
        }
        if (ref.hash.isBlank()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_kugou_play_url_failed)) }
            return
        }
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "kugou_play_url", promptUser = false)) {
            appendRuntimeLog("kugou play paused: network offline, retaining track=${track.title}")
            pendingAutoResumeTrack = track
            sourcePlaybackSession.markKugouActive(track)
            refreshCurrentPlaybackViews("kugou_offline_paused")
            updateState {
                it.copy(
                    currentTrack = track.title,
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    playPauseEnabled = true,
                    nextEnabled = resolveKugouNextEnabled(),
                    feedbackText = "网络未连通，已保留曲目，连网后将自动续播"
                )
            }
            showToastMessage("网络未连通，连网后将自动续播")
            return
        }
        pendingAutoResumeTrack = null
        sourcePlaybackSession.markKugouActive(track)
        refreshCurrentPlaybackViews("kugou_current_changed")
        val queueSnapshot = currentKugouQueueSnapshot().ifEmpty { listOf(track) }
        kugouResumeStore.save(
            tracks = queueSnapshot,
            currentTrack = track
        )
        val requestId = ++playbackRequestId
        pauseRequestedRequestId = -1
        stopDownloadController()
        cancelNetworkRecoveryRetry()
        updateState {
            it.copy(
                currentTrack = track.title,
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                playPauseEnabled = false,
                nextEnabled = resolveKugouNextEnabled(),
                feedbackText = getString(R.string.feedback_kugou_play_url_loading)
            )
        }
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "kugou_direct_play_url_request",
            properties = mapOf(
                "source" to "kugou",
                "feature" to "kugou_playback",
                "stage" to "play_url"
            )
        )
        backgroundExecutor.execute {
            val resolved = kugouDirectContentClient.getPlayUrlResult(
                hash = ref.hash,
                quality = ref.quality.ifBlank { "128" },
                albumAudioId = ref.albumAudioId
            )
            runOnUiThread {
                if (requestId != playbackRequestId) {
                    return@runOnUiThread
                }
                if (!resolved.isSuccess || resolved.playUrl == null) {
                    handleKugouPlayUrlFailure(resolved)
                    return@runOnUiThread
                }
                PostHogTracker.capture(
                    context = applicationContext,
                    eventName = "kugou_direct_play_url_success",
                    properties = mapOf(
                        "source" to "kugou",
                        "feature" to "kugou_playback",
                        "stage" to "play_url"
                    )
                )
                sourcePlaybackSession.markKugouActive(track)
                refreshCurrentPlaybackViews("kugou_play_url_resolved")
                prepareAndPlayKugouUrl(track, resolved.playUrl.url, requestId)
            }
        }
    }

    private fun handleKugouPlayUrlFailure(result: KugouPlayUrlResult) {
        val activeNetworkType = wifiNetworkGate.resolveActiveNetworkType()
        val isNetworkIssue = result.failureKind == KugouPlayUrlFailureKind.NETWORK ||
            result.httpCode == -1 ||
            result.httpCode in 500..599 ||
            activeNetworkType == "offline" ||
            result.errorCode.contains("NETWORK") ||
            result.errorCode.contains("TIMEOUT") ||
            result.errorCode.contains("HTTP_-1")

        if (isNetworkIssue) {
            appendRuntimeLog("kugou playback failure: network issue kind=${result.failureKind} errCode=${result.errCode} httpCode=${result.httpCode} -> keep session, pause playback")
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    playPauseEnabled = true,
                    feedbackText = "网络连接中断，等待网络恢复后可重试"
                )
            }
            showToastMessage("网络连接中断，等待网络恢复后重试")
            return
        }

        val isRestricted = result.failureKind in listOf(
            KugouPlayUrlFailureKind.VIP_REQUIRED,
            KugouPlayUrlFailureKind.PERMISSION_DENIED,
            KugouPlayUrlFailureKind.PAID_REQUIRED,
            KugouPlayUrlFailureKind.TRIAL_UNAVAILABLE
        )
        if (isRestricted) {
            val detailReason = when (result.failureKind) {
                KugouPlayUrlFailureKind.VIP_REQUIRED -> "VIP专享"
                KugouPlayUrlFailureKind.PERMISSION_DENIED -> "版权受限"
                KugouPlayUrlFailureKind.PAID_REQUIRED -> "付费专辑"
                KugouPlayUrlFailureKind.TRIAL_UNAVAILABLE -> "试听不可用"
                else -> "权限受限"
            }
            appendRuntimeLog("kugou playback failure: $detailReason -> attempt skip next")
            showToastMessage("当前曲目$detailReason，尝试播放下一首")
            if (skipBlockedKugouTrack("restricted_$detailReason")) {
                return
            }
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    playPauseEnabled = true,
                    feedbackText = "当前曲目$detailReason，无法播放"
                )
            }
            return
        }

        if (result.failureKind == KugouPlayUrlFailureKind.SESSION_REQUIRED) {
            appendRuntimeLog("kugou playback failure: session expired -> prompt re-login")
            clearKugouSessionState(clearStored = true)
            requestKugouLogin(
                reason = "play_failed_auto_reauth",
                action = KugouLoginRecoveryCoordinator.PendingAction.PLAY_TRACK
            )
            updateState {
                it.copy(
                    playPauseEnabled = false,
                    feedbackText = "酷狗登录已失效，已生成新登录二维码"
                )
            }
            showToastMessage("酷狗登录已失效，请重新扫码登录")
            return
        }

        appendRuntimeLog("kugou playback failure: unknown failure kind=${result.failureKind} errCode=${result.errCode} httpCode=${result.httpCode} -> keep session")
        updateState {
            it.copy(
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                playPauseEnabled = true,
                feedbackText = "歌曲解析失败，可重试或播放下一首"
            )
        }
        showToastMessage("歌曲暂无法播放，可重试或下一首")

        val errorCode = result.errorCode.ifBlank { "KUGOU_DIRECT_PLAY_URL_FAILED" }
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "kugou_direct_play_url_failed",
            properties = mapOf(
                "source" to "kugou",
                "feature" to "kugou_playback",
                "stage" to "play_url",
                "error_code" to errorCode,
                "failure_kind" to (result.failureKind?.name ?: "UNKNOWN"),
                "http_code" to result.httpCode,
                "kg_status" to result.status,
                "priv_status" to result.privStatus,
                "err_code" to result.errCode
            ),
            priority = PostHogTracker.Priority.HIGH
        )
    }

    private fun skipBlockedKugouTrack(reason: String): Boolean {
        val current = sourcePlaybackSession.currentKugouTrack()
        val nextTrack = if (kugouRadioSessionManager.isActive()) {
            kugouRadioSessionManager.next()
        } else {
            kugouQueueManager.getNext(current)
        }
        if (nextTrack == null || nextTrack.sourceTrackId == current?.sourceTrackId) {
            refreshCurrentPlaybackViews("${reason}_no_next")
            return false
        }
        appendRuntimeLog("kugou skip blocked reason=$reason next=${nextTrack.title}")
        updateKugouPlaybackUi(nextTrack, getString(R.string.feedback_next_pressed))
        refreshCurrentPlaybackViews("${reason}_next")
        playKugouTrack(nextTrack)
        return true
    }

    private fun prepareAndPlayKugouUrl(track: SourceTrack, playUrl: String, requestId: Int) {
        try {
            releasePlayer()
            val engine = ensurePlaybackEngine(OkHttpClient())
            engine.prepare(
                source = Uri.parse(playUrl),
                callback = object : PlaybackEngineCallback {
                    override fun onPrepared() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        if (pauseRequestedRequestId == requestId) {
                            appendRuntimeLog("kugou prepared requestId=$requestId skipped reason=pause-requested")
                            return
                        }
                        sourcePlaybackSession.markKugouActive(track)
                        refreshCurrentPlaybackViews("kugou_prepared")
                        observePlaybackAudioSession(source = "kugou_on_prepared")
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "play_success",
                            properties = mapOf(
                                "track_id" to track.sourceTrackId,
                                "source" to "kugou",
                                "decoder" to "exo_remote_url"
                            )
                        )
                        engine.play()
                        runOnUiThread {
                            updateState {
                                it.copy(
                                    currentTrack = track.title,
                                    isPlaying = true,
                                    playbackStatusRes = R.string.status_playing,
                                    playPauseLabelRes = R.string.action_pause,
                                    playPauseEnabled = true,
                                    nextEnabled = resolveKugouNextEnabled(),
                                    feedbackText = getString(R.string.feedback_kugou_play_success, track.title)
                                )
                            }
                        }
                    }

                    override fun onCompletion() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        runOnUiThread {
                            val radioNextTrack = if (kugouRadioSessionManager.isActive()) {
                                kugouRadioSessionManager.next()
                            } else {
                                null
                            }
                            if (radioNextTrack != null) {
                                updateKugouPlaybackUi(radioNextTrack, getString(R.string.feedback_next_pressed))
                                refreshCurrentPlaybackViews("kugou_radio_completion_next")
                                playKugouTrack(radioNextTrack)
                                return@runOnUiThread
                            }
                            val nextTrack = kugouQueueManager.getNext(track)
                            if (nextTrack != null) {
                                updateKugouPlaybackUi(nextTrack, getString(R.string.feedback_next_pressed))
                                refreshCurrentPlaybackViews("kugou_queue_completion_next")
                                playKugouTrack(nextTrack)
                                return@runOnUiThread
                            }
                            updateState {
                                it.copy(
                                    isPlaying = false,
                                    playbackStatusRes = R.string.status_paused,
                                    playPauseLabelRes = R.string.action_play,
                                    feedbackText = getString(R.string.feedback_end_of_queue)
                                )
                            }
                        }
                    }

                    override fun onError(code: Int, detail: String) {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        val category = categorizePlaybackError(code, detail)
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_failed",
                            properties = mapOf(
                                "track_id" to track.sourceTrackId,
                                "source" to "kugou",
                                "stage" to "kugou_remote_url",
                                "error_code" to mapPlaybackErrorCode(code, category),
                                "error_summary" to detail.take(160)
                            ),
                            priority = PostHogTracker.Priority.HIGH
                        )
                        runOnUiThread {
                            releasePlayer()
                            updateState {
                                it.copy(
                                    isPlaying = false,
                                    playbackStatusRes = R.string.status_paused,
                                    playPauseLabelRes = R.string.action_play,
                                    playPauseEnabled = true,
                                    feedbackText = "播放异常或网络中断，等待网络恢复后可重试"
                                )
                            }
                            showToastMessage("播放异常或网络中断，请稍后重试")
                        }
                    }

                    override fun onBufferingStart() {
                        appendRuntimeLog("kugou buffering start track=${track.title}")
                    }

                    override fun onBufferingEnd() {
                        appendRuntimeLog("kugou buffering end track=${track.title}")
                    }

                    override fun onPlayStateChanged(isPlaying: Boolean, reason: String) {
                        syncPlaybackStateFromEngine(requestId, isPlaying, reason)
                    }
                }
            )
            updateState {
                it.copy(
                    feedbackText = getString(R.string.feedback_kugou_play_buffering, track.title)
                )
            }
        } catch (e: Exception) {
            appendRuntimeLog("kugou playback exception type=${e.javaClass.simpleName} msg=${e.message}")
            releasePlayer()
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    playPauseEnabled = true,
                    feedbackText = "播放加载异常，请稍后重试"
                )
            }
            showToastMessage("播放加载异常，请稍后重试")
        }
    }

    private fun buildLikeStatusItem(
        track: SourceTrack,
        remoteStatus: String,
        ingestStatus: String,
        failureReason: String
    ): LikeStatusItem {
        return LikeStatusItem(
            source = track.source,
            sourceTrackId = track.sourceTrackId,
            title = track.title,
            artist = track.artist,
            hash = track.playbackRef.hash,
            actionAtMs = System.currentTimeMillis(),
            remoteStatus = remoteStatus,
            ingestStatus = ingestStatus,
            failureReason = failureReason
        )
    }

    private fun renderLikeStatusPage() {
        if (!this::likeStatusList.isInitialized) {
            return
        }
        likeStatusList.removeAllViews()
        val items = likeStatusStore.load()
        if (this::likeStatusBadge.isInitialized) {
            likeStatusBadge.text = if (items.isEmpty()) {
                getString(R.string.like_status_badge_placeholder)
            } else {
                getString(R.string.like_status_count_format, items.size)
            }
        }
        if (items.isEmpty()) {
            likeStatusList.addView(sourceRowRenderer.buildEmptyRow(getString(R.string.like_status_empty)))
            return
        }
        items.forEachIndexed { index, item ->
            val subtitle = item.artist.ifBlank { getString(R.string.track_artist_server) }
            val ref = SourcePlaybackRef(
                source = item.source,
                primaryId = item.sourceTrackId.ifBlank { item.hash },
                hash = item.hash
            )
            val track = SourceTrack(
                source = item.source,
                sourceTrackId = item.sourceTrackId.ifBlank { item.hash },
                title = item.title,
                artist = item.artist,
                playbackRef = ref
            )
            val row = sourceRowRenderer.buildKugouTrackRow(
                track = track,
                subtitleText = subtitle,
                active = false,
                onClick = {
                    if (item.source == MusicSource.KUGOU) {
                        playKugouTrack(track)
                    }
                },
                onLike = {
                    requestLikeTrack(track)
                }
            )
            sourceRowRenderer.addRow(likeStatusList, row, index)
        }
    }

    private fun playFromList(index: Int, source: ListSource) {
        dailyRecommendCoordinator.markManualQueueSelected(source.name.lowercase(Locale.US))
        val targetTracks = if (source == ListSource.LIBRARY) libraryTracks else loadedTracks
        if (targetTracks.isEmpty()) {
            updateState { it.copy(feedbackText = getString(R.string.feedback_need_emby)) }
            return
        }

        if (source == ListSource.LIBRARY) {
            val safeLibraryIndex = index.coerceIn(0, targetTracks.lastIndex)
            val endExclusive = (safeLibraryIndex + DEFAULT_HOME_QUEUE_SIZE).coerceAtMost(targetTracks.size)
            loadedTracks = targetTracks.subList(safeLibraryIndex, endExclusive)
            currentTrackIndex = 0
        } else {
            val safeIndex = index.coerceIn(0, loadedTracks.lastIndex)
            currentTrackIndex = safeIndex
        }
        previewArtistOverride = loadedTracks[currentTrackIndex].artist.ifBlank { null }
        syncNativeQueueToCurrentIndex()
        val first = loadedTracks[currentTrackIndex].title

        val feedbackRes = if (source == ListSource.QUEUE) R.string.feedback_play_now_queue else R.string.feedback_play_now_library
        updateState {
            it.copy(
                currentTrack = first,
                nextEnabled = hasNextTrack(),
                feedbackText = getString(feedbackRes),
                isPlaying = true,
                playbackStatusRes = R.string.status_playing,
                playPauseLabelRes = R.string.action_pause
            )
        }
        rebuildTrackLists()
        playTrackAtCurrentIndex(if (source == ListSource.QUEUE) "queue_tap" else "library_tap")
    }

    private fun promptDeleteSourceTrack(track: EmbyTrack) {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_delete_source_title)
            .setMessage(getString(R.string.dialog_delete_source_message_final, track.title))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                deleteSourceTrack(track)
            }
            .show()
    }

    private fun deleteSourceTrack(track: EmbyTrack) {
        val base = embySessionBaseUrl
        val token = embyAccessToken
        if (base.isNullOrBlank() || token.isNullOrBlank()) {
            updateState {
                it.copy(feedbackText = getString(R.string.feedback_delete_source_missing_session))
            }
            showToast(R.string.toast_delete_source_failed)
            return
        }
        val wasPlaying = uiState.isPlaying
        appendRuntimeLog("delete source start track=${track.title} id=${shortId(track.id)}")
        val embyClient = embyApi.buildHttpClient(base, resolveCfReferenceDomain())
        backgroundExecutor.execute {
            val code = requestDeleteTrackFromEmby(base, token, track.id, embyClient)
            runOnUiThread {
                if (code !in 200..299 && code != 404) {
                    appendRuntimeLog("delete source failed code=$code track=${track.title} id=${shortId(track.id)}")
                    updateState {
                        it.copy(feedbackText = getString(R.string.feedback_delete_source_failed, code))
                    }
                    showToast(R.string.toast_delete_source_failed)
                    return@runOnUiThread
                }
                val outcome = applyDeletedTrackLocally(track.id)
                if (!outcome.removedAnything) {
                    appendRuntimeLog("delete source local-miss track=${track.title} id=${shortId(track.id)}")
                    updateState {
                        it.copy(
                            feedbackText = getString(
                                R.string.feedback_delete_source_success,
                                track.title
                            ),
                            nextEnabled = hasNextTrack()
                        )
                    }
                    showToast(R.string.toast_delete_source_success)
                    return@runOnUiThread
                }
                if (outcome.removedCurrentTrack && !outcome.queueEmptyAfterDelete && wasPlaying) {
                    appendRuntimeLog("delete source removed-current autoplay-next index=$currentTrackIndex")
                    updateState {
                        it.copy(
                            feedbackText = getString(
                                R.string.feedback_delete_source_skip_next,
                                loadedTracks[currentTrackIndex].title
                            ),
                            nextEnabled = hasNextTrack()
                        )
                    }
                    playTrackAtCurrentIndex()
                } else if (outcome.queueEmptyAfterDelete) {
                    updateState {
                        it.copy(
                            feedbackText = getString(R.string.feedback_delete_source_queue_empty),
                            nextEnabled = false
                        )
                    }
                } else if (outcome.removedCurrentTrack) {
                    updateState {
                        it.copy(
                            feedbackText = getString(
                                R.string.feedback_delete_source_current_selected,
                                loadedTracks[currentTrackIndex].title
                            ),
                            nextEnabled = hasNextTrack()
                        )
                    }
                } else {
                    updateState {
                        it.copy(
                            feedbackText = getString(
                                R.string.feedback_delete_source_success,
                                track.title
                            ),
                            nextEnabled = hasNextTrack()
                        )
                    }
                }
                appendRuntimeLog("delete source success code=$code track=${track.title} id=${shortId(track.id)}")
                showToast(R.string.toast_delete_source_success)
            }
        }
    }

    private fun requestDeleteTrackFromEmby(
        embyBase: String,
        token: String,
        trackId: String,
        httpClient: OkHttpClient
    ): Int {
        val endpoint = "$embyBase/Items/${urlEncode(trackId)}?api_key=${urlEncode(token)}"
        return try {
            val request = Request.Builder()
                .url(endpoint)
                .delete()
                .header("Accept", "application/json")
                .header("X-Emby-Token", token)
                .build()
            val callClient = httpClient.newBuilder()
                .connectTimeout(6000L, TimeUnit.MILLISECONDS)
                .readTimeout(10000L, TimeUnit.MILLISECONDS)
                .build()
            callClient.newCall(request).execute().use { response ->
                response.code()
            }
        } catch (e: Exception) {
            appendRuntimeLog("delete source exception type=${e.javaClass.simpleName} msg=${e.message}")
            -1
        }
    }

    private fun applyDeletedTrackLocally(trackId: String): DeleteTrackOutcome {
        val queueBefore = loadedTracks
        val removedIndices = mutableListOf<Int>()
        queueBefore.forEachIndexed { index, item ->
            if (item.id == trackId) {
                removedIndices.add(index)
            }
        }
        val removedFromQueue = removedIndices.isNotEmpty()
        val removedCurrentTrack = removedIndices.contains(currentTrackIndex)
        if (removedFromQueue) {
            val removedBeforeCurrent = removedIndices.count { it < currentTrackIndex }
            loadedTracks = queueBefore.filterNot { it.id == trackId }
            currentTrackIndex = when {
                loadedTracks.isEmpty() -> 0
                removedCurrentTrack -> currentTrackIndex.coerceAtMost(loadedTracks.lastIndex)
                else -> (currentTrackIndex - removedBeforeCurrent).coerceIn(0, loadedTracks.lastIndex)
            }
        }
        val removedFromLibrary = libraryTracks.removeAll { it.id == trackId }
        removeTrackFromTodayRecommendCache(trackId)
        removeTrackDownloadArtifacts(trackId)

        val removedAnything = removedFromQueue || removedFromLibrary
        if (!removedAnything) {
            return DeleteTrackOutcome(
                removedFromQueue = false,
                removedCurrentTrack = false,
                queueEmptyAfterDelete = loadedTracks.isEmpty(),
                removedAnything = false
            )
        }
        if (loadedTracks.isEmpty()) {
            playbackRequestId += 1
            stopDownloadController()
            releasePlayer()
            previewArtistOverride = null
            updateState {
                it.copy(
                    currentTrack = getString(R.string.track_not_loaded),
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    playPauseEnabled = false,
                    nextEnabled = false
                )
            }
            rebuildTrackLists()
            return DeleteTrackOutcome(
                removedFromQueue = removedFromQueue,
                removedCurrentTrack = removedCurrentTrack,
                queueEmptyAfterDelete = true,
                removedAnything = true
            )
        }
        currentTrackIndex = currentTrackIndex.coerceIn(0, loadedTracks.lastIndex)
        previewArtistOverride = loadedTracks[currentTrackIndex].artist.ifBlank { null }
        syncNativeQueueToCurrentIndex()
        updateState {
            it.copy(
                currentTrack = loadedTracks[currentTrackIndex].title,
                playPauseEnabled = true,
                nextEnabled = hasNextTrack()
            )
        }
        rebuildTrackLists()
        return DeleteTrackOutcome(
            removedFromQueue = removedFromQueue,
            removedCurrentTrack = removedCurrentTrack,
            queueEmptyAfterDelete = false,
            removedAnything = true
        )
    }

    private fun hasNextTrack(): Boolean {
        if (loadedTracks.isEmpty()) {
            return false
        }
        return currentTrackIndex < loadedTracks.lastIndex
    }

    private fun autoCleanupDownloadCacheAfterTrackCompletion(completedTrackId: String) {
        if (completedTrackId.isBlank()) {
            return
        }
        val keepTrackId = loadedTracks.getOrNull(currentTrackIndex + 1)?.id
            ?.takeIf { it.isNotBlank() && it != completedTrackId }
        val cleared = clearDownloadCacheFiles(
            reason = "track-complete",
            keepTrackId = keepTrackId
        )
        appendRuntimeLog(
            "download-cache auto-cleanup completedTrackId=$completedTrackId keepTrackId=${keepTrackId.orEmpty()} success=$cleared"
        )
        refreshDownloadCacheInfoUi()
    }

    private fun moveToNextTrack(): String? {
        if (!hasNextTrack()) {
            return null
        }
        currentTrackIndex = (currentTrackIndex + 1).coerceAtMost(loadedTracks.lastIndex)
        val currentTitle = loadedTracks[currentTrackIndex].title
        syncNativeQueueToCurrentIndex()
        maybeRefillQueueAtTail("next-track")
        return currentTitle
    }

    private fun maybeRefillQueueAtTail(trigger: String) {
        if (queueTailRefillInFlight) {
            return
        }
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "queue_tail_refill", promptUser = false)) {
            return
        }
        if (loadedTracks.size < 4) {
            return
        }
        val remaining = loadedTracks.lastIndex - currentTrackIndex
        if (remaining > 2) {
            return
        }
        val base = embySessionBaseUrl ?: return
        var userId = embySessionUserId ?: return
        var token = embyAccessToken ?: return
        val credentials = EmbyCredentials(
            baseUrl = embyBaseUrlInput.text.toString().trim(),
            username = embyUsernameInput.text.toString().trim(),
            password = embyPasswordInput.text.toString().trim(),
            cfReferenceDomain = resolveCfReferenceDomain()
        )
        queueTailRefillInFlight = true

        val removedPlayed = currentTrackIndex.coerceAtLeast(0)
        if (removedPlayed > 0) {
            loadedTracks = loadedTracks.drop(currentTrackIndex)
            currentTrackIndex = 0
            syncNativeQueueToCurrentIndex()
            rebuildTrackLists()
        }

        appendRuntimeLog("queue tail refill start trigger=$trigger removed=$removedPlayed keep=${loadedTracks.size}")
        val embyClient = embyApi.buildHttpClient(base, credentials.cfReferenceDomain)
        backgroundExecutor.execute {
            var response = embyApi.executeGet(
                endpoint = embyApi.buildRecommendedItemsUrl(base, userId, token, DEFAULT_HOME_QUEUE_SIZE),
                token = token,
                requestLabel = "GET /Users/{id}/Items (Tail Refill/${DEFAULT_HOME_QUEUE_SIZE})",
                log = { message -> appendRuntimeLog("queue-refill $message") },
                httpClient = embyClient
            )
            if (response.code == 401 && credentials.username.isNotEmpty() && credentials.password.isNotEmpty()) {
                val refreshed = embyApi.authenticateByName(
                    embyBase = base,
                    username = credentials.username,
                    password = credentials.password,
                    log = { message -> appendRuntimeLog("queue-refill $message") },
                    httpClient = embyClient
                )
                if (refreshed != null) {
                    userId = refreshed.userId
                    token = refreshed.accessToken
                    embySessionUserId = refreshed.userId
                    embyAccessToken = refreshed.accessToken
                    embySessionCache.persistCachedSessionAuth(base, credentials.username, refreshed)
                    response = embyApi.executeGet(
                        endpoint = embyApi.buildRecommendedItemsUrl(base, userId, token, DEFAULT_HOME_QUEUE_SIZE),
                        token = token,
                        requestLabel = "GET /Users/{id}/Items (Tail Refill Retry/${DEFAULT_HOME_QUEUE_SIZE})",
                        log = { message -> appendRuntimeLog("queue-refill $message") },
                        httpClient = embyClient
                    )
                }
            }
            val fetched = if (response.code in 200..299) TrackCodec.parseTrackItems(response.payload) else emptyList()
            runOnUiThread {
                queueTailRefillInFlight = false
                if (response.code !in 200..299 || fetched.isEmpty()) {
                    appendRuntimeLog("queue tail refill skip code=${response.code} fetched=${fetched.size}")
                    return@runOnUiThread
                }
                val existingIds = HashSet<String>(loadedTracks.size * 2 + fetched.size)
                loadedTracks.forEach { existingIds.add(it.id) }
                val append = fetched.filter { existingIds.add(it.id) }.take(DEFAULT_HOME_QUEUE_SIZE)
                if (append.isEmpty()) {
                    appendRuntimeLog("queue tail refill no-append reason=dedupe")
                    return@runOnUiThread
                }
                loadedTracks = loadedTracks + append
                syncNativeQueueToCurrentIndex()
                rebuildTrackLists()
                updateState {
                    it.copy(
                        nextEnabled = hasNextTrack(),
                        feedbackText = getString(
                            R.string.feedback_queue_tail_refill,
                            append.size,
                            removedPlayed
                        )
                    )
                }
                appendRuntimeLog("queue tail refill done appended=${append.size} total=${loadedTracks.size}")
            }
        }
    }

    private fun syncNativeQueueToCurrentIndex(): Boolean {
        if (!NativePlaybackBridge.isAvailable() || loadedTracks.isEmpty()) {
            return false
        }
        val first = NativePlaybackBridge.initializeQueue(loadedTracks.map { it.title }) ?: return false
        if (first.isEmpty()) {
            return false
        }
        for (i in 0 until currentTrackIndex) {
            val next = NativePlaybackBridge.nextTitle() ?: return false
            if (next.isEmpty()) {
                return false
            }
        }
        return true
    }

    private fun showToast(@StringRes textRes: Int) {
        val toast = Toast.makeText(this, textRes, Toast.LENGTH_SHORT)
        toast.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dpToPx(56))
        toast.show()
    }

    private fun showToastMessage(message: String) {
        val toast = Toast.makeText(this, message, Toast.LENGTH_SHORT)
        toast.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dpToPx(56))
        toast.show()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun refreshPlayPauseButtonBackground() {
        if (!this::playPauseButton.isInitialized) {
            return
        }
        playPauseButton.background = buildPlayPauseButtonBackground(Color.parseColor("#38BDF8"))
    }

    private fun buildPlayPauseButtonBackground(strokeColor: Int): StateListDrawable {
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                buildPlayPauseButtonShape(
                    startColor = Color.parseColor("#55BDE6"),
                    endColor = Color.parseColor("#2A9FD8"),
                    strokeColor = strokeColor
                )
            )
            addState(
                intArrayOf(),
                buildPlayPauseButtonShape(
                    startColor = Color.parseColor("#5FD3FF"),
                    endColor = Color.parseColor("#2A9FD8"),
                    strokeColor = strokeColor
                )
            )
        }
    }

    private fun buildPlayPauseButtonShape(startColor: Int, endColor: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(startColor, endColor)
        ).apply {
            shape = GradientDrawable.OVAL
            setStroke(dpToPx(3), strokeColor)
        }
    }

    private fun startUiProgressTicker() {
        uiProgressHandler.removeCallbacks(uiProgressTicker)
        uiProgressHandler.post(uiProgressTicker)
    }

    private fun stopUiProgressTicker() {
        uiProgressHandler.removeCallbacks(uiProgressTicker)
    }

    private fun refreshProgressMetrics() {
        if (!this::playbackProgressValue.isInitialized || !this::playbackDurationValue.isInitialized || !this::downloadProgressValue.isInitialized || !this::playbackSeekBar.isInitialized) {
            return
        }
        val snapshot = currentSourcePlaybackSnapshot()
        if (snapshot == null) {
            playbackProgressValue.text = formatDurationClock(-1L)
            playbackDurationValue.text = formatDurationClock(-1L)
            downloadProgressValue.text = getString(R.string.download_progress_placeholder)
            if (!isUserSeeking) {
                playbackSeekBar.progress = 0
            }
            homeLyricsBinder.renderPosition(0L)
            maybeSyncServiceCommandTrace()
            return
        }

        val engineDurationMs = playbackEngine?.durationMs() ?: -1L
        val durationMs = if (snapshot.source == MusicSource.EMBY) {
            val track = loadedTracks.getOrNull(currentTrackIndex)
            if (track != null) resolveTrackDurationMs(track, engineDurationMs) else snapshot.durationMs
        } else {
            snapshot.durationMs
        }
        val positionMsRaw = playbackEngine?.currentPositionMs() ?: -1L
        val positionMs = positionMsRaw.coerceAtLeast(0L)
        observePlaybackAudioSession(source = "progress_tick")
        val positionText = if (positionMsRaw >= 0L) {
            formatDurationClock(positionMs)
        } else {
            "--:--"
        }
        val totalText = if (durationMs > 0L) {
            formatDurationClock(durationMs)
        } else {
            "--:--"
        }
        playbackProgressValue.text = positionText
        playbackDurationValue.text = totalText
        if (!isUserSeeking) {
            val seekProgress = if (durationMs > 0L) {
                ((positionMs * SEEK_BAR_MAX.toLong()) / durationMs).toInt().coerceIn(0, SEEK_BAR_MAX)
            } else {
                0
            }
            playbackSeekBar.progress = seekProgress
        }
        homeLyricsBinder.renderPosition(positionMs)
        maybePersistPlaybackResumeState(positionMs = positionMs)
        maybeSyncServiceCommandTrace()
        reportPlaybackStateToService()

        if (snapshot.source == MusicSource.KUGOU) {
            downloadProgressValue.text = getString(R.string.download_progress_placeholder)
            return
        }

        val track = loadedTracks.getOrNull(currentTrackIndex) ?: run {
            downloadProgressValue.text = getString(R.string.download_progress_placeholder)
            return
        }
        val state = getOrCreateTrackDownloadState(track)
        val downloadedBytes = state.downloadedBytes.coerceAtLeast(0L)
        val totalBytes = state.totalBytes
        val downloadedText = Formatter.formatShortFileSize(this, downloadedBytes)
        val totalBytesText = if (totalBytes > 0L) {
            Formatter.formatShortFileSize(this, totalBytes)
        } else {
            "?"
        }
        val playableSec = estimatePlayableSeconds(track, durationMs)
        val playableText = formatDurationClock(playableSec * 1000L)
        val durationText = if (durationMs > 0L) {
            formatDurationClock(durationMs)
        } else {
            "--:--"
        }
        downloadProgressValue.text = getString(
            R.string.download_progress_format,
            downloadedText,
            totalBytesText,
            playableText,
            durationText
        )
    }

    private fun observePlaybackAudioSession(source: String) {
        val engine = playbackEngine ?: return
        val sessionId = engine.audioSessionId()
        if (sessionId <= 0) {
            return
        }
        val changed = sessionId != lastObservedAudioSessionId
        if (changed) {
            lastObservedAudioSessionId = sessionId
            appendRuntimeLog("audio session observed id=$sessionId source=$source")
        }
        if (this::equalizerManager.isInitialized) {
            equalizerManager.onSessionChanged(sessionId, source)
            refreshEqualizerSettingsUi()
        }
    }

    private fun openSystemEqualizerSessionIfPossible(sessionId: Int, source: String) {
        if (!USE_SYSTEM_EQ_INHERIT_MODE || eqEnabled || sessionId <= 0) {
            return
        }
        if (systemEqSessionId == sessionId) {
            return
        }
        closeSystemEqualizerSession("reopen:$source")
        val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        }
        val hasReceiver = runCatching {
            packageManager.queryBroadcastReceivers(intent, 0).isNotEmpty()
        }.getOrDefault(false)
        if (!hasReceiver) {
            appendRuntimeLog("system-eq open skip no-receiver session=$sessionId source=$source")
            maybeShowSystemEqUnavailableHint()
            return
        }
        runCatching {
            sendBroadcast(intent)
            systemEqSessionId = sessionId
            systemEqFallbackHintShown = false
            appendRuntimeLog("system-eq open session=$sessionId source=$source")
        }.onFailure { error ->
            appendRuntimeLog(
                "system-eq open fail session=$sessionId source=$source type=${error.javaClass.simpleName} msg=${error.message}"
            )
            maybeShowSystemEqUnavailableHint()
        }
    }

    private fun closeSystemEqualizerSession(source: String) {
        val openedSession = systemEqSessionId
        if (openedSession <= 0) {
            return
        }
        runCatching {
            val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, openedSession)
            }
            sendBroadcast(intent)
            appendRuntimeLog("system-eq close session=$openedSession source=$source")
        }.onFailure { error ->
            appendRuntimeLog(
                "system-eq close fail session=$openedSession source=$source type=${error.javaClass.simpleName} msg=${error.message}"
            )
        }
        systemEqSessionId = -1
    }

    private fun maybeShowSystemEqUnavailableHint() {
        val now = SystemClock.elapsedRealtime()
        if (systemEqFallbackHintShown && now - lastSystemEqUnavailableToastAtMs < SYSTEM_EQ_HINT_TOAST_INTERVAL_MS) {
            return
        }
        systemEqFallbackHintShown = true
        lastSystemEqUnavailableToastAtMs = now
        showToast(R.string.toast_eq_system_unavailable_use_app_eq)
        if (this::uiState.isInitialized) {
            updateState {
                it.copy(feedbackText = getString(R.string.feedback_eq_system_unavailable_use_app_eq))
            }
        }
    }

    private fun maybeSyncServiceCommandTrace() {
        if (!this::playbackStateStore.isInitialized) {
            return
        }
        val trace = playbackStateStore.readCommandTrace()
        if (trace.updatedAtMs <= 0L || trace.updatedAtMs == lastObservedCommandTraceAtMs) {
            return
        }
        lastObservedCommandTraceAtMs = trace.updatedAtMs
        appendRuntimeLog(
            "service cmd result action=${trace.action} source=${trace.source} handled=${trace.handled} detail=${trace.detail}"
        )
    }

    private fun applySeekTarget(targetMs: Long) {
        if (targetMs < 0L) {
            refreshProgressMetrics()
            return
        }
        val engine = playbackEngine
        if (engine == null) {
            refreshProgressMetrics()
            return
        }
        val ok = engine.seekTo(targetMs)
        appendRuntimeLog("play seek targetMs=$targetMs ok=$ok")
        if (!ok) {
            updateState {
                it.copy(feedbackText = getString(R.string.feedback_seek_failed))
            }
        }
        refreshProgressMetrics()
    }

    private fun categorizePlaybackError(code: Int, detail: String): PlaybackFailureCategory {
        val lower = detail.lowercase(Locale.US)
        if (code == 4003 ||
            code in 4000..4099 ||
            lower.contains("mediacodec") ||
            lower.contains("renderer") ||
            lower.contains("decode")
        ) {
            return PlaybackFailureCategory.DECODER_FAILURE
        }
        if (code in 2000..2099 || lower.contains("timeout") || lower.contains("network") || lower.contains("connection")) {
            return PlaybackFailureCategory.NETWORK_FAILURE
        }
        if (lower.contains("http") || lower.contains("container") || lower.contains("unsupported") || lower.contains("parser")) {
            return PlaybackFailureCategory.SOURCE_FAILURE
        }
        return PlaybackFailureCategory.UNKNOWN
    }

    private fun mapPlaybackErrorCode(code: Int, category: PlaybackFailureCategory): String {
        return when (category) {
            PlaybackFailureCategory.DECODER_FAILURE -> {
                if (code == 4003) "CODEC_INIT_TIMEOUT" else "DECODER_FAILURE"
            }
            PlaybackFailureCategory.NETWORK_FAILURE -> {
                if (code > 0) "NETWORK_$code" else "NETWORK_FAILURE"
            }
            PlaybackFailureCategory.SOURCE_FAILURE -> {
                if (code > 0) "SOURCE_$code" else "SOURCE_FAILURE"
            }
            PlaybackFailureCategory.UNKNOWN -> {
                if (code > 0) "UNKNOWN_$code" else "UNKNOWN_FAILURE"
            }
        }
    }

    private fun handlePlaybackErrorAutoSkip(
        requestId: Int,
        code: Int,
        detail: String,
        source: String
    ) {
        if (requestId != playbackRequestId) {
            return
        }
        val category = categorizePlaybackError(code, detail)
        synchronized(playbackErrorHandleLock) {
            if (playbackErrorHandledRequestId == requestId) {
                return
            }
            playbackErrorHandledRequestId = requestId
        }
        val track = loadedTracks.getOrNull(currentTrackIndex)
        appendRuntimeLog(
            "playback error source=$source requestId=$requestId category=$category code=$code detail=$detail track=${track?.title ?: "<unknown>"}"
        )
        if (category == PlaybackFailureCategory.NETWORK_FAILURE) {
            runOnUiThread {
                if (requestId != playbackRequestId) {
                    return@runOnUiThread
                }
                val activeTrack = loadedTracks.getOrNull(currentTrackIndex)
                if (activeTrack == null) {
                    return@runOnUiThread
                }
                cancelNetworkRecoveryRetry()
                scheduleNetworkRecoveryRetry(activeTrack.id, source)
            }
            return
        }
        runOnUiThread {
            if (requestId != playbackRequestId) {
                return@runOnUiThread
            }
            val nextTitle = moveToNextTrack()
            if (nextTitle != null) {
                updateState {
                    it.copy(
                        currentTrack = nextTitle,
                        isPlaying = false,
                        playbackStatusRes = R.string.status_paused,
                        playPauseLabelRes = R.string.action_play,
                        nextEnabled = hasNextTrack(),
                        feedbackText = getString(R.string.feedback_auto_skipped_failed_track)
                    )
                }
                rebuildTrackLists()
                refreshCurrentPlaybackViews("emby_error_skip")
                playTrackAtCurrentIndex()
            } else {
                updateState {
                    it.copy(
                        isPlaying = false,
                        playbackStatusRes = R.string.status_paused,
                        playPauseLabelRes = R.string.action_play,
                        nextEnabled = false,
                        feedbackText = getString(R.string.feedback_no_next_after_failed_track)
                    )
                }
                rebuildTrackLists()
                refreshCurrentPlaybackViews("emby_error_no_next")
            }
        }
    }

    private fun scheduleNetworkRecoveryRetry(trackId: String, source: String) {
        if (trackId.isBlank()) {
            return
        }
        val track = loadedTracks.getOrNull(currentTrackIndex)
        val trackTitle = track?.title ?: getString(R.string.track_not_loaded)
        if (!networkRecoveryRetryScheduled || networkRecoveryRetryTrackId != trackId) {
            appendRuntimeLog("network retry schedule source=$source track=$trackTitle")
        }
        networkRecoveryRetryScheduled = true
        networkRecoveryRetryTrackId = trackId
        updateState {
            it.copy(
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                feedbackText = "动作反馈：网络中断，等待恢复后重试当前歌曲"
            )
        }
        uiProgressHandler.removeCallbacks(networkRecoveryRetryRunnable)
        uiProgressHandler.postDelayed(networkRecoveryRetryRunnable, NETWORK_RECOVERY_RETRY_INTERVAL_MS)
    }

    private fun cancelNetworkRecoveryRetry() {
        networkRecoveryRetryScheduled = false
        networkRecoveryRetryTrackId = ""
        uiProgressHandler.removeCallbacks(networkRecoveryRetryRunnable)
    }

    private fun resolveTrackDurationMs(track: EmbyTrack, durationMsHint: Long): Long {
        if (durationMsHint > 0L) {
            return durationMsHint
        }
        return runTimeTicksToDurationMs(track.runtimeTicks)
    }

    private fun runTimeTicksToDurationMs(runTimeTicks: Long): Long {
        if (runTimeTicks <= 0L) {
            return -1L
        }
        // Emby RunTimeTicks follows .NET ticks (100ns per tick).
        return (runTimeTicks / 10_000L).coerceAtLeast(0L)
    }

    private fun formatDurationClock(durationMs: Long): String {
        if (durationMs < 0L) {
            return "00:00"
        }
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun maybeAutoRefreshQueueRecommendations(trigger: String) {
        if (!explicitEmbyUserActivation) {
            appendRuntimeLog("queue auto refresh skip trigger=$trigger reason=default-kugou-startup")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "emby_auto_refresh_skipped",
                properties = mapOf(
                    "stage" to "startup_source_gate",
                    "reason" to "default_kugou_startup",
                    "trigger" to trigger
                )
            )
            return
        }
        if (loadedTracks.isNotEmpty()) {
            return
        }
        if (queueAutoRefreshInFlight) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastQueueAutoRefreshMs < AUTO_QUEUE_REFRESH_COOLDOWN_MS) {
            return
        }
        val credentials = EmbyCredentials(
            baseUrl = embyBaseUrlInput.text.toString().trim(),
            username = embyUsernameInput.text.toString().trim(),
            password = embyPasswordInput.text.toString().trim(),
            cfReferenceDomain = resolveCfReferenceDomain()
        )
        if (credentials.baseUrl.isEmpty() || credentials.username.isEmpty() || credentials.password.isEmpty()) {
            appendRuntimeLog("queue auto refresh skip trigger=$trigger reason=missing-emby-credentials")
            return
        }
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "queue_auto_refresh", promptUser = true)) {
            return
        }
        lastQueueAutoRefreshMs = now
        queueAutoRefreshInFlight = true
        appendRuntimeLog("queue auto refresh start trigger=$trigger")
        requestTracksFromEmby(
            credentials = credentials,
            onFinished = {
                queueAutoRefreshInFlight = false
                appendRuntimeLog("queue auto refresh finish trigger=$trigger tracks=${loadedTracks.size}")
            }
        )
    }

    private fun requestTracksFromEmby(
        credentials: EmbyCredentials,
        onFinished: (() -> Unit)? = null,
        forceRefreshRecommendations: Boolean = false
    ) {
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "emby_load", promptUser = true)) {
            onFinished?.invoke()
            updateState {
                it.copy(
                    testEmbyEnabled = true,
                    embyStatusText = getString(R.string.emby_status_failed),
                    feedbackText = getString(R.string.feedback_network_wifi_required)
                )
            }
            showToast(R.string.toast_network_wifi_required)
            return
        }
        appendRuntimeLog("emby load start base=${credentials.baseUrl}")
        updateState {
            it.copy(
                testEmbyEnabled = false,
                embyStatusText = getString(R.string.emby_status_testing),
                feedbackText = getString(R.string.feedback_emby_testing)
            )
        }

        backgroundExecutor.execute {
            val result = fetchTracksFromEmby(
                credentials = credentials,
                forceRefreshRecommendations = forceRefreshRecommendations
            )
            runOnUiThread {
                try {
                    if (result.success) {
                        appendRuntimeLog("emby load success tracks=${result.tracks.size}")
                        loadedTracks = result.tracks.take(DEFAULT_HOME_QUEUE_SIZE)
                        embySessionBaseUrl = result.embyBase
                        embySessionUserId = result.embyUserId
                        embyAccessToken = result.accessToken
                        libraryTracks.clear()
                        libraryNextStartIndex = 0
                        libraryTotalRecordCount = Int.MAX_VALUE
                        currentTrackIndex = 0
                        previewArtistOverride = loadedTracks.firstOrNull()?.artist?.takeIf { it.isNotBlank() }
                        playbackRequestId += 1
                        stopDownloadController()
                        releasePlayer()
                        val firstTrack = loadedTracks.firstOrNull()?.title
                            ?: getString(R.string.track_not_loaded)
                        persistCredentials(credentials)
                        val nativeSynced = syncNativeQueueToCurrentIndex()
                        val feedbackTail = if (nativeSynced) {
                            result.feedbackText
                        } else {
                            result.feedbackText + "\n- 原生队列不可用，播放保持降级模式"
                        }
                        updateState {
                            it.copy(
                                currentTrack = firstTrack,
                                playbackStatusRes = R.string.status_paused,
                                playPauseLabelRes = R.string.action_play,
                                isPlaying = false,
                                playPauseEnabled = true,
                                nextEnabled = hasNextTrack(),
                                testEmbyEnabled = true,
                                embyStatusText = result.statusText,
                                feedbackText = getString(R.string.feedback_emby_autosaved) + "\n- " + feedbackTail
                            )
                        }
                        rebuildTrackLists()
                        if (selectedPage == PAGE_LIBRARY) {
                            ensureLibraryTracksLoaded("emby-load-success")
                        }
                        showToast(R.string.toast_emby_success)
                        if (AUTO_PLAY_FIRST_TRACK_ON_EMBY_LOAD && loadedTracks.isNotEmpty()) {
                            appendRuntimeLog("emby load success autoplay-first-track")
                            playTrackAtCurrentIndex("autoplay_first")
                        }
                    } else {
                        appendRuntimeLog("emby load failed")
                        loadedTracks = emptyList()
                        libraryTracks.clear()
                        libraryNextStartIndex = 0
                        libraryTotalRecordCount = Int.MAX_VALUE
                        embySessionBaseUrl = null
                        embySessionUserId = null
                        embyAccessToken = null
                        currentTrackIndex = 0
                        previewArtistOverride = null
                        playbackRequestId += 1
                        stopDownloadController()
                        releasePlayer()
                        updateState {
                            it.copy(
                                currentTrack = getString(R.string.track_not_loaded),
                                playbackStatusRes = R.string.status_paused,
                                playPauseLabelRes = R.string.action_play,
                                isPlaying = false,
                                playPauseEnabled = false,
                                nextEnabled = false,
                                testEmbyEnabled = true,
                                embyStatusText = result.statusText,
                                feedbackText = result.feedbackText
                            )
                        }
                        rebuildTrackLists()
                        showToast(R.string.toast_emby_failed)
                    }
                } finally {
                    onFinished?.invoke()
                }
            }
        }
    }

    private fun requestLrcApiConnectionTest(credentials: LrcApiCredentials) {
        if (!ensureWifiConnectedForNetworkRequest(requestTag = "lrcapi_test", promptUser = true)) {
            updateState {
                it.copy(
                    testLrcApiEnabled = true,
                    lrcApiStatusText = getString(R.string.lrcapi_status_failed),
                    feedbackText = getString(R.string.feedback_network_wifi_required)
                )
            }
            showToast(R.string.toast_network_wifi_required)
            return
        }
        updateState {
            it.copy(
                testLrcApiEnabled = false,
                lrcApiStatusText = getString(R.string.lrcapi_status_testing),
                feedbackText = getString(R.string.feedback_lrcapi_testing)
            )
        }
        backgroundExecutor.execute {
            val result = testLrcApiConnection(credentials.baseUrl)
            runOnUiThread {
                if (result.success) {
                    persistLrcApiCredentials(credentials)
                    updateState {
                        it.copy(
                            testLrcApiEnabled = true,
                            lrcApiStatusText = result.statusText,
                            feedbackText = result.feedbackText
                        )
                    }
                    showToast(R.string.toast_lrcapi_success)
                } else {
                    updateState {
                        it.copy(
                            testLrcApiEnabled = true,
                            lrcApiStatusText = result.statusText,
                            feedbackText = result.feedbackText
                        )
                    }
                    showToast(R.string.toast_lrcapi_failed)
                }
            }
        }
    }

    private fun testLrcApiConnection(baseUrl: String): LrcApiTestResult {
        val normalized = baseUrl.trim().trimEnd('/')
        if (!isHttpUrl(normalized)) {
            appendRuntimeLog("lrcapi test invalid-url base=$baseUrl")
            return LrcApiTestResult(
                success = false,
                statusText = getString(R.string.lrcapi_status_failed),
                feedbackText = getString(R.string.feedback_lrcapi_failed)
            )
        }
        val lrcApiClient = embyApi.buildHttpClient(normalized, resolveCfReferenceDomain())
        return try {
            appendRuntimeLog("lrcapi test GET $normalized")
            val request = Request.Builder()
                .url(normalized)
                .get()
                .build()
            lrcApiClient.newCall(request).execute().use { response ->
                val code = response.code()
                appendRuntimeLog("lrcapi test response code=$code")
                if (code in 200..499) {
                    LrcApiTestResult(
                        success = true,
                        statusText = getString(R.string.lrcapi_status_connected),
                        feedbackText = getString(R.string.feedback_lrcapi_autosaved)
                    )
                } else {
                    LrcApiTestResult(
                        success = false,
                        statusText = getString(R.string.lrcapi_status_failed),
                        feedbackText = getString(R.string.feedback_lrcapi_failed)
                    )
                }
            }
        } catch (e: Exception) {
            appendRuntimeLog("lrcapi test exception type=${e.javaClass.simpleName} msg=${e.message}")
            LrcApiTestResult(
                success = false,
                statusText = getString(R.string.lrcapi_status_failed),
                feedbackText = getString(R.string.feedback_lrcapi_failed)
            )
        }
    }

    private fun startOrResumePlayback(source: String) {
        cancelNetworkRecoveryRetry()
        playbackStateStore.setUserPaused(false)
        val existing = playbackEngine
        if (existing != null) {
            if (existing.play()) {
                pauseRequestedRequestId = -1
                val trackId = loadedTracks.getOrNull(currentTrackIndex)?.id.orEmpty()
                PostHogTracker.capture(
                    context = applicationContext,
                    eventName = "resume",
                    properties = mapOf(
                        "track_id" to trackId,
                        "source" to source
                    )
                )
                updateState {
                    it.copy(
                        isPlaying = true,
                        playbackStatusRes = R.string.status_playing,
                        playPauseLabelRes = R.string.action_pause,
                        feedbackText = getString(R.string.feedback_play_pressed)
                    )
                }
                return
            }
            releasePlayer()
        }
        playTrackAtCurrentIndex(source)
    }

    private fun pausePlayback(source: String) {
        cancelNetworkRecoveryRetry()
        if (source != PlaybackActions.CMD_SOURCE_MUTE && source != PlaybackActions.CMD_SOURCE_VOICE) {
            playbackStateStore.setUserPaused(true)
        }
        pauseRequestedRequestId = playbackRequestId
        stopDownloadController()
        playbackEngine?.pause()
        val trackId = loadedTracks.getOrNull(currentTrackIndex)?.id.orEmpty()
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "pause",
            properties = mapOf(
                "track_id" to trackId,
                "source" to source
            )
        )
        updateState {
            it.copy(
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                feedbackText = getString(R.string.feedback_play_pressed)
            )
        }
    }

    private fun playTrackAtCurrentIndex(source: String = "system") {
        cancelNetworkRecoveryRetry()
        playbackStateStore.setUserPaused(false)
        if (loadedTracks.isEmpty()) {
            return
        }
        synchronized(playbackErrorHandleLock) {
            playbackErrorHandledRequestId = -1
        }
        val base = embySessionBaseUrl
        val userId = embySessionUserId
        val token = embyAccessToken
        if (base.isNullOrBlank() || userId.isNullOrBlank() || token.isNullOrBlank()) {
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "playback_failed",
                properties = mapOf(
                    "track_id" to loadedTracks.getOrNull(currentTrackIndex)?.id.orEmpty(),
                    "stage" to "session_check",
                    "error_code" to "SESSION_UNAVAILABLE",
                    "source" to source
                ),
                priority = PostHogTracker.Priority.HIGH
            )
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    feedbackText = "动作反馈：播放会话缺失"
                )
            }
            return
        }

        currentTrackIndex = currentTrackIndex.coerceIn(0, loadedTracks.lastIndex)
        kugouQueueManager.clear()
        kugouRadioSessionManager.clear()
        sourcePlaybackSession.markEmbyActive()
        refreshCurrentPlaybackViews("emby_current_changed")
        val track = loadedTracks[currentTrackIndex]
        val nextTrack = loadedTracks.getOrNull(currentTrackIndex + 1)
        val downloadUrl = embyApi.buildDownloadUrl(base, track.id, token)
        val embyClient = embyApi.buildHttpClient(base, resolveCfReferenceDomain())
        val requestId = ++playbackRequestId
        pauseRequestedRequestId = -1
        val streamPrepared = AtomicBoolean(false)
        val fallbackTriggered = AtomicBoolean(false)
        val prepareStartMs = SystemClock.elapsedRealtime()
        val wasPlayingAtStart = uiState.isPlaying
        var bufferingStartMs = 0L
        var prepareTimeoutTriggered = false
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "play_start",
            properties = mapOf(
                "track_id" to track.id,
                "position_ms" to 0L,
                "is_playing_before_start" to wasPlayingAtStart,
                "from_source" to source
            )
        )
        appendRuntimeLog("play request track=${track.title} downloadUrl=$downloadUrl requestId=$requestId")
        releasePlayer()
        startDownloadController(
            requestId = requestId,
            embyBase = base,
            token = token,
            currentTrack = track,
            nextTrack = nextTrack,
            httpClient = embyClient
        )

        fun triggerCachedFallback(feedback: String) {
            if (requestId != playbackRequestId) {
                return
            }
            if (!fallbackTriggered.compareAndSet(false, true)) {
                return
            }
            appendRuntimeLog("play fallback requestId=$requestId reason=$feedback")
            runOnUiThread {
                if (requestId != playbackRequestId) {
                    return@runOnUiThread
                }
                releasePlayer()
                stopDownloadController()
                updateState {
                    it.copy(
                        isPlaying = false,
                        playbackStatusRes = R.string.status_paused,
                        playPauseLabelRes = R.string.action_play,
                        feedbackText = feedback
                    )
                }
                downloadAndPlayTrack(track, base, token, requestId, embyClient)
            }
        }

        try {
            val engine = ensurePlaybackEngine(embyClient)
            appendRuntimeLog("play mode=download-only-url requestId=$requestId")
            engine.prepare(
                source = Uri.parse(downloadUrl),
                callback = object : PlaybackEngineCallback {
                    override fun onPrepared() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        streamPrepared.set(true)
                        observePlaybackAudioSession(source = "download_on_prepared")
                        if (pauseRequestedRequestId == requestId) {
                            appendRuntimeLog("play prepared requestId=$requestId skipped reason=pause-requested")
                            return
                        }
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "play_success",
                            properties = mapOf(
                                "track_id" to track.id,
                                "prepare_ms" to (SystemClock.elapsedRealtime() - prepareStartMs).coerceAtLeast(0L),
                                "decoder" to "exo_download"
                            )
                        )
                        appendRuntimeLog("play prepared requestId=$requestId track=${track.title} source=download")
                        engine.play()
                        runOnUiThread {
                            updateState {
                                it.copy(
                                    isPlaying = true,
                                    playbackStatusRes = R.string.status_playing,
                                    playPauseLabelRes = R.string.action_pause,
                                    feedbackText = "动作反馈：正在播放 ${track.title}"
                                )
                            }
                        }
                    }

                    override fun onCompletion() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        val completedTrackId = track.id
                        runOnUiThread {
                            autoCleanupDownloadCacheAfterTrackCompletion(completedTrackId)
                            val nextTitle = moveToNextTrack()
                            if (nextTitle != null) {
                                updateState { s ->
                                    s.copy(
                                        currentTrack = nextTitle,
                                        nextEnabled = hasNextTrack()
                                    )
                                }
                                rebuildTrackLists()
                                refreshCurrentPlaybackViews("emby_completion_next")
                                playTrackAtCurrentIndex("auto_next")
                            } else {
                                updateState { s ->
                                    s.copy(
                                        isPlaying = false,
                                        playbackStatusRes = R.string.status_paused,
                                        playPauseLabelRes = R.string.action_play,
                                        nextEnabled = false,
                                        feedbackText = getString(R.string.feedback_end_of_queue)
                                    )
                                }
                                rebuildTrackLists()
                            }
                        }
                    }

                    override fun onError(code: Int, detail: String) {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        if (pauseRequestedRequestId == requestId) {
                            appendRuntimeLog("play error ignored requestId=$requestId reason=pause-requested code=$code")
                            return
                        }
                        val category = categorizePlaybackError(code, detail)
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_failed",
                            properties = mapOf(
                                "track_id" to track.id,
                                "stage" to "download_prepare",
                                "error_code" to mapPlaybackErrorCode(code, category),
                                "error_summary" to detail.take(160)
                            ),
                            priority = PostHogTracker.Priority.HIGH
                        )
                        handlePlaybackErrorAutoSkip(
                            requestId = requestId,
                            code = code,
                            detail = detail,
                            source = "download"
                        )
                    }

                    override fun onBufferingStart() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        bufferingStartMs = SystemClock.elapsedRealtime()
                        appendRuntimeLog("play buffering start requestId=$requestId track=${track.title}")
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_buffering_start",
                            properties = mapOf(
                                "track_id" to track.id,
                                "source" to source
                            )
                        )
                        runOnUiThread {
                            if (pauseRequestedRequestId == requestId) {
                                return@runOnUiThread
                            }
                            updateState {
                                it.copy(
                                    feedbackText = "动作反馈：缓冲中 ${track.title}"
                                )
                            }
                        }
                    }

                    override fun onBufferingEnd() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        appendRuntimeLog("play buffering end requestId=$requestId track=${track.title}")
                        val bufferingMs = if (bufferingStartMs > 0L) {
                            (SystemClock.elapsedRealtime() - bufferingStartMs).coerceAtLeast(0L)
                        } else {
                            -1L
                        }
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_buffering_end",
                            properties = mapOf(
                                "track_id" to track.id,
                                "source" to source,
                                "buffering_ms" to bufferingMs
                            )
                        )
                        runOnUiThread {
                            if (pauseRequestedRequestId == requestId) {
                                return@runOnUiThread
                            }
                            updateState {
                                it.copy(
                                    feedbackText = "动作反馈：正在播放 ${track.title}"
                                )
                            }
                        }
                    }

                    override fun onPlayStateChanged(isPlaying: Boolean, reason: String) {
                        syncPlaybackStateFromEngine(requestId, isPlaying, reason)
                    }
                }
            )
            appendRuntimeLog("play prepareAsync requestId=$requestId")
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    feedbackText = "动作反馈：准备播放 ${track.title}"
                )
            }
            Thread {
                try {
                    Thread.sleep(STREAM_PREPARE_TIMEOUT_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (requestId != playbackRequestId || streamPrepared.get()) {
                    return@Thread
                }
                if (pauseRequestedRequestId == requestId) {
                    return@Thread
                }
                runOnUiThread {
                    if (requestId != playbackRequestId || streamPrepared.get()) {
                        return@runOnUiThread
                    }
                    if (pauseRequestedRequestId == requestId) {
                        return@runOnUiThread
                    }
                    val active = playbackEngine
                    if (active != null && active.isPlaying()) {
                        streamPrepared.set(true)
                        appendRuntimeLog("play timeout guard ignored requestId=$requestId reason=already-playing")
                        return@runOnUiThread
                    }
                    appendRuntimeLog("play timeout guard confirmed requestId=$requestId")
                    prepareTimeoutTriggered = true
                    PostHogTracker.capture(
                        context = applicationContext,
                        eventName = "playback_stall_detected",
                        properties = mapOf(
                            "track_id" to track.id,
                            "stage" to "download_prepare",
                            "error_code" to "PREPARE_TIMEOUT",
                            "source" to source,
                            "timeout_ms" to STREAM_PREPARE_TIMEOUT_MS
                        ),
                        priority = PostHogTracker.Priority.HIGH
                    )
                    triggerCachedFallback("动作反馈：下载播放超时，切换本地缓存播放")
                }
            }.start()
        } catch (e: Exception) {
            appendRuntimeLog("play setup exception requestId=$requestId type=${e.javaClass.simpleName} msg=${e.message}")
            triggerCachedFallback(
                "动作反馈：下载链路初始化失败（${e.javaClass.simpleName}），切换本地缓存播放"
            )
        }
    }

    private fun startDownloadController(
        requestId: Int,
        embyBase: String,
        token: String,
        currentTrack: EmbyTrack,
        nextTrack: EmbyTrack?,
        httpClient: OkHttpClient
    ) {
        stopDownloadController()
        downloadControllerStop = false
        downloadControllerRequestId = requestId
        val worker = Thread {
            runDownloadController(
                requestId = requestId,
                embyBase = embyBase,
                token = token,
                currentTrack = currentTrack,
                nextTrack = nextTrack,
                httpClient = httpClient
            )
        }
        worker.name = "download-controller-$requestId"
        worker.isDaemon = true
        downloadControllerThread = worker
        worker.start()
    }

    private fun stopDownloadController() {
        downloadControllerStop = true
        downloadControllerRequestId = -1
        downloadControllerThread?.interrupt()
        downloadControllerThread = null
    }

    private fun resumeDownloadControllerIfNeeded() {
        if (!uiState.isPlaying) {
            return
        }
        if (downloadControllerThread != null) {
            return
        }
        val base = embySessionBaseUrl ?: return
        val token = embyAccessToken ?: return
        val current = loadedTracks.getOrNull(currentTrackIndex) ?: return
        val next = loadedTracks.getOrNull(currentTrackIndex + 1)
        val requestId = playbackRequestId
        if (requestId <= 0) {
            return
        }
        appendRuntimeLog("resume track download controller requestId=$requestId track=${current.title}")
        startDownloadController(
            requestId = requestId,
            embyBase = base,
            token = token,
            currentTrack = current,
            nextTrack = next,
            httpClient = embyApi.buildHttpClient(base, resolveCfReferenceDomain())
        )
    }

    private fun runDownloadController(
        requestId: Int,
        embyBase: String,
        token: String,
        currentTrack: EmbyTrack,
        nextTrack: EmbyTrack?,
        httpClient: OkHttpClient
    ) {
        appendRuntimeLog("dl-ctl start requestId=$requestId current=${currentTrack.title}")
        var lastPhase: DownloadControlPhase? = null
        var lastHeartbeatMs = 0L
        while (!downloadControllerStop && requestId == playbackRequestId) {
            val durationMs = playbackEngine?.durationMs() ?: -1L
            val positionMs = playbackEngine?.currentPositionMs() ?: -1L
            val playedSec = if (positionMs >= 0L) positionMs / 1000L else -1L
            val remainingSec = if (durationMs > 0L && positionMs >= 0L) {
                ((durationMs - positionMs).coerceAtLeast(0L) / 1000L)
            } else {
                Long.MAX_VALUE
            }
            val currentPlayableSec = estimatePlayableSeconds(currentTrack, durationMs)
            val currentAheadSec = if (playedSec >= 0L) {
                (currentPlayableSec - playedSec).coerceAtLeast(0L)
            } else {
                currentPlayableSec
            }
            val currentComplete = isTrackDownloadComplete(currentTrack, durationMs)
            val nextPlayableSec = if (nextTrack != null) {
                estimatePlayableSeconds(nextTrack, -1L)
            } else {
                -1L
            }
            val phase = chooseDownloadControlPhase(
                remainingSec = remainingSec,
                currentAheadSec = currentAheadSec,
                playbackPositionKnown = positionMs >= 0L,
                currentTrackComplete = currentComplete,
                hasNextTrack = nextTrack != null,
                nextPlayableSec = nextPlayableSec
            )
            if (phase != lastPhase) {
                appendRuntimeLog(
                    "dl-ctl phase=$phase remainSec=$remainingSec currentPlayableSec=$currentPlayableSec currentAheadSec=$currentAheadSec nextPlayableSec=$nextPlayableSec"
                )
                if (phase == DownloadControlPhase.IDLE) {
                    appendRuntimeLog(
                        "dl-ctl pause reason=${describeIdleReason(remainingSec, currentAheadSec, currentComplete, nextTrack != null, nextPlayableSec)}"
                    )
                }
                lastPhase = phase
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastHeartbeatMs >= DOWNLOAD_HEARTBEAT_LOG_INTERVAL_MS) {
                val state = getOrCreateTrackDownloadState(currentTrack)
                val remainText = if (remainingSec == Long.MAX_VALUE) "unknown" else "${remainingSec}s"
                appendRuntimeLog(
                    "dl-ctl heartbeat phase=$phase remain=$remainText track=${currentTrack.title} downloaded=${state.downloadedBytes}/${state.totalBytes} playableSec=$currentPlayableSec aheadSec=$currentAheadSec posMs=$positionMs durationMs=$durationMs"
                )
                lastHeartbeatMs = now
            }

            val didWork = when (phase) {
                DownloadControlPhase.MAINTAIN_CURRENT_WINDOW,
                DownloadControlPhase.FINISH_CURRENT_TRACK -> {
                    downloadChunkForTrack(
                        track = currentTrack,
                        embyBase = embyBase,
                        token = token,
                        httpClient = httpClient,
                        durationMsHint = durationMs,
                        maxChunkBytes = DOWNLOAD_CHUNK_BYTES
                    )
                }
                DownloadControlPhase.PREFETCH_NEXT_WINDOW -> {
                    if (nextTrack == null) {
                        false
                    } else {
                        downloadChunkForTrack(
                            track = nextTrack,
                            embyBase = embyBase,
                            token = token,
                            httpClient = httpClient,
                            durationMsHint = -1L,
                            maxChunkBytes = DOWNLOAD_CHUNK_BYTES
                        )
                    }
                }
                DownloadControlPhase.IDLE -> false
            }

            if (!didWork) {
                try {
                    Thread.sleep(DOWNLOAD_CONTROLLER_IDLE_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        appendRuntimeLog("dl-ctl stop requestId=$requestId")
    }

    private fun chooseDownloadControlPhase(
        remainingSec: Long,
        currentAheadSec: Long,
        playbackPositionKnown: Boolean,
        currentTrackComplete: Boolean,
        hasNextTrack: Boolean,
        nextPlayableSec: Long
    ): DownloadControlPhase {
        if (remainingSec < DOWNLOAD_WINDOW_SEC) {
            if (!currentTrackComplete) {
                return DownloadControlPhase.FINISH_CURRENT_TRACK
            }
            if (hasNextTrack && nextPlayableSec in 0 until DOWNLOAD_WINDOW_SEC) {
                return DownloadControlPhase.PREFETCH_NEXT_WINDOW
            }
            return DownloadControlPhase.IDLE
        }
        if (!playbackPositionKnown && !currentTrackComplete) {
            return DownloadControlPhase.MAINTAIN_CURRENT_WINDOW
        }
        if (currentAheadSec < DOWNLOAD_WINDOW_SEC) {
            return DownloadControlPhase.MAINTAIN_CURRENT_WINDOW
        }
        if (!currentTrackComplete) {
            return DownloadControlPhase.FINISH_CURRENT_TRACK
        }
        if (hasNextTrack && nextPlayableSec in 0 until DOWNLOAD_WINDOW_SEC) {
            return DownloadControlPhase.PREFETCH_NEXT_WINDOW
        }
        return DownloadControlPhase.IDLE
    }

    private fun describeIdleReason(
        remainingSec: Long,
        currentAheadSec: Long,
        currentTrackComplete: Boolean,
        hasNextTrack: Boolean,
        nextPlayableSec: Long
    ): String {
        if (remainingSec < DOWNLOAD_WINDOW_SEC) {
            if (!hasNextTrack) {
                return "near-end-no-next-track"
            }
            if (!currentTrackComplete) {
                return "near-end-current-not-complete"
            }
            if (nextPlayableSec >= DOWNLOAD_WINDOW_SEC) {
                return "near-end-next-window-ready"
            }
            return "near-end-waiting-next-window"
        }
        if (hasNextTrack && nextPlayableSec >= DOWNLOAD_WINDOW_SEC && currentAheadSec >= DOWNLOAD_WINDOW_SEC) {
            return "current-window-ready-next-window-ready"
        }
        if (currentAheadSec >= DOWNLOAD_WINDOW_SEC) {
            return "current-window-ready"
        }
        return "no-op"
    }

    private fun isTrackDownloadComplete(track: EmbyTrack, durationMsHint: Long): Boolean {
        val state = getOrCreateTrackDownloadState(track)
        if (state.completed) {
            return true
        }
        val durationMs = resolveTrackDurationMs(track, durationMsHint)
        if (durationMs > 0L) {
            val durationSec = durationMs / 1000L
            if (durationSec > 0L) {
                val playableSec = estimatePlayableSeconds(track, durationMs)
                if (playableSec + 1 >= durationSec) {
                    synchronized(downloadStateLock) {
                        state.completed = true
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun estimatePlayableSeconds(track: EmbyTrack, durationMsHint: Long): Long {
        val state = getOrCreateTrackDownloadState(track)
        val durationMs = resolveTrackDurationMs(track, durationMsHint)
        if (durationMs > 0L && state.totalBytes > 0L) {
            val durationSec = durationMs / 1000L
            if (durationSec > 0L) {
                return ((state.downloadedBytes.toDouble() / state.totalBytes.toDouble()) * durationSec.toDouble()).toLong()
            }
        }
        val bitrate = state.bitrateBps.coerceAtLeast(64_000L)
        return ((state.downloadedBytes * 8L) / bitrate).coerceAtLeast(0L)
    }

    private fun getOrCreateTrackDownloadState(track: EmbyTrack): TrackDownloadState {
        val cacheFile = File(cacheDir, "emby_${track.id}.cache")
        synchronized(downloadStateLock) {
            val existing = trackDownloadStates[track.id]
            if (existing != null) {
                val fileLen = cacheFile.length().coerceAtLeast(0L)
                if (fileLen > existing.downloadedBytes) {
                    existing.downloadedBytes = fileLen
                }
                if (existing.totalBytes > 0L && existing.downloadedBytes >= existing.totalBytes) {
                    existing.completed = true
                }
                return existing
            }
            val created = TrackDownloadState(
                trackId = track.id,
                downloadedBytes = cacheFile.length().coerceAtLeast(0L),
                bitrateBps = lastKnownBitrateBps
            )
            trackDownloadStates[track.id] = created
            if (trackDownloadStates.size > TRACK_DOWNLOAD_STATE_MAX_SIZE) {
                val iterator = trackDownloadStates.entries.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            return created
        }
    }

    private fun downloadChunkForTrack(
        track: EmbyTrack,
        embyBase: String,
        token: String,
        httpClient: OkHttpClient,
        durationMsHint: Long,
        maxChunkBytes: Long
    ): Boolean {
        val state = getOrCreateTrackDownloadState(track)
        if (state.completed) {
            appendRuntimeLog("dl-ctl chunk skip-completed track=${track.title}")
            return false
        }
        val file = File(cacheDir, "emby_${track.id}.cache")
        val start = file.length().coerceAtLeast(0L)
        if (state.totalBytes > 0L && start >= state.totalBytes) {
            synchronized(downloadStateLock) {
                state.downloadedBytes = start
                state.completed = true
            }
            appendRuntimeLog("dl-ctl chunk skip-eof track=${track.title} bytes=$start")
            return false
        }
        val end = if (state.totalBytes > 0L) {
            (start + maxChunkBytes - 1L).coerceAtMost(state.totalBytes - 1L)
        } else {
            start + maxChunkBytes - 1L
        }
        appendRuntimeLog("dl-ctl chunk start track=${track.title} range=$start-$end")
        val request = Request.Builder()
            .url(embyApi.buildDownloadUrl(embyBase, track.id, token))
            .get()
            .header("Accept", "audio/*")
            .header("X-Emby-Token", token)
            .header("Range", "bytes=$start-$end")
            .build()
        val callClient = httpClient.newBuilder()
            .connectTimeout(10000L, TimeUnit.MILLISECONDS)
            .readTimeout(20000L, TimeUnit.MILLISECONDS)
            .build()
        try {
            callClient.newCall(request).execute().use { response ->
                val code = response.code()
                if (code !in 200..299) {
                    appendRuntimeLog("dl-ctl chunk fail code=$code track=${track.title}")
                    return false
                }
                if (code == 200 && start > 0L) {
                    appendRuntimeLog("dl-ctl range-unsupported track=${track.title} start=$start")
                    return false
                }
                val responseBody = response.body() ?: return false
                var written = 0L
                responseBody.byteStream().use { input ->
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        if (code == 206) {
                            raf.seek(start)
                        } else {
                            raf.setLength(0L)
                            raf.seek(0L)
                        }
                        val buffer = ByteArray(8192)
                        var len = input.read(buffer)
                        while (len >= 0) {
                            if (len > 0) {
                                raf.write(buffer, 0, len)
                                written += len.toLong()
                            }
                            len = input.read(buffer)
                        }
                    }
                }
                if (written <= 0L) {
                    return false
                }

                val totalBytesFromHeader = parseTotalBytesFromResponse(response, start)
                synchronized(downloadStateLock) {
                    state.downloadedBytes = file.length().coerceAtLeast(0L)
                    if (totalBytesFromHeader > 0L) {
                        state.totalBytes = totalBytesFromHeader
                    }
                    if (state.totalBytes > 0L && state.downloadedBytes >= state.totalBytes) {
                        state.completed = true
                    }
                    val durationMs = resolveTrackDurationMs(track, durationMsHint)
                    if (durationMs > 0L && state.totalBytes > 0L) {
                        val bitrate = ((state.totalBytes * 8L * 1000L) / durationMs).coerceAtLeast(64_000L)
                        state.bitrateBps = bitrate
                        lastKnownBitrateBps = bitrate
                    }
                }
                val playableSecAfter = estimatePlayableSeconds(track, durationMsHint)
                appendRuntimeLog(
                    "dl-ctl chunk ok track=${track.title} written=$written downloaded=${state.downloadedBytes} total=${state.totalBytes} playableSec=$playableSecAfter complete=${state.completed}"
                )
                return true
            }
        } catch (e: Exception) {
            appendRuntimeLog("dl-ctl chunk exception track=${track.title} type=${e.javaClass.simpleName}")
            return false
        }
    }

    private fun parseTotalBytesFromResponse(response: okhttp3.Response, start: Long): Long {
        val contentRange = response.header("Content-Range").orEmpty()
        if (contentRange.isNotEmpty()) {
            val slashIndex = contentRange.lastIndexOf('/')
            if (slashIndex >= 0 && slashIndex + 1 < contentRange.length) {
                val tail = contentRange.substring(slashIndex + 1).trim()
                val parsed = tail.toLongOrNull() ?: -1L
                if (parsed > 0L) {
                    return parsed
                }
            }
        }
        val bodyLength = response.body()?.contentLength() ?: -1L
        if (bodyLength > 0L) {
            return if (response.code() == 206) start + bodyLength else bodyLength
        }
        return -1L
    }

    private fun downloadAndPlayTrack(
        track: EmbyTrack,
        embyBase: String,
        token: String,
        requestId: Int,
        httpClient: OkHttpClient
    ) {
        appendRuntimeLog("cache fallback start requestId=$requestId track=${track.title}")
        runOnUiThread {
            if (requestId != playbackRequestId) {
                return@runOnUiThread
            }
            updateState {
                it.copy(
                    isPlaying = false,
                    playbackStatusRes = R.string.status_paused,
                    playPauseLabelRes = R.string.action_play,
                    feedbackText = "动作反馈：正在下载缓存 ${track.title}"
                )
            }
        }
        backgroundExecutor.execute {
            val cacheFile = downloadTrackToCache(track, embyBase, token, httpClient)
            runOnUiThread {
                if (requestId != playbackRequestId) {
                    return@runOnUiThread
                }
                if (cacheFile == null || !cacheFile.exists()) {
                    appendRuntimeLog("cache fallback failed requestId=$requestId track=${track.title}")
                    PostHogTracker.capture(
                        context = applicationContext,
                        eventName = "playback_failed",
                        properties = mapOf(
                            "track_id" to track.id,
                            "stage" to "cache_download",
                            "error_code" to "CACHE_DOWNLOAD_FAILED",
                            "error_summary" to "cache file missing after fallback download"
                        ),
                        priority = PostHogTracker.Priority.HIGH
                    )
                    handlePlaybackErrorAutoSkip(
                        requestId = requestId,
                        code = -1,
                        detail = "cache fallback download failed",
                        source = "cache_download"
                    )
                    return@runOnUiThread
                }

                try {
                    appendRuntimeLog("cache fallback file ready requestId=$requestId path=${cacheFile.absolutePath} size=${cacheFile.length()}")
                    releasePlayer()
                    val engine = ensurePlaybackEngine(httpClient)
                    engine.prepare(
                        source = Uri.fromFile(cacheFile),
                        callback = object : PlaybackEngineCallback {
                    override fun onPrepared() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        observePlaybackAudioSession(source = "cache_on_prepared")
                        if (pauseRequestedRequestId == requestId) {
                            appendRuntimeLog("cache playback prepared requestId=$requestId skipped reason=pause-requested")
                            return
                        }
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "play_success",
                            properties = mapOf(
                                "track_id" to track.id,
                                "prepare_ms" to -1L,
                                "decoder" to "exo_cache"
                            )
                        )
                        appendRuntimeLog("cache playback prepared requestId=$requestId")
                        engine.play()
                        runOnUiThread {
                            updateState {
                                it.copy(
                                    isPlaying = true,
                                    playbackStatusRes = R.string.status_playing,
                                    playPauseLabelRes = R.string.action_pause,
                                    feedbackText = "动作反馈：正在播放缓存 ${track.title}"
                                )
                            }
                        }
                    }

                    override fun onCompletion() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        val completedTrackId = track.id
                        runOnUiThread {
                            autoCleanupDownloadCacheAfterTrackCompletion(completedTrackId)
                            val nextTitle = moveToNextTrack()
                            if (nextTitle != null) {
                                updateState { s ->
                                    s.copy(
                                        currentTrack = nextTitle,
                                        nextEnabled = hasNextTrack()
                                    )
                                }
                                rebuildTrackLists()
                                refreshCurrentPlaybackViews("emby_cache_completion_next")
                                playTrackAtCurrentIndex("auto_next")
                            } else {
                                updateState { s ->
                                    s.copy(
                                        isPlaying = false,
                                        playbackStatusRes = R.string.status_paused,
                                        playPauseLabelRes = R.string.action_play,
                                        nextEnabled = false,
                                        feedbackText = getString(R.string.feedback_end_of_queue)
                                    )
                                }
                                rebuildTrackLists()
                            }
                        }
                    }

                            override fun onError(code: Int, detail: String) {
                                if (requestId != playbackRequestId) {
                                    return
                                }
                                if (pauseRequestedRequestId == requestId) {
                                    appendRuntimeLog("cache playback error ignored requestId=$requestId reason=pause-requested code=$code")
                                    return
                                }
                                val category = categorizePlaybackError(code, detail)
                                PostHogTracker.capture(
                                    context = applicationContext,
                                    eventName = "playback_failed",
                                    properties = mapOf(
                                        "track_id" to track.id,
                                        "stage" to "cache_prepare",
                                        "error_code" to mapPlaybackErrorCode(code, category),
                                        "error_summary" to detail.take(160)
                                    ),
                                    priority = PostHogTracker.Priority.HIGH
                                )
                                handlePlaybackErrorAutoSkip(
                                    requestId = requestId,
                                    code = code,
                                    detail = detail,
                                    source = "cache"
                                )
                            }

                            override fun onBufferingStart() {
                                if (requestId != playbackRequestId) {
                                    return
                                }
                        appendRuntimeLog("cache buffering start requestId=$requestId")
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_buffering_start",
                            properties = mapOf(
                                "track_id" to track.id,
                                "source" to "cache_fallback"
                            )
                        )
                    }

                    override fun onBufferingEnd() {
                        if (requestId != playbackRequestId) {
                            return
                        }
                        appendRuntimeLog("cache buffering end requestId=$requestId")
                        PostHogTracker.capture(
                            context = applicationContext,
                            eventName = "playback_buffering_end",
                            properties = mapOf(
                                "track_id" to track.id,
                                "source" to "cache_fallback"
                            )
                        )
                    }

                    override fun onPlayStateChanged(isPlaying: Boolean, reason: String) {
                        syncPlaybackStateFromEngine(requestId, isPlaying, reason)
                    }
                }
            )
                    appendRuntimeLog("cache playback prepareAsync requestId=$requestId")
                    updateState {
                        it.copy(
                            isPlaying = false,
                            playbackStatusRes = R.string.status_paused,
                            playPauseLabelRes = R.string.action_play,
                            feedbackText = "动作反馈：缓存缓冲中 ${track.title}"
                        )
                    }
                } catch (e: Exception) {
                    appendRuntimeLog("cache playback exception requestId=$requestId type=${e.javaClass.simpleName} msg=${e.message}")
                    releasePlayer()
                    PostHogTracker.capture(
                        context = applicationContext,
                        eventName = "playback_failed",
                        properties = mapOf(
                            "track_id" to track.id,
                            "stage" to "cache_prepare",
                            "error_code" to "CACHE_PLAYBACK_SETUP_EXCEPTION",
                            "error_summary" to e.javaClass.simpleName
                        ),
                        priority = PostHogTracker.Priority.HIGH
                    )
                    handlePlaybackErrorAutoSkip(
                        requestId = requestId,
                        code = -1,
                        detail = "cache playback exception ${e.javaClass.simpleName}",
                        source = "cache"
                    )
                }
            }
        }
    }

    private fun downloadTrackToCache(
        track: EmbyTrack,
        embyBase: String,
        token: String,
        httpClient: OkHttpClient
    ): File? {
        val candidateUrls = listOf(
            embyApi.buildDownloadUrl(embyBase, track.id, token)
        )
        for (candidateUrl in candidateUrls) {
            try {
                appendRuntimeLog("emby download try GET $candidateUrl")
                val request = Request.Builder()
                    .url(candidateUrl)
                    .get()
                    .header("Accept", "audio/*")
                    .header("X-Emby-Token", token)
                    .build()
                val callClient = httpClient.newBuilder()
                    .connectTimeout(10000L, TimeUnit.MILLISECONDS)
                    .readTimeout(20000L, TimeUnit.MILLISECONDS)
                    .build()
                callClient.newCall(request).execute().use { response ->
                    val code = response.code()
                    if (code !in 200..299) {
                        appendRuntimeLog("emby download non-2xx code=$code url=$candidateUrl")
                        Log.w(LOG_TAG, "downloadTrackToCache HTTP $code url=$candidateUrl")
                        return@use
                    }
                    val responseBody = response.body()
                    if (responseBody == null) {
                        appendRuntimeLog("emby download empty body url=$candidateUrl")
                        return@use
                    }
                    val file = File(cacheDir, "emby_${track.id}.cache")
                    responseBody.byteStream().use { input ->
                        FileOutputStream(file, false).use { out ->
                            val buffer = ByteArray(8192)
                            var len = input.read(buffer)
                            while (len >= 0) {
                                if (len > 0) {
                                    out.write(buffer, 0, len)
                                }
                                len = input.read(buffer)
                            }
                            out.flush()
                        }
                    }
                    if (file.length() <= 0L) {
                        appendRuntimeLog("emby download empty file url=$candidateUrl")
                        Log.e(LOG_TAG, "downloadTrackToCache empty file url=$candidateUrl")
                        file.delete()
                        return@use
                    }
                    enforcePlaybackCacheLimit(
                        reason = "emby-cache-download",
                        keepFileName = file.name
                    )
                    appendRuntimeLog("emby download success bytes=${file.length()} url=$candidateUrl")
                    return file
                }
            } catch (e: Exception) {
                appendRuntimeLog("emby download exception type=${e.javaClass.simpleName} msg=${e.message} url=$candidateUrl")
                Log.w(
                    LOG_TAG,
                    "downloadTrackToCache failed url=$candidateUrl: ${e.javaClass.simpleName} ${e.message}"
                )
            }
        }
        return null
    }

    private fun ensurePlaybackEngine(@Suppress("UNUSED_PARAMETER") httpClient: OkHttpClient): PlaybackEngine {
        val existing = playbackEngine
        if (existing != null) {
            return existing
        }
        // Keep API17 compatibility: avoid exoplayer extension-okhttp (minSdk 21 in 2.17.1).
        // Streaming path uses Exo default HTTP stack; Emby API/download control path still uses OkHttp client.
        val defaultDataSourceFactory = DefaultDataSource.Factory(
            this,
            DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
        )
        val created = ExoPlaybackEngine(
            context = this,
            dataSourceFactory = defaultDataSourceFactory,
            log = { message -> appendRuntimeLog(message) },
            minBufferMs = LOAD_CONTROL_MIN_BUFFER_MS,
            maxBufferMs = LOAD_CONTROL_MAX_BUFFER_MS,
            playbackBufferMs = LOAD_CONTROL_PLAYBACK_MS,
            rebufferMs = LOAD_CONTROL_REBUFFER_MS
        )
        playbackEngine = created
        return created
    }

    private fun syncPlaybackStateFromEngine(requestId: Int, isPlaying: Boolean, reason: String) {
        if (requestId != playbackRequestId) {
            return
        }
        runOnUiThread {
            if (requestId != playbackRequestId) {
                return@runOnUiThread
            }
            if (isPlaying && pauseRequestedRequestId == requestId) {
                return@runOnUiThread
            }
            if (uiState.isPlaying == isPlaying) {
                return@runOnUiThread
            }
            appendRuntimeLog("engine state sync requestId=$requestId isPlaying=$isPlaying reason=$reason")
            updateState {
                it.copy(
                    isPlaying = isPlaying,
                    playbackStatusRes = if (isPlaying) R.string.status_playing else R.string.status_paused,
                    playPauseLabelRes = if (isPlaying) R.string.action_pause else R.string.action_play
                )
            }
            reportPlaybackStateToService(force = true)
        }
    }

    private fun releasePlayer() {
        playbackEngine?.release()
        playbackEngine = null
        lastObservedAudioSessionId = -1
        closeSystemEqualizerSession("main_activity_release_player")
        if (this::equalizerManager.isInitialized) {
            equalizerManager.onPlayerReleased(source = "main_activity_release_player")
        }
    }

    private fun fetchTracksFromEmby(
        credentials: EmbyCredentials,
        forceRefreshRecommendations: Boolean
    ): EmbyLoadResult {
        val logs = mutableListOf<String>()
        val logger: (String) -> Unit = { message ->
            logs.add(message)
            appendRuntimeLog("emby $message")
        }

        try {
            val embyBase = embyApi.normalizeEmbyBase(credentials.baseUrl)
            val embyClient = embyApi.buildHttpClient(embyBase, credentials.cfReferenceDomain)
            val ownerKey = TrackCodec.buildRecommendCacheOwnerKey(embyBase, credentials.username)
            logger("base=$embyBase")
            logger("force-refresh=$forceRefreshRecommendations")

            var auth: AuthByNameResult? = embySessionCache.loadCachedSessionAuth(
                embyBase = embyBase,
                username = credentials.username
            )
            if (auth != null) {
                logger("auth-mode=cached-token user=${shortId(auth.userId)}")
            } else {
                logger("auth-mode=username-password")
            }

            if (!forceRefreshRecommendations && auth != null) {
                val cachedTracks = embySessionCache.loadTodayRecommendCache(ownerKey)
                if (cachedTracks.isNotEmpty()) {
                    logger("tracks=${cachedTracks.size}")
                    logger("tracks-source=缓存-当日")
                    logger("tracks-sample=${cachedTracks.take(3).joinToString(" | ") { it.title }}")
                    val cachedAuth = auth
                    if (cachedAuth != null) {
                        return EmbyLoadResult(
                            success = true,
                            statusText = getString(R.string.emby_status_connected) + " (${cachedTracks.size}, 缓存-当日)",
                            feedbackText = formatFeedback(
                                headline = getString(R.string.feedback_emby_connected),
                                logs = logs
                            ),
                            tracks = cachedTracks,
                            embyBase = embyBase,
                            embyUserId = cachedAuth.userId,
                            accessToken = cachedAuth.accessToken
                        )
                    }
                }
            }

            if (auth == null) {
                auth = embyApi.authenticateByName(
                    embyBase = embyBase,
                    username = credentials.username,
                    password = credentials.password,
                    log = logger,
                    httpClient = embyClient
                ) ?: return failedResult(
                    headline = "动作反馈：Emby 鉴权失败",
                    logs = logs
                )
                logger("auth success user=${shortId(auth.userId)}")
            }

            var retriedAfterUnauthorized = false
            while (true) {
                val activeAuth = auth ?: return failedResult(
                    headline = "动作反馈：Emby 鉴权失败",
                    logs = logs
                )
                val recommendedEndpoint = embyApi.buildRecommendedItemsUrl(
                    embyBase = embyBase,
                    userId = activeAuth.userId,
                    token = activeAuth.accessToken,
                    limit = DEFAULT_HOME_QUEUE_SIZE
                )
                val recommendedResponse = embyApi.executeGet(
                    endpoint = recommendedEndpoint,
                    token = activeAuth.accessToken,
                    requestLabel = "GET /Users/{id}/Items (Random/${DEFAULT_HOME_QUEUE_SIZE})",
                    log = logger,
                    httpClient = embyClient
                )

                if (recommendedResponse.code == 401 && !retriedAfterUnauthorized) {
                    logger("recommend unauthorized -> re-auth")
                    embySessionCache.clearCachedSessionAuth(embyBase, credentials.username)
                    auth = embyApi.authenticateByName(
                        embyBase = embyBase,
                        username = credentials.username,
                        password = credentials.password,
                        log = logger,
                        httpClient = embyClient
                    ) ?: return failedResult(
                        headline = "动作反馈：Emby 鉴权失败",
                        logs = logs
                    )
                    retriedAfterUnauthorized = true
                    continue
                }

                if (recommendedResponse.code !in 200..299) {
                    return failedResult(
                        headline = "动作反馈：Emby 随机拉取失败（HTTP ${recommendedResponse.code}）",
                        logs = logs
                    )
                }

                val source = "随机-${DEFAULT_HOME_QUEUE_SIZE}"
                val tracks = TrackCodec.parseTrackItems(recommendedResponse.payload)

                logger("tracks=${tracks.size}")
                if (tracks.isNotEmpty()) {
                    logger("tracks-source=$source")
                    logger("tracks-sample=${tracks.take(3).joinToString(" | ") { it.title }}")
                }
                if (tracks.isEmpty()) {
                    return failedResult(
                        headline = "动作反馈：未返回可播放音频",
                        logs = logs
                    )
                }

                embySessionCache.persistCachedSessionAuth(
                    embyBase = embyBase,
                    username = credentials.username,
                    auth = activeAuth
                )
                embySessionCache.persistTodayRecommendCache(ownerKey, tracks)

                return EmbyLoadResult(
                    success = true,
                    statusText = getString(R.string.emby_status_connected) + " (${tracks.size}, $source)",
                    feedbackText = formatFeedback(
                        headline = getString(R.string.feedback_emby_connected),
                        logs = logs
                    ),
                    tracks = tracks,
                    embyBase = embyBase,
                    embyUserId = activeAuth.userId,
                    accessToken = activeAuth.accessToken
                )
            }
        } catch (e: Exception) {
            logger("exception=${e.javaClass.simpleName}: ${e.message ?: "unknown"}")
            return failedResult(
                headline = getString(R.string.feedback_emby_failed),
                logs = logs
            )
        }
    }

    private fun readTextWithLineBreaks(stream: InputStream?): String {
        if (stream == null) {
            return ""
        }
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            val sb = StringBuilder()
            var line = reader.readLine()
            while (line != null) {
                if (sb.isNotEmpty()) {
                    sb.append('\n')
                }
                sb.append(line)
                line = reader.readLine()
            }
            return sb.toString()
        }
    }

    private fun failedResult(headline: String, logs: List<String>): EmbyLoadResult {
        return EmbyLoadResult(
            success = false,
            statusText = getString(R.string.emby_status_failed),
            feedbackText = formatFeedback(headline, logs)
        )
    }

    private fun formatFeedback(headline: String, logs: List<String>): String {
        val tail = logs.takeLast(8)
        val builder = StringBuilder(headline)
        for (line in tail) {
            builder.append('\n').append("- ").append(line)
        }
        return builder.toString()
    }

    private fun shortId(value: String): String {
        return if (value.length <= 8) value else value.take(4) + "..." + value.takeLast(4)
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun isHttpUrl(value: String): Boolean {
        val lower = value.lowercase(Locale.US)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun restorePlaybackResumeStateIfNeeded() {
        if (!ENABLE_RESUME_STATE_RESTORE) {
            if (playbackResumeStore.read() != null) {
                appendRuntimeLog("resume restore disabled: clear snapshot")
                clearPersistedPlaybackResumeState()
            }
            resumeRestoreAttempted = true
            return
        }
        if (!explicitEmbyUserActivation) {
            resumeRestoreAttempted = true
            appendRuntimeLog("resume restore skipped reason=default-kugou-startup")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "resume_restore_skipped",
                properties = mapOf(
                    "stage" to "startup_source_gate",
                    "reason" to "default_kugou_startup",
                    "music_source" to "kugou"
                )
            )
            return
        }
        if (resumeRestoreAttempted) {
            return
        }
        resumeRestoreAttempted = true
        val snapshot = playbackResumeStore.read() ?: return
        val ageMs = (System.currentTimeMillis() - snapshot.savedAtMs).coerceAtLeast(0L)
        appendRuntimeLog(
            "resume restore snapshot-hit ageMs=$ageMs queueLen=${snapshot.queueJson.length} index=${snapshot.index}"
        )
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "resume_restore_attempt",
            properties = mapOf(
                "has_snapshot" to true,
                "snapshot_age_ms" to ageMs
            )
        )
        val payload = snapshot.queueJson
        if (payload.isBlank()) {
            appendRuntimeLog("resume restore snapshot-empty")
            return
        }
        val restoredTracks = TrackCodec.parseCachedTrackArray(payload)
        if (restoredTracks.isEmpty()) {
            appendRuntimeLog("resume restore snapshot-parse-empty")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "resume_restore_failed",
                properties = mapOf(
                    "stage" to "parse_snapshot",
                    "error_code" to "RESUME_SNAPSHOT_INVALID"
                ),
                priority = PostHogTracker.Priority.HIGH
            )
            clearPersistedPlaybackResumeState()
            return
        }
        loadedTracks = restoredTracks
        currentTrackIndex = snapshot.index.coerceIn(0, loadedTracks.lastIndex)
        previewArtistOverride = loadedTracks[currentTrackIndex].artist.ifBlank { null }
        syncNativeQueueToCurrentIndex()
        rebuildTrackLists()

        val sessionReady = restorePlaybackSessionForResume(snapshot)

        val feedback = if (sessionReady) {
            "动作反馈：已恢复上次播放，自动续播当前索引"
        } else {
            "动作反馈：已恢复上次播放列表，正在尝试自动鉴权续播"
        }
        updateState {
            it.copy(
                currentTrack = loadedTracks[currentTrackIndex].title,
                isPlaying = false,
                playbackStatusRes = R.string.status_paused,
                playPauseLabelRes = R.string.action_play,
                playPauseEnabled = true,
                nextEnabled = hasNextTrack(),
                feedbackText = feedback
            )
        }
        maybePersistPlaybackResumeState(force = true)
        maybeStartResumePlayback("resume-restore")
    }

    private fun restorePlaybackSessionForResume(snapshot: PlaybackResumeStore.Snapshot): Boolean {
        val persistedBase = snapshot.baseUrl.trim()
        val persistedUser = snapshot.username.trim()
        val inputBase = embyBaseUrlInput.text?.toString()?.trim().orEmpty()
        val inputUser = embyUsernameInput.text?.toString()?.trim().orEmpty()
        val embyBase = when {
            persistedBase.isNotEmpty() -> persistedBase
            isHttpUrl(inputBase) -> embyApi.normalizeEmbyBase(inputBase)
            else -> ""
        }
        val username = if (persistedUser.isNotEmpty()) persistedUser else inputUser
        if (embyBase.isEmpty() || username.isEmpty()) {
            return false
        }
        val auth = embySessionCache.loadCachedSessionAuth(embyBase = embyBase, username = username)
        if (auth != null) {
            embySessionBaseUrl = embyBase
            embySessionUserId = auth.userId
            embyAccessToken = auth.accessToken
            appendRuntimeLog("resume restore session-hit user=${shortId(auth.userId)}")
            return true
        } else {
            appendRuntimeLog("resume restore session-miss base=$embyBase")
            return false
        }
    }

    private fun maybeStartResumePlayback(trigger: String) {
        if (loadedTracks.isEmpty()) {
            return
        }
        if (uiState.isPlaying) {
            return
        }
        if (hasPlaybackSession()) {
            appendRuntimeLog("resume autoplay start trigger=$trigger track=${loadedTracks[currentTrackIndex].title}")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "resume_restore_success",
                properties = mapOf(
                    "track_id" to loadedTracks[currentTrackIndex].id,
                    "trigger" to trigger
                )
            )
            updateState {
                it.copy(
                    isPlaying = true,
                    playbackStatusRes = R.string.status_playing,
                    playPauseLabelRes = R.string.action_pause,
                    feedbackText = "动作反馈：恢复上次播放中"
                )
            }
            playTrackAtCurrentIndex("resume_autoplay")
            return
        }
        val credentials = EmbyCredentials(
            baseUrl = embyBaseUrlInput.text.toString().trim(),
            username = embyUsernameInput.text.toString().trim(),
            password = embyPasswordInput.text.toString().trim(),
            cfReferenceDomain = resolveCfReferenceDomain()
        )
        if (credentials.baseUrl.isEmpty() || credentials.username.isEmpty() || credentials.password.isEmpty()) {
            appendRuntimeLog("resume autoplay skip trigger=$trigger reason=missing-credentials")
            PostHogTracker.capture(
                context = applicationContext,
                eventName = "resume_restore_failed",
                properties = mapOf(
                    "stage" to "session_restore",
                    "error_code" to "RESUME_SESSION_MISSING"
                ),
                priority = PostHogTracker.Priority.HIGH
            )
            return
        }
        appendRuntimeLog("resume autoplay auth-retry trigger=$trigger")
        requestTracksFromEmby(
            credentials = credentials,
            onFinished = { maybeStartResumePlayback("$trigger-auth-retry") },
            forceRefreshRecommendations = false
        )
    }

    private fun maybePersistPlaybackResumeState(positionMs: Long = -1L, force: Boolean = false) {
        if (!ENABLE_RESUME_STATE_RESTORE) {
            return
        }
        if (sourcePlaybackSession.isKugouActive()) {
            val kugouCurrent = sourcePlaybackSession.currentKugouTrack()
            if (kugouCurrent != null) {
                val now = System.currentTimeMillis()
                val queue = currentKugouQueueSnapshot().ifEmpty { listOf(kugouCurrent) }
                val queueSize = queue.size
                val trackChanged = kugouCurrent.sourceTrackId != lastResumePersistTrackId || queueSize != lastResumePersistQueueSize
                if (force || trackChanged) {
                    lastResumePersistTrackId = kugouCurrent.sourceTrackId
                    lastResumePersistQueueSize = queueSize
                    lastResumePersistAtMs = now
                    kugouResumeStore.save(
                        tracks = queue,
                        currentTrack = kugouCurrent
                    )
                }
            }
            return
        }
        if (!resumeRestoreAttempted) {
            return
        }
        if (loadedTracks.isEmpty()) {
            appendRuntimeLog("resume persist skip reason=empty-queue")
            clearPersistedPlaybackResumeState()
            return
        }
        val safeIndex = currentTrackIndex.coerceIn(0, loadedTracks.lastIndex)
        val activeTrack = loadedTracks[safeIndex]
        val queueSize = loadedTracks.size
        val now = System.currentTimeMillis()
        val stateChanged = force ||
            activeTrack.id != lastResumePersistTrackId ||
            safeIndex != lastResumePersistIndex ||
            queueSize != lastResumePersistQueueSize
        if (!stateChanged) {
            if (positionMs >= 0L && now - lastResumePersistAtMs < RESUME_INDEX_PERSIST_INTERVAL_MS) {
                return
            }
        }
        val baseForPersist = resolveResumeBaseForPersist().orEmpty()
        val usernameForPersist = embyUsernameInput.text?.toString()?.trim().orEmpty()
        playbackResumeStore.save(
            PlaybackResumeStore.Snapshot(
                queueJson = TrackCodec.buildCachedTrackArray(loadedTracks),
                index = safeIndex,
                savedAtMs = now,
                baseUrl = baseForPersist,
                username = usernameForPersist
            )
        )
        appendRuntimeLog(
            "resume persist saved index=$safeIndex queueSize=$queueSize"
        )
        lastResumePersistTrackId = activeTrack.id
        lastResumePersistIndex = safeIndex
        lastResumePersistQueueSize = queueSize
        lastResumePersistAtMs = now
    }

    private fun clearPersistedPlaybackResumeState() {
        playbackResumeStore.clear()
        appendRuntimeLog("resume persist cleared")
        lastResumePersistTrackId = ""
        lastResumePersistIndex = -1
        lastResumePersistQueueSize = -1
        lastResumePersistAtMs = 0L
    }

    private fun resolveResumeBaseForPersist(): String? {
        val sessionBase = embySessionBaseUrl?.trim().orEmpty()
        if (sessionBase.isNotEmpty()) {
            return sessionBase
        }
        val inputBase = embyBaseUrlInput.text?.toString()?.trim().orEmpty()
        if (!isHttpUrl(inputBase)) {
            return null
        }
        return runCatching { embyApi.normalizeEmbyBase(inputBase) }.getOrNull()
    }

    private fun hasPlaybackSession(): Boolean {
        return !embySessionBaseUrl.isNullOrBlank() &&
            !embySessionUserId.isNullOrBlank() &&
            !embyAccessToken.isNullOrBlank()
    }

    private fun removeTrackFromTodayRecommendCache(trackId: String) {
        val prefs = getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
        val payload = prefs.getString(KEY_RECOMMEND_CACHE_JSON, "").orEmpty()
        if (payload.isBlank()) {
            return
        }
        val tracks = TrackCodec.parseCachedTrackArray(payload)
        val filtered = tracks.filterNot { it.id == trackId }
        if (filtered.size == tracks.size) {
            return
        }
        prefs.edit()
            .putString(KEY_RECOMMEND_CACHE_JSON, TrackCodec.buildCachedTrackArray(filtered))
            .apply()
    }

    private fun removeTrackDownloadArtifacts(trackId: String) {
        val cacheFile = File(cacheDir, "emby_${trackId}.cache")
        runCatching {
            if (cacheFile.exists()) {
                cacheFile.delete()
            }
        }
        synchronized(downloadStateLock) {
            trackDownloadStates.remove(trackId)
        }
    }

    private fun maybeClearDownloadCacheOnColdStart() {
        if (downloadCacheClearedAtColdStart) {
            return
        }
        downloadCacheClearedAtColdStart = true
        backgroundExecutor.execute {
            val keepTrackId = resolveResumeTrackIdForColdStartKeep()
            enforcePlaybackCacheLimit(
                reason = "cold-start-limit",
                keepFileName = keepTrackId?.let { "emby_${it}.cache" }
            )
            val cleared = clearDownloadCacheFiles(
                reason = "cold-start",
                keepTrackId = keepTrackId
            )
            appendRuntimeLog("download-cache cold-start keepTrackId=$keepTrackId success=$cleared")
            runOnUiThread {
                refreshDownloadCacheInfoUi()
            }
        }
    }

    private fun resolveResumeTrackIdForColdStartKeep(): String? {
        val snapshot = playbackResumeStore.read() ?: return null
        val tracks = TrackCodec.parseCachedTrackArray(snapshot.queueJson)
        if (tracks.isEmpty()) {
            return null
        }
        val safeIndex = snapshot.index.coerceIn(0, tracks.lastIndex)
        return tracks.getOrNull(safeIndex)?.id?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun clearDownloadCacheFiles(reason: String, keepTrackId: String? = null): Boolean {
        val files = cacheDir?.listFiles()?.filter {
            it.isFile && isPlaybackCacheFile(it)
        }.orEmpty()
        val keepFileName = keepTrackId?.let { "emby_${it}.cache" }
        var kept = 0
        var allDeleted = true
        files.forEach { file ->
            if (!keepFileName.isNullOrEmpty() && file.name == keepFileName) {
                kept += 1
                return@forEach
            }
            val deleted = runCatching { file.delete() }.getOrDefault(false)
            if (!deleted) {
                allDeleted = false
            }
        }
        synchronized(downloadStateLock) {
            if (keepTrackId.isNullOrEmpty()) {
                trackDownloadStates.clear()
            } else {
                val keepState = trackDownloadStates[keepTrackId]
                trackDownloadStates.clear()
                if (keepState != null) {
                    trackDownloadStates[keepTrackId] = keepState
                }
            }
        }
        appendRuntimeLog(
            "download-cache clear reason=$reason files=${files.size} kept=$kept keepTrackId=${keepTrackId.orEmpty()} success=$allDeleted"
        )
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "cache_cleanup",
            properties = mapOf(
                "reason" to reason,
                "files_total" to files.size,
                "files_kept" to kept,
                "keep_track_id" to keepTrackId.orEmpty(),
                "success" to allDeleted
            ),
            priority = if (allDeleted) PostHogTracker.Priority.NORMAL else PostHogTracker.Priority.HIGH
        )
        return allDeleted
    }

    private fun enforcePlaybackCacheLimit(reason: String, keepFileName: String? = null): Boolean {
        val files = cacheDir?.listFiles()?.filter {
            it.isFile && isPlaybackCacheFile(it)
        }?.sortedBy { it.lastModified() }.orEmpty()
        var totalBytes = files.sumOfCompat { it.length().coerceAtLeast(0L) }
        var deleted = 0
        var allDeleted = true
        files.forEach { file ->
            if (totalBytes <= PLAYBACK_CACHE_MAX_BYTES) {
                return@forEach
            }
            if (!keepFileName.isNullOrEmpty() && file.name == keepFileName) {
                return@forEach
            }
            val size = file.length().coerceAtLeast(0L)
            val ok = runCatching { file.delete() }.getOrDefault(false)
            if (ok) {
                totalBytes = (totalBytes - size).coerceAtLeast(0L)
                deleted += 1
            } else {
                allDeleted = false
            }
        }
        appendRuntimeLog(
            "playback-cache guard reason=$reason files=${files.size} deleted=$deleted bytes=$totalBytes limit=$PLAYBACK_CACHE_MAX_BYTES success=$allDeleted"
        )
        refreshDownloadCacheInfoUi()
        return allDeleted
    }

    private fun isPlaybackCacheFile(file: File): Boolean {
        return file.name.endsWith(".cache") &&
            (file.name.startsWith("emby_") || file.name.startsWith("kugou_"))
    }

    private inline fun Iterable<File>.sumOfCompat(selector: (File) -> Long): Long {
        var total = 0L
        forEach { total += selector(it) }
        return total
    }

    private fun ensureWifiConnectedForNetworkRequest(requestTag: String, promptUser: Boolean): Boolean {
        return wifiNetworkGate.ensureWifiConnectedForNetworkRequest(
            requestTag = requestTag,
            promptUser = promptUser
        )
    }

    private fun captureBootStage(stage: String, bootStartMs: Long) {
        PostHogTracker.capture(
            context = applicationContext,
            eventName = "boot_stage",
            properties = mapOf(
                "stage" to stage,
                "elapsed_ms" to (SystemClock.elapsedRealtime() - bootStartMs).coerceAtLeast(0L)
            )
        )
    }

    private fun calculateDownloadCacheBytes(): Long {
        val files = cacheDir?.listFiles()?.filter {
            it.isFile && isPlaybackCacheFile(it)
        }.orEmpty()
        var total = 0L
        files.forEach { file ->
            total += file.length().coerceAtLeast(0L)
        }
        return total
    }

    private fun refreshDownloadCacheInfoUi() {
        if (!this::downloadCacheSizeValue.isInitialized) {
            return
        }
        backgroundExecutor.execute {
            val bytes = calculateDownloadCacheBytes()
            runOnUiThread {
                if (!this::downloadCacheSizeValue.isInitialized) {
                    return@runOnUiThread
                }
                val text = Formatter.formatShortFileSize(this, bytes)
                downloadCacheSizeValue.text = getString(R.string.download_cache_size_format, text)
            }
        }
    }

    private fun loadSavedCredentials() {
        val prefs = getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
        embyBaseUrlInput.setText(prefs.getString(KEY_BASE_URL, "").orEmpty())
        cfRefDomainInput.setText(prefs.getString(KEY_CF_REF_DOMAIN, "").orEmpty())
        embyUsernameInput.setText(prefs.getString(KEY_USERNAME, "").orEmpty())
        embyPasswordInput.setText(prefs.getString(KEY_PASSWORD, "").orEmpty())
        lrcApiBaseUrlInput.setText(prefs.getString(KEY_LRCAPI_BASE_URL, "").orEmpty())
        eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false)
        eqPresetIndex = prefs.getInt(KEY_EQ_PRESET_INDEX, 0)
        val savedMode = prefs.getString(KEY_EQ_MODE, EqualizerManager.EqMode.PRESET.name)
        eqMode = runCatching { EqualizerManager.EqMode.valueOf(savedMode.orEmpty()) }
            .getOrDefault(EqualizerManager.EqMode.PRESET)
        val customLevelsRaw = prefs.getString(KEY_EQ_CUSTOM_LEVELS, "")
        if (!customLevelsRaw.isNullOrBlank()) {
            val parsed = customLevelsRaw.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (parsed.isNotEmpty()) {
                eqCustomBandLevels = parsed.toMutableList()
            }
        }
        while (eqCustomBandLevels.size < 5) {
            eqCustomBandLevels.add(0)
        }
        applyEqualizerConfig("prefs_load")
        persistEqualizerConfig()
        refreshEqualizerSettingsUi()
        val savedModeName = prefs.getString(KEY_SOURCE_MODE, MusicSource.KUGOU.name)
        val mode = runCatching { MusicSource.valueOf(savedModeName.orEmpty()) }.getOrDefault(MusicSource.KUGOU)
        applySourceMode(mode, userInitiated = false)
    }

    private fun persistCredentials(credentials: EmbyCredentials) {
        getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
            .edit()
            .putString(KEY_BASE_URL, credentials.baseUrl)
            .putString(KEY_CF_REF_DOMAIN, credentials.cfReferenceDomain)
            .putString(KEY_USERNAME, credentials.username)
            .putString(KEY_PASSWORD, credentials.password)
            .apply()
    }

    private fun persistLrcApiCredentials(credentials: LrcApiCredentials) {
        getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
            .edit()
            .putString(KEY_LRCAPI_BASE_URL, credentials.baseUrl)
            .apply()
    }

    private fun persistEqualizerConfig() {
        getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EQ_ENABLED, eqEnabled)
            .putInt(KEY_EQ_PRESET_INDEX, eqPresetIndex.coerceAtLeast(0))
            .putString(KEY_EQ_MODE, eqMode.name)
            .putString(KEY_EQ_CUSTOM_LEVELS, eqCustomBandLevels.joinToString(","))
            .apply()
    }

    private fun applyEqualizerConfig(source: String) {
        if (!this::equalizerManager.isInitialized) {
            return
        }
        equalizerManager.updateConfig(
            enabled = eqEnabled,
            presetIndex = eqPresetIndex,
            mode = eqMode,
            customBandLevels = eqCustomBandLevels.toList(),
            source = source
        )
    }

    private fun handleEqualizerToggle(isChecked: Boolean) {
        if (eqEnabled == isChecked) {
            return
        }
        eqEnabled = isChecked
        applyEqualizerConfig("ui_toggle")
        persistEqualizerConfig()
        refreshEqualizerSettingsUi()
        updateState {
            it.copy(
                feedbackText = getString(
                    if (isChecked) R.string.feedback_eq_enabled else R.string.feedback_eq_disabled
                )
            )
        }
        showToast(if (isChecked) R.string.toast_eq_enabled else R.string.toast_eq_disabled)
    }

    private fun applyPresetSelection(presetIndex: Int) {
        eqPresetIndex = presetIndex.coerceAtLeast(0)
        eqMode = EqualizerManager.EqMode.PRESET
        if (!eqEnabled) {
            eqEnabled = true
        }
        applyEqualizerConfig("ui_preset")
        persistEqualizerConfig()
        refreshEqualizerSettingsUi()
        val capabilities = if (this::equalizerManager.isInitialized) {
            equalizerManager.capabilitiesSnapshot()
        } else {
            EqualizerManager.EqCapabilities(emptyList(), emptyList())
        }
        val presetName = equalizerPageBinder.resolvePresetDisplayNames(capabilities.presetNames)
            .getOrNull(eqPresetIndex) ?: getString(R.string.eq_preset_default_name)
        updateState {
            it.copy(feedbackText = getString(R.string.feedback_eq_preset_changed, presetName))
        }
        showToastMessage(getString(R.string.feedback_eq_preset_changed, presetName))
    }

    private fun applyBandLevelChange(bandIndex: Int, levelMillibel: Int) {
        while (eqCustomBandLevels.size <= bandIndex) {
            eqCustomBandLevels.add(0)
        }
        eqCustomBandLevels[bandIndex] = levelMillibel
        eqMode = EqualizerManager.EqMode.CUSTOM
        if (!eqEnabled) {
            eqEnabled = true
        }
        applyEqualizerConfig("ui_band_slider")
        persistEqualizerConfig()
        refreshEqualizerSettingsUi()
    }

    private fun refreshEqualizerSettingsUi() {
        if (!this::equalizerPageBinder.isInitialized) {
            return
        }
        val capabilities = if (this::equalizerManager.isInitialized) {
            equalizerManager.capabilitiesSnapshot()
        } else {
            EqualizerManager.EqCapabilities(emptyList(), emptyList())
        }
        val presetNames = equalizerPageBinder.resolvePresetDisplayNames(capabilities.presetNames)
        val activePresetName = presetNames.getOrNull(eqPresetIndex) ?: getString(R.string.eq_preset_default_name)

        equalizerPageBinder.renderSettings(
            enabled = eqEnabled,
            presetName = activePresetName,
            mode = eqMode,
            isPageVisible = selectedPage == PAGE_EQ
        )
        if (selectedPage == PAGE_EQ) {
            renderEqualizerFullscreenPage()
        }
    }

    private fun renderEqualizerFullscreenPage() {
        if (!this::equalizerPageBinder.isInitialized) {
            return
        }
        val capabilities = if (this::equalizerManager.isInitialized) {
            equalizerManager.capabilitiesSnapshot()
        } else {
            EqualizerManager.EqCapabilities(emptyList(), emptyList())
        }
        equalizerPageBinder.renderFullscreenPage(
            enabled = eqEnabled,
            eqMode = eqMode,
            presetIndex = eqPresetIndex,
            customBandLevels = eqCustomBandLevels,
            capabilities = capabilities
        )
    }

    private fun openCarSystemSoundSettings() {
        val candidates = listOf(
            Intent().setClassName("com.yecon.sound.setting", "com.yecon.sound.setting.AudioSetting"),
            Intent().setClassName("com.carocean.carsetting", "com.carocean.carsetting.sound.EQActivity"),
            Intent().setClassName("com.carocean.carsetting", "com.carocean.carsetting.sound.SoundActivity"),
            Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolvable = packageManager.resolveActivity(intent, 0) != null
            if (resolvable) {
                val started = runCatching {
                    startActivity(intent)
                    true
                }.getOrDefault(false)
                if (started) {
                    appendRuntimeLog("opened car sound setting with intent=$intent")
                    showToastMessage("已打开原车音效调节")
                    return
                }
            }
        }
        showToastMessage("当前车机未开放独立原车音效应用")
    }

    private fun promptRootInspection() {
        appendRuntimeLog("promptRootInspection requested")
        showToastMessage("正在检测系统 Root 状态与底层提权权限…")
        backgroundExecutor.execute {
            val result = SystemDiagnosticManager.inspectRoot()
            val summary = SystemDiagnosticManager.buildInspectionSummary(result)
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_root_inspection_title)
                    .setMessage(summary)
                    .setPositiveButton("确定", null)
                    .show()
            }
        }
    }

    private fun refreshSystemAppStatusUi() {
        val statusView = findViewById<TextView>(R.id.system_app_status_value) ?: return
        val convertButton = findViewById<Button>(R.id.btn_convert_to_system_app)
        val status = RootShellHelper.inspectSystemAppStatus(this)
        when (status.state) {
            RootShellHelper.SystemAppState.SYSTEM_SYNCED -> {
                val sysVer = status.systemApkVersionName ?: status.currentVersionName
                statusView.text = "固化状态：🟢 已固化为系统应用 (/system/app，v$sysVer)"
                statusView.setTextColor(Color.parseColor("#00D26A"))
                convertButton?.text = "已固化 (点击可重新同步到 /system/app)"
            }
            RootShellHelper.SystemAppState.SYSTEM_OUTDATED_UPDATED_DATA -> {
                val sysVer = status.systemApkVersionName ?: "未知旧版"
                statusView.text = "固化状态：🟡 系统应用已通过更新覆盖 (当前 v${status.currentVersionName}，/system 为 v$sysVer)"
                statusView.setTextColor(Color.parseColor("#FFAB00"))
                convertButton?.text = "同步新版 (v${status.currentVersionName}) 到 /system/app"
            }
            RootShellHelper.SystemAppState.NOT_SYSTEM -> {
                statusView.text = "固化状态：⚪ 未固化（当前为普通应用 /data/app，v${status.currentVersionName}）"
                statusView.setTextColor(resources.getColor(R.color.text_secondary))
                convertButton?.text = "一键将本应用固化为系统应用 (/system/app)"
            }
        }
    }

    private fun promptConvertToSystemApp() {
        appendRuntimeLog("promptConvertToSystemApp requested")
        val status = RootShellHelper.inspectSystemAppStatus(this)
        val currentHint = when (status.state) {
            RootShellHelper.SystemAppState.SYSTEM_SYNCED ->
                "当前状态：已固化（运行于 /system/app，v${status.currentVersionName}）。"
            RootShellHelper.SystemAppState.SYSTEM_OUTDATED_UPDATED_DATA ->
                "当前状态：已具备系统应用身份，但新版本 v${status.currentVersionName} 位于 /data/app，/system/app 内仍为旧版 v${status.systemApkVersionName ?: "未知"}（恢复出厂会回退旧版）。"
            RootShellHelper.SystemAppState.NOT_SYSTEM ->
                "当前状态：未固化（普通用户应用 /data/app，v${status.currentVersionName}）。"
        }
        AlertDialog.Builder(this)
            .setTitle("固化为系统原生应用 (/system/app)")
            .setMessage(
                "$currentHint\n\n" +
                "本功能将利用 Root 权限将当前版本复制到车机系统分区 (${RootShellHelper.SYSTEM_APP_TARGET_PATH})：\n\n" +
                "• 拥有原生系统级常驻特权，免疫低内存清理与省电策略杀后台\n" +
                "• 享有原生开机广播最高优先级，绕过 stopped 状态限制\n" +
                "• 更新后通常仍保留系统身份，无需每次重固化；但若想避免恢复出厂回退旧版，可点此同步新版\n\n" +
                "确定立即写入 /system/app 吗？"
            )
            .setPositiveButton("立即固化 / 同步") { _, _ ->
                showToastMessage("正在通过 Root 固化为系统应用，请稍候…")
                backgroundExecutor.execute {
                    val (ok, msg) = RootShellHelper.convertToSystemApp(this)
                    runOnUiThread {
                        refreshSystemAppStatusUi()
                        AlertDialog.Builder(this)
                            .setTitle(if (ok) "固化成功" else "固化失败")
                            .setMessage(msg)
                            .setPositiveButton("确定", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptFactoryRestore() {
        appendRuntimeLog("promptFactoryRestore requested")
        backgroundExecutor.execute {
            val status = SystemRestoreManager.checkStatus()
            runOnUiThread {
                if (!status.isRootAvailable) {
                    Toast.makeText(this, R.string.factory_restore_no_root, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_factory_restore_title)
                    .setMessage(R.string.dialog_factory_restore_message)
                    .setNegativeButton(R.string.dialog_factory_restore_cancel, null)
                    .setPositiveButton(R.string.dialog_factory_restore_confirm) { _, _ ->
                        performFactoryRestore()
                    }
                    .show()
            }
        }
    }

    private fun performFactoryRestore() {
        Toast.makeText(this, R.string.factory_restore_in_progress, Toast.LENGTH_LONG).show()
        appendRuntimeLog("performFactoryRestore starting execution")
        backgroundExecutor.execute {
            val result = SystemRestoreManager.executeRestoreAndReboot { msg ->
                appendRuntimeLog("factoryRestore: $msg")
            }
            if (result is SystemRestoreManager.RestoreResult.Failure) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        getString(R.string.factory_restore_failed, result.reason),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun promptSystemFirmwareUpgrade() {
        appendRuntimeLog("promptSystemFirmwareUpgrade requested")
        backgroundExecutor.execute {
            val inspection = SystemUpgradeManager.inspectFirmware()
            runOnUiThread {
                val sb = StringBuilder()
                sb.append("【U盘挂载检测】：\n")
                if (inspection.isUsbMounted) {
                    sb.append("• 已检测到挂载目录: ${inspection.mountedPaths.joinToString(", ")}\n")
                } else {
                    sb.append("• 警告：未检测到任何 U 盘挂载设备！请确保已插入车机主 USB 口。\n")
                }

                sb.append("\n【固件文件检测】：\n")
                if (inspection.firmwarePath != null) {
                    sb.append("• 固件路径: ${inspection.firmwarePath}\n")
                }
                sb.append("• yc8317.img (扳机文件): ${if (inspection.hasTriggerFile) "✓ 已就绪" else "✗ 未检测到"}\n")
                sb.append("• system.img.ext4 (系统镜像): ${if (inspection.hasSystemImg) "✓ 已就绪" else "✗ 未检测到"}\n")
                sb.append("• u-boot.bin (引导文件): ${if (inspection.hasUboot) "✓ 已就绪" else "✗ 未检测到"}\n")

                sb.append("\n【原理与提示】：\n")
                sb.append("点击确认后，应用将直接向底层硬件 METAZONE 写入升级模式标志 (UpdateMode=1)，绕过车机开机防误刷状态锁。\n")
                if (!inspection.isComplete) {
                    sb.append("\n⚠️ 提示：固件文件不完整或未平铺在 U 盘根目录！若继续，U-Boot 重启后可能无法找到固件。建议先检查 U 盘。")
                }

                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_system_upgrade_title)
                    .setMessage(sb.toString())
                    .setNegativeButton(R.string.dialog_system_upgrade_cancel, null)
                    .setPositiveButton(R.string.dialog_system_upgrade_confirm) { _, _ ->
                        performSystemFirmwareUpgrade()
                    }
                    .show()
            }
        }
    }

    private fun performSystemFirmwareUpgrade() {
        Toast.makeText(this, R.string.toast_system_upgrade_starting, Toast.LENGTH_LONG).show()
        appendRuntimeLog("performSystemFirmwareUpgrade executing")
        backgroundExecutor.execute {
            val result = SystemUpgradeManager.triggerUpgrade(this) { msg ->
                appendRuntimeLog(msg)
            }
            runOnUiThread {
                when (result) {
                    is SystemUpgradeManager.UpgradeTriggerResult.Rebooting -> {
                        Toast.makeText(this, "正在重启进入底层刷机界面，请勿断电...", Toast.LENGTH_LONG).show()
                    }
                    is SystemUpgradeManager.UpgradeTriggerResult.ManualRebootRequired -> {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.dialog_system_upgrade_manual_title)
                            .setMessage(result.message)
                            .setPositiveButton(R.string.dialog_system_upgrade_manual_btn, null)
                            .setCancelable(false)
                            .show()
                    }
                    is SystemUpgradeManager.UpgradeTriggerResult.Failure -> {
                        AlertDialog.Builder(this)
                            .setTitle("升级标志写入失败")
                            .setMessage(result.error)
                            .setPositiveButton("确定", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun appendRuntimeLog(message: String) {
        if (this::runtimeLogBinder.isInitialized) {
            runtimeLogBinder.append(message)
        } else {
            Log.d(LOG_TAG, message)
        }
    }

    private fun updateState(reducer: (UiState) -> UiState) {
        uiState = reducer(uiState)
        render(uiState)
    }

    private fun render(state: UiState) {
        val sourceSnapshot = currentSourcePlaybackSnapshot()
        if (this::trackSourceBadge.isInitialized) {
            val isKugou = sourcePlaybackSession.isKugouActive()
            trackSourceBadge.text = getString(if (isKugou) R.string.source_mode_kugou else R.string.source_mode_emby)
        }
        embyStatusValue.text = state.embyStatusText
        lrcApiStatusValue.text = state.lrcApiStatusText
        val currentTrack = sourceSnapshot?.title ?: state.currentTrack
        trackValue.text = currentTrack
        val currentArtist = sourceSnapshot?.artist?.takeIf { it.isNotBlank() }
            ?: previewArtistOverride
            ?: getString(R.string.track_artist_placeholder)
        trackArtistValue.text = currentArtist
        playbackValue.setText(state.playbackStatusRes)
        homeLyricsBinder.updateTrack(sourceSnapshot, state.isPlaying, playbackEngine?.currentPositionMs()?.coerceAtLeast(0L) ?: 0L)
        prevButton.setImageResource(android.R.drawable.ic_media_previous)
        nextButton.setImageResource(android.R.drawable.ic_media_next)
        playPauseButton.setImageResource(
            if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        playPauseButton.contentDescription = getString(state.playPauseLabelRes)
        playPauseButton.isEnabled = state.playPauseEnabled
        prevButton.setColorFilter(resources.getColor(R.color.white))
        nextButton.setColorFilter(resources.getColor(R.color.white))
        playPauseButton.setColorFilter(resources.getColor(R.color.white))
        refreshHomeLikeButtonState()
        prevButton.isEnabled = sourceSnapshot?.hasTrack == true || loadedTracks.isNotEmpty()
        nextButton.isEnabled = state.nextEnabled
        testEmbyButton.isEnabled = state.testEmbyEnabled
        testLrcApiButton.isEnabled = state.testLrcApiEnabled
        reportPlaybackStateToService()
        maybePersistPlaybackResumeState()
    }

    override fun onPlaybackCommand(action: String, source: String, allowToast: Boolean): Boolean {
        if (!this::uiState.isInitialized) {
            return false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return performPlaybackCommand(action, source = source, allowToast = allowToast)
        }
        val latch = CountDownLatch(1)
        val handledRef = booleanArrayOf(false)
        runOnUiThread {
            handledRef[0] = performPlaybackCommand(action, source = source, allowToast = allowToast)
            latch.countDown()
        }
        return try {
            if (!latch.await(EXTERNAL_COMMAND_WAIT_MS, TimeUnit.MILLISECONDS)) {
                appendRuntimeLog("service cmd timeout action=$action source=$source")
                false
            } else {
                handledRef[0]
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun reportPlaybackStateToService(force: Boolean = false) {
        val snapshot = currentSourcePlaybackSnapshot()
        val trackTitle = snapshot?.title ?: uiState.currentTrack
        val artist = snapshot?.artist?.takeIf { it.isNotBlank() }
            ?: previewArtistOverride
            ?: ""
        val hasTrack = snapshot?.hasTrack == true
        val trackId = snapshot?.trackId.orEmpty()
        val isPlaying = uiState.isPlaying && hasTrack
        val positionMs = playbackEngine?.currentPositionMs()?.coerceAtLeast(0L) ?: 0L
        val durationMs = snapshot?.durationMs?.coerceAtLeast(0L)
            ?: playbackEngine?.durationMs()?.coerceAtLeast(0L)
            ?: 0L
        val nowMs = SystemClock.elapsedRealtime()
        val baseUnchanged = trackId == lastReportedServiceTrackId &&
            trackTitle == lastReportedServiceTrackTitle &&
            artist == lastReportedServiceArtist &&
            hasTrack == lastReportedServiceHasTrack &&
            isPlaying == lastReportedServiceIsPlaying &&
            durationMs == lastReportedServiceDurationMs
        val positionDeltaMs = abs(positionMs - lastReportedServicePositionMs)
        val elapsedMs = nowMs - lastReportedServiceAtMs
        val currentLyric = if (this::homeLyricsBinder.isInitialized) {
            homeLyricsBinder.getCurrentLyricLine(positionMs)
        } else ""
        val lyricChanged = currentLyric != lastReportedServiceLyric
        val shouldSend = force ||
            !baseUnchanged ||
            lyricChanged ||
            positionDeltaMs >= SERVICE_REPORT_POSITION_DELTA_MS ||
            (isPlaying && elapsedMs >= SERVICE_REPORT_HEARTBEAT_MS)
        if (!shouldSend) {
            return
        }
        lastReportedServiceTrackId = trackId
        lastReportedServiceTrackTitle = trackTitle
        lastReportedServiceArtist = artist
        lastReportedServiceHasTrack = hasTrack
        lastReportedServiceIsPlaying = isPlaying
        lastReportedServicePositionMs = positionMs
        lastReportedServiceDurationMs = durationMs
        lastReportedServiceLyric = currentLyric
        lastReportedServiceAtMs = nowMs
        sendPlaybackServiceIntent(PlaybackActions.ACTION_STATE_UPDATE) {
            putExtra(PlaybackActions.EXTRA_TRACK_TITLE, trackTitle)
            putExtra(PlaybackActions.EXTRA_ARTIST, artist)
            putExtra(PlaybackActions.EXTRA_TRACK_ID, trackId)
            putExtra(PlaybackActions.EXTRA_HAS_ACTIVE_TRACK, hasTrack)
            putExtra(PlaybackActions.EXTRA_IS_PLAYING, isPlaying)
            putExtra(PlaybackActions.EXTRA_POSITION_MS, positionMs)
            putExtra(PlaybackActions.EXTRA_DURATION_MS, durationMs)
            putExtra(PlaybackActions.EXTRA_CURRENT_LYRIC, currentLyric)
        }
    }

    private fun sendPlaybackServiceIntent(action: String, extras: (Intent.() -> Unit)? = null): Boolean {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        extras?.invoke(intent)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            return true
        } catch (e: Exception) {
            appendRuntimeLog("playback-service send failed action=$action type=${e.javaClass.simpleName}")
            return false
        }
    }

    private fun maybeRequestOverlayPermission() {
        if (Build.VERSION.SDK_INT < 23) {
            return
        }
        if (Settings.canDrawOverlays(this)) {
            return
        }
        val prefs = getSharedPreferences(PREFS_EMBY, MODE_PRIVATE)
        val prompted = prefs.getBoolean(KEY_OVERLAY_PERMISSION_PROMPTED, false)
        if (prompted) {
            return
        }
        prefs.edit().putBoolean(KEY_OVERLAY_PERMISSION_PROMPTED, true).apply()
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        val canOpenSettings = intent.resolveActivity(packageManager) != null
        if (canOpenSettings) {
            runCatching {
                startActivity(intent)
            }
        } else {
            appendRuntimeLog("overlay permission settings activity unavailable")
        }
        showToast(R.string.toast_overlay_permission_needed)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    performPlaybackCommand(
                        PlaybackActions.ACTION_CMD_PREV,
                        source = PlaybackActions.CMD_SOURCE_HARDWARE_KEY,
                        allowToast = false
                    )
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    performPlaybackCommand(
                        PlaybackActions.ACTION_CMD_NEXT,
                        source = PlaybackActions.CMD_SOURCE_HARDWARE_KEY,
                        allowToast = false
                    )
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    performPlaybackCommand(
                        PlaybackActions.ACTION_CMD_PLAY_PAUSE,
                        source = PlaybackActions.CMD_SOURCE_HARDWARE_KEY,
                        allowToast = false
                    )
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    performPlaybackCommand(
                        PlaybackActions.ACTION_CMD_PLAY,
                        source = PlaybackActions.CMD_SOURCE_HARDWARE_KEY,
                        allowToast = false
                    )
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    performPlaybackCommand(
                        PlaybackActions.ACTION_CMD_PAUSE,
                        source = PlaybackActions.CMD_SOURCE_HARDWARE_KEY,
                        allowToast = false
                    )
                    return true
                }
                KeyEvent.KEYCODE_VOICE_ASSIST,
                KeyEvent.KEYCODE_SEARCH,
                KeyEvent.KEYCODE_ASSIST,
                KeyEvent.KEYCODE_HEADSETHOOK,
                231 -> {
                    com.skodamusic.app.bridge.CarVoiceFeedbackManager.onVoiceTriggered(
                        this,
                        "HardwareKey(${event.keyCode})"
                    )
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onBackPressed() {
        if (selectedPage == PAGE_EQ || selectedPage == PAGE_DEBLOAT) {
            switchPage(PAGE_SETTINGS)
            return
        }
        if (selectedPage != PAGE_HOME) {
            switchPage(PAGE_HOME)
            updateState { it.copy(feedbackText = "动作反馈：已返回首页") }
            return
        }
        appendRuntimeLog("back pressed -> move task to background")
        moveTaskToBack(true)
    }

    private fun resolveBuildVersionTag(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val versionName = info.versionName?.takeIf { it.isNotBlank() }
            val versionCode = if (Build.VERSION.SDK_INT >= 28) {
                val field = info.javaClass.getField("longVersionCode")
                field.getLong(info)
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            if (versionName != null) "v$versionName" else "#$versionCode"
        } catch (_: Exception) {
            "#?"
        }
    }

    private fun performPlaybackCommand(action: String, source: String, allowToast: Boolean): Boolean {
        return when (action) {
            PlaybackActions.ACTION_CMD_PLAY_PAUSE -> performPlayPauseAction(
                forcePlay = null,
                source = source,
                allowToast = allowToast
            )
            PlaybackActions.ACTION_CMD_PLAY -> performPlayPauseAction(
                forcePlay = true,
                source = source,
                allowToast = allowToast
            )
            PlaybackActions.ACTION_CMD_PAUSE -> performPlayPauseAction(
                forcePlay = false,
                source = source,
                allowToast = allowToast
            )
            PlaybackActions.ACTION_CMD_NEXT -> performNextAction(source = source, allowToast = allowToast)
            PlaybackActions.ACTION_CMD_PREV -> performPrevAction(source = source, allowToast = allowToast)
            else -> false
        }
    }

    private class VerticalSeekBar(context: android.content.Context) : SeekBar(context) {
        var onUserProgressChanged: ((Int) -> Unit)? = null
        var onUserStopTracking: (() -> Unit)? = null

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(heightMeasureSpec, widthMeasureSpec)
            setMeasuredDimension(measuredHeight, measuredWidth)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.rotate(-90f)
            canvas.translate(-height.toFloat(), 0f)
            super.onDraw(canvas)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) {
                return false
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_UP -> {
                    parent?.requestDisallowInterceptTouchEvent(event.action != MotionEvent.ACTION_UP)
                    if (height <= 0) {
                        return true
                    }
                    val nextProgress = (max - (max * event.y / height).toInt()).coerceIn(0, max)
                    if (progress != nextProgress) {
                        progress = nextProgress
                        onUserProgressChanged?.invoke(nextProgress)
                    }
                    onSizeChanged(width, height, 0, 0)
                    if (event.action == MotionEvent.ACTION_UP) {
                        onUserStopTracking?.invoke()
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    companion object {
        const val EXTRA_BOOT_START = "extra_boot_start"
        const val LOG_TAG = "SkodaMusicEmby"
        const val PREFS_EMBY = "emby_credentials"
        const val KEY_BASE_URL = "base_url"
        const val KEY_CF_REF_DOMAIN = "cf_ref_domain"
        const val KEY_USERNAME = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_LRCAPI_BASE_URL = "lrcapi_base_url"
        const val KEY_AUTH_BASE_URL = "auth_base_url"
        const val KEY_AUTH_USERNAME = "auth_username"
        const val KEY_AUTH_ACCESS_TOKEN = "auth_access_token"
        const val KEY_AUTH_USER_ID = "auth_user_id"
        const val KEY_AUTH_SAVED_AT_MS = "auth_saved_at_ms"
        const val KEY_OVERLAY_PERMISSION_PROMPTED = "overlay_permission_prompted"
        const val KEY_RECOMMEND_CACHE_DAY = "recommend_cache_day"
        const val KEY_RECOMMEND_CACHE_OWNER = "recommend_cache_owner"
        const val KEY_RECOMMEND_CACHE_JSON = "recommend_cache_json"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_EQ_PRESET_INDEX = "eq_preset_index"
        const val KEY_EQ_MODE = "eq_mode"
        const val KEY_EQ_CUSTOM_LEVELS = "eq_custom_levels"
        const val KEY_SOUND_EFFECT_ENABLED = "sound_effect_enabled"
        const val KEY_SOUND_EFFECT_MODE = "sound_effect_mode"
        const val KEY_SOURCE_MODE = "source_mode"
        const val USE_SYSTEM_EQ_INHERIT_MODE = false
        // Start playback once playable duration is >=3s and rebuffer with >=1s.
        const val LOAD_CONTROL_MIN_BUFFER_MS = 8_000
        const val LOAD_CONTROL_MAX_BUFFER_MS = 50_000
        const val LOAD_CONTROL_PLAYBACK_MS = 3_000
        const val LOAD_CONTROL_REBUFFER_MS = 1_000
        const val DOWNLOAD_WINDOW_SEC = 30L
        const val PLAYBACK_CACHE_MAX_BYTES = 100L * 1024L * 1024L
        const val DOWNLOAD_CHUNK_BYTES = 512L * 1024L
        const val DOWNLOAD_CONTROLLER_IDLE_MS = 300L
        const val TRACK_DOWNLOAD_STATE_MAX_SIZE = 48
        const val DEFAULT_ESTIMATED_BITRATE_BPS = 192_000L
        const val STREAM_PREPARE_TIMEOUT_MS = 45_000L
        const val UI_PROGRESS_REFRESH_MS = 1_000L
        const val SEEK_BAR_MAX = 1000
        const val DOWNLOAD_HEARTBEAT_LOG_INTERVAL_MS = 5_000L
        const val EXTERNAL_COMMAND_WAIT_MS = 800L
        const val SERVICE_REPORT_POSITION_DELTA_MS = 2_000L
        const val SERVICE_REPORT_HEARTBEAT_MS = 10_000L
        const val ENABLE_RESUME_STATE_RESTORE = true
        const val RESUME_INDEX_PERSIST_INTERVAL_MS = 4_000L
        const val AUTO_QUEUE_REFRESH_COOLDOWN_MS = 15_000L
        const val APP_STARTUP_QUEUE_REFRESH_DELAY_MS = 400L
        const val AUTO_UPDATE_CHECK_DELAY_MS = 1_500L
        const val NETWORK_RECOVERY_RETRY_INTERVAL_MS = 4_000L
        const val SYSTEM_EQ_HINT_TOAST_INTERVAL_MS = 8_000L
        const val KUGOU_QR_POLL_INTERVAL_MS = 2_000L
        const val PAGE_HOME = 0
        const val PAGE_KUGOU_RADIO = 1
        const val PAGE_KUGOU_SCENE = 2
        const val PAGE_KUGOU_DISCOVER = 3
        const val PAGE_QUEUE = 4
        const val PAGE_LIKE_STATUS = 5
        const val PAGE_SETTINGS = 6
        const val PAGE_EQ = 7
        const val PAGE_LIBRARY = 8
        const val PAGE_DEBLOAT = 9
        const val DEFAULT_HOME_QUEUE_SIZE = 20
        const val LIBRARY_PAGE_SIZE = 40
        const val LYRICS_CACHE_MAX_TRACKS = 32
        const val AUTO_PLAY_FIRST_TRACK_ON_EMBY_LOAD = true
        val FIXED_EQ_FLAT_LEVELS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        @Volatile var downloadCacheClearedAtColdStart = false
    }
}
