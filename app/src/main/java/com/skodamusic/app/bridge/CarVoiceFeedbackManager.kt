package com.skodamusic.app.bridge

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.Toast
import com.skodamusic.app.R
import com.skodamusic.app.playback.PlaybackActions
import com.skodamusic.app.playback.PlaybackControlBus
import com.skodamusic.app.playback.PlaybackStateStore
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Handles instant auditory and visual feedback for steering wheel voice button presses,
 * manages outgoing wake requests to phone (Yiyu), logs trigger history, and executes
 * fallback actions when the phone assistant is offline.
 *
 * Fully compatible with Android API 17 (Jelly Bean 4.2.2).
 */
object CarVoiceFeedbackManager {
    private const val TAG = "CarVoiceFeedback"
    private const val PREFS_NAME = "car_voice_prefs"
    const val KEY_BEEP_ENABLED = "voice_beep_enabled"
    const val KEY_TOAST_ENABLED = "voice_toast_enabled"
    const val KEY_FALLBACK_ACTION = "voice_fallback_action"
    const val KEY_HISTORY_JSON = "voice_history_json"

    const val FALLBACK_PLAY_PAUSE = "PLAY_PAUSE"
    const val FALLBACK_NEXT = "NEXT"
    const val FALLBACK_GAODE = "GAODE"
    const val FALLBACK_NONE = "NONE"

    data class VoiceEvent(
        val id: Long = System.currentTimeMillis(),
        val time: String,
        val source: String,
        var detail: String,
        var isSuccess: Boolean? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val history = CopyOnWriteArrayList<VoiceEvent>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val micRecorder = CarMicRecorder()
    private var currentToast: Toast? = null
    private var toneGenerator: ToneGenerator? = null
    @Volatile
    private var lastTriggerElapsedMs: Long = 0L
    @Volatile
    private var voiceSessionStartElapsedMs: Long = 0L
    @Volatile
    private var pausedMusicForVoice: Boolean = false
    @Volatile
    private var commandReceivedDuringVoice: Boolean = false
    private const val VOICE_DEBOUNCE_MS = 650L
    private const val RECORD_STOP_MIN_MS = 1200L
    private const val BEEP_TO_RECORD_DELAY_MS = 180L
    private const val RESUME_CHECK_DELAY_MS = 2500L

    init {
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to initialize ToneGenerator: ${e.message}")
        }
    }

