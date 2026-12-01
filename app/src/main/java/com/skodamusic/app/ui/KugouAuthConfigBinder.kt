package com.skodamusic.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.skodamusic.app.BuildConfig
import com.skodamusic.app.R
import com.skodamusic.app.core.concurrent.AppBackgroundExecutor
import com.skodamusic.app.kugou.KugouDirectAuthClient
import com.skodamusic.app.kugou.KugouDirectMobileLoginResult
import com.skodamusic.app.kugou.KugouDirectQrStatus
import com.skodamusic.app.kugou.KugouDirectSessionClient
import com.skodamusic.app.kugou.KugouDirectSessionSnapshot
import com.skodamusic.app.kugou.KugouDirectSessionState
import com.skodamusic.app.kugou.KugouDirectSessionStore
import com.skodamusic.app.kugou.KugouDirectSigner
import com.skodamusic.app.kugou.KugouSessionStore
import com.skodamusic.app.kugou.KugouWebApiClient
import com.skodamusic.app.observability.PostHogTracker

class KugouAuthConfigBinder(
    private val activity: AppCompatActivity,
    private val uiProgressHandler: Handler,
    private val backgroundExecutor: AppBackgroundExecutor,
    private val pollIntervalMs: Long,
    private val ensureWifiConnectedForNetworkRequest: (String, Boolean) -> Boolean,
    private val setFeedbackText: (String) -> Unit,
    private val showToast: (Int) -> Unit,
    private val appendRuntimeLog: (String) -> Unit,
    private val onSessionCleared: () -> Unit,
    private val onLoginSucceeded: () -> Unit
) {
    val webApiClient = KugouWebApiClient { message -> appendRuntimeLog(message) }

    private val sessionStore = KugouSessionStore(activity.applicationContext)
    private val directSessionStore = KugouDirectSessionStore(activity.applicationContext)
    private val directAuthClient = KugouDirectAuthClient { message -> appendRuntimeLog(message) }
    private val directSessionClient = KugouDirectSessionClient { message -> appendRuntimeLog(message) }
    private lateinit var statusValue: TextView
    private lateinit var homeStatusValue: TextView
    private lateinit var qrStatusValue: TextView
    private lateinit var qrUrlValue: TextView
    private lateinit var qrImage: ImageView
    private lateinit var refreshQrButton: Button
    private lateinit var mobileInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var sendSmsButton: Button
    private lateinit var smsLoginButton: Button
    private lateinit var logoutButton: Button
    private lateinit var homeLoginPanel: View

    var sessionKey: String = ""
        private set
    var lastUserId: String = ""
        private set
    var displayName: String = ""
        private set
    private var qrKey: String = ""
    private var qrPollingActive: Boolean = false
    private var qrPollGeneration: Int = 0
    private var qrRequestGeneration: Int = 0
    private var sessionValidationGeneration: Int = 0
    private var directValidationState: String = KugouDirectSessionState.PENDING_VALIDATION
    private var loginDialog: Dialog? = null
    private var dialogQrStatusValue: TextView? = null
    private var dialogQrImage: ImageView? = null
    private var dialogRefreshQrButton: Button? = null
    private var smsDialog: Dialog? = null
    private var smsDialogStatusText: TextView? = null
    private var smsDialogCodeInput: EditText? = null
    private var smsDialogRetryButton: Button? = null
    private var smsDialogLoginButton: Button? = null
    private var lastAutoSmsSentAtMs: Long = 0L
    private var smsSendInFlight: Boolean = false
    private var smsLoginInFlight: Boolean = false

    fun bindViews() {
        statusValue = activity.findViewById(R.id.kugou_status_value)
        homeStatusValue = activity.findViewById(R.id.kugou_home_status_value)
        qrStatusValue = activity.findViewById(R.id.kugou_qr_status_value)
        qrUrlValue = activity.findViewById(R.id.kugou_qr_url_value)
        qrImage = activity.findViewById(R.id.kugou_qr_image)
        refreshQrButton = activity.findViewById(R.id.btn_kugou_refresh_qr)
        mobileInput = activity.findViewById(R.id.kugou_mobile_input)
        codeInput = activity.findViewById(R.id.kugou_code_input)
        sendSmsButton = activity.findViewById(R.id.btn_kugou_send_sms)
        smsLoginButton = activity.findViewById(R.id.btn_kugou_sms_login)
        logoutButton = activity.findViewById(R.id.btn_kugou_logout)
        homeLoginPanel = activity.findViewById(R.id.kugou_home_login_panel)

        refreshQrButton.setOnClickListener { showLoginDialog("home_login") }
        sendSmsButton.setOnClickListener { requestSmsCode() }
        smsLoginButton.setOnClickListener { requestSmsLogin() }
        logoutButton.setOnClickListener { requestLogout() }

        val configuredMobile = BuildConfig.KUGOU_AUTO_LOGIN_MOBILE.trim()
        if (configuredMobile.isNotBlank() && mobileInput.text.isNullOrBlank()) {
            mobileInput.setText(configuredMobile)
        }
    }

    fun restoreFromCache() {
        sessionStore.clearLegacyWebApiState()
        val snapshot = directSessionStore.load()
        if (snapshot == null) {
            clearSessionState(clearStored = false)
            refreshLoginUi()
            setQrText(activity.getString(R.string.kugou_qr_waiting))
            return
        }
        sessionKey = snapshot.token
        lastUserId = snapshot.userId
        displayName = snapshot.nickname
        directValidationState = snapshot.validationState
        if (snapshot.validationState == KugouDirectSessionState.VALID) {
            refreshLoginUi()
            setQrText(activity.getString(R.string.kugou_qr_success))
            setFeedbackText(activity.getString(R.string.feedback_kugou_login_success))
        } else {
            refreshLoginUi()
            setQrText(activity.getString(R.string.kugou_session_validating))
            setFeedbackText(activity.getString(R.string.feedback_kugou_session_validating))
            validateDirectSession(snapshot)
        }
    }

    fun requestQrLogin() {
        ensureLoginDialogVisible("qr_refresh", captureDialogEvent = false)
        if (!ensureWifiConnectedForNetworkRequest("kugou_direct_qr", true)) {
            captureAuthEvent(
                eventName = "kugou_qr_refresh_failed",
                stage = "network_gate",
                errorCode = "WIFI_NOT_CONNECTED",
                priority = PostHogTracker.Priority.HIGH
            )
            return
        }
        stopQrPolling()
        qrKey = ""
        val generation = ++qrRequestGeneration
        val startedAtMs = System.currentTimeMillis()
        setStatusText(activity.getString(R.string.kugou_status_not_logged_in))
        setQrText(activity.getString(R.string.kugou_qr_loading))
        setFeedbackText(activity.getString(R.string.feedback_kugou_qr_loading))
        clearQrImage()
        setRefreshButtonsEnabled(false)
        captureAuthEvent(
            eventName = "kugou_qr_refresh_start",
            stage = "qr_key"
        )
        backgroundExecutor.execute {
            val result = loadQrRefreshResult()
            activity.runOnUiThread {
                if (!isCurrentQrRequest(generation)) {
                    return@runOnUiThread
                }
                setRefreshButtonsEnabled(!hasSession())
                val qr = result.qr
                val bitmap = result.bitmap
                if (qr == null || bitmap == null) {
                    handleQrRefreshFailure(result)
                    return@runOnUiThread
                }
                qrKey = qr.key
                qrUrlValue.text = qr.imageUrl
                setQrImageBitmap(bitmap)
                setQrText(activity.getString(R.string.kugou_qr_scan))
                captureAuthEvent(
                    eventName = "kugou_qr_refresh_success",
                    stage = "qr_image",
                    elapsedMs = System.currentTimeMillis() - startedAtMs
                )
                startQrPolling(qr.key)
            }
        }
    }

    fun showLoginDialog(reason: String, captureDialogEvent: Boolean = true) {
        val autoMobile = resolveAutoMobile()
        if (autoMobile != null) {
            showSmsLoginDialogAndAutoSend(autoMobile, reason, captureDialogEvent)
            return
        }
        ensureLoginDialogVisible(reason, captureDialogEvent)
        requestQrLogin()
    }

    fun stop() {
        stopQrPolling()
        qrRequestGeneration += 1
        sessionValidationGeneration += 1
        dismissLoginDialog()
        dismissSmsDialog()
    }

    fun clearSessionState(clearStored: Boolean) {
        stopQrPolling()
        sessionKey = ""
        lastUserId = ""
        displayName = ""
        qrKey = ""
        qrRequestGeneration += 1
        directValidationState = KugouDirectSessionState.PENDING_VALIDATION
        sessionValidationGeneration += 1
        if (this::qrImage.isInitialized) {
            qrImage.setImageDrawable(null)
        }
        dialogQrImage?.setImageDrawable(null)
        if (this::qrUrlValue.isInitialized) {
            qrUrlValue.text = activity.getString(R.string.kugou_qr_waiting)
        }
        if (clearStored) {
            sessionStore.clearLegacyWebApiState()
            directSessionStore.clear()
        }
        refreshLoginUi()
        if (clearStored) {
            onSessionCleared()
        }
    }

    fun refreshLoginUi() {
        val hasSession = hasSession()
        val userLabel = when {
            displayName.isNotBlank() -> displayName
            lastUserId.isNotBlank() -> lastUserId
            else -> "--"
        }
        val statusText = when {
            hasSession -> activity.getString(R.string.kugou_status_logged_in_format, userLabel)
            sessionKey.isNotBlank() && directValidationState == KugouDirectSessionState.BLOCKED ->
                activity.getString(R.string.kugou_status_failed)
            sessionKey.isNotBlank() -> activity.getString(R.string.kugou_status_checking)
            else -> activity.getString(R.string.kugou_status_not_logged_in)
        }
        setStatusText(statusText)
        homeLoginPanel.visibility = if (hasSession) View.GONE else View.VISIBLE
        refreshQrButton.isEnabled = !hasSession
        dialogRefreshQrButton?.isEnabled = !hasSession
        logoutButton.isEnabled = sessionKey.isNotBlank()
    }

    fun resolveBaseUrl(): String {
        return ""
    }

    fun hasSession(): Boolean {
        return sessionKey.isNotBlank() &&
            lastUserId.isNotBlank() &&
            lastUserId != "0" &&
            directValidationState == KugouDirectSessionState.VALID
    }

    fun updateSessionKey(newSessionKey: String) {
        val clean = newSessionKey.trim()
        if (clean.isEmpty()) {
            return
        }
        appendRuntimeLog("kugou session update ignored reason=direct-api-pending")
    }

    private fun stopQrPolling() {
        qrPollingActive = false
        qrPollGeneration += 1
    }

    private fun startQrPolling(qrKey: String) {
        val generation = ++qrPollGeneration
        qrPollingActive = true
        uiProgressHandler.postDelayed(object : Runnable {
            override fun run() {
                if (!qrPollingActive || generation != qrPollGeneration) {
                    return
                }
                backgroundExecutor.execute {
                    val status = runCatching {
                        directAuthClient.checkQrStatus(qrKey)
                    }.onFailure { error ->
                        appendRuntimeLog("kugou qr poll exception type=${error.javaClass.simpleName}")
                        captureAuthEvent(
                            eventName = "kugou_qr_poll_failed",
                            stage = "qr_poll",
                            errorCode = "QR_POLL_EXCEPTION",
                            errorType = error.javaClass.simpleName,
                            priority = PostHogTracker.Priority.HIGH
                        )
                    }.getOrNull()
                    activity.runOnUiThread {
                        if (!qrPollingActive || generation != qrPollGeneration) {
                            return@runOnUiThread
                        }
                        when {
                            status == null -> {
                                captureAuthEvent(
                                    eventName = "kugou_qr_poll_failed",
                                    stage = "qr_poll",
                                    errorCode = "QR_POLL_EMPTY_OR_FAILED",
                                    priority = PostHogTracker.Priority.HIGH
                                )
                                uiProgressHandler.postDelayed(this, pollIntervalMs)
                            }
                            status.status == KugouDirectQrStatus.STATUS_WAITING_FOR_SCAN -> {
                                setQrText(activity.getString(R.string.kugou_qr_scan))
                                uiProgressHandler.postDelayed(this, pollIntervalMs)
                            }
                            status.status == KugouDirectQrStatus.STATUS_WAITING_FOR_CONFIRM -> {
                                setQrText(activity.getString(R.string.kugou_qr_confirm))
                                uiProgressHandler.postDelayed(this, pollIntervalMs)
                            }
                            status.isSuccess -> applyDirectLogin(status)
                            status.status == KugouDirectQrStatus.STATUS_EXPIRED -> {
                                stopQrPolling()
                                setQrText(activity.getString(R.string.kugou_qr_expired))
                                captureAuthEvent(
                                    eventName = "kugou_qr_poll_failed",
                                    stage = "qr_poll",
                                    errorCode = "QR_EXPIRED"
                                )
                            }
                            else -> uiProgressHandler.postDelayed(this, pollIntervalMs)
                        }
                    }
                }
            }
        }, pollIntervalMs)
    }

    private fun requestSmsCode() {
        val mobile = resolveAutoMobile() ?: mobileInput.text.toString().trim()
        if (mobile.length != 11 || !mobile.all { it.isDigit() }) {
            setFeedbackText(activity.getString(R.string.feedback_kugou_sms_invalid))
            return
        }
        sendSmsCodeAsync(mobile, openDialogOnSuccess = true, reason = "manual_sms")
    }

    private fun requestSmsLogin() {
        val mobile = resolveAutoMobile() ?: mobileInput.text.toString().trim()
        val code = codeInput.text.toString().trim()
        if (mobile.length != 11 || !mobile.all { it.isDigit() } || code.isEmpty()) {
            setFeedbackText(activity.getString(R.string.feedback_kugou_sms_invalid))
            return
        }
        loginByMobileAsync(mobile, code)
    }

    private fun requestLogout() {
        stopQrPolling()
        dismissLoginDialog()
        dismissSmsDialog()
        clearSessionState(clearStored = true)
        setFeedbackText(activity.getString(R.string.feedback_kugou_logged_out))
        showToast(R.string.toast_kugou_logged_out)
    }

    private fun resolveAutoMobile(): String? {
        val inputMobile = if (this::mobileInput.isInitialized) {
            mobileInput.text.toString().trim()
        } else {
            ""
        }
        if (inputMobile.length == 11 && inputMobile.all { it.isDigit() }) {
            return inputMobile
        }
        val secretMobile = BuildConfig.KUGOU_AUTO_LOGIN_MOBILE.trim()
        return if (secretMobile.length == 11 && secretMobile.all { it.isDigit() }) {
            secretMobile
        } else {
            null
        }
    }

    private fun maskMobile(mobile: String): String {
        return if (mobile.length == 11) {
            "${mobile.substring(0, 3)}****${mobile.substring(7)}"
        } else {
            mobile
        }
    }

    private fun showSmsLoginDialogAndAutoSend(mobile: String, reason: String, captureDialogEvent: Boolean) {
        ensureSmsDialogVisible(mobile, reason, captureDialogEvent)
        val now = System.currentTimeMillis()
        if (now - lastAutoSmsSentAtMs >= SMS_AUTO_COOLDOWN_MS) {
            sendSmsCodeAsync(mobile, openDialogOnSuccess = false, reason = reason)
        } else {
            smsDialogStatusText?.text = "验证码已发送至 ${maskMobile(mobile)}，请输入数字验证码"
            focusSmsCodeInputWithKeyboard()
        }
    }

    private fun sendSmsCodeAsync(mobile: String, openDialogOnSuccess: Boolean, reason: String) {
        if (smsSendInFlight) {
            return
        }
        if (!ensureWifiConnectedForNetworkRequest("kugou_send_sms", true)) {
            smsDialogStatusText?.text = "网络未连接，请连接 Wi-Fi 后点击重发"
            return
        }
        smsSendInFlight = true
        smsDialogRetryButton?.isEnabled = false
        smsDialogStatusText?.text = "正在向 ${maskMobile(mobile)} 发送验证码…"
        backgroundExecutor.execute {
            val res = runCatching { directAuthClient.sendSmsCode(mobile) }
                .getOrElse { error ->
                    com.skodamusic.app.kugou.KugouDirectSmsResult(
                        isSuccess = false,
                        message = error.message ?: error.javaClass.simpleName
                    )
                }
            activity.runOnUiThread {
                smsSendInFlight = false
                smsDialogRetryButton?.isEnabled = true
                if (activity.isFinishing || activity.isDestroyed) {
                    return@runOnUiThread
                }
                if (res.isSuccess) {
                    lastAutoSmsSentAtMs = System.currentTimeMillis()
                    setFeedbackText(activity.getString(R.string.feedback_kugou_sms_sent))
                    showToast(R.string.toast_kugou_sms_sent)
                    appendRuntimeLog("kugou direct sms sent reason=$reason mobile=${maskMobile(mobile)}")
                    if (openDialogOnSuccess) {
                        ensureSmsDialogVisible(mobile, reason, captureDialogEvent = false)
                    }
                    smsDialogStatusText?.text = "验证码已发送至 ${maskMobile(mobile)}，请输入验证码"
                    focusSmsCodeInputWithKeyboard()
                } else {
                    val msg = res.message.ifBlank { "发送失败" }
                    setFeedbackText("动作反馈：验证码发送失败（$msg）")
                    appendRuntimeLog("kugou direct sms send failed msg=$msg")
                    if (openDialogOnSuccess) {
                        ensureSmsDialogVisible(mobile, reason, captureDialogEvent = false)
                    }
                    smsDialogStatusText?.text = "发送失败：$msg（可点击重发或改用扫码）"
                }
            }
        }
    }

    private fun loginByMobileAsync(mobile: String, code: String) {
        if (smsLoginInFlight) {
            return
        }
        if (!ensureWifiConnectedForNetworkRequest("kugou_sms_login", true)) {
            smsDialogStatusText?.text = "网络未连接，请检查网络后重试"
            return
        }
        smsLoginInFlight = true
        smsDialogLoginButton?.isEnabled = false
        smsDialogStatusText?.text = "正在登录酷狗…"
        val deviceIds = directSessionStore.newPendingSession("0", "", "")
        backgroundExecutor.execute {
            val res = runCatching {
                directAuthClient.loginByMobile(
                    mobile = mobile,
                    code = code,
                    installGuid = deviceIds.installGuid,
                    installMac = deviceIds.installMac,
                    installDev = deviceIds.installDev
                )
            }.getOrElse { error ->
                KugouDirectMobileLoginResult(
                    isSuccess = false,
                    message = error.message ?: error.javaClass.simpleName
                )
            }
            activity.runOnUiThread {
                smsLoginInFlight = false
                smsDialogLoginButton?.isEnabled = true
                if (activity.isFinishing || activity.isDestroyed) {
                    return@runOnUiThread
                }
                if (res.isSuccess) {
                    applyDirectMobileLogin(res, deviceIds)
                } else {
                    val msg = res.message.ifBlank { "登录失败" }
                    smsDialogStatusText?.text = "登录失败：$msg（可修改验证码或点击重发）"
                    setFeedbackText(activity.getString(R.string.feedback_kugou_login_failed))
                    showToast(R.string.toast_kugou_failed)
                    appendRuntimeLog("kugou direct sms login failed msg=$msg")
                }
            }
        }
    }

    private fun applyDirectMobileLogin(
        result: KugouDirectMobileLoginResult,
        deviceIds: KugouDirectSessionSnapshot
    ) {
        stopQrPolling()
        val activeSession = deviceIds.copy(
            userId = result.userId,
            token = result.token,
            nickname = result.nickname,
            t1 = result.t1,
            vipType = result.vipType.ifBlank { "0" },
            savedAtMs = System.currentTimeMillis(),
            validationState = KugouDirectSessionState.VALID,
            validationReason = "sms_login_ok",
            validatedAtMs = System.currentTimeMillis()
        )
        directSessionStore.persist(activeSession)
        sessionKey = activeSession.token
        lastUserId = activeSession.userId
        displayName = activeSession.nickname
        directValidationState = activeSession.validationState
        setQrText(activity.getString(R.string.kugou_qr_success))
        refreshLoginUi()
        dismissSmsDialog()
        dismissLoginDialog()
        setFeedbackText(activity.getString(R.string.feedback_kugou_login_success))
        showToast(R.string.toast_kugou_success)
        appendRuntimeLog("kugou direct sms login success userHash=${safeHash(lastUserId)}")
        captureAuthEvent(eventName = "kugou_sms_login_success", stage = "sms_login")
        validateDirectSession(activeSession)
        onLoginSucceeded()
    }

    private fun ensureSmsDialogVisible(mobile: String, reason: String, captureDialogEvent: Boolean) {
        val existing = smsDialog
        if (existing != null && existing.isShowing) {
            return
        }
        val dialog = Dialog(activity).apply {
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(20), dpToPx(16), dpToPx(20), dpToPx(16))
        }
        val title = TextView(activity).apply {
            text = "酷狗验证码登录 (${maskMobile(mobile)})"
            textSize = 19f
        }
        val status = TextView(activity).apply {
            text = "准备向 ${maskMobile(mobile)} 发送验证码…"
            textSize = 15f
            setPadding(0, dpToPx(8), 0, dpToPx(12))
        }
        val codeBox = EditText(activity).apply {
            hint = "请输入数字验证码"
            textSize = 20f
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(8))
            isSingleLine = true
            setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10))
        }
        codeBox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                val entered = codeBox.text.toString().trim()
                if (entered.isNotEmpty()) {
                    loginByMobileAsync(mobile, entered)
                }
                true
            } else {
                false
            }
        }

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpToPx(12), 0, 0)
        }
        val loginBtn = Button(activity).apply {
            text = "登录"
        }
        val retryBtn = Button(activity).apply {
            text = "重发验证码"
        }
        val qrBtn = Button(activity).apply {
            text = "改用扫码"
        }
        val closeBtn = Button(activity).apply {
            text = "关闭"
        }

        val weightParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        btnRow.addView(loginBtn, weightParams)
        btnRow.addView(retryBtn, weightParams)
        btnRow.addView(qrBtn, weightParams)
        btnRow.addView(closeBtn, weightParams)

        root.addView(title, matchWrapParams())
        root.addView(status, matchWrapParams())
        root.addView(codeBox, matchWrapParams())
        root.addView(btnRow, matchWrapParams())

        dialog.setContentView(root)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.setOnDismissListener {
            if (smsDialog === dialog) {
                smsDialog = null
                smsDialogStatusText = null
                smsDialogCodeInput = null
                smsDialogRetryButton = null
                smsDialogLoginButton = null
            }
        }

        loginBtn.setOnClickListener {
            val entered = codeBox.text.toString().trim()
            if (entered.isEmpty()) {
                status.text = "请先输入数字验证码"
                focusSmsCodeInputWithKeyboard()
            } else {
                loginByMobileAsync(mobile, entered)
            }
        }
        retryBtn.setOnClickListener {
            sendSmsCodeAsync(mobile, openDialogOnSuccess = false, reason = "manual_retry")
        }
        qrBtn.setOnClickListener {
            dismissSmsDialog()
            ensureLoginDialogVisible("sms_fallback_qr", captureDialogEvent = false)
            requestQrLogin()
        }
        closeBtn.setOnClickListener {
            dismissSmsDialog()
        }

        smsDialog = dialog
        smsDialogStatusText = status
        smsDialogCodeInput = codeBox
        smsDialogRetryButton = retryBtn
        smsDialogLoginButton = loginBtn
        dialog.show()
        appendRuntimeLog("kugou sms login dialog shown reason=$reason")
        if (captureDialogEvent) {
            captureAuthEvent(eventName = "kugou_auth_dialog_shown", stage = reason)
        }
    }

    private fun focusSmsCodeInputWithKeyboard() {
        val edit = smsDialogCodeInput ?: return
        edit.post {
            edit.requestFocus()
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun dismissSmsDialog() {
        smsDialog?.takeIf { it.isShowing }?.dismiss()
        smsDialog = null
        smsDialogStatusText = null
        smsDialogCodeInput = null
        smsDialogRetryButton = null
        smsDialogLoginButton = null
    }

    private fun applyDirectLogin(status: KugouDirectQrStatus) {
        stopQrPolling()
        val activeSession = directSessionStore.newValidatedQrSession(
            userId = status.userId.ifBlank { "0" },
            token = status.token,
            nickname = status.nickname
        )
        directSessionStore.persist(activeSession)
        sessionKey = activeSession.token
        lastUserId = activeSession.userId
        displayName = activeSession.nickname
        directValidationState = activeSession.validationState
        setQrText(activity.getString(R.string.kugou_qr_success))
        refreshLoginUi()
        dismissLoginDialog()
        setFeedbackText(activity.getString(R.string.feedback_kugou_login_success))
        appendRuntimeLog("kugou direct qr login success userHash=${safeHash(lastUserId)} validation=background")
        captureAuthEvent(
            eventName = "kugou_qr_login_success",
            stage = "qr_poll"
        )
        validateDirectSession(activeSession)
        onLoginSucceeded()
    }

    private fun validateDirectSession(snapshot: KugouDirectSessionSnapshot) {
        val generation = ++sessionValidationGeneration
        backgroundExecutor.execute {
            val result = directSessionClient.validateQrSession(snapshot)
            activity.runOnUiThread {
                if (generation != sessionValidationGeneration) {
                    return@runOnUiThread
                }
                val validated = result.snapshot
                if (validated == null) {
                    directSessionStore.persist(
                        snapshot.copy(
                            validationState = KugouDirectSessionState.VALID,
                            validationReason = result.message.ifBlank { "session_validation_deferred" },
                            validatedAtMs = System.currentTimeMillis()
                        )
                    )
                    appendRuntimeLog("kugou direct session validation deferred reason=${result.message}")
                    captureAuthEvent(
                        eventName = "kugou_session_validation_deferred",
                        stage = result.message.ifBlank { "session_validation" }
                    )
                    return@runOnUiThread
                }
                directSessionStore.persist(validated)
                sessionKey = validated.token
                lastUserId = validated.userId
                displayName = validated.nickname
                directValidationState = validated.validationState
                setQrText(activity.getString(R.string.kugou_qr_success))
                refreshLoginUi()
                dismissLoginDialog()
                setFeedbackText(activity.getString(R.string.feedback_kugou_login_success))
                appendRuntimeLog(
                    "kugou direct session validated userHash=${safeHash(lastUserId)} reason=${validated.validationReason}"
                )
                val eventName = if (validated.validationReason.endsWith("_deferred")) {
                    "kugou_session_validation_deferred"
                } else {
                    "kugou_session_validation_success"
                }
                captureAuthEvent(
                    eventName = eventName,
                    stage = validated.validationReason.ifBlank { "session_validation" }
                )
                showToast(R.string.toast_kugou_success)
            }
        }
    }

    private fun setStatusText(text: String) {
        statusValue.text = text
        homeStatusValue.text = text
    }

    private fun setQrText(text: String) {
        qrStatusValue.text = text
        dialogQrStatusValue?.text = text
        if (qrKey.isEmpty()) {
            qrUrlValue.text = text
        }
    }

    private fun showSmsDirectPending() {
        setFeedbackText(activity.getString(R.string.feedback_kugou_sms_direct_pending))
        appendRuntimeLog("kugou direct sms login pending: RawLoginApi LoginByMobile requires AES/RSA port")
    }

    private fun loadQrRefreshResult(): QrRefreshResult {
        val qr = runCatching {
            directAuthClient.getQrCode()
        }.onFailure { error ->
            appendRuntimeLog("kugou qr refresh exception stage=qr_key type=${error.javaClass.simpleName}")
        }.getOrNull() ?: return QrRefreshResult(
            qr = null,
            bitmap = null,
            failureStage = "qr_key",
            errorCode = "QR_KEY_UNAVAILABLE"
        )
        val bitmap = runCatching {
            directAuthClient.downloadBitmap(qr.imageUrl)
        }.onFailure { error ->
            appendRuntimeLog("kugou qr refresh exception stage=qr_image type=${error.javaClass.simpleName}")
        }.getOrNull() ?: return QrRefreshResult(
            qr = qr,
            bitmap = null,
            failureStage = "qr_image",
            errorCode = "QR_IMAGE_UNAVAILABLE"
        )
        return QrRefreshResult(
            qr = qr,
            bitmap = bitmap,
            failureStage = "",
            errorCode = ""
        )
    }

    private fun handleQrRefreshFailure(result: QrRefreshResult) {
        setStatusText(activity.getString(R.string.kugou_status_failed))
        setQrText(activity.getString(R.string.kugou_qr_expired))
        setFeedbackText(activity.getString(R.string.feedback_kugou_login_failed))
        clearQrImage()
        appendRuntimeLog(
            "kugou qr refresh failed stage=${result.failureStage} code=${result.errorCode}"
        )
        captureAuthEvent(
            eventName = "kugou_qr_refresh_failed",
            stage = result.failureStage.ifBlank { "qr_refresh" },
            errorCode = result.errorCode.ifBlank { "QR_REFRESH_FAILED" },
            priority = PostHogTracker.Priority.HIGH
        )
        showToast(R.string.toast_kugou_failed)
    }

    private fun ensureLoginDialogVisible(reason: String, captureDialogEvent: Boolean) {
        val existing = loginDialog
        if (existing != null && existing.isShowing) {
            return
        }
        val dialog = Dialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(18), dpToPx(16), dpToPx(18), dpToPx(16))
        }
        val title = TextView(activity).apply {
            text = activity.getString(R.string.kugou_login_title)
            textSize = 20f
        }
        val status = TextView(activity).apply {
            text = activity.getString(R.string.kugou_qr_waiting)
            textSize = 16f
            setPadding(0, dpToPx(10), 0, dpToPx(10))
        }
        val image = ImageView(activity).apply {
            contentDescription = activity.getString(R.string.kugou_qr_image_desc)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dpToPx(240), dpToPx(240))
        }
        val refresh = Button(activity).apply {
            text = activity.getString(R.string.action_kugou_refresh_qr)
        }
        root.addView(title, matchWrapParams())
        root.addView(status, matchWrapParams())
        root.addView(image)
        root.addView(refresh, matchWrapParams())
        dialog.setContentView(root)
        dialog.setOnDismissListener {
            if (loginDialog === dialog) {
                dialogQrStatusValue = null
                dialogQrImage = null
                dialogRefreshQrButton = null
                loginDialog = null
            }
        }
        dialogQrStatusValue = status
        dialogQrImage = image
        dialogRefreshQrButton = refresh
        loginDialog = dialog
        refresh.setOnClickListener { requestQrLogin() }
        dialog.show()
        appendRuntimeLog("kugou auth dialog shown reason=$reason")
        if (captureDialogEvent) {
            captureAuthEvent(
                eventName = "kugou_auth_dialog_shown",
                stage = reason
            )
        }
    }

    private fun dismissLoginDialog() {
        loginDialog?.takeIf { it.isShowing }?.dismiss()
        loginDialog = null
        dialogQrStatusValue = null
        dialogQrImage = null
        dialogRefreshQrButton = null
    }

    private fun setRefreshButtonsEnabled(enabled: Boolean) {
        refreshQrButton.isEnabled = enabled
        dialogRefreshQrButton?.isEnabled = enabled
    }

    private fun clearQrImage() {
        qrImage.setImageDrawable(null)
        dialogQrImage?.setImageDrawable(null)
    }

    private fun setQrImageBitmap(bitmap: Bitmap) {
        qrImage.setImageBitmap(bitmap)
        dialogQrImage?.setImageBitmap(bitmap)
    }

    private fun matchWrapParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * activity.resources.displayMetrics.density).toInt()
    }

    private fun isCurrentQrRequest(generation: Int): Boolean {
        // Async QR results can outlive a refresh/logout/background transition; stale UI writes are ignored.
        return generation == qrRequestGeneration && !activity.isFinishing && !activity.isDestroyed
    }

    private fun captureAuthEvent(
        eventName: String,
        stage: String,
        errorCode: String? = null,
        errorType: String? = null,
        elapsedMs: Long? = null,
        priority: PostHogTracker.Priority = PostHogTracker.Priority.NORMAL
    ) {
        val properties = linkedMapOf<String, Any?>(
            "source" to "kugou",
            "feature" to "kugou_auth",
            "stage" to stage
        )
        if (!errorCode.isNullOrBlank()) {
            properties["error_code"] = errorCode
        }
        if (!errorType.isNullOrBlank()) {
            properties["error_type"] = errorType
        }
        if (elapsedMs != null) {
            properties["elapsed_ms"] = elapsedMs
        }
        PostHogTracker.capture(
            context = activity.applicationContext,
            eventName = eventName,
            properties = properties,
            priority = priority
        )
    }

    private fun safeHash(value: String): String {
        return KugouDirectSigner.md5(value).take(8).ifBlank { "unknown" }
    }

    private data class QrRefreshResult(
        val qr: com.skodamusic.app.kugou.KugouDirectQrCode?,
        val bitmap: Bitmap?,
        val failureStage: String,
        val errorCode: String
    )

    companion object {
        private const val SMS_AUTO_COOLDOWN_MS = 60_000L
    }
}
