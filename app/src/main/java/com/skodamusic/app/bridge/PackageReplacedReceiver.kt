package com.skodamusic.app.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.skodamusic.app.MainActivity
import com.skodamusic.app.playback.PlaybackActions
import com.skodamusic.app.playback.PlaybackService

/**
 * Automatically relaunches the app and PlaybackService right after an in-place APK update
 * (whether installed via Root silent update or standard system PackageInstaller).
 * Compatible with Android API 17 (MY_PACKAGE_REPLACED introduced in API 12).
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        Log.i(TAG, "MY_PACKAGE_REPLACED received, relaunching PlaybackService and MainActivity")
        try {
            val serviceIntent = Intent(context, PlaybackService::class.java).apply {
                action = PlaybackActions.ACTION_SERVICE_INIT
            }
            context.startService(serviceIntent)

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            context.startActivity(launchIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to relaunch after package replace: ${e.message}", e)
        }
    }

    private companion object {
        const val TAG = "PackageReplacedReceiver"
    }
}