    fun isBeepEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BEEP_ENABLED, true)
    }

    fun setBeepEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BEEP_ENABLED, enabled)
            .apply()
    }

    fun isToastEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TOAST_ENABLED, true)
    }

    fun setToastEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TOAST_ENABLED, enabled)
            .apply()
    }

    fun getFallbackAction(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_FALLBACK_ACTION, FALLBACK_PLAY_PAUSE) ?: FALLBACK_PLAY_PAUSE
    }

    fun setFallbackAction(context: Context, action: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FALLBACK_ACTION, action)
            .apply()
    }

    fun addListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun getHistory(): List<VoiceEvent> = history.toList()

    private fun notifyListeners() {
        mainHandler.post {
            for (listener in listeners) {
                try {
                    listener()
                } catch (e: Exception) {
                    Log.w(TAG, "Listener invocation error: ${e.message}")
                }
            }
        }
    }

    /**
     * Plays immediate hardware auditory feedback tone.
     */
    fun playTone(context: Context, toneType: Int, durationMs: Int = 150) {
        if (!isBeepEnabled(context)) return
        try {
            if (toneGenerator == null) {
                toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            }
            toneGenerator?.startTone(toneType, durationMs)
        } catch (e: Exception) {
            Log.w(TAG, "Tone playback failed: ${e.message}")
        }
    }

    /**
     * Displays a prominent high-visibility HUD banner toast.
     */
    fun showVoiceToast(
        context: Context,
        title: String,
        message: String,
        icon: String = "🎙️"
    ) {
        if (!isToastEnabled(context)) return

        mainHandler.post {
            try {
                currentToast?.cancel()

                val inflater = LayoutInflater.from(context.applicationContext)
                val layout = inflater.inflate(R.layout.toast_voice_feedback, null)
                val tvIcon = layout.findViewById<TextView>(R.id.toast_voice_icon)
                val tvTitle = layout.findViewById<TextView>(R.id.toast_voice_title)
                val tvMsg = layout.findViewById<TextView>(R.id.toast_voice_message)

                tvIcon?.text = icon
                tvTitle?.text = title
                tvMsg?.text = message

                val toast = Toast(context.applicationContext).apply {
                    setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 70)
                    duration = Toast.LENGTH_LONG
                    view = layout
                }
                currentToast = toast
                toast.show()
            } catch (e: Exception) {
                Log.w(TAG, "showVoiceToast error: ${e.message}")
            }
        }
    }

    /**
     * Marks that a voice command (PLAY/PAUSE/NEXT/PREV/SEARCH_PLAY) arrived from phone agent,
     * so we do not blindly restore pre-voice playback state.
     */
    fun markVoiceCommandReceived() {
        commandReceivedDuringVoice = true
        pausedMusicForVoice = false
    }

    private fun pauseMusicForVoiceIfNeeded(context: Context): Boolean {
        val stateStore = PlaybackStateStore(context)
        val wasPlaying = stateStore.readSnapshot().isPlaying
        if (!wasPlaying) {
            return false
        }
        val res = PlaybackControlBus.dispatchWithResult(
            action = PlaybackActions.ACTION_CMD_PAUSE,
            source = PlaybackActions.CMD_SOURCE_VOICE,
            allowToast = false
        )
        Log.i(TAG, "Paused music for voice input: handled=${res.handled} detail=${res.detail}")
        return true
    }

    private fun resumeMusicAfterVoiceIfNeeded(context: Context, delayMs: Long = 0L) {
        if (!pausedMusicForVoice) return
        val resumeTask = Runnable {
            if (!pausedMusicForVoice || commandReceivedDuringVoice) {
                return@Runnable
            }
            val stateStore = PlaybackStateStore(context)
            pausedMusicForVoice = false
            if (stateStore.isUserPaused()) {
                return@Runnable
            }
            val res = PlaybackControlBus.dispatchWithResult(
                action = PlaybackActions.ACTION_CMD_PLAY,
                source = PlaybackActions.CMD_SOURCE_VOICE,
                allowToast = false
            )
            Log.i(TAG, "Resumed music after voice input: handled=${res.handled} detail=${res.detail}")
        }
        if (delayMs > 0L) {
            mainHandler.postDelayed(resumeTask, delayMs)
        } else {
            mainHandler.post(resumeTask)
        }
    }

    /**
     * Main entry point when a voice button / hardware intent is intercepted.
     */
    fun onVoiceTriggered(context: Context, sourceAction: String) {
        val appContext = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()

        // If already recording from car mic and pressed again after 1.2s, stop & submit immediately.
        if (micRecorder.isRecording()) {
            if (nowElapsed - voiceSessionStartElapsedMs >= RECORD_STOP_MIN_MS) {
                Log.i(TAG, "Second voice press while recording -> stopping car mic capture")
                micRecorder.stop()
            } else {
                Log.d(TAG, "Ignored bounce during early voice recording")
            }
            return
        }

        if (sourceAction != "UI_MANUAL_TEST" && nowElapsed - lastTriggerElapsedMs < VOICE_DEBOUNCE_MS) {
            Log.d(TAG, "Debounced duplicate voice trigger: source=$sourceAction")
            return
        }
        lastTriggerElapsedMs = nowElapsed
        voiceSessionStartElapsedMs = nowElapsed
        commandReceivedDuringVoice = false

        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        Log.i(TAG, "onVoiceTriggered: source=$sourceAction at $timeStr")

        // 1. Immediately pause music so car mic captures voice cleanly instead of speaker output
        pausedMusicForVoice = pauseMusicForVoiceIfNeeded(appContext)

        // 2. Instant auditory feedback tone
        playTone(appContext, ToneGenerator.TONE_PROP_BEEP, 120)

        // 3. Ensure CarBridge server & keep-alive heartbeat are running
        CarBridgeManager.start(appContext)
        CarBridgeHeartbeatManager.start(appContext)
        CarBridgeHeartbeatManager.pingNow(appContext)

        val phoneIp = CarBridgeManager.getPhoneIp(appContext)
        val pauseHint = if (pausedMusicForVoice) "（已暂停音乐）" else ""
        val event = VoiceEvent(
            time = timeStr,
            source = sourceAction,
            detail = "车机麦克风收音中$pauseHint -> $phoneIp",
            isSuccess = null
        )
        addHistoryEvent(appContext, event)

        CarVoiceTopHud.showListening(appContext, "车机正在收音$pauseHint，请直接说话…")
        showVoiceToast(
            context = appContext,
            title = "车机语音已唤醒",
            message = "请直接对车机说话$pauseHint，说完自动识别",
            icon = "🎙️"
        )
        sendRuntimeBroadcast(appContext, "[VoiceKey] 收到按键: $sourceAction，已启动车机收音$pauseHint")

        // Delay starting AudioRecord slightly so the confirmation beep is not captured.
        mainHandler.postDelayed({
            startCarMicCapture(appContext, event, phoneIp, pauseHint)
        }, BEEP_TO_RECORD_DELAY_MS)
    }

    private fun startCarMicCapture(
        context: Context,
        event: VoiceEvent,
        phoneIp: String,
        pauseHint: String
    ) {
        micRecorder.start(object : CarMicRecorder.Listener {
            override fun onStarted() {
                CarVoiceTopHud.showListening(context, "车机正在收音$pauseHint，说完自动发送（再按可提前结束）")
            }

            override fun onLevelChanged(rmsNormalized: Float, elapsedMs: Long) {
                val sec = elapsedMs / 1000L
                val bars = when {
                    rmsNormalized > 0.55f -> "▅▆▇"
                    rmsNormalized > 0.25f -> "▃▄▅"
                    rmsNormalized > 0.08f -> "▂▃"
                    else -> "▁"
                }
                CarVoiceTopHud.showListening(context, "车机收音中 $bars ${sec}s$pauseHint（再按结束）")
            }

            override fun onCompleted(wavBytes: ByteArray, durationMs: Long, hadSpeech: Boolean) {
                if (!hadSpeech || wavBytes.size <= 4400) {
                    event.detail = "未检测到语音 (${durationMs}ms)"
                    event.isSuccess = false
                    saveHistory(context)
                    notifyListeners()
                    playTone(context, ToneGenerator.TONE_PROP_NACK, 160)
                    CarVoiceTopHud.showError(context, "未听到声音，已恢复播放", autoDismissMs = 3000L)
                    resumeMusicAfterVoiceIfNeeded(context)
                    return
                }

                CarVoiceTopHud.showListening(context, "正在将车机录音发送至手机识别 (${wavBytes.size / 1024}KB)…")
                CarBridgeManager.uploadVoiceAudio(context, wavBytes) { success, statusCode, targetIp, userText, replyText, errorMsg ->
                    mainHandler.post {
                        if (success) {
                            playTone(context, ToneGenerator.TONE_PROP_ACK, 180)
                            val summary = buildString {
                                if (!userText.isNullOrBlank()) append("“$userText”")
                                if (!replyText.isNullOrBlank()) {
                                    if (isNotEmpty()) append(" -> ")
                                    append(replyText)
                                }
                                if (isEmpty()) append("手机已接收车机音频 (HTTP $statusCode)")
                            }
                            event.detail = summary
                            event.isSuccess = true
                            saveHistory(context)
                            notifyListeners()
                            if (!userText.isNullOrBlank()) {
                                CarVoiceTopHud.showVoiceContent(context, userText, replyText, autoDismissMs = 6500L)
                            } else {
                                CarVoiceTopHud.showSuccess(context, summary, autoDismissMs = 5000L)
                            }
                            sendRuntimeBroadcast(context, "[VoiceKey] 车机音频识别成功: $summary")
                            // Wait briefly for phone to dispatch PLAY/PAUSE/SEARCH_PLAY before resuming
                            resumeMusicAfterVoiceIfNeeded(context, delayMs = RESUME_CHECK_DELAY_MS)
                        } else if (statusCode == 404 || statusCode == 405) {
                            // Phone Yiyu does not yet expose /api/agent/audio; notify honestly and wake as fallback.
                            event.detail = "车机已录音(${wavBytes.size / 1024}KB)，但手机易语未开放 /api/agent/audio (HTTP $statusCode)"
                            event.isSuccess = false
                            saveHistory(context)
                            notifyListeners()
                            playTone(context, ToneGenerator.TONE_PROP_NACK, 200)
                            CarVoiceTopHud.showError(
                                context,
                                "车机已收音，但手机易语需升级支持 /api/agent/audio",
                                autoDismissMs = 6500L
                            )
                            sendRuntimeBroadcast(
                                context,
                                "[VoiceKey] 手机易语($targetIp)未实现 POST /api/agent/audio (HTTP $statusCode)，已尝试回退 wake"
                            )
                            CarBridgeManager.notifyVoiceTriggered(context) { _, _, _, _ -> }
                            resumeMusicAfterVoiceIfNeeded(context, delayMs = RESUME_CHECK_DELAY_MS)
                        } else {
                            playTone(context, ToneGenerator.TONE_PROP_NACK, 220)
                            val failReason = errorMsg ?: "HTTP $statusCode 无响应"
                            event.detail = "发送录音失败 ($failReason)"
                            event.isSuccess = false
                            val fallback = getFallbackAction(context)
                            val fallbackExecuted = if (fallback == FALLBACK_PLAY_PAUSE && pausedMusicForVoice) {
                                "" // Don't double-toggle pause if we already paused for voice
                            } else {
                                executeFallbackAction(context, fallback, targetIp)
                            }
                            if (fallbackExecuted.isNotEmpty()) {
                                event.detail += " -> $fallbackExecuted"
                            }
                            saveHistory(context)
                            notifyListeners()
                            val fallbackHint = if (fallbackExecuted.isNotEmpty()) "，已自动：$fallbackExecuted" else ""
                            CarVoiceTopHud.showError(
                                context,
                                "手机未连接 ($phoneIp)$fallbackHint",
                                autoDismissMs = 4500L
                            )
                            sendRuntimeBroadcast(context, "[VoiceKey] 手机未响应 ($failReason), 兜底: $fallback")
                            if (fallbackExecuted.isEmpty()) {
                                resumeMusicAfterVoiceIfNeeded(context)
                            }
                        }
                    }
                }
            }

            override fun onError(message: String) {
                mainHandler.post {
                    playTone(context, ToneGenerator.TONE_PROP_NACK, 220)
                    event.detail = message
                    event.isSuccess = false
                    saveHistory(context)
                    notifyListeners()
                    CarVoiceTopHud.showError(context, message, autoDismissMs = 5000L)
                    sendRuntimeBroadcast(context, "[VoiceKey] $message")
                    resumeMusicAfterVoiceIfNeeded(context)
                }
            }
        })
    }

    private fun executeFallbackAction(context: Context, fallbackType: String, phoneIp: String): String {
        return when (fallbackType) {
            FALLBACK_PLAY_PAUSE -> {
                PlaybackControlBus.dispatchWithResult(
                    PlaybackActions.ACTION_CMD_PLAY_PAUSE,
                    source = "voice_fallback"
                )
                showVoiceToast(
                    context = context,
                    title = "⚠️ 手机未连接 (${phoneIp})",
                    message = "已自动执行兜底动作：切换音乐播放/暂停",
                    icon = "⏯️"
                )
                "已切换音乐播放/暂停"
            }
            FALLBACK_NEXT -> {
                PlaybackControlBus.dispatchWithResult(
                    PlaybackActions.ACTION_CMD_NEXT,
                    source = "voice_fallback"
                )
                showVoiceToast(
                    context = context,
                    title = "⚠️ 手机未连接 (${phoneIp})",
                    message = "已自动执行兜底动作：播放下一曲",
                    icon = "⏭️"
                )
                "已切换下一曲"
            }
            FALLBACK_GAODE -> {
                AmapAutoBridge.startNavi(context, "")
                showVoiceToast(
                    context = context,
                    title = "⚠️ 手机未连接 (${phoneIp})",
                    message = "已自动调起高德地图",
                    icon = "🗺️"
                )
                "已调起高德地图"
            }
            else -> {
                showVoiceToast(
                    context = context,
                    title = "⚠️ 手机语音助手未响应",
                    message = "车机未连通 $phoneIp:8999，请确认手机已开启热点与易语",
                    icon = "⚠️"
                )
                "无兜底动作"
            }
        }
    }

    private fun addHistoryEvent(context: Context, event: VoiceEvent) {
        history.add(0, event)
        while (history.size > 20) {
            history.removeAt(history.size - 1)
        }
        saveHistory(context)
        notifyListeners()
    }

    private fun saveHistory(context: Context) {
        try {
            val arr = JSONArray()
            for (item in history.take(15)) {
                val obj = JSONObject().apply {
                    put("time", item.time)
                    put("source", item.source)
                    put("detail", item.detail)
                    put("isSuccess", item.isSuccess ?: false)
                }
                arr.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HISTORY_JSON, arr.toString())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "saveHistory error: ${e.message}")
        }
    }

    fun loadHistory(context: Context) {
        if (history.isNotEmpty()) return
        try {
            val jsonStr = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_HISTORY_JSON, null) ?: return
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                history.add(
                    VoiceEvent(
                        time = obj.optString("time", "--:--"),
                        source = obj.optString("source", "未知"),
                        detail = obj.optString("detail", ""),
                        isSuccess = if (obj.has("isSuccess")) obj.optBoolean("isSuccess") else null
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "loadHistory error: ${e.message}")
        }
    }

    fun clearHistory(context: Context) {
        history.clear()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HISTORY_JSON)
            .apply()
        notifyListeners()
    }

    private fun sendRuntimeBroadcast(context: Context, logMsg: String) {
        try {
            val intent = Intent("com.skodamusic.app.action.RUNTIME_LOG").apply {
                putExtra("log_message", logMsg)
                setPackage(context.packageName)
            }
            context.sendBroadcast(intent)
        } catch (_: Exception) {}
    }
}
