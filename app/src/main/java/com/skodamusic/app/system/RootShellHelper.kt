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

    fun runCommands(commands: List<String>, timeoutMs: Long = 45000L, destroyOnExit: Boolean = true): CommandResult {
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
            if (destroyOnExit) {
                proc?.destroy()
            }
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

    enum class ApkInstallFailureKind {
        NONE,
        FILE_MISSING,
        NO_ROOT,
        VERSION_DOWNGRADE,
        SIGNATURE_MISMATCH,
        INSUFFICIENT_STORAGE,
        PARSE_FAILED,
        OTHER
    }

    data class ApkInstallResult(
        val success: Boolean,
        val message: String,
        val failureKind: ApkInstallFailureKind = ApkInstallFailureKind.NONE,
        val rawOutput: String = ""
    )

    private fun classifyPmInstallFailure(output: String): ApkInstallFailureKind {
        val upper = output.uppercase()
        return when {
            upper.contains("VERSION_DOWNGRADE") -> ApkInstallFailureKind.VERSION_DOWNGRADE
            upper.contains("UPDATE_INCOMPATIBLE") ||
                upper.contains("INCONSISTENT_CERTIFICATES") ||
                upper.contains("SIGNATURE") -> ApkInstallFailureKind.SIGNATURE_MISMATCH
            upper.contains("INSUFFICIENT_STORAGE") ||
                upper.contains("NO SPACE") -> ApkInstallFailureKind.INSUFFICIENT_STORAGE
            upper.contains("PARSE_FAILED") ||
                upper.contains("INVALID_APK") -> ApkInstallFailureKind.PARSE_FAILED
            else -> ApkInstallFailureKind.OTHER
        }
    }

    /**
     * Installs an APK silently via Root with full UID 1000 / PM access bypass.
     * Copies the APK to /data/local/tmp/silent_install_temp.apk, sets 777, and tries
     * `pm install -r -d` (downgrade-allowed) first, falling back to `pm install -r` if the
     * head-unit `pm` binary does not recognize `-d`.
     *
     * When [restartComponent] is provided (for self-update), spawns a detached root shell script
     * so `am start` executes even after `pm install -r` SIGKILLs the current app process.
     */
    fun installApkViaRoot(apkFile: File, restartComponent: String? = null): Pair<Boolean, String> {
        val res = installApkViaRootDetailed(apkFile, restartComponent)
        return res.success to res.message
    }

    private fun looksLikeNoRootFailure(exitCode: Int, output: String): Boolean {
        if (exitCode == -1) return true
        val lower = output.lowercase()
        return lower.contains("su: not found") ||
            lower.contains("su: permission denied") ||
            lower.contains("cannot run program \"su\"") ||
            lower.contains("permission denied") && lower.contains("su") ||
            lower.contains("error=2,") ||
            lower.contains("error=13,")
    }

    fun installApkViaRootDetailed(
        apkFile: File,
        restartComponent: String? = null,
        allowDowngrade: Boolean = true
    ): ApkInstallResult {
        if (!apkFile.exists()) {
            return ApkInstallResult(
                success = false,
                message = "安装包文件不存在: ${apkFile.absolutePath}",
                failureKind = ApkInstallFailureKind.FILE_MISSING
            )
        }
        val tmpPath = "/data/local/tmp/silent_install_temp.apk"
        // Do NOT gate on `isRootAvailable()` (`id` output/exit varies across OEM car `su` binaries).
        // Execute the real prepare step via `su` directly and inspect its actual output.
        val prepareResult = runCommands(
            listOf(
                "settings put secure install_non_market_apps 1",
                "cat \"${apkFile.absolutePath}\" > \"$tmpPath\"",
                "chmod 777 \"$tmpPath\"",
                "[ -s \"$tmpPath\" ] && echo SKODA_COPY_OK"
            ),
            45000L
        )
        val prepareOut = "${prepareResult.stdout} ${prepareResult.stderr}".trim()
        val copyVerified = prepareOut.contains("SKODA_COPY_OK")
        if (!prepareResult.isSuccess || !copyVerified) {
            val isNoRoot = looksLikeNoRootFailure(prepareResult.exitCode, prepareOut)
            return ApkInstallResult(
                success = false,
                message = if (isNoRoot) {
                    "未检测到有效 Root 权限 (退出码 ${prepareResult.exitCode}): $prepareOut"
                } else {
                    "拷贝安装包到 /data/local/tmp 失败 (退出码 ${prepareResult.exitCode}): $prepareOut"
                },
                failureKind = if (isNoRoot) ApkInstallFailureKind.NO_ROOT else ApkInstallFailureKind.OTHER,
                rawOutput = prepareOut
            )
        }

        // For self-update, run pm install + am start in a tiny pure-POSIX script (no heredoc / no trap)
        // so `am start` still runs after `pm install -r` SIGKILLs the app process.
        if (!restartComponent.isNullOrBlank()) {
            val scriptPath = "/data/local/tmp/skoda_self_update.sh"
            val dollar = "$"
            val pmInstallCmd = if (allowDowngrade) {
                "OUT=${dollar}(pm install -r -d \"$tmpPath\" 2>&1); case \"${dollar}OUT\" in *unknown*option*|*Unknown*option*|*Invalid*option*|*usage:*pm*) OUT=${dollar}(pm install -r \"$tmpPath\" 2>&1);; esac"
            } else {
                "OUT=${dollar}(pm install -r \"$tmpPath\" 2>&1)"
            }
            val scriptLines = listOf(
                "rm -f \"$scriptPath\"",
                "echo '#!/system/bin/sh' > \"$scriptPath\"",
                "echo 'sleep 1' >> \"$scriptPath\"",
                "echo '$pmInstallCmd' >> \"$scriptPath\"",
                "echo 'rm -f \"$tmpPath\"' >> \"$scriptPath\"",
                "echo 'echo \"${dollar}OUT\" > /data/local/tmp/skoda_self_update.log' >> \"$scriptPath\"",
                "echo 'case \"${dollar}OUT\" in *Success*) sleep 1; am start -n $restartComponent ;; esac' >> \"$scriptPath\"",
                "echo 'rm -f \"$scriptPath\"' >> \"$scriptPath\"",
                "chmod 755 \"$scriptPath\"",
                "sh \"$scriptPath\" </dev/null >/dev/null 2>&1 &",
                "sleep 1"
            )
            val launchRes = runCommands(scriptLines, 15000L, destroyOnExit = false)
            if (launchRes.isSuccess) {
                return ApkInstallResult(
                    success = true,
                    message = "已启动 Root 静默更新，安装完成后将自动重启"
                )
            }
            Log.w(TAG, "Detached self-update script launch failed (code=${launchRes.exitCode}), falling back to direct pm install")
            // Fall through to direct synchronous pm install (MY_PACKAGE_REPLACED will relaunch).
        }

        var pmResult = runCommand(
            if (allowDowngrade) "pm install -r -d \"$tmpPath\"" else "pm install -r \"$tmpPath\"",
            90000L
        )
        var combined = "${pmResult.stdout} ${pmResult.stderr}".trim()
        val unsupportedDowngradeFlag = allowDowngrade &&
            !combined.contains("Success", ignoreCase = true) &&
            (combined.contains("unknown option", ignoreCase = true) ||
                combined.contains("invalid option", ignoreCase = true) ||
                combined.contains("Error: unknown", ignoreCase = true) ||
                combined.contains("usage: pm", ignoreCase = true))
        if (unsupportedDowngradeFlag) {
            Log.w(TAG, "pm does not support -d on this ROM, retrying with pm install -r")
            pmResult = runCommand("pm install -r \"$tmpPath\"", 90000L)
            combined = "${pmResult.stdout} ${pmResult.stderr}".trim()
        }

        runCommand("rm -f \"$tmpPath\"", 5000L)

        if (pmResult.exitCode == 0 && combined.contains("Success", ignoreCase = true)) {
            return ApkInstallResult(
                success = true,
                message = if (allowDowngrade && !unsupportedDowngradeFlag) {
                    "安装成功（已支持保留数据覆盖/降级安装）！"
                } else {
                    "安装成功！"
                },
                rawOutput = combined
            )
        }

        val kind = classifyPmInstallFailure(combined)
        val friendlyReason = when (kind) {
            ApkInstallFailureKind.VERSION_DOWNGRADE ->
                "当前车机已安装更高版本（且本机 pm 不支持 -d 直接降级），需先卸载旧版后再安装。\n原始信息: $combined"
            ApkInstallFailureKind.SIGNATURE_MISMATCH ->
                "新旧安装包签名不一致，无法直接覆盖，需先卸载旧版后再安装。\n原始信息: $combined"
            ApkInstallFailureKind.INSUFFICIENT_STORAGE ->
                "车机存储空间不足，请清理缓存后重试。\n原始信息: $combined"
            ApkInstallFailureKind.PARSE_FAILED ->
                "安装包解析失败或文件损坏，请重新下载。\n原始信息: $combined"
            else ->
                "Root pm install 退出码 ${pmResult.exitCode}: $combined"
        }
        return ApkInstallResult(
            success = false,
            message = friendlyReason,
            failureKind = kind,
            rawOutput = combined
        )
    }

    /**
     * Uninstalls a package via Root. For packages that also exist as pre-installed `/system/app`
     * APKs, only the `/data/app` update is removed by `pm uninstall`; optionally freezes matching
     * system APK files when [systemApkPrefix] is given.
     *
     * Safety guard: NEVER freeze/disable factory Amap (`com.autonavi.amapauto` / `Auto_V*.apk`),
     * because doing so breaks GPS signal on the Skoda head unit.
     */
    fun uninstallPackageViaRoot(packageName: String, systemApkPrefix: String? = null): Pair<Boolean, String> {
        val stopAndUninstall = runCommands(
            listOf(
                "am force-stop \"$packageName\"",
                "pm uninstall \"$packageName\""
            ),
            45000L
        )
        val combined = "${stopAndUninstall.stdout} ${stopAndUninstall.stderr}".trim()
        val uninstalledOk = stopAndUninstall.exitCode == 0 && combined.contains("Success", ignoreCase = true)

        val logs = mutableListOf<String>()
        if (uninstalledOk) {
            logs.add("已通过 Root 卸载 $packageName")
        } else {
            logs.add("pm uninstall 返回: ${combined.ifBlank { "退出码 ${stopAndUninstall.exitCode}" }}")
        }

        // Never freeze factory system Amap APKs (breaks GPS signal on the head unit).
        val isProtectedAmap = packageName == "com.autonavi.amapauto" ||
            systemApkPrefix?.startsWith("Auto_V", ignoreCase = true) == true
        if (!systemApkPrefix.isNullOrBlank() && !isProtectedAmap) {
            val sysDir = File("/system/app")
            val matches = sysDir.listFiles { f ->
                f.isFile && f.name.startsWith(systemApkPrefix, ignoreCase = true) &&
                    f.name.endsWith(".apk", ignoreCase = true)
            }?.toList().orEmpty()
            if (matches.isNotEmpty()) {
                val cmds = mutableListOf("mount -o remount,rw /system")
                for (apk in matches) {
                    cmds.add("mv \"${apk.absolutePath}\" \"${apk.absolutePath}.disabled\"")
                }
                cmds.add("mount -o remount,ro /system")
                runCommands(cmds, 20000L)
                logs.add("已冻结原厂系统包: ${matches.joinToString { it.name }}")
                if (!uninstalledOk) {
                    // Retry removing data update after freezing system copy
                    val retry = runCommand("pm uninstall \"$packageName\"", 30000L)
                    val retryOut = "${retry.stdout} ${retry.stderr}".trim()
                    if (retry.exitCode == 0 && retryOut.contains("Success", ignoreCase = true)) {
                        return true to (logs + "重试卸载更新包成功").joinToString("；")
                    }
                }
            }
        }

        return uninstalledOk to logs.joinToString("；")
    }

    /**
     * Uninstalls an existing conflicting package via Root and immediately installs [apkFile].
     */
    fun uninstallAndInstallApkViaRoot(
        apkFile: File,
        packageName: String,
        systemApkPrefix: String? = null
    ): ApkInstallResult {
        if (!apkFile.exists()) {
            return ApkInstallResult(
                success = false,
                message = "安装包文件不存在: ${apkFile.absolutePath}",
                failureKind = ApkInstallFailureKind.FILE_MISSING
            )
        }
        val (unOk, unMsg) = uninstallPackageViaRoot(packageName, systemApkPrefix)
        Log.i(TAG, "uninstallAndInstall step1 uninstall=$unOk msg=$unMsg")
        val installRes = installApkViaRootDetailed(apkFile, allowDowngrade = true)
        return if (installRes.success) {
            installRes.copy(message = "已卸载旧版并成功安装新版！\n（$unMsg）")
        } else {
            installRes.copy(message = "卸载阶段：$unMsg\n安装阶段：${installRes.message}")
        }
    }

    /**
     * Fallback: Launches Android system uninstall dialog for [packageName].
     */
    fun uninstallViaSystemIntent(context: Context, packageName: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch system uninstall dialog: ${e.message}", e)
            false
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
