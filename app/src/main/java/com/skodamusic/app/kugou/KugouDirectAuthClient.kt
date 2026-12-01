package com.skodamusic.app.kugou

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class KugouDirectQrCode(
    val key: String,
    val imageUrl: String
)

data class KugouDirectQrStatus(
    val status: Int,
    val userId: String,
    val nickname: String,
    val token: String
) {
    val isSuccess: Boolean
        get() = status == STATUS_SUCCESS && token.isNotBlank() && userId.isNotBlank() && userId != "0"

    companion object {
        const val STATUS_EXPIRED = 0
        const val STATUS_WAITING_FOR_SCAN = 1
        const val STATUS_WAITING_FOR_CONFIRM = 2
        const val STATUS_SUCCESS = 4
    }
}

data class KugouDirectSmsResult(
    val isSuccess: Boolean,
    val errorCode: Int = 0,
    val message: String = ""
)

data class KugouDirectMobileLoginResult(
    val isSuccess: Boolean,
    val userId: String = "",
    val nickname: String = "",
    val token: String = "",
    val t1: String = "",
    val vipType: String = "",
    val errorCode: Int = 0,
    val message: String = ""
)

class KugouDirectAuthClient(
    private val log: (String) -> Unit
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6000L, TimeUnit.MILLISECONDS)
        .readTimeout(10000L, TimeUnit.MILLISECONDS)
        .build()

    fun getQrCode(): KugouDirectQrCode? {
        val params = linkedMapOf(
            "appid" to "1001",
            "clientver" to "11040",
            "type" to "1",
            "plat" to "4",
            "srcappid" to "2919",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=3116&"
        )
        val json = executeGet(WEB_HOST, "/v2/qrcode", params, "kugou direct qr key") ?: return null
        val data = responseData(json)
        val key = data.optString("qrcode").trim()
        val imageUrl = data.optString("qrcode_img").trim()
        if (key.isEmpty() || imageUrl.isEmpty()) {
            log("kugou direct qr key missing fields")
            return null
        }
        return KugouDirectQrCode(key = key, imageUrl = imageUrl)
    }

    fun checkQrStatus(key: String): KugouDirectQrStatus? {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty()) {
            return null
        }
        val params = linkedMapOf(
            "plat" to "4",
            "appid" to KugouDirectSigner.APP_ID,
            "srcappid" to "2919",
            "qrcode" to cleanKey
        )
        val json = executeGet(WEB_HOST, "/v2/get_userinfo_qrcode", params, "kugou direct qr check")
            ?: return null
        val data = responseData(json)
        return KugouDirectQrStatus(
            status = data.optInt("status", json.optInt("status", -1)),
            userId = data.optString("userid").trim(),
            nickname = data.optString("nickname").trim(),
            token = data.optString("token").trim()
        )
    }

    fun downloadBitmap(url: String): Bitmap? {
        val clean = url.trim()
        decodeEmbeddedBitmap(clean)?.let { return it }
        val normalizedUrl = normalizeImageUrl(clean)
        if (normalizedUrl.isNullOrBlank()) {
            log("kugou direct qr image unsupported ref kind=${imageRefKind(clean)}")
            return null
        }
        return runCatching {
            val request = Request.Builder()
                .url(normalizedUrl)
                .header("User-Agent", KugouDirectSigner.USER_AGENT)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    log("kugou direct qr image http=${response.code()}")
                    return null
                }
                response.body()?.byteStream()?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }.onFailure { error ->
            log("kugou direct qr image failed ${error.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun normalizeImageUrl(value: String): String? {
        return when {
            value.startsWith("https://") || value.startsWith("http://") -> value
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> "$WEB_HOST$value"
            value.contains("://") -> null
            value.contains(".") && !value.contains(" ") -> "https://$value"
            else -> null
        }
    }

    private fun decodeEmbeddedBitmap(value: String): Bitmap? {
        if (!value.startsWith("data:image")) {
            return null
        }
        val payload = value.substringAfter(',', missingDelimiterValue = "").trim()
        if (payload.isEmpty()) {
            return null
        }
        return runCatching {
            val bytes = Base64.decode(payload, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.onFailure { error ->
            log("kugou direct qr image data decode failed ${error.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun imageRefKind(value: String): String {
        return when {
            value.isBlank() -> "empty"
            value.startsWith("data:image") -> "data-image"
            value.startsWith("//") -> "protocol-relative"
            value.startsWith("/") -> "relative-path"
            value.contains("://") -> "unsupported-scheme"
            else -> "unknown"
        }
    }

    private fun executeGet(
        baseUrl: String,
        path: String,
        params: Map<String, String>,
        label: String
    ): JSONObject? {
        val signedParams = signedParams(params)
        val request = Request.Builder()
            .url("$baseUrl$path?${queryString(signedParams)}")
            .header("Accept", "application/json")
            .header("User-Agent", KugouDirectSigner.USER_AGENT)
            .header("dfid", signedParams["dfid"].orEmpty())
            .header("mid", signedParams["mid"].orEmpty())
            .header("clienttime", signedParams["clienttime"].orEmpty())
            .header("kg-rc", "1")
            .header("kg-thash", "5d816a0")
            .header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                val payload = response.body()?.string().orEmpty()
                if (!response.isSuccessful) {
                    log("$label http=${response.code()}")
                    return null
                }
                JSONObject(payload)
            }
        }.onFailure { error ->
            log("$label failed ${error.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun signedParams(params: Map<String, String>): LinkedHashMap<String, String> {
        val clientTimeSeconds = System.currentTimeMillis() / 1000L
        val merged = KugouDirectSigner.withDefaultParams(params, clientTimeSeconds)
        merged["signature"] = KugouDirectSigner.calcWebQrSignature(merged)
        return merged
    }

    private fun responseData(json: JSONObject): JSONObject {
        val status = json.optInt("status", -1)
        val data = json.opt("data")
        return if (status == 1 && data is JSONObject) data else json
    }

    private fun queryString(params: Map<String, String>): String {
        return params.entries.joinToString("&") { (key, value) ->
            "${urlEncode(key)}=${urlEncode(value)}"
        }
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
    }

    fun sendSmsCode(mobile: String): KugouDirectSmsResult {
        val cleanMobile = mobile.trim()
        if (cleanMobile.length != 11 || !cleanMobile.all { it.isDigit() }) {
            return KugouDirectSmsResult(isSuccess = false, message = "请输入 11 位手机号")
        }
        val body = JSONObject()
            .put("businessid", 5)
            .put("mobile", cleanMobile)
            .put("plat", 3)
            .toString()
        val json = executePost(
            baseUrl = LOGIN_HOST,
            path = "/v7/send_mobile_code",
            body = body,
            router = LOGIN_ROUTER,
            extraHeaders = emptyMap(),
            label = "kugou direct send sms"
        ) ?: return KugouDirectSmsResult(isSuccess = false, message = "发送验证码网络失败")
        val status = json.optInt("status", -1)
        val errorCode = json.optInt("error_code", 0)
        if (status == 1) {
            return KugouDirectSmsResult(isSuccess = true)
        }
        val errMsg = json.optString("error").ifBlank { json.optString("msg") }.ifBlank { "error_code=$errorCode" }
        log("kugou direct send sms rejected status=$status code=$errorCode msg=$errMsg")
        return KugouDirectSmsResult(isSuccess = false, errorCode = errorCode, message = errMsg)
    }

    fun loginByMobile(
        mobile: String,
        code: String,
        installGuid: String,
        installMac: String,
        installDev: String
    ): KugouDirectMobileLoginResult {
        val cleanMobile = mobile.trim()
        val cleanCode = code.trim()
        if (cleanMobile.length != 11 || cleanCode.isEmpty()) {
            return KugouDirectMobileLoginResult(isSuccess = false, message = "请输入手机号和验证码")
        }
        val dateTime = System.currentTimeMillis()
        val t1Enc = KugouDirectCrypto.aesEncrypt("|$dateTime", LITE_T1_KEY, LITE_T1_IV).encrypted
        val t2Raw = "$installGuid|$T2_FIXED_HASH|$installMac|$installDev|$dateTime"
        val t2Enc = KugouDirectCrypto.aesEncrypt(t2Raw, LITE_T2_KEY, LITE_T2_IV).encrypted

        val aesJson = JSONObject()
            .put("mobile", cleanMobile)
            .put("code", cleanCode)
            .toString()
        val aesPayload = KugouDirectCrypto.aesEncrypt(aesJson)
        val pkJson = JSONObject()
            .put("clienttime_ms", dateTime)
            .put("key", aesPayload.key)
            .toString()
        val pk = KugouDirectCrypto.rsaEncryptNoPadding(pkJson).uppercase(Locale.US)
        val maskedMobile = "${cleanMobile.substring(0, 2)}*****${cleanMobile.substring(10, 11)}"

        val body = JSONObject()
            .put("plat", 1)
            .put("support_multi", 1)
            .put("t1", t1Enc)
            .put("t2", t2Enc)
            .put("clienttime_ms", dateTime)
            .put("mobile", maskedMobile)
            .put("key", KugouDirectSigner.calcLoginKey(dateTime))
            .put("pk", pk)
            .put("params", aesPayload.encrypted)
            .put("dfid", "-")
            .put("dev", installDev)
            .put("gitversion", "5f0b7c4")
            .toString()

        val rawJson = executePost(
            baseUrl = LOGIN_RETRY_HOST,
            path = "/v7/login_by_verifycode",
            body = body,
            router = LOGIN_ROUTER,
            extraHeaders = mapOf("support-calm" to "1"),
            label = "kugou direct sms login"
        ) ?: return KugouDirectMobileLoginResult(isSuccess = false, message = "验证码登录网络失败")

        val merged = decryptLoginResponse(rawJson, aesPayload.key)
        val status = merged.optInt("status", -1)
        val errorCode = merged.optInt("error_code", 0)
        val data = responseData(merged)
        val token = data.optString("token").trim()
        val userId = data.optString("userid").trim()
        if (status != 1 || token.isEmpty() || userId.isEmpty() || userId == "0") {
            val errMsg = merged.optString("error").ifBlank { merged.optString("msg") }.ifBlank { "error_code=$errorCode" }
            log("kugou direct sms login rejected status=$status code=$errorCode msg=$errMsg")
            return KugouDirectMobileLoginResult(isSuccess = false, errorCode = errorCode, message = errMsg)
        }
        val nickname = data.optString("nickname").trim()
            .ifBlank { data.optString("username").trim() }
        val t1 = data.optString("t1").trim()
        val vipType = data.optString("is_vip").trim()
        return KugouDirectMobileLoginResult(
            isSuccess = true,
            userId = userId,
            nickname = nickname,
            token = token,
            t1 = t1,
            vipType = vipType
        )
    }

    private fun decryptLoginResponse(json: JSONObject, aesKey: String): JSONObject {
        val status = json.optInt("status", -1)
        val data = json.optJSONObject("data") ?: return json
        val secuParams = data.optString("secu_params").trim()
        if (status != 1 || secuParams.isEmpty()) {
            return json
        }
        return runCatching {
            val decrypted = JSONObject(KugouDirectCrypto.aesDecrypt(secuParams, aesKey))
            val keys = decrypted.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                data.put(key, decrypted.opt(key))
            }
            json
        }.onFailure { error ->
            log("kugou direct sms decrypt failed ${error.javaClass.simpleName}")
        }.getOrDefault(json)
    }

    private fun executePost(
        baseUrl: String,
        path: String,
        body: String,
        router: String,
        extraHeaders: Map<String, String>,
        label: String
    ): JSONObject? {
        val clientTimeSeconds = System.currentTimeMillis() / 1000L
        val signedParams = KugouDirectSigner.withDefaultParams(emptyMap(), clientTimeSeconds)
        signedParams["signature"] = KugouDirectSigner.calcPostSignature(signedParams, body)
        val builder = Request.Builder()
            .url("$baseUrl$path?${queryString(signedParams)}")
            .post(RequestBody.create(JSON_MEDIA_TYPE, body))
            .header("Accept", "application/json")
            .header("User-Agent", KugouDirectSigner.USER_AGENT)
            .header("x-router", router)
            .header("dfid", signedParams["dfid"].orEmpty())
            .header("mid", signedParams["mid"].orEmpty())
            .header("clienttime", signedParams["clienttime"].orEmpty())
            .header("kg-rc", "1")
            .header("kg-thash", "5d816a0")
            .header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
        for ((k, v) in extraHeaders) {
            builder.header(k, v)
        }
        return runCatching {
            httpClient.newCall(builder.build()).execute().use { response ->
                val payload = response.body()?.string().orEmpty()
                if (!response.isSuccessful) {
                    log("$label http=${response.code()}")
                    return null
                }
                JSONObject(payload)
            }
        }.onFailure { error ->
            log("$label failed ${error.javaClass.simpleName}")
        }.getOrNull()
    }

    companion object {
        private const val WEB_HOST = "https://login-user.kugou.com"
        private const val LOGIN_HOST = "http://login.user.kugou.com"
        private const val LOGIN_RETRY_HOST = "https://loginserviceretry.kugou.com"
        private const val LOGIN_ROUTER = "login.user.kugou.com"
        private const val LITE_T1_KEY = "5e4ef500e9597fe004bd09a46d8add98"
        private const val LITE_T1_IV = "04bd09a46d8add98"
        private const val LITE_T2_KEY = "fd14b35e3f81af3817a20ae7adae7020"
        private const val LITE_T2_IV = "17a20ae7adae7020"
        private const val T2_FIXED_HASH = "0f607264fc6318a92b9e13c65db7cd3c"
        private val JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8")
    }
}
