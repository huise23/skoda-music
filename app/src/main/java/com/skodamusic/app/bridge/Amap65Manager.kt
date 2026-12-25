package com.skodamusic.app.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import com.skodamusic.app.system.RootShellHelper
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Manager for downloading, checking and installing AutoNavi Car Edition (Amap Auto).
 *
 * All built-in download URLs have been verified HTTP 200 against AutoNavi's official CDN and
 * inspected directly via AndroidManifest.xml for minSdkVersion <= 15 and armeabi-v7a ABI
 * compatibility with Android 4.2.2 (API 17) car head units.
 */
object Amap65Manager {
    private const val TAG = "AmapAutoManager"

    const val PACKAGE_NAME = "com.autonavi.amapauto"
    const val TARGET_VERSION_NAME = "7.1.1.600337"
    const val OFFICIAL_DOWNLOAD_URL = "https://mapdownload.autonavi.com/apps/auto/manual/V710/Auto_V7.1.1.600337_release_signed.apk"
    const val EXPECTED_SIZE_BYTES = 92361163L
    const val TARGET_APK_FILENAME = "Auto_V7.1.1.600337_release_signed.apk"

    data class AmapRelease(
        val id: String,
        val displayTitle: String,
        val versionName: String,
        val url: String,
        val sizeBytes: Long,
        val fileName: String,
        val minSdk: Int,
        val isBeta: Boolean,
        val isRecommended: Boolean,
        val description: String
    ) {
        val sizeMbText: String
            get() = String.format(java.util.Locale.US, "%.1f MB", sizeBytes / (1024f * 1024f))
    }

    val AVAILABLE_RELEASES: List<AmapRelease> = listOf(
        AmapRelease(
            id = "v650",
            displayTitle = "6.5.0 正式版 (极简省内存)",
            versionName = "6.5.0.601571",
            url = "https://mapdownload.autonavi.com/apps/auto/manual/V650/Auto_V6.5.0.601571_release.apk",
            sizeBytes = 85614616L,
            fileName = "Auto_V6.5.0.601571_release.apk",
            minSdk = 14,
            isBeta = false,
            isRecommended = false,
            description = "最低门槛(Android 4.0+)，极简保底"
        ),
        AmapRelease(
            id = "v660",
            displayTitle = "6.6.0 正式版 (经典稳定)",
            versionName = "6.6.0.602552",
            url = "https://mapdownload.autonavi.com/apps/auto/manual/V660/Auto_V6.6.0.602552_release_signed.apk",
            sizeBytes = 85429137L,
            fileName = "Auto_V6.6.0.602552_release_signed.apk",
            minSdk = 14,
            isBeta = false,
            isRecommended = false,
            description = "1GB 内存省心版，红绿灯倒计时与车道引导稳定"
        ),
        AmapRelease(
            id = "v710",
            displayTitle = "7.1.0 正式版 (已实测可用)",
            versionName = "7.1.0.600067",
            url = "https://mapdownload.autonavi.com/apps/auto/manual/V710/Auto_V7.1.0.600067_release_signed.apk",
            sizeBytes = 91614402L,
            fileName = "Auto_V7.1.0.600067_release_signed.apk",
            minSdk = 14,
            isBeta = false,
            isRecommended = false,
            description = "本机已实测可用，绿波路段与新UI配色"
        ),
        AmapRelease(
            id = "v711",
            displayTitle = "7.1.1 正式版 ★首推 (最高 minSdk 14 稳定版)",
            versionName = "7.1.1.600337",
            url = "https://mapdownload.autonavi.com/apps/auto/manual/V710/Auto_V7.1.1.600337_release_signed.apk",
            sizeBytes = 92361163L,
            fileName = "Auto_V7.1.1.600337_release_signed.apk",
            minSdk = 14,
            isBeta = false,
            isRecommended = true,
            description = "比 7.1.0 更成熟稳定，仅多约 0.7MB，推荐首选"
        ),
        AmapRelease(
            id = "v750",
            displayTitle = "7.5.0 正式版 (尝鲜试装)",
            versionName = "7.5.0.600064",
            url = "https://mapdownload.autonavi.com/apps/auto/manual/V750/Auto_V7.5.0.600064_release_signed.apk",
            sizeBytes = 108386451L,
            fileName = "Auto_V7.5.0.600064_release_signed.apk",
            minSdk = 15,
            isBeta = false,
            isRecommended = false,
            description = "替代无法启动的 beta；minSdk 15 体积增大，需实测是否可启动"
        )
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun isInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(PACKAGE_NAME, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun getInstalledVersion(context: Context): String? {
        return try {
            val pi = context.packageManager.getPackageInfo(PACKAGE_NAME, 0)
            pi.versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    fun launchAmap(context: Context): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE_NAME)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch Amap: ${e.message}")
            false
        }
    }

    /**
     * Scans internal and USB external storage paths for existing Gaode 6.6 or 6.5 APK.
     */
    fun findLocalApk(context: Context): File? {
        val candidateDirs = listOfNotNull(
            context.externalCacheDir,
            context.cacheDir,
            File("/sdcard"),
            File("/sdcard/Download"),
            File("/storage/udisk"),
            File("/storage/udisk0"),
            File("/storage/udisk1"),
            File("/storage/sdcard1"),
            File("/storage/usbdisk"),
            File("/mnt/udisk"),
            File("/mnt/sdcard")
        )

        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            for (release in AVAILABLE_RELEASES.reversed()) {
                val direct = File(dir, release.fileName)
                if (direct.exists() && direct.length() > 50_000_000L) {
                    return direct
                }
            }
            // Search other matching apk files
            val matches = dir.listFiles { f ->
                f.isFile && f.name.endsWith(".apk", ignoreCase = true) &&
                        (f.name.contains("Auto_V6.", ignoreCase = true) ||
                                f.name.contains("Auto_V7.", ignoreCase = true) ||
                                f.name.contains("Auto_7.", ignoreCase = true) ||
                                f.name.contains("Auto_8.", ignoreCase = true) ||
                                (f.name.contains("amap", ignoreCase = true) && f.length() > 70_000_000L))
            }
            if (!matches.isNullOrEmpty()) {
                return matches.first()
            }
        }
        return null
    }

