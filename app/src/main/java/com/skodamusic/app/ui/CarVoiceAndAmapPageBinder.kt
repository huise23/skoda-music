package com.skodamusic.app.ui

import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.skodamusic.app.R
import com.skodamusic.app.bridge.Amap65Manager
import com.skodamusic.app.bridge.CarBridgeHeartbeatManager
import com.skodamusic.app.bridge.CarBridgeManager
import com.skodamusic.app.bridge.CarVoiceDriverHelper
import com.skodamusic.app.bridge.CarVoiceFeedbackManager
import com.skodamusic.app.net.CarWifiAutoReconnectManager
import com.skodamusic.app.system.RootShellHelper
import java.io.File

/**
 * UI Binder for Steering Wheel Voice, CarBridge keep-alive channel settings, as well as
 * AutoNavi (Amap Auto) 6.6.0 installation and management.
 * Fully compatible with Android API 17 (Jelly Bean 4.2.2).
 */
class CarVoiceAndAmapPageBinder(
    private val activity: AppCompatActivity,
    private val log: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var tvGateway: TextView
    private lateinit var tvChannelStatus: TextView
    private lateinit var tvSpeechAdaptStatus: TextView
    private lateinit var btnRestoreSpeechAdapt: Button
    private var btnDisableSpeechAdapt: Button? = null
    private lateinit var switchBeep: SwitchCompat
    private lateinit var switchToast: SwitchCompat
    private lateinit var btnFallbackPlayPause: Button
    private lateinit var btnFallbackNext: Button
    private lateinit var btnFallbackNone: Button
    private lateinit var tvRecentLog: TextView
    private lateinit var btnTestVoiceKey: Button
    private lateinit var btnPingPhone: Button

    private var switchWifiAutoReconnect: SwitchCompat? = null
    private var btnResetWifiCoexistence: Button? = null
    private var tvWifiCoexistenceStatus: TextView? = null

    private lateinit var tvAmapStatus: TextView
    private lateinit var progressBarAmap: ProgressBar
    private lateinit var tvProgressAmap: TextView
    private lateinit var btnAmapDownload: Button
    private lateinit var btnAmapScan: Button
    private lateinit var btnAmapLaunch: Button
    private var btnAmapUninstall: Button? = null

    private val voiceListener: () -> Unit = {
        mainHandler.post { refreshVoiceSection() }
    }

    private val heartbeatListener: (CarBridgeHeartbeatManager.HeartbeatState) -> Unit = { state ->
        mainHandler.post { updateChannelStatusUi(state) }
    }

    fun bindViews(
        tvGateway: TextView,
        tvChannelStatus: TextView,
        tvSpeechAdaptStatus: TextView,
        btnRestoreSpeechAdapt: Button,
        btnDisableSpeechAdapt: Button? = null,
        switchBeep: SwitchCompat,
        switchToast: SwitchCompat,
        btnFallbackPlayPause: Button,
        btnFallbackNext: Button,
        btnFallbackNone: Button,
        tvRecentLog: TextView,
        btnTestVoiceKey: Button,
        btnPingPhone: Button,
        switchWifiAutoReconnect: SwitchCompat? = null,
        btnResetWifiCoexistence: Button? = null,
        tvWifiCoexistenceStatus: TextView? = null,
        tvAmapStatus: TextView,
        progressBarAmap: ProgressBar,
        tvProgressAmap: TextView,
        btnAmapDownload: Button,
        btnAmapScan: Button,
        btnAmapLaunch: Button,
        btnAmapUninstall: Button? = null
    ) {
        this.tvGateway = tvGateway
        this.tvChannelStatus = tvChannelStatus
        this.tvSpeechAdaptStatus = tvSpeechAdaptStatus
        this.btnRestoreSpeechAdapt = btnRestoreSpeechAdapt
        this.btnDisableSpeechAdapt = btnDisableSpeechAdapt
        this.switchBeep = switchBeep
        this.switchToast = switchToast
        this.btnFallbackPlayPause = btnFallbackPlayPause
        this.btnFallbackNext = btnFallbackNext
        this.btnFallbackNone = btnFallbackNone
        this.tvRecentLog = tvRecentLog
        this.btnTestVoiceKey = btnTestVoiceKey
        this.btnPingPhone = btnPingPhone

        this.switchWifiAutoReconnect = switchWifiAutoReconnect
        this.btnResetWifiCoexistence = btnResetWifiCoexistence
        this.tvWifiCoexistenceStatus = tvWifiCoexistenceStatus

        this.tvAmapStatus = tvAmapStatus
        this.progressBarAmap = progressBarAmap
        this.tvProgressAmap = tvProgressAmap
        this.btnAmapDownload = btnAmapDownload
        this.btnAmapScan = btnAmapScan
        this.btnAmapLaunch = btnAmapLaunch
        this.btnAmapUninstall = btnAmapUninstall

        CarVoiceFeedbackManager.loadHistory(activity)
        initListeners()
        refreshAll()
        CarVoiceFeedbackManager.addListener(voiceListener)
        CarBridgeHeartbeatManager.addListener(heartbeatListener)
    }

    fun unbind() {
        CarVoiceFeedbackManager.removeListener(voiceListener)
        CarBridgeHeartbeatManager.removeListener(heartbeatListener)
    }

    private fun initListeners() {
        switchBeep.setOnCheckedChangeListener { _, isChecked ->
            CarVoiceFeedbackManager.setBeepEnabled(activity, isChecked)
            log("Voice beep enabled changed: $isChecked")
        }

        switchToast.setOnCheckedChangeListener { _, isChecked ->
            CarVoiceFeedbackManager.setToastEnabled(activity, isChecked)
            log("Voice toast enabled changed: $isChecked")
        }

        btnFallbackPlayPause.setOnClickListener {
            CarVoiceFeedbackManager.setFallbackAction(activity, CarVoiceFeedbackManager.FALLBACK_PLAY_PAUSE)
            refreshFallbackButtons(CarVoiceFeedbackManager.FALLBACK_PLAY_PAUSE)
            Toast.makeText(activity, "已设置手机未连时兜底：切换播放/暂停", Toast.LENGTH_SHORT).show()
        }

        btnFallbackNext.setOnClickListener {
            CarVoiceFeedbackManager.setFallbackAction(activity, CarVoiceFeedbackManager.FALLBACK_NEXT)
            refreshFallbackButtons(CarVoiceFeedbackManager.FALLBACK_NEXT)
            Toast.makeText(activity, "已设置手机未连时兜底：播放下一曲", Toast.LENGTH_SHORT).show()
        }

        btnFallbackNone.setOnClickListener {
            CarVoiceFeedbackManager.setFallbackAction(activity, CarVoiceFeedbackManager.FALLBACK_NONE)
            refreshFallbackButtons(CarVoiceFeedbackManager.FALLBACK_NONE)
            Toast.makeText(activity, "已设置手机未连时兜底：仅提示，不执行动作", Toast.LENGTH_SHORT).show()
        }

        btnTestVoiceKey.setOnClickListener {
            log("Manual test voice trigger pressed")
            CarVoiceFeedbackManager.onVoiceTriggered(activity, "UI_MANUAL_TEST")
        }

        btnPingPhone.setOnClickListener {
            btnPingPhone.isEnabled = false
            btnPingPhone.text = "检测中..."
            CarBridgeManager.pingPhone(activity) { success, message ->
                mainHandler.post {
                    btnPingPhone.isEnabled = true
                    btnPingPhone.text = "测试手机连通性"
                    AlertDialog.Builder(activity)
                        .setTitle(if (success) "手机端易语助手连接正常" else "手机连接检测失败")
                        .setMessage(message)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
        }

        btnRestoreSpeechAdapt.setOnClickListener {
            btnRestoreSpeechAdapt.isEnabled = false
            btnRestoreSpeechAdapt.text = "正在解冻..."
            Thread {
                val (ok, msg) = CarVoiceDriverHelper.restoreDriver()
                mainHandler.post {
                    btnRestoreSpeechAdapt.isEnabled = true
                    btnRestoreSpeechAdapt.text = "一键解冻按键驱动"
                    refreshSpeechAdaptStatus()
                    AlertDialog.Builder(activity)
                        .setTitle(if (ok) "驱动恢复完成" else "恢复失败")
                        .setMessage(msg)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }.start()
        }

        btnDisableSpeechAdapt?.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle("禁用 SpeechAdapt 按键驱动")
                .setMessage("将停用 com.jsbd.vradapter 并将 /system/app/SpeechAdapt.apk 冻结为 .disabled。\n\n如禁用后发现方向盘语音键异常，可随时点击“一键解冻按键驱动”恢复。\n确定禁用吗？")
                .setPositiveButton("确认禁用") { _, _ ->
                    btnDisableSpeechAdapt?.isEnabled = false
                    btnDisableSpeechAdapt?.text = "正在禁用..."
                    Thread {
                        val (ok, msg) = CarVoiceDriverHelper.disableDriver()
                        mainHandler.post {
                            btnDisableSpeechAdapt?.isEnabled = true
                            btnDisableSpeechAdapt?.text = "禁用按键驱动"
                            refreshSpeechAdaptStatus()
                            AlertDialog.Builder(activity)
                                .setTitle(if (ok) "驱动已禁用" else "禁用失败")
                                .setMessage(msg)
                                .setPositiveButton("确定", null)
                                .show()
                        }
                    }.start()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        btnAmapDownload.setOnClickListener {
            promptDownloadAmap()
        }

        btnAmapScan.setOnClickListener {
            scanLocalAmap()
        }

        btnAmapLaunch.setOnClickListener {
            if (Amap65Manager.isInstalled(activity)) {
                Amap65Manager.launchAmap(activity)
            } else {
                Toast.makeText(activity, "高德车机版尚未安装，请点击下载或扫描安装", Toast.LENGTH_LONG).show()
            }
        }

        btnAmapUninstall?.setOnClickListener {
            promptUninstallAmap()
        }

        switchWifiAutoReconnect?.isChecked = CarWifiAutoReconnectManager.isAutoReconnectEnabled(activity)
        switchWifiAutoReconnect?.setOnCheckedChangeListener { _, isChecked ->
            CarWifiAutoReconnectManager.setAutoReconnectEnabled(activity, isChecked)
            log("Wi-Fi auto reconnect enabled: $isChecked")
        }

        btnResetWifiCoexistence?.setOnClickListener {
            tvWifiCoexistenceStatus?.text = "状态: 正在复位车机 Wi-Fi 芯片射频并主动搜网..."
            Toast.makeText(activity, "正在重置车机 Wi-Fi 射频并重新搜网...", Toast.LENGTH_SHORT).show()
            btnResetWifiCoexistence?.isEnabled = false
            CarWifiAutoReconnectManager.manualResetWifi(activity) { success ->
                btnResetWifiCoexistence?.isEnabled = true
                if (success) {
                    tvWifiCoexistenceStatus?.text = "状态: 🟢 Wi-Fi 射频已复位，正在发起热点重连！"
                    Toast.makeText(activity, "车机 Wi-Fi 已复位，正在发起热点重连！", Toast.LENGTH_LONG).show()
                } else {
                    tvWifiCoexistenceStatus?.text = "状态: ⚠️ 复位完成，请检查手机热点是否开启"
                }
            }
        }
    }

    fun refreshAll() {
        refreshVoiceSection()
        refreshAmapSection()
        updateChannelStatusUi(CarBridgeHeartbeatManager.getState())
        val isConnected = CarWifiAutoReconnectManager.isWifiConnected(activity)
        tvWifiCoexistenceStatus?.text = if (isConnected) {
            "状态: 🟢 Wi-Fi 已连接正常 (2.4G 射频工作良好)"
        } else {
            "状态: ⚪ Wi-Fi 未连接，若先连蓝牙后起热点搜不到，可点击上方按钮一键复位"
        }
    }

    private fun updateChannelStatusUi(state: CarBridgeHeartbeatManager.HeartbeatState) {
        if (state.isConnected) {
            tvChannelStatus.text = "车载通道: 🟢 在线保活中 (延迟 ${state.latencyMs}ms | 目标: ${state.phoneIp}:8999 | 心跳: ${state.pingCount}次)"
            tvChannelStatus.setTextColor(Color.parseColor("#00D26A"))
        } else {
            val hint = if (state.consecutiveFailures > 0) {
                "连接异常 (连续超时 ${state.consecutiveFailures} 次: ${state.lastError ?: "网络无响应"})"
            } else {
                "未连通 (热点未开启或手机易语未运行)"
            }
            tvChannelStatus.text = "车载通道: 🔴 $hint"
            tvChannelStatus.setTextColor(Color.parseColor("#FF5252"))
        }
    }

    private fun refreshVoiceSection() {
        val phoneIp = CarBridgeManager.getPhoneIp(activity)
        val dynamicGateway = CarBridgeManager.resolveHotspotGatewayIp(activity)
        val statusText = if (dynamicGateway != null) "已连热点网关: $phoneIp:8999" else "静态配置网关: $phoneIp:8999 (未连热点)"
        tvGateway.text = statusText

        refreshSpeechAdaptStatus()

        switchBeep.isChecked = CarVoiceFeedbackManager.isBeepEnabled(activity)
        switchToast.isChecked = CarVoiceFeedbackManager.isToastEnabled(activity)

        val fallback = CarVoiceFeedbackManager.getFallbackAction(activity)
        refreshFallbackButtons(fallback)

        val history = CarVoiceFeedbackManager.getHistory()
        if (history.isNotEmpty()) {
            val sb = StringBuilder()
            for ((idx, item) in history.take(3).withIndex()) {
                if (idx > 0) sb.append("\n")
                sb.append("[${item.time}] ${item.source} -> ${item.detail}")
            }
            tvRecentLog.text = sb.toString()
        } else {
            tvRecentLog.text = "最近触发: 暂无触发记录 (按下方向盘语音键即可实时记录)"
        }
    }

    private fun refreshSpeechAdaptStatus() {
        val status = CarVoiceDriverHelper.checkStatus(activity)
        if (status.isReady) {
            tvSpeechAdaptStatus.text = "按键驱动: 🟢 ${status.detail}"
            tvSpeechAdaptStatus.setTextColor(Color.parseColor("#00D26A"))
            btnRestoreSpeechAdapt.visibility = View.GONE
            btnDisableSpeechAdapt?.visibility = View.VISIBLE
        } else {
            tvSpeechAdaptStatus.text = "按键驱动: 🔴 ${status.detail}"
            tvSpeechAdaptStatus.setTextColor(Color.parseColor("#FF5252"))
            btnRestoreSpeechAdapt.visibility = if (status.needsRestore) View.VISIBLE else View.GONE
            btnDisableSpeechAdapt?.visibility = View.GONE
        }
    }

    private fun refreshFallbackButtons(selected: String) {
        val activeBg = R.drawable.button_primary
        val idleBg = R.drawable.button_secondary
        val activeColor = Color.parseColor("#FFFFFF")
        val idleColor = Color.parseColor("#C5D0DC")

        btnFallbackPlayPause.setBackgroundResource(if (selected == CarVoiceFeedbackManager.FALLBACK_PLAY_PAUSE) activeBg else idleBg)
        btnFallbackPlayPause.setTextColor(if (selected == CarVoiceFeedbackManager.FALLBACK_PLAY_PAUSE) activeColor else idleColor)

        btnFallbackNext.setBackgroundResource(if (selected == CarVoiceFeedbackManager.FALLBACK_NEXT) activeBg else idleBg)
        btnFallbackNext.setTextColor(if (selected == CarVoiceFeedbackManager.FALLBACK_NEXT) activeColor else idleColor)

        btnFallbackNone.setBackgroundResource(if (selected == CarVoiceFeedbackManager.FALLBACK_NONE) activeBg else idleBg)
        btnFallbackNone.setTextColor(if (selected == CarVoiceFeedbackManager.FALLBACK_NONE) activeColor else idleColor)
    }

    private fun refreshAmapSection() {
        val installedVersion = Amap65Manager.getInstalledVersion(activity)
        if (installedVersion != null) {
            tvAmapStatus.text = "当前状态: 已安装 v$installedVersion"
            tvAmapStatus.setTextColor(Color.parseColor("#00D26A"))
            btnAmapLaunch.visibility = View.VISIBLE
            btnAmapUninstall?.visibility = View.VISIBLE
            btnAmapDownload.text = "切换/重装版本 (6.5~7.5)"
        } else {
            tvAmapStatus.text = "当前状态: 未安装 (首推 7.1.1 正式版)"
            tvAmapStatus.setTextColor(Color.parseColor("#FFAB00"))
            btnAmapLaunch.visibility = View.GONE
            btnAmapUninstall?.visibility = View.GONE
            btnAmapDownload.text = "选择版本下载 (6.5~7.5)"
        }
    }

    private fun promptUninstallAmap() {
        val ver = Amap65Manager.getInstalledVersion(activity) ?: "当前版本"
        AlertDialog.Builder(activity)
            .setTitle("卸载高德地图车机版")
            .setMessage(
                "当前已安装：v$ver\n\n" +
                "将优先通过 Root 执行 pm uninstall 卸载 /data/app 中的更新包（不会禁用或冻结 /system/app 原厂高德，否则会导致无 GPS 信号），" +
                "无 Root 时将引导调起系统卸载界面。\n\n" +
                "注意：卸载会清除旧版高德数据，之后即可重新安装任意版本。\n确定卸载吗？"
            )
            .setPositiveButton("确认卸载") { _, _ ->
                setAmapButtonsEnabled(false)
                Toast.makeText(activity, "正在卸载高德车机版，请稍候…", Toast.LENGTH_SHORT).show()
                Thread {
                    val (ok, msg) = Amap65Manager.uninstallViaRoot()
                    mainHandler.post {
                        setAmapButtonsEnabled(true)
                        refreshAmapSection()
                        if (ok) {
                            AlertDialog.Builder(activity)
                                .setTitle("高德卸载成功")
                                .setMessage("$msg\n\n现在可以点击“选择版本下载”重新安装任意版本。")
                                .setPositiveButton("确定", null)
                                .show()
                        } else {
                            AlertDialog.Builder(activity)
                                .setTitle("Root 卸载未成功")
                                .setMessage("$msg\n\n是否调起系统卸载界面手动卸载？")
                                .setPositiveButton("调起系统卸载") { _, _ ->
                                    Amap65Manager.uninstallViaSystemIntent(activity)
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setAmapButtonsEnabled(enabled: Boolean) {
        btnAmapDownload.isEnabled = enabled
        btnAmapScan.isEnabled = enabled
        btnAmapUninstall?.isEnabled = enabled
    }

    private fun promptDownloadAmap() {
        val releases = Amap65Manager.AVAILABLE_RELEASES
        val labels = releases.map { r ->
            "${r.displayTitle}\n${r.versionName} · ${r.sizeMbText} · minSdk ${r.minSdk} · ${r.description}"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("选择高德地图车机版 (官方直链已验)")
            .setItems(labels) { _, which ->
                val selected = releases[which]
                confirmDownloadAmapRelease(selected)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDownloadAmapRelease(release: Amap65Manager.AmapRelease) {
        AlertDialog.Builder(activity)
            .setTitle("下载安装 ${release.displayTitle}")
            .setMessage(
                "安装包信息：\n" +
                "• 版本号：${release.versionName}\n" +
                "• 文件名：${release.fileName}\n" +
                "• 大小：约 ${release.sizeMbText}\n" +
                "• 兼容：minSdk ${release.minSdk} (armeabi-v7a，兼容本机 API 17)\n" +
                "• 说明：${release.description}\n\n" +
                "下载完成后将通过 Root 静默安装（无 Root 会提示调起系统安装器），确定开始下载吗？"
            )
            .setPositiveButton("开始下载") { _, _ ->
                startAmapDownload(release)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startAmapDownload(release: Amap65Manager.AmapRelease) {
        progressBarAmap.visibility = View.VISIBLE
        progressBarAmap.progress = 0
        tvProgressAmap.visibility = View.VISIBLE
        tvProgressAmap.text = "正在连接高德官方服务器 (${release.versionName})..."
        btnAmapDownload.isEnabled = false
        btnAmapScan.isEnabled = false
        btnAmapUninstall?.isEnabled = false

        Amap65Manager.downloadAndInstall(
            context = activity,
            release = release,
            onProgress = { percent, bytesRead, total ->
                progressBarAmap.progress = percent
                val readMb = String.format(java.util.Locale.US, "%.1f", bytesRead / (1024f * 1024f))
                val totalMb = String.format(java.util.Locale.US, "%.1f", total / (1024f * 1024f))
                tvProgressAmap.text = "下载中: $percent% ($readMb MB / $totalMb MB)"
            },
            onComplete = { result, apkFile ->
                progressBarAmap.visibility = View.GONE
                tvProgressAmap.visibility = View.GONE
                setAmapButtonsEnabled(true)

                refreshAmapSection()

                if (result.success) {
                    AlertDialog.Builder(activity)
                        .setTitle("高德地图车机版安装成功！")
                        .setMessage(result.message)
                        .setPositiveButton("立即启动") { _, _ ->
                            Amap65Manager.launchAmap(activity)
                        }
                        .show()
                } else {
                    val targetDir = activity.externalCacheDir ?: activity.cacheDir
                    val targetFile = apkFile ?: File(targetDir, release.fileName)
                    showAmapInstallFailureDialog(result, targetFile)
                }
            }
        )
    }

    private fun showAmapInstallFailureDialog(
        result: RootShellHelper.ApkInstallResult,
        targetFile: File
    ) {
        val title = when (result.failureKind) {
            RootShellHelper.ApkInstallFailureKind.VERSION_DOWNGRADE -> "降级安装被系统拦截"
            RootShellHelper.ApkInstallFailureKind.SIGNATURE_MISMATCH -> "签名不一致无法覆盖"
            RootShellHelper.ApkInstallFailureKind.NO_ROOT -> "未检测到 Root 权限"
            RootShellHelper.ApkInstallFailureKind.INSUFFICIENT_STORAGE -> "存储空间不足"
            RootShellHelper.ApkInstallFailureKind.PARSE_FAILED -> "安装包解析失败"
            else -> "安装未成功"
        }
        val needsUninstall = result.failureKind == RootShellHelper.ApkInstallFailureKind.VERSION_DOWNGRADE ||
            result.failureKind == RootShellHelper.ApkInstallFailureKind.SIGNATURE_MISMATCH

        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(result.message)
            .setNegativeButton("取消", null)

        if (needsUninstall && targetFile.exists()) {
            builder.setPositiveButton("卸载旧版并安装") { _, _ ->
                setAmapButtonsEnabled(false)
                Toast.makeText(activity, "正在卸载旧版并安装新版，请稍候…", Toast.LENGTH_LONG).show()
                Thread {
                    val retryRes = Amap65Manager.uninstallAndReinstallViaRoot(targetFile)
                    mainHandler.post {
                        setAmapButtonsEnabled(true)
                        refreshAmapSection()
                        if (retryRes.success) {
                            AlertDialog.Builder(activity)
                                .setTitle("高德地图车机版安装成功！")
                                .setMessage(retryRes.message)
                                .setPositiveButton("立即启动") { _, _ ->
                                    Amap65Manager.launchAmap(activity)
                                }
                                .show()
                        } else {
                            AlertDialog.Builder(activity)
                                .setTitle("卸载重装仍未成功")
                                .setMessage("${retryRes.message}\n\n可先调起系统卸载界面清理旧版，再重新安装。")
                                .setPositiveButton("调起系统卸载") { _, _ ->
                                    Amap65Manager.uninstallViaSystemIntent(activity)
                                }
                                .setNeutralButton("调起系统安装器") { _, _ ->
                                    if (targetFile.exists()) {
                                        Amap65Manager.installViaSystemPackageInstaller(activity, targetFile)
                                    }
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        }
                    }
                }.start()
            }
            builder.setNeutralButton("调起系统安装器") { _, _ ->
                if (targetFile.exists()) {
                    Amap65Manager.installViaSystemPackageInstaller(activity, targetFile)
                }
            }
        } else {
            builder.setPositiveButton("调起系统安装器") { _, _ ->
                if (targetFile.exists()) {
                    Amap65Manager.installViaSystemPackageInstaller(activity, targetFile)
                } else {
                    Toast.makeText(activity, "安装包不存在", Toast.LENGTH_SHORT).show()
                }
            }
            if (Amap65Manager.isInstalled(activity)) {
                builder.setNeutralButton("卸载旧版") { _, _ ->
                    promptUninstallAmap()
                }
            }
        }
        builder.show()
    }

    private fun scanLocalAmap() {
        val localApk = Amap65Manager.findLocalApk(activity)
        if (localApk != null) {
            val sizeMb = String.format(java.util.Locale.US, "%.1f", localApk.length() / (1024f * 1024f))
            AlertDialog.Builder(activity)
                .setTitle("发现本地高德地图安装包")
                .setMessage(
                    "路径：${localApk.absolutePath}\n" +
                    "大小：$sizeMb MB\n\n" +
                    "是否立即使用 Root 权限静默安装（支持自动尝试 -r -d 降级）？"
                )
                .setPositiveButton("立即安装") { _, _ ->
                    setAmapButtonsEnabled(false)
                    Toast.makeText(activity, "正在静默安装，请稍候...", Toast.LENGTH_SHORT).show()
                    Thread {
                        val result = Amap65Manager.installSilentViaRootDetailed(localApk)
                        mainHandler.post {
                            setAmapButtonsEnabled(true)
                            refreshAmapSection()
                            if (result.success) {
                                AlertDialog.Builder(activity)
                                    .setTitle("安装成功")
                                    .setMessage(result.message)
                                    .setPositiveButton("启动") { _, _ -> Amap65Manager.launchAmap(activity) }
                                    .show()
                            } else {
                                showAmapInstallFailureDialog(result, localApk)
                            }
                        }
                    }.start()
                }
                .setNegativeButton("取消", null)
                .show()
        } else {
            Toast.makeText(
                activity,
                "未在内部存储或 U 盘发现高德安装包，请插入 U 盘或点击官方下载",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
