package com.skodamusic.app.system

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader

/**
 * Robust Root Shell Helper for Android 4.2.2 (API 17) car head units.
 *
 * Avoids the pitfalls of `arrayOf("su", "-c", "...")` which fails on many OEM Toybox/custom su binaries.
 * Uses standard stream piping (`DataOutputStream`) to feed shell commands directly into `su`,
 * handling stdout/stderr concurrently without deadlocking.
 */
object RootShellHelper {
    private const val TAG = "RootShellHelper"

    data class CommandResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    ) {
        val isSuccess: Boolean
            get() = exitCode == 0
    }

    fun isRootAvailable(): Boolean {
        val res = runCommand("id", 5000L)
        return res.isSuccess && (res.stdout.contains("uid=0") || res.stdout.contains("root"))
    }

    fun runCommand(cmd: String, timeoutMs: Long = 30000L): CommandResult {
        return runCommands(listOf(cmd), timeoutMs)
    }

    fun runCommands(commands: List<String>, timeoutMs: Long = 45000L): CommandResult {
        var proc: Process? = null
        try {
            proc = Runtime.getRuntime().exec("su")
            val os = DataOutputStream(proc.outputStream)
            for (cmd in commands) {
                os.writeBytes(cmd + "\n")
            }
            os.writeBytes("exit\n")
            os.flush()

            val stdoutBuilder = StringBuilder()
            val stderrBuilder = StringBuilder()

            val outThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stdoutBuilder.append(line).append("\n")
                        }
                    }
                }
            }

            val errThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stderrBuilder.append(line).append("\n")
                        }
                    }
                }
            }

            outThread.start()
            errThread.start()

            val exitCode = proc.waitFor()
            outThread.join(2000L)
            errThread.join(2000L)

            return CommandResult(
                exitCode = exitCode,
                stdout = stdoutBuilder.toString().trim(),
                stderr = stderrBuilder.toString().trim()
            )
        } catch (e: Exception) {
            Log.e(TAG, "Root execution failed: ${e.message}", e)
            return CommandResult(-1, "", e.message ?: "su execution exception")
        } finally {
            proc?.destroy()
        }
    }

    const val SYSTEM_APP_TARGET_PATH = "/system/app/SkodaMusic.apk"

    enum class SystemAppState {
        NOT_SYSTEM,
        SYSTEM_SYNCED,
        SYSTEM_OUTDATED_UPDATED_DATA
    }

    data class SystemAppStatus(
        val state: SystemAppState,
        val isSystemFlag: Boolean,
        val isUpdatedSystemApp: Boolean,
        val currentCodePath: String,
        val currentVersionName: String,
        val systemApkVersionName: String?,
        val systemApkExists: Boolean
    )

    fun inspectSystemAppStatus(context: Context): SystemAppStatus {
        val appInfo = context.applicationInfo
        val flags = appInfo.flags
        val isSystemFlag = (flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val isUpdatedSystemApp = (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        val currentCodePath = appInfo.sourceDir.orEmpty()
        val pm = context.packageManager
        val currentVersionName = runCatching {
            pm.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val sysFile = File(SYSTEM_APP_TARGET_PATH)
        val sysExists = sysFile.exists() && sysFile.length() > 0L
        val sysVersion = if (sysExists) {
            runCatching {
                pm.getPackageArchiveInfo(SYSTEM_APP_TARGET_PATH, 0)?.versionName
            }.getOrNull()
        } else {
            null
        }
        val state = when {
            isUpdatedSystemApp || (sysExists && currentCodePath.startsWith("/data/app/")) -> {
                if (sysVersion != null && currentVersionName.isNotEmpty() && sysVersion == currentVersionName && !isUpdatedSystemApp) {
                    SystemAppState.SYSTEM_SYNCED
                } else {
                    SystemAppState.SYSTEM_OUTDATED_UPDATED_DATA
                }
            }
            isSystemFlag || currentCodePath.startsWith("/system/app/") -> {
                SystemAppState.SYSTEM_SYNCED
            }
            sysExists -> {
                // File was just copied into /system/app before reboot
                if (sysVersion != null && currentVersionName.isNotEmpty() && sysVersion == currentVersionName) {
                    SystemAppState.SYSTEM_SYNCED
                } else {
                    SystemAppState.SYSTEM_OUTDATED_UPDATED_DATA
                }
            }
            else -> SystemAppState.NOT_SYSTEM
        }
        return SystemAppStatus(
            state = state,
            isSystemFlag = isSystemFlag,
            isUpdatedSystemApp = isUpdatedSystemApp,
            currentCodePath = currentCodePath,
            currentVersionName = currentVersionName,
            systemApkVersionName = sysVersion,
            systemApkExists = sysExists
        )
    }

    /**
     * Installs an APK silently via Root with full UID 1000 / PM access bypass.
     * Copies the APK to /data/local/tmp/silent_install_temp.apk, sets 777, and runs pm install.
     *
     * When [restartComponent] is provided (for self-update), spawns a detached root shell script
     * so `am start` executes even after `pm install -r` SIGKILLs the current app process.
     */
    fun installApkViaRoot(apkFile: File, restartComponent: String? = null): Pair<Boolean, String> {
        if (!apkFile.exists()) {
            return false to "安装包文件不存在: ${apkFile.absolutePath}"
        }
        val tmpPath = "/data/local/tmp/silent_install_temp.apk"
        if (!restartComponent.isNullOrBlank()) {
            if (!isRootAvailable()) {
                return false to "未检测到 Root 权限 (uid=0)"
            }
            val scriptPath = "/data/local/tmp/skoda_self_update.sh"
            val dollar = "$"
            val script = buildString {
                append("#!/system/bin/sh\n")
                append("settings put secure install_non_market_apps 1\n")
                append("cat \"${apkFile.absolutePath}\" > \"$tmpPath\"\n")
                append("chmod 777 \"$tmpPath\"\n")
                append("OUT=${dollar}(pm install -r \"$tmpPath\" 2>&1)\n")
                append("rm -f \"$tmpPath\"\n")
                append("echo \"${dollar}OUT\" > /data/local/tmp/skoda_self_update.log\n")
                append("sleep 1\n")
                append("case \"${dollar}OUT\" in *Success*) am start -n $restartComponent ;; esac\n")
                append("rm -f \"$scriptPath\"\n")
            }
            val writeAndRun = listOf(
                "cat <<'SKODA_EOF' > \"$scriptPath\"\n${script}SKODA_EOF",
                "chmod 755 \"$scriptPath\"",
                "(trap '' HUP; sh \"$scriptPath\" </dev/null >/dev/null 2>&1) &"
            )
            val result = runCommands(writeAndRun, 15000L)
            return if (result.isSuccess) {
                true to "已启动独立 Root 静默更新进程，安装完成后将自动重启应用"
            } else {
                false to "启动静默更新脚本失败 (退出码 ${result.exitCode}): ${result.stderr.ifBlank { result.stdout }}"
            }
        }
        val commands = listOf(
            "settings put secure install_non_market_apps 1",
            "cat \"${apkFile.absolutePath}\" > \"$tmpPath\"",
            "chmod 777 \"$tmpPath\"",
            "pm install -r \"$tmpPath\"",
            "rm -f \"$tmpPath\""
        )
        val result = runCommands(commands, 60000L)
        val combined = "${result.stdout} ${result.stderr}".trim()
        val ok = result.exitCode == 0 && combined.contains("Success", ignoreCase = true)
        return if (ok) {
            true to "安装成功！"
        } else {
            false to "Root pm install 退出码 ${result.exitCode}: $combined"
        }
    }

    /**
     * Fallback to system package installer intent.
     * Ensures unknown sources are unlocked via Root if possible before dispatching.
     */
    fun installViaSystemPackageInstaller(context: Context, apkFile: File): Boolean {
        return try {
            // Proactively unlock unknown sources if root is accessible
            runCommand("settings put secure install_non_market_apps 1", 3000L)
            runCommand("chmod 777 \"${apkFile.absolutePath}\"", 3000L)

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch package installer: ${e.message}", e)
            false
        }
    }

    /**
     * Converts current app into a privileged system app (/system/app/SkodaMusic.apk) via Root.
     * System apps cannot be killed by background low-memory killers, have guaranteed boot broadcasts,
     * and bypass stopped-state restrictions.
     */
    fun convertToSystemApp(context: Context): Pair<Boolean, String> {
        val apkPath = context.packageCodePath
        val targetPath = SYSTEM_APP_TARGET_PATH
        val commands = listOf(
            "mount -o remount,rw /system",
            "cat \"$apkPath\" > \"$targetPath\"",
            "chmod 644 \"$targetPath\"",
            "chown 0.0 \"$targetPath\"",
            "mount -o remount,ro /system"
        )
        val result = runCommands(commands, 30000L)
        val targetFile = File(targetPath)
        val success = result.isSuccess && targetFile.exists() && targetFile.length() > 0L
        return if (success) {
            true to "已成功同步并固化到 $targetPath！\n\n应用已升级为车机原生系统应用（重启车机后彻底生效），享有系统级最高自启优先级与防杀保护。\n\n提示：今后通过 OTA/安装包更新时，新版会安装在 /data/app 下但仍保留系统应用身份；若想避免恢复出厂回退旧版，可在更新后再次点击“同步新版到 /system/app”。"
        } else {
            false to "固化失败 (退出码 ${result.exitCode}): ${result.stderr.ifBlank { result.stdout }}"
        }
    }
}