    /**
     * Executes root silent install via RootShellHelper (supports `-r -d` downgrade + precise errors).
     */
    fun installSilentViaRoot(apkFile: File): Pair<Boolean, String> {
        val res = installSilentViaRootDetailed(apkFile)
        return res.success to res.message
    }

    fun installSilentViaRootDetailed(apkFile: File): RootShellHelper.ApkInstallResult {
        return RootShellHelper.installApkViaRootDetailed(apkFile, allowDowngrade = true)
    }

    fun uninstallAndReinstallViaRoot(apkFile: File): RootShellHelper.ApkInstallResult {
        // Never freeze/disable factory /system/app Amap APK — doing so breaks GPS signal on the head unit.
        return RootShellHelper.uninstallAndInstallApkViaRoot(
            apkFile = apkFile,
            packageName = PACKAGE_NAME,
            systemApkPrefix = null
        )
    }

    fun uninstallViaRoot(): Pair<Boolean, String> {
        // Only uninstall /data/app update package; keep /system/app factory Amap intact for GPS.
        return RootShellHelper.uninstallPackageViaRoot(
            packageName = PACKAGE_NAME,
            systemApkPrefix = null
        )
    }

    fun uninstallViaSystemIntent(context: Context): Boolean {
        return RootShellHelper.uninstallViaSystemIntent(context, PACKAGE_NAME)
    }

    /**
     * Fallback: Launches Android system PackageInstaller.
     */
    fun installViaSystemPackageInstaller(context: Context, apkFile: File): Boolean {
        return RootShellHelper.installViaSystemPackageInstaller(context, apkFile)
    }

    /**
     * Downloads the selected Gaode Auto release directly from AutoNavi official CDN and installs via Root.
     */
    fun downloadAndInstall(
        context: Context,
        release: AmapRelease = AVAILABLE_RELEASES[3],
        onProgress: (percent: Int, bytesRead: Long, totalBytes: Long) -> Unit,
        onComplete: (result: RootShellHelper.ApkInstallResult, apkFile: File?) -> Unit
    ) {
        val targetDir = context.externalCacheDir ?: context.cacheDir
        val targetFile = File(targetDir, release.fileName)
        val tmpFile = File(targetDir, "${release.fileName}.tmp")

        executor.execute {
            // 1. Check if targetFile is already valid
            if (targetFile.exists() && targetFile.length() == release.sizeBytes) {
                mainHandler.post {
                    onProgress(100, release.sizeBytes, release.sizeBytes)
                }
                val res = installSilentViaRootDetailed(targetFile)
                mainHandler.post { onComplete(res, targetFile) }
                return@execute
            }

            // 2. Download from official link
            try {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }

                val request = Request.Builder()
                    .url(release.url)
                    .header("User-Agent", "SkodaMusic-HeadUnit/1.0 (Android 4.2.2)")
                    .build()

                val response = okHttpClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    mainHandler.post {
                        onComplete(
                            RootShellHelper.ApkInstallResult(
                                success = false,
                                message = "官方服务器连接失败 (${release.versionName}): HTTP ${response.code()}",
                                failureKind = RootShellHelper.ApkInstallFailureKind.OTHER
                            ),
                            null
                        )
                    }
                    return@execute
                }

                val body = response.body() ?: throw IllegalStateException("Empty response body")
                val contentLength = if (body.contentLength() > 0) body.contentLength() else release.sizeBytes

                val input: InputStream = body.byteStream()
                val output = FileOutputStream(tmpFile)
                val buffer = ByteArray(16384)
                var bytesReadTotal = 0L
                var lastReportPercent = -1

                input.use { inStream ->
                    output.use { outStream ->
                        var read: Int
                        while (inStream.read(buffer).also { read = it } != -1) {
                            outStream.write(buffer, 0, read)
                            bytesReadTotal += read
                            val percent = ((bytesReadTotal * 100) / contentLength).toInt().coerceIn(0, 100)
                            if (percent != lastReportPercent) {
                                lastReportPercent = percent
                                mainHandler.post {
                                    onProgress(percent, bytesReadTotal, contentLength)
                                }
                            }
                        }
                        outStream.flush()
                    }
                }

                // Rename temp file to target file
                if (tmpFile.renameTo(targetFile)) {
                    Log.i(TAG, "Download finished successfully: ${targetFile.length()} bytes")
                    mainHandler.post {
                        onProgress(100, targetFile.length(), targetFile.length())
                    }
                    val res = installSilentViaRootDetailed(targetFile)
                    mainHandler.post { onComplete(res, targetFile) }
                } else {
                    mainHandler.post {
                        onComplete(
                            RootShellHelper.ApkInstallResult(
                                success = false,
                                message = "临时安装包重命名失败",
                                failureKind = RootShellHelper.ApkInstallFailureKind.OTHER
                            ),
                            null
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Download error: ${e.message}", e)
                mainHandler.post {
                    onComplete(
                        RootShellHelper.ApkInstallResult(
                            success = false,
                            message = "下载失败: ${e.javaClass.simpleName}: ${e.message}",
                            failureKind = RootShellHelper.ApkInstallFailureKind.OTHER
                        ),
                        null
                    )
                }
            }
        }
    }
}
