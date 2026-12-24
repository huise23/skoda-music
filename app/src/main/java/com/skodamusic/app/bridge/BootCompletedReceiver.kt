package com.skodamusic.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.skodamusic.app.MainActivity
import com.skodamusic.app.playback.PlaybackActions
import com.skodamusic.app.playback.PlaybackService
import com.skodamusic.app.playback.PlaybackStateStore

/**
 * BroadcastReceiver for system BOOT_COMPLETED and AutoChips / Yecon platform wakeups.
 * Starts PlaybackService, CarBridge, and launches MainActivity in background dock mode.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootCompletedReceiver"
        const val PREFS_BOOT = "boot_prefs"
        const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
        const val KEY_BOOT_AUTO_PLAY = "boot_auto_play"
        const val KEY_BOOT_START_MODE = "boot_start_mode"
        const val BOOT_MODE_DOCK = "dock"
        const val BOOT_MODE_FOREGROUND = "foreground"
        private const val BOOT_TRIGGER_DEBOUNCE_MS = 15_000L

        @Volatile
        private var lastBootTriggerElapsedMs: Long = -BOOT_TRIGGER_DEBOUNCE_MS

        val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            "autochips.intent.action.QB_POWERON",
            "autochips.intent.action.QB_PREPOWERON",
            "autochips.intent.action.RESUME_APPS",
            "autochips.intent.action.QB_SERVICE",
            "com.autochips.quickboot.poweron",
            "com.autochips.action.RESUME_APPS",
            "com.autochips.intent.action.QB_POWERON",
            "com.yecon.action.ACC_ON",
            "com.yecon.action.RESUME_APPS",
            "com.yecon.action.YECON_BOOT_COMPLETED",
            PlaybackActions.ACTION_YECON_MCU_STARTUP_DONE,
            PlaybackActions.ACTION_YECON_SYSTEM_READY,
            "com.yunos.action.accstat",
            Intent.ACTION_USER_PRESENT
        )
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "Received broadcast action: $action")

        if (action == "com.yunos.action.accstat" && intent.getIntExtra("state", -1) == 0) {
            Log.i(TAG, "accstat is 0 (ACC OFF / sleep), ignoring")
            return
        }

        if (!BOOT_ACTIONS.contains(action)) {
            return
        }

        val prefs = context.getSharedPreferences(PREFS_BOOT, Context.MODE_PRIVATE)
        val autoStart = prefs.getBoolean(KEY_AUTO_START_ON_BOOT, true)
        if (!autoStart) {
            Log.i(TAG, "Auto-start on boot is disabled by user setting")
            return
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastBootTriggerElapsedMs < BOOT_TRIGGER_DEBOUNCE_MS) {
            Log.i(TAG, "Ignoring duplicate boot wakeup action=$action within ${BOOT_TRIGGER_DEBOUNCE_MS}ms")
            return
        }
        lastBootTriggerElapsedMs = nowElapsed

        try {
            // Reset dismissed-by-user flag so overlay dock is available on fresh car startup
            val stateStore = PlaybackStateStore(context)
            stateStore.setOverlayDismissedByUser(false)

            val bootMode = prefs.getString(KEY_BOOT_START_MODE, BOOT_MODE_DOCK)
            val startInBackground = bootMode == BOOT_MODE_DOCK

            // 1. Start PlaybackService first (in background dock mode when configured so overlay
            // shows even if the system launcher or navi reclaims foreground during cold boot).
            val serviceIntent = Intent(context, PlaybackService::class.java).apply {
                this.action = PlaybackActions.ACTION_SERVICE_INIT
                putExtra(PlaybackActions.EXTRA_START_IN_BACKGROUND, startInBackground)
            }
            context.startService(serviceIntent)
            Log.i(TAG, "Successfully started PlaybackService on boot (bg=$startInBackground)")

            // 2. Start CarBridgeServer & Wi-Fi auto-reconnect check
            CarBridgeManager.start(context)
            com.skodamusic.app.net.CarWifiAutoReconnectManager.onWakeup(context)

            // 3. Launch MainActivity with EXTRA_BOOT_START
            val activityIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(MainActivity.EXTRA_BOOT_START, true)
            }
            context.startActivity(activityIntent)
            Log.i(TAG, "Successfully triggered MainActivity boot startup")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute boot startup: ${e.message}", e)
        }
    }
}
