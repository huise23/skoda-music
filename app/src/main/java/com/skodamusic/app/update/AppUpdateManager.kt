package com.skodamusic.app.update

import android.content.Context
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class AppUpdateManager(
    context: Context,
    private val owner: String,
    private val repo: String,
    private val log: (String) -> Unit = {}
) {
    data class LocalVersion(
        val versionCode: Long,
        val versionName: String
    )

    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val sha256Digest: String = ""
    )

    data class ReleaseInfo(
        val tagName: String,
        val releaseName: String,
        val htmlUrl: String,
        val publishedAt: String,
        val versionCode: Long,
        val versionName: String,
        val asset: ReleaseAsset,
        val patchAsset: ReleaseAsset? = null
    )

    data class CachedState(
        val lastCheckAtMs: Long,
        val lastStatus: String,
        val lastErrorCode: String,
        val remoteTag: String,
        val remoteVersionCode: Long,
        val remoteVersionName: String
    )

    enum class UpdateCheckStatus {
        SKIPPED_THROTTLED,
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        NO_RELEASE,
        NO_APK_ASSET,
        NETWORK_ERROR,
        PARSE_ERROR
    }

    data class UpdateCheckResult(
        val status: UpdateCheckStatus,
        val trigger: String,
        val localVersion: LocalVersion,
        val remoteVersionCode: Long = -1L,
        val remoteVersionName: String = "",
        val remoteTag: String = "",
        val releaseInfo: ReleaseInfo? = null,
        val httpStatus: Int = -1,
        val errorCode: String = "",
        val message: String = "",
        val failedStage: String = "",
        val failedUrl: String = "",
        val attemptedUrls: List<String> = emptyList(),
        val checkedAtMs: Long = System.currentTimeMillis(),
        val cooldownMs: Long = 0L
    )

    enum class UpdateInstallStatus {
        INSTALL_LAUNCHED,
        DOWNLOAD_FAILED,
        INSTALL_FAILED
    }

    data class UpdateInstallResult(
        val status: UpdateInstallStatus,
        val trigger: String,
        val releaseTag: String,
        val remoteVersionCode: Long,
        val remoteVersionName: String,
        val attemptedUrls: List<String> = emptyList(),
        val usedUrl: String = "",
        val apkPath: String = "",
        val apkBytes: Long = -1L,
        val expectedBytes: Long = -1L,
        val failedStage: String = "",
        val pathKind: String = "",
        val uriKind: String = "",
        val mimeType: String = "",
        val installerResolved: Boolean = false,
        val silentInstalled: Boolean = false,
        val apkReadable: Boolean = false,
        val parentReadable: Boolean = false,
        val parentExecutable: Boolean = false,
        val preparseResult: String = "",
        val preparsePackage: String = "",
        val preparseVersionCode: Long = -1L,
        val errorCode: String = "",
        val message: String = ""
    )

    data class DownloadProgress(
        val attemptedUrl: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val percent: Int
    )

    private data class ReleaseFetchResult(
        val releaseInfo: ReleaseInfo? = null,
        val httpStatus: Int = -1,
        val errorCode: String = "",
        val message: String = "",
        val hasStableReleaseWithoutApk: Boolean = false,
        val failedStage: String = "",
        val failedUrl: String = "",
        val attemptedUrls: List<String> = emptyList()
    )

    private data class DownloadResult(
        val success: Boolean,
        val file: File? = null,
        val attemptedUrls: List<String> = emptyList(),
        val usedUrl: String = "",
        val errorCode: String = "",
        val message: String = ""
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()
    private val apkVerifier = AppUpdateApkVerifier(appContext)
    private val installer = AppUpdateInstaller(appContext, log)
    private val patcher = AppUpdatePatcher(appContext, log)
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CLIENT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(CLIENT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(CLIENT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    fun readCachedState(): CachedState {
        return CachedState(
            lastCheckAtMs = prefs.getLong(KEY_LAST_CHECK_AT_MS, 0L),
            lastStatus = prefs.getString(KEY_LAST_STATUS, "").orEmpty(),
            lastErrorCode = prefs.getString(KEY_LAST_ERROR_CODE, "").orEmpty(),
            remoteTag = prefs.getString(KEY_REMOTE_TAG, "").orEmpty(),
            remoteVersionCode = prefs.getLong(KEY_REMOTE_VERSION_CODE, -1L),
            remoteVersionName = prefs.getString(KEY_REMOTE_VERSION_NAME, "").orEmpty()
        )
    }

    fun checkForUpdates(force: Boolean, trigger: String, callback: (UpdateCheckResult) -> Unit) {
        val localVersion = resolveLocalVersion()
        val nowMs = System.currentTimeMillis()
        val lastCheckAtMs = prefs.getLong(KEY_LAST_CHECK_AT_MS, 0L)
        val lastStatus = prefs.getString(KEY_LAST_STATUS, "").orEmpty()
        val cooldownMs = resolveCooldownMs(lastStatus)

        if (!force && lastCheckAtMs > 0L) {
            val ageMs = nowMs - lastCheckAtMs
            if (ageMs in 0 until cooldownMs) {
                callback(
                    UpdateCheckResult(
                        status = UpdateCheckStatus.SKIPPED_THROTTLED,
                        trigger = trigger,
                        localVersion = localVersion,
                        message = "skip by cooldown",
                        cooldownMs = cooldownMs,
                        checkedAtMs = lastCheckAtMs
                    )
                )
                return
            }
        }

        worker.execute {
            val result = runCatching {
                performCheck(trigger = trigger, localVersion = localVersion)
            }.getOrElse { e ->
                UpdateCheckResult(
                    status = UpdateCheckStatus.NETWORK_ERROR,
                    trigger = trigger,
                    localVersion = localVersion,
                    errorCode = "CHECK_EXCEPTION",
                    message = "${e.javaClass.simpleName}: ${e.message.orEmpty()}",
                    failedStage = "check_for_updates",
                    checkedAtMs = System.currentTimeMillis()
                )
            }

            persistCheckResult(result)
            callback(result)
        }
    }

    fun downloadAndInstall(
        releaseInfo: ReleaseInfo,
        trigger: String,
        onProgress: (DownloadProgress) -> Unit = {},
        callback: (UpdateInstallResult) -> Unit
    ) {
        worker.execute {
            val downloadResult = obtainReleaseApk(releaseInfo, onProgress)
            if (!downloadResult.success || downloadResult.file == null) {
                callback(
                    UpdateInstallResult(
                        status = UpdateInstallStatus.DOWNLOAD_FAILED,
                        trigger = trigger,
                        releaseTag = releaseInfo.tagName,
                        remoteVersionCode = releaseInfo.versionCode,
                        remoteVersionName = releaseInfo.versionName,
                        attemptedUrls = downloadResult.attemptedUrls,
                        usedUrl = downloadResult.usedUrl,
                        errorCode = downloadResult.errorCode,
                        message = downloadResult.message
                    )
                )
                return@execute
            }

            val verifyResult = apkVerifier.verifyInstallCompatibility(
                apkFile = downloadResult.file,
                localVersionCode = resolveLocalVersion().versionCode
            )
            if (!verifyResult.success) {
                callback(
                    UpdateInstallResult(
                        status = UpdateInstallStatus.INSTALL_FAILED,
                        trigger = trigger,
                        releaseTag = releaseInfo.tagName,
                        remoteVersionCode = releaseInfo.versionCode,
                        remoteVersionName = releaseInfo.versionName,
                        attemptedUrls = downloadResult.attemptedUrls,
                        usedUrl = downloadResult.usedUrl,
                        apkPath = downloadResult.file.absolutePath,
                        apkBytes = downloadResult.file.length(),
                        expectedBytes = releaseInfo.asset.sizeBytes,
                        failedStage = verifyResult.failedStage,
                        preparseResult = verifyResult.preparseResult,
                        preparsePackage = verifyResult.preparsePackage,
                        preparseVersionCode = verifyResult.preparseVersionCode,
                        errorCode = verifyResult.errorCode,
                        message = verifyResult.message
                    )
                )
                return@execute
            }

            val dispatchResult = installer.dispatchInstallIntent(downloadResult.file)
            if (!dispatchResult.success) {
                callback(
                    UpdateInstallResult(
                        status = UpdateInstallStatus.INSTALL_FAILED,
                        trigger = trigger,
                        releaseTag = releaseInfo.tagName,
                        remoteVersionCode = releaseInfo.versionCode,
                        remoteVersionName = releaseInfo.versionName,
                        attemptedUrls = downloadResult.attemptedUrls,
                        usedUrl = downloadResult.usedUrl,
                        apkPath = dispatchResult.installFile?.absolutePath ?: downloadResult.file.absolutePath,
                        apkBytes = dispatchResult.installFile?.length() ?: downloadResult.file.length(),
                        expectedBytes = releaseInfo.asset.sizeBytes,
                        failedStage = dispatchResult.failedStage,
                        pathKind = dispatchResult.pathKind,
                        uriKind = dispatchResult.uriKind,
                        mimeType = dispatchResult.mimeType,
                        installerResolved = dispatchResult.installerResolved,
                        apkReadable = dispatchResult.apkReadable,
                        parentReadable = dispatchResult.parentReadable,
                        parentExecutable = dispatchResult.parentExecutable,
                        preparseResult = verifyResult.preparseResult,
                        preparsePackage = verifyResult.preparsePackage,
                        preparseVersionCode = verifyResult.preparseVersionCode,
                        errorCode = dispatchResult.errorCode,
                        message = dispatchResult.message
                    )
                )
                return@execute
            }

            callback(
                UpdateInstallResult(
                    status = UpdateInstallStatus.INSTALL_LAUNCHED,
                    trigger = trigger,
                    releaseTag = releaseInfo.tagName,
                    remoteVersionCode = releaseInfo.versionCode,
                    remoteVersionName = releaseInfo.versionName,
                    attemptedUrls = downloadResult.attemptedUrls,
                    usedUrl = downloadResult.usedUrl,
                    apkPath = dispatchResult.installFile?.absolutePath ?: downloadResult.file.absolutePath,
                    apkBytes = dispatchResult.installFile?.length() ?: downloadResult.file.length(),
                    expectedBytes = releaseInfo.asset.sizeBytes,
                    failedStage = dispatchResult.failedStage,
                    pathKind = dispatchResult.pathKind,
                    uriKind = dispatchResult.uriKind,
                    mimeType = dispatchResult.mimeType,
                    installerResolved = dispatchResult.installerResolved,
                    silentInstalled = dispatchResult.silentInstalled,
                    apkReadable = dispatchResult.apkReadable,
                    parentReadable = dispatchResult.parentReadable,
                    parentExecutable = dispatchResult.parentExecutable,
                    preparseResult = verifyResult.preparseResult,
                    preparsePackage = verifyResult.preparsePackage,
                    preparseVersionCode = verifyResult.preparseVersionCode
                )
            )
        }
    }

    private fun performCheck(trigger: String, localVersion: LocalVersion): UpdateCheckResult {
        val fetchResult = fetchLatestRelease()
        val nowMs = System.currentTimeMillis()
        val release = fetchResult.releaseInfo

        if (release == null) {
            val status = when {
                fetchResult.httpStatus > 0 -> UpdateCheckStatus.NETWORK_ERROR
                fetchResult.errorCode == "PARSE_RELEASE_PAYLOAD" -> UpdateCheckStatus.PARSE_ERROR
                fetchResult.hasStableReleaseWithoutApk -> UpdateCheckStatus.NO_APK_ASSET
                else -> UpdateCheckStatus.NO_RELEASE
            }
            return UpdateCheckResult(
                status = status,
                trigger = trigger,
                localVersion = localVersion,
                httpStatus = fetchResult.httpStatus,
                errorCode = fetchResult.errorCode,
                message = fetchResult.message,
                failedStage = fetchResult.failedStage,
                failedUrl = fetchResult.failedUrl,
                attemptedUrls = fetchResult.attemptedUrls,
                checkedAtMs = nowMs
            )
        }

        val hasUpdate = isRemoteNewer(localVersion, release)
        return if (hasUpdate) {
            UpdateCheckResult(
                status = UpdateCheckStatus.UPDATE_AVAILABLE,
                trigger = trigger,
                localVersion = localVersion,
                remoteVersionCode = release.versionCode,
                remoteVersionName = release.versionName,
                remoteTag = release.tagName,
                releaseInfo = release,
                checkedAtMs = nowMs
            )
        } else {
            UpdateCheckResult(
                status = UpdateCheckStatus.UP_TO_DATE,
                trigger = trigger,
                localVersion = localVersion,
                remoteVersionCode = release.versionCode,
                remoteVersionName = release.versionName,
                remoteTag = release.tagName,
                checkedAtMs = nowMs
            )
        }
    }

    private fun fetchLatestRelease(): ReleaseFetchResult {
        val cacheBuster = System.currentTimeMillis() / 60000L
        val apiUrl = "$GITHUB_API_BASE/repos/$owner/$repo/releases?per_page=8&_ts=$cacheBuster"
        val requestUrls = buildReleaseApiCandidates(apiUrl)
        val attemptedUrls = ArrayList<String>()

        var lastFailure = ReleaseFetchResult(
            errorCode = "GITHUB_RELEASE_REQUEST_NOT_EXECUTED",
            message = "no request executed",
            failedStage = "fetch_release_prepare",
            attemptedUrls = requestUrls
        )
        for (url in requestUrls) {
            attemptedUrls.add(url)
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", UPDATE_USER_AGENT)
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code() !in 200..299) {
                        lastFailure = ReleaseFetchResult(
                            httpStatus = response.code(),
                            errorCode = "GITHUB_RELEASE_HTTP_${response.code()}",
                            message = "github releases http ${response.code()} via ${shortenUrlForLog(url)}",
                            failedStage = "fetch_release_http",
                            failedUrl = url,
                            attemptedUrls = attemptedUrls.toList()
                        )
                    } else {
                        val body = response.body()?.string().orEmpty()
                        if (body.isBlank()) {
                            lastFailure = ReleaseFetchResult(
                                errorCode = "GITHUB_RELEASE_EMPTY_BODY",
                                message = "github releases empty body via ${shortenUrlForLog(url)}",
                                failedStage = "fetch_release_empty_body",
                                failedUrl = url,
                                attemptedUrls = attemptedUrls.toList()
                            )
                        } else {
                            val parsed = parseReleasePayload(body)
                            if (parsed.releaseInfo != null) {
                                return parsed
                            }
                            lastFailure = parsed.copy(
                                failedUrl = url,
                                attemptedUrls = attemptedUrls.toList()
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                lastFailure = ReleaseFetchResult(
                    errorCode = "GITHUB_RELEASE_EXCEPTION",
                    message = "${e.javaClass.simpleName}: ${e.message.orEmpty()} via ${shortenUrlForLog(url)}",
                    failedStage = "fetch_release_exception",
                    failedUrl = url,
                    attemptedUrls = attemptedUrls.toList()
                )
            }
        }

        // Fallback to atom feed if all JSON endpoints fail or rate-limit
        val atomCandidates = buildAtomFeedCandidates()
        for (atomUrl in atomCandidates) {
            attemptedUrls.add(atomUrl)
            val request = Request.Builder()
                .url(atomUrl)
                .header("User-Agent", UPDATE_USER_AGENT)
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code() in 200..299) {
                        val body = response.body()?.string().orEmpty()
                        if (body.isNotBlank()) {
                            val atomParsed = parseAtomFeedPayload(body)
                            if (atomParsed.releaseInfo != null) {
                                log("release check resolved via atom feed: ${shortenUrlForLog(atomUrl)} tag=${atomParsed.releaseInfo.tagName}")
                                return atomParsed
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                log("atom feed fetch failed via ${shortenUrlForLog(atomUrl)}: ${e.message.orEmpty()}")
            }
        }

        return lastFailure.copy(attemptedUrls = attemptedUrls.toList())
    }

    private fun parseAtomFeedPayload(payload: String): ReleaseFetchResult {
        return try {
            val entryMatcher = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL).matcher(payload)
            var hasAnyEntry = false
            while (entryMatcher.find()) {
                hasAnyEntry = true
                val entryContent = entryMatcher.group(1).orEmpty()
                val titleMatcher = Pattern.compile("<title>([^<]+)</title>").matcher(entryContent)
                val tag = if (titleMatcher.find()) titleMatcher.group(1)?.trim().orEmpty() else ""
                if (tag.isBlank()) {
                    continue
                }
                val linkMatcher = Pattern.compile("<link[^>]+href=[\"']([^\"']+)[\"']").matcher(entryContent)
                val htmlUrl = if (linkMatcher.find()) linkMatcher.group(1)?.trim().orEmpty() else "https://github.com/$owner/$repo/releases/tag/$tag"
                val updatedMatcher = Pattern.compile("<updated>([^<]+)</updated>").matcher(entryContent)
                val updated = if (updatedMatcher.find()) updatedMatcher.group(1)?.trim().orEmpty() else ""

                val apkName = "skoda-music-mvp-signed.apk"
                val apkDownloadUrl = "https://github.com/$owner/$repo/releases/download/$tag/$apkName"
                val patchName = "skoda-music-mvp-signed.patch"
                val patchDownloadUrl = "https://github.com/$owner/$repo/releases/download/$tag/$patchName"

                val resolvedVersionCode = resolveRemoteVersionCode(tag, apkName)
                val resolvedVersionName = resolveRemoteVersionName(tag, tag, apkName)

                val releaseInfo = ReleaseInfo(
                    tagName = tag,
                    releaseName = tag,
                    htmlUrl = htmlUrl,
                    publishedAt = updated,
                    versionCode = resolvedVersionCode,
                    versionName = resolvedVersionName,
                    asset = ReleaseAsset(
                        name = apkName,
                        downloadUrl = apkDownloadUrl,
                        sizeBytes = -1L,
                        sha256Digest = ""
                    ),
                    patchAsset = ReleaseAsset(
                        name = patchName,
                        downloadUrl = patchDownloadUrl,
                        sizeBytes = -1L,
                        sha256Digest = ""
                    )
                )
                return ReleaseFetchResult(releaseInfo = releaseInfo)
            }

            ReleaseFetchResult(
                errorCode = if (hasAnyEntry) "ATOM_NO_VALID_RELEASE" else "NO_RELEASE_IN_ATOM",
                message = if (hasAnyEntry) "no valid release tag in atom feed" else "no entry found in atom feed",
                failedStage = "parse_atom_feed"
            )
        } catch (e: Exception) {
            ReleaseFetchResult(
                errorCode = "PARSE_ATOM_PAYLOAD",
                message = "${e.javaClass.simpleName}: ${e.message.orEmpty()}",
                failedStage = "parse_atom_payload"
            )
        }
    }

    private fun parseReleasePayload(payload: String): ReleaseFetchResult {
        return try {
            val arr = JSONArray(payload)
            var hasReleaseWithoutApk = false
            for (index in 0 until arr.length()) {
                val item = arr.optJSONObject(index) ?: continue
                val draft = item.optBoolean("draft", false)
                if (draft) {
                    continue
                }
                val tagName = item.optString("tag_name").orEmpty().trim()
                val releaseName = item.optString("name").orEmpty().trim()
                val htmlUrl = item.optString("html_url").orEmpty().trim()
                val publishedAt = item.optString("published_at").orEmpty().trim()
                val asset = pickPreferredApkAsset(item.optJSONArray("assets"))
                if (asset == null) {
                    hasReleaseWithoutApk = true
                    continue
                }
                val localVersion = resolveLocalVersion()
                val patchAsset = pickPreferredPatchAsset(item.optJSONArray("assets"), localVersion.versionCode)
                val resolvedVersionCode = resolveRemoteVersionCode(tagName, asset.name)
                val resolvedVersionName = resolveRemoteVersionName(tagName, releaseName, asset.name)
                val releaseInfo = ReleaseInfo(
                    tagName = tagName,
                    releaseName = releaseName,
                    htmlUrl = htmlUrl,
                    publishedAt = publishedAt,
                    versionCode = resolvedVersionCode,
                    versionName = resolvedVersionName,
                    asset = asset,
                    patchAsset = patchAsset
                )
                return ReleaseFetchResult(
                    releaseInfo = releaseInfo
                )
            }

            ReleaseFetchResult(
                hasStableReleaseWithoutApk = hasReleaseWithoutApk,
                errorCode = if (hasReleaseWithoutApk) "RELEASE_NO_APK" else "NO_RELEASE",
                failedStage = "parse_release_filter"
            )
        } catch (e: Exception) {
            ReleaseFetchResult(
                errorCode = "PARSE_RELEASE_PAYLOAD",
                message = "${e.javaClass.simpleName}: ${e.message.orEmpty()}",
                failedStage = "parse_release_payload"
            )
        }
    }

    private fun pickPreferredPatchAsset(assets: JSONArray?, localVersionCode: Long): ReleaseAsset? {
        if (assets == null) {
            return null
        }
        var bestAsset: ReleaseAsset? = null
        for (index in 0 until assets.length()) {
            val item = assets.optJSONObject(index) ?: continue
            val name = item.optString("name").orEmpty().trim()
            val lower = name.lowercase(Locale.US)
            if (!lower.endsWith(".patch") && !lower.endsWith(".bspatch")) {
                continue
            }
            val downloadUrl = item.optString("browser_download_url").orEmpty().trim()
            if (downloadUrl.isBlank()) {
                continue
            }
            val matchesLocal = localVersionCode > 0L && (lower.contains("r$localVersionCode") || lower.contains("from-$localVersionCode"))
            val candidate = ReleaseAsset(
                name = name,
                downloadUrl = downloadUrl,
                sizeBytes = item.optLong("size", -1L),
                sha256Digest = normalizeSha256Digest(item.optString("digest").orEmpty())
            )
            if (matchesLocal) {
                return candidate
            }
            if (bestAsset == null) {
                bestAsset = candidate
            }
        }
        return bestAsset
    }

    private fun pickPreferredApkAsset(assets: JSONArray?): ReleaseAsset? {
        if (assets == null) {
            return null
        }
        var bestScore = Int.MIN_VALUE
        var bestAsset: ReleaseAsset? = null

        for (index in 0 until assets.length()) {
            val item = assets.optJSONObject(index) ?: continue
            val name = item.optString("name").orEmpty().trim()
            if (!name.lowercase(Locale.US).endsWith(".apk")) {
                continue
            }
            val downloadUrl = item.optString("browser_download_url").orEmpty().trim()
            if (downloadUrl.isBlank()) {
                continue
            }
            val contentType = item.optString("content_type").orEmpty().trim().lowercase(Locale.US)
            var score = 0
            val lowerName = name.lowercase(Locale.US)
            // Never pick unsigned artifacts for in-app updates; they are not installable.
            if (lowerName.contains("unsigned")) {
                continue
            }
            if (lowerName.contains("signed")) score += 100
            if (lowerName.contains("release")) score += 40
            if (lowerName.contains("debug")) score -= 80
            if (contentType.contains("android.package-archive")) score += 10
            if (downloadUrl.contains("/releases/download/")) score += 5
            if (score > bestScore) {
                bestScore = score
                bestAsset = ReleaseAsset(
                    name = name,
                    downloadUrl = downloadUrl,
                    sizeBytes = item.optLong("size", -1L),
                    sha256Digest = normalizeSha256Digest(item.optString("digest").orEmpty())
                )
            }
        }
        return bestAsset
    }

    private fun resolveLocalVersion(): LocalVersion {
        return try {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) {
                val field = info.javaClass.getField("longVersionCode")
                field.getLong(info)
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            LocalVersion(
                versionCode = code,
                versionName = info.versionName.orEmpty().ifBlank { "unknown" }
            )
        } catch (_: Exception) {
            LocalVersion(versionCode = -1L, versionName = "unknown")
        }
    }

    private fun resolveRemoteVersionCode(tagName: String, assetName: String): Long {
        val joined = "$assetName|$tagName"
        val runMatch = RUN_NUMBER_REGEX.find(joined)
        if (runMatch != null) {
            return runMatch.groupValues[1].toLongOrNull() ?: -1L
        }

        val semver = parseSemver(tagName)
        if (semver != null) {
            val (major, minor, patch) = semver
            return major * 1_000_000L + minor * 1_000L + patch
        }
        return -1L
    }

    private fun resolveRemoteVersionName(tagName: String, releaseName: String, assetName: String): String {
        if (tagName.isNotBlank()) {
            return tagName
        }
        if (releaseName.isNotBlank()) {
            return releaseName
        }
        return assetName.ifBlank { "unknown" }
    }

    private fun isRemoteNewer(localVersion: LocalVersion, release: ReleaseInfo): Boolean {
        val remoteDigest = release.asset.sha256Digest
        val localDigest = resolveInstalledApkSha256()
        if (remoteDigest.isNotBlank() && localDigest.isNotBlank() &&
            remoteDigest.equals(localDigest, ignoreCase = true)
        ) {
            return false
        }

        if (release.versionCode > 0L && localVersion.versionCode > 0L) {
            return release.versionCode > localVersion.versionCode
        }

        val remoteSemver = parseSemver(release.versionName)
        val localSemver = parseSemver(localVersion.versionName)
        if (remoteSemver != null && localSemver != null) {
            if (remoteSemver.first != localSemver.first) {
                return remoteSemver.first > localSemver.first
            }
            if (remoteSemver.second != localSemver.second) {
                return remoteSemver.second > localSemver.second
            }
            return remoteSemver.third > localSemver.third
        }

        if (remoteDigest.isNotBlank() && localDigest.isNotBlank()) {
            return !remoteDigest.equals(localDigest, ignoreCase = true)
        }

        val tagHasComparableVersion = RUN_NUMBER_REGEX.containsMatchIn(release.tagName) ||
            parseSemver(release.tagName) != null
        if (tagHasComparableVersion) {
            return release.tagName.isNotBlank() && !release.tagName.equals(localVersion.versionName, ignoreCase = true)
        }
        return false
    }

    private fun parseSemver(input: String): Triple<Long, Long, Long>? {
        val match = SEMVER_REGEX.find(input) ?: return null
        val major = match.groupValues[1].toLongOrNull() ?: return null
        val minor = match.groupValues[2].toLongOrNull() ?: return null
        val patch = match.groupValues[3].toLongOrNull() ?: return null
        return Triple(major, minor, patch)
    }

    private fun obtainReleaseApk(
        releaseInfo: ReleaseInfo,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        val patchAsset = releaseInfo.patchAsset
        if (patchAsset != null && patcher.isPatchingSupported()) {
            log("incremental update available: patch=${patchAsset.name} size=${patchAsset.sizeBytes}B")
            val patchDownload = downloadAssetFile(
                asset = patchAsset,
                targetFileName = sanitizeFileName(patchAsset.name),
                validateApk = false,
                onProgress = onProgress
            )
            if (patchDownload.success && patchDownload.file != null) {
                val updatesDir = File(appContext.cacheDir, UPDATE_CACHE_DIR_NAME)
                val finalName = sanitizeApkFileName(releaseInfo.asset.name)
                val synthesizedApk = File(updatesDir, finalName)
                val patchResult = patcher.synthesizeNewApk(patchDownload.file, synthesizedApk)
                patchDownload.file.delete()
                if (patchResult.success && synthesizedApk.exists() && synthesizedApk.length() > 0L) {
                    val validation = apkVerifier.validateDownloadFile(
                        apkFile = synthesizedApk,
                        expectedBytes = releaseInfo.asset.sizeBytes,
                        expectedSha256Digest = releaseInfo.asset.sha256Digest
                    )
                    if (validation.success) {
                        log("incremental update synthesized and validated successfully")
                        return DownloadResult(
                            success = true,
                            file = synthesizedApk,
                            attemptedUrls = patchDownload.attemptedUrls,
                            usedUrl = patchDownload.usedUrl
                        )
                    } else {
                        log("incremental update synthesized validation failed: ${validation.errorCode}, fallback to full apk")
                        synthesizedApk.delete()
                    }
                } else {
                    log("incremental update patch synthesis failed: ${patchResult.errorCode}, fallback to full apk")
                }
            } else {
                log("incremental update patch download failed: ${patchDownload.errorCode}, fallback to full apk")
            }
        }
        return downloadAssetFile(
            asset = releaseInfo.asset,
            targetFileName = sanitizeApkFileName(releaseInfo.asset.name),
            validateApk = true,
            onProgress = onProgress
        )
    }

    private fun downloadAssetFile(
        asset: ReleaseAsset,
        targetFileName: String,
        validateApk: Boolean,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult {
        val officialUrl = asset.downloadUrl
        val candidates = buildMirrorCandidates(officialUrl)
        val updatesDir = File(appContext.cacheDir, UPDATE_CACHE_DIR_NAME)
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return DownloadResult(
                success = false,
                attemptedUrls = candidates,
                errorCode = "UPDATE_CACHE_DIR_CREATE_FAILED",
                message = "failed to create update cache dir"
            )
        }

        val finalName = targetFileName
        val finalFile = File(updatesDir, finalName)
        val tmpFile = File(updatesDir, "$finalName.download")
        var lastFailureCode = "UPDATE_DOWNLOAD_ALL_FAILED"
        var lastFailureMessage = "all mirrors and official url failed"

        for (candidate in candidates) {
            runCatching {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
                val request = Request.Builder()
                    .url(candidate)
                    .get()
                    .header("User-Agent", UPDATE_USER_AGENT)
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code() !in 200..299) {
                        throw IllegalStateException("http ${response.code()}")
                    }
                    val body = response.body() ?: throw IllegalStateException("empty body")
                    val totalBytes = body.contentLength().coerceAtLeast(-1L)
                    var downloadedBytes = 0L
                    var lastProgressEmitMs = 0L
                    FileOutputStream(tmpFile, false).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) {
                                    break
                                }
                                output.write(buffer, 0, read)
                                downloadedBytes += read.toLong()
                                val now = System.currentTimeMillis()
                                if (now - lastProgressEmitMs >= DOWNLOAD_PROGRESS_EMIT_INTERVAL_MS ||
                                    (totalBytes > 0 && downloadedBytes >= totalBytes)
                                ) {
                                    onProgress(
                                        DownloadProgress(
                                            attemptedUrl = candidate,
                                            downloadedBytes = downloadedBytes,
                                            totalBytes = totalBytes,
                                            percent = computePercent(downloadedBytes, totalBytes)
                                        )
                                    )
                                    lastProgressEmitMs = now
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (!tmpFile.exists() || tmpFile.length() <= 0L) {
                    throw IllegalStateException("download file empty")
                }

                if (finalFile.exists()) {
                    finalFile.delete()
                }
                val renamed = tmpFile.renameTo(finalFile)
                if (!renamed) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }

                val validation = if (validateApk) {
                    apkVerifier.validateDownloadFile(
                        apkFile = finalFile,
                        expectedBytes = asset.sizeBytes,
                        expectedSha256Digest = asset.sha256Digest
                    )
                } else {
                    if (asset.sha256Digest.isNotBlank()) {
                        val actualDigest = runCatching { AppUpdatePackageInspector(appContext).sha256File(finalFile) }.getOrDefault("")
                        if (!actualDigest.equals(asset.sha256Digest, ignoreCase = true)) {
                            AppUpdateApkVerifier.Result(success = false, errorCode = "UPDATE_PATCH_DIGEST_MISMATCH", message = "patch digest mismatch")
                        } else {
                            AppUpdateApkVerifier.Result(success = true)
                        }
                    } else {
                        AppUpdateApkVerifier.Result(success = true)
                    }
                }
                if (!validation.success) {
                    finalFile.delete()
                    throw IllegalStateException("${validation.errorCode}:${validation.message}")
                }
                log("update download success url=${shortenUrlForLog(candidate)} bytes=${finalFile.length()}")
                return DownloadResult(
                    success = true,
                    file = finalFile,
                    attemptedUrls = candidates,
                    usedUrl = candidate
                )
            }.onFailure { e ->
                val text = e.message.orEmpty()
                if (text.startsWith("UPDATE_")) {
                    val split = text.split(":", limit = 2)
                    lastFailureCode = split.getOrNull(0).orEmpty().ifBlank { "UPDATE_DOWNLOAD_FAILED" }
                    lastFailureMessage = split.getOrNull(1).orEmpty().ifBlank { text }
                }
                log("update download fail url=${shortenUrlForLog(candidate)} reason=${e.javaClass.simpleName}:${e.message.orEmpty()}")
            }
        }

        return DownloadResult(
            success = false,
            attemptedUrls = candidates,
            errorCode = lastFailureCode,
            message = lastFailureMessage
        )
    }

    private fun sanitizeFileName(raw: String): String {
        val source = raw.ifBlank { "update_asset" }
        return source.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun computePercent(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) {
            return -1
        }
        val pct = ((downloadedBytes * 100L) / totalBytes).toInt()
        return pct.coerceIn(0, 100)
    }

    private fun cleanGithubUrl(raw: String): String {
        val trimmed = raw.trim()
        val ghIndex = trimmed.indexOf("https://github.com/")
        if (ghIndex >= 0) {
            return trimmed.substring(ghIndex)
        }
        val httpGhIndex = trimmed.indexOf("http://github.com/")
        if (httpGhIndex >= 0) {
            return "https://" + trimmed.substring(httpGhIndex + 7)
        }
        return trimmed
    }

    private fun cleanGithubApiUrl(raw: String): String {
        val trimmed = raw.trim()
        val ghIndex = trimmed.indexOf("https://api.github.com/")
        if (ghIndex >= 0) {
            return trimmed.substring(ghIndex)
        }
        return trimmed
    }

    private fun buildReleaseApiCandidates(apiUrl: String): List<String> {
        val normalized = cleanGithubApiUrl(apiUrl)
        if (normalized.isBlank()) {
            return emptyList()
        }
        return listOf(
            "https://gh-proxy.com/$normalized",
            "https://gh-proxy.org/$normalized",
            normalized,
            buildCfProxyUrl(normalized)
        ).filter { it.isNotBlank() }.distinct()
    }

    private fun buildAtomFeedCandidates(): List<String> {
        val atomUrl = "https://github.com/$owner/$repo/releases.atom"
        return listOf(
            "https://gh-proxy.com/$atomUrl",
            atomUrl,
            buildCfProxyUrl(atomUrl)
        ).filter { it.isNotBlank() }.distinct()
    }

    private fun buildMirrorCandidates(officialUrl: String): List<String> {
        val normalized = cleanGithubUrl(officialUrl)
        if (normalized.isBlank()) {
            return emptyList()
        }
        return listOf(
            "https://ghfast.top/$normalized",
            "https://gh-proxy.com/$normalized",
            "https://mirror.ghproxy.com/$normalized",
            "https://ghproxy.net/$normalized",
            "https://github.moeyy.xyz/$normalized",
            "https://gh-proxy.org/$normalized",
            normalized,
            buildCfProxyUrl(normalized)
        ).filter { it.isNotBlank() }.distinct()
    }

    private fun buildCfProxyUrl(rawUrl: String): String {
        val normalized = rawUrl.trim()
        if (normalized.isEmpty()) {
            return normalized
        }
        val encoded = URLEncoder.encode(normalized, "UTF-8")
        return "$CF_ACCEL_PROXY_PREFIX$encoded"
    }

    private fun shortenUrlForLog(rawUrl: String): String {
        val text = rawUrl.trim()
        if (text.isBlank()) {
            return ""
        }
        return runCatching {
            val uri = URI(text)
            val host = uri.host.orEmpty()
            val path = uri.path.orEmpty()
            if (host.isBlank()) {
                text.substringBefore('?').take(96)
            } else {
                "$host$path".take(160)
            }
        }.getOrElse {
            text.substringBefore('?').take(96)
        }
    }

    private fun sanitizeApkFileName(raw: String): String {
        val source = raw.ifBlank { "skoda-music-update.apk" }
        val safe = source.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (safe.lowercase(Locale.US).endsWith(".apk")) safe else "$safe.apk"
    }

    private fun resolveInstalledApkSha256(): String {
        return try {
            val path = appContext.applicationInfo?.sourceDir.orEmpty()
            if (path.isBlank()) {
                return ""
            }
            val file = File(path)
            if (!file.exists() || !file.isFile) {
                return ""
            }
            sha256File(file)
        } catch (_: Exception) {
            ""
        }
    }

    private fun normalizeSha256Digest(raw: String): String {
        val text = raw.trim().lowercase(Locale.US)
        if (text.isBlank()) {
            return ""
        }
        val cleaned = if (text.startsWith("sha256:")) text.removePrefix("sha256:") else text
        return if (cleaned.matches(Regex("[0-9a-f]{64}"))) cleaned else ""
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (b in this) {
            val value = b.toInt() and 0xff
            if (value < 16) {
                out.append('0')
            }
            out.append(value.toString(16))
        }
        return out.toString()
    }

    private fun persistCheckResult(result: UpdateCheckResult) {
        prefs.edit()
            .putLong(KEY_LAST_CHECK_AT_MS, result.checkedAtMs)
            .putString(KEY_LAST_STATUS, result.status.name)
            .putString(KEY_LAST_ERROR_CODE, result.errorCode)
            .putString(KEY_REMOTE_TAG, result.remoteTag)
            .putLong(KEY_REMOTE_VERSION_CODE, result.remoteVersionCode)
            .putString(KEY_REMOTE_VERSION_NAME, result.remoteVersionName)
            .apply()
    }

    private fun resolveCooldownMs(lastStatus: String): Long {
        return when (lastStatus.uppercase(Locale.US)) {
            UpdateCheckStatus.UPDATE_AVAILABLE.name,
            UpdateCheckStatus.UP_TO_DATE.name -> AUTO_CHECK_SUCCESS_COOLDOWN_MS
            else -> AUTO_CHECK_RETRY_COOLDOWN_MS
        }
    }

    private companion object {
        const val PREFS_NAME = "app_update"
        const val KEY_LAST_CHECK_AT_MS = "last_check_at_ms"
        const val KEY_LAST_STATUS = "last_status"
        const val KEY_LAST_ERROR_CODE = "last_error_code"
        const val KEY_REMOTE_TAG = "remote_tag"
        const val KEY_REMOTE_VERSION_CODE = "remote_version_code"
        const val KEY_REMOTE_VERSION_NAME = "remote_version_name"

        const val GITHUB_API_BASE = "https://api.github.com"
        const val CF_ACCEL_PROXY_PREFIX = "https://config-ui.52mn.ru/api/fetch-url?SECRET_TOKEN=id93UYra8P0E1I&url="
        const val UPDATE_USER_AGENT = "skoda-music-update-checker"

        const val AUTO_CHECK_SUCCESS_COOLDOWN_MS = 24L * 60L * 60L * 1000L
        const val AUTO_CHECK_RETRY_COOLDOWN_MS = 30L * 60L * 1000L

        const val CLIENT_CONNECT_TIMEOUT_MS = 6000L
        const val CLIENT_READ_TIMEOUT_MS = 15000L
        const val CLIENT_WRITE_TIMEOUT_MS = 15000L

        const val UPDATE_CACHE_DIR_NAME = "updates"
        const val DOWNLOAD_BUFFER_BYTES = 8 * 1024
        const val DOWNLOAD_PROGRESS_EMIT_INTERVAL_MS = 350L
        val RUN_NUMBER_REGEX = Regex("(?:^|\\D)r(\\d{1,10})(?:\\D|$)", RegexOption.IGNORE_CASE)
        val SEMVER_REGEX = Regex("v?(\\d+)\\.(\\d+)\\.(\\d+)", RegexOption.IGNORE_CASE)
    }
}
