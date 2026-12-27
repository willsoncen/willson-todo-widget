package cn.cen.willsontodo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class TodoTask(val id: String, val title: String, val due: String, val done: Boolean)

class AuthExpiredException : Exception("登录已过期")

/** auth-gate 会话令牌：Android Keystore AES-GCM 加密后存 SharedPreferences，明文不落盘。 */
object SecureStore {
    private const val PREFS = "secure_store"
    private const val KEY_ALIAS = "willson_todo_session_key"
    private const val PREF_TOKEN = "session_token_enc"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun saveToken(context: Context, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val packed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(PREF_TOKEN, packed).apply()
    }

    fun token(context: Context): String? {
        val packed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_TOKEN, null) ?: return null
        return try {
            val (ivB64, ctB64) = packed.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(PREF_TOKEN).apply()
    }
}

object TodoApi {
    private const val AUTH_BASE = "https://auth.arm.202237.xyz"
    private const val TODO_BASE = "https://calendar.arm.202237.xyz/auth/todo"

    private data class Resp(val code: Int, val body: String, val setCookies: List<String>)

    private fun request(
        url: String,
        method: String = "GET",
        jsonBody: String? = null,
        cookieToken: String? = null
    ): Resp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "WillsonTodo-Android/1.0")
            if (cookieToken != null) {
                setRequestProperty("Cookie", "arm_gate_session=$cookieToken")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (jsonBody != null) {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        val cookies = conn.headerFields.entries
            .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
            .flatMap { it.value }
        conn.disconnect()
        return Resp(code, body, cookies)
    }

    private fun extractError(body: String, code: Int, fallback: String): String {
        val msg = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
        return if (msg.isNotBlank()) msg else "$fallback ($code)"
    }

    private fun extractSessionCookie(setCookies: List<String>): String? {
        val cookie = setCookies.firstOrNull { it.trimStart().startsWith("arm_gate_session=") } ?: return null
        return cookie.substringAfter("arm_gate_session=").substringBefore(";")
    }

    /**
     * 保存服务端轮换下发的新会话 Cookie。auth-gate 每日轮换 token，
     * 不接住新值的话旧 token 过宽限期后 App 会天天 401 掉登录。
     * 空值（服务端清 Cookie）不保存，避免把有效会话覆盖成空。
     */
    private fun saveRotatedCookie(context: Context, r: Resp) {
        val rotated = extractSessionCookie(r.setCookies)?.trim()
        if (!rotated.isNullOrBlank() && rotated != SecureStore.token(context)) {
            SecureStore.saveToken(context, rotated)
        }
    }

    // ---- 手机确认登录（复用 auth-gate 现有流程）----
    data class LoginRequest(val id: String, val secret: String, val code: String)

    fun startLogin(): LoginRequest {
        val r = request("$AUTH_BASE/api/auth/qr/start", "POST", "{}")
        if (r.code != 200) throw Exception("发起登录失败 (${r.code})")
        val o = JSONObject(r.body)
        return LoginRequest(o.getString("id"), o.getString("secret"), o.getString("code"))
    }

    /** 返回会话令牌；仍在等待确认时返回 null；过期抛异常。 */
    fun pollLogin(req: LoginRequest): String? {
        val q = "id=${URLEncoder.encode(req.id, "UTF-8")}&secret=${URLEncoder.encode(req.secret, "UTF-8")}"
        val r = request("$AUTH_BASE/api/auth/qr/status?$q")
        if (r.code != 200) throw Exception("登录状态查询失败 (${r.code})")
        val o = JSONObject(r.body)
        return when (o.optString("status")) {
            "pending" -> null
            "approved" -> extractSessionCookie(r.setCookies)
                ?: throw Exception("已确认但未收到会话，请重试")
            else -> throw Exception("登录请求已过期，请重新发起")
        }
    }

    // ---- 设备密钥身份（EC P-256 登记 / 签名重登 / 签名批准浏览器）----
    data class RegisteredDevice(val deviceId: String, val fingerprint: String, val name: String)

    fun registerDevice(context: Context, name: String, publicKeySpkiB64: String): RegisteredDevice {
        val token = SecureStore.token(context) ?: throw AuthExpiredException()
        val body = JSONObject()
            .put("name", name)
            .put("public_key", publicKeySpkiB64)
            .put("platform", "android")
            .toString()
        val r = request("$AUTH_BASE/api/auth/devices/register", "POST", body, token)
        if (r.code == 401 || r.code == 302 || r.code == 303) {
            SecureStore.clear(context)
            throw AuthExpiredException()
        }
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "登记设备失败"))
        saveRotatedCookie(context, r)
        val o = JSONObject(r.body)
        return RegisteredDevice(
            deviceId = o.getString("device_id"),
            fingerprint = o.optString("fingerprint"),
            name = o.optString("name", name)
        )
    }

    private fun requestDeviceChallenge(deviceId: String, purpose: String): String {
        val body = JSONObject()
            .put("device_id", deviceId)
            .put("purpose", purpose)
            .toString()
        val r = request("$AUTH_BASE/api/auth/devices/challenge", "POST", body)
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "获取挑战失败"))
        return JSONObject(r.body).getString("nonce")
    }

    /** 使用设备私钥签名重登，返回新会话令牌（由调用方存入 SecureStore）。 */
    fun deviceLogin(deviceId: String): String {
        val nonce = requestDeviceChallenge(deviceId, "login")
        val signature = DeviceKey.sign("willson-device-login:$deviceId:$nonce")
        val body = JSONObject()
            .put("device_id", deviceId)
            .put("nonce", nonce)
            .put("signature", signature)
            .toString()
        val r = request("$AUTH_BASE/api/auth/devices/login", "POST", body)
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "设备签名登录失败"))
        return extractSessionCookie(r.setCookies)
            ?: throw Exception("登录成功但未收到会话，请重试")
    }

    /** 使用设备私钥签名批准浏览器 pending 登录确认码。 */
    fun approveBrowserLogin(deviceId: String, code: String) {
        val cleanCode = code.trim()
        val nonce = requestDeviceChallenge(deviceId, "approve")
        val signature = DeviceKey.sign("willson-device-approve:$deviceId:$cleanCode:$nonce")
        val body = JSONObject()
            .put("device_id", deviceId)
            .put("code", cleanCode)
            .put("nonce", nonce)
            .put("signature", signature)
            .toString()
        val r = request("$AUTH_BASE/api/auth/devices/approve", "POST", body)
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "签名批准失败"))
    }

    /** redeem 发起方信息（服务端按 nonce 记录的浏览器 IP/UA/是否陌生网络）。 */
    data class RedeemInfo(
        val ip: String,
        val ua: String,
        /** true=陌生网络，false=常用网络，null=服务端未给出判断 */
        val stranger: Boolean?,
        val code: String
    )

    /**
     * 拉 redeem 请求来源，供确认弹窗展示。nonce 本身即凭据（与 redeem/complete
     * 一致，不带会话 Cookie）。接口未上线/请求已过期时抛异常，调用方按
     * 「来源未知」警告展示，绝不因此跳过确认。
     */
    fun redeemInfo(nonce: String): RedeemInfo {
        val q = URLEncoder.encode(nonce, "UTF-8")
        val r = request("$AUTH_BASE/api/auth/devices/redeem/info?nonce=$q")
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "获取请求来源失败"))
        val o = JSONObject(r.body)
        // 字段名容错：服务端并行开发中，兼容几种常见命名
        val stranger = when {
            o.has("stranger") && !o.isNull("stranger") -> o.optBoolean("stranger")
            o.has("is_stranger") && !o.isNull("is_stranger") -> o.optBoolean("is_stranger")
            o.has("known_network") && !o.isNull("known_network") -> !o.optBoolean("known_network")
            else -> null
        }
        return RedeemInfo(
            ip = o.optString("ip"),
            ua = o.optString("ua").ifBlank { o.optString("user_agent") }
                .ifBlank { o.optString("browser") },
            stranger = stranger,
            code = o.optString("code").ifBlank { o.optString("confirm_code") }
        )
    }

    /** 浏览器 Deep Link 唤起：签名 nonce 完成 redeem，浏览器轮询换 Cookie。调用方必须先经用户确认+生物识别。 */
    fun redeemBrowser(deviceId: String, nonce: String) {
        val signature = DeviceKey.sign("willson-device-redeem:$deviceId:$nonce")
        val body = JSONObject().put("device_id", deviceId).put("nonce", nonce)
            .put("signature", signature).toString()
        val r = request("$AUTH_BASE/api/auth/devices/redeem/complete", "POST", body)
        if (r.code !in 200..299) throw Exception(extractError(r.body, r.code, "设备认证失败"))
    }

    // ---- 待办 API（与 PWA 同源）----
    private fun authed(context: Context, path: String, method: String = "GET", body: String? = null): JSONObject {
        val token = SecureStore.token(context) ?: throw AuthExpiredException()
        val r = request("$TODO_BASE$path", method, body, token)
        if (r.code == 401 || r.code == 302 || r.code == 303) {
            SecureStore.clear(context)
            throw AuthExpiredException()
        }
        if (r.code !in 200..299) throw Exception("请求失败 (${r.code})")
        saveRotatedCookie(context, r)
        return JSONObject(r.body.ifBlank { "{}" })
    }

    fun todayTasks(context: Context): List<TodoTask> {
        val o = authed(context, "/api/tasks?include_done=1")
        val arr: JSONArray = o.optJSONArray("tasks") ?: JSONArray()
        val today = LocalDate.now().toString()
        val all = (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            TodoTask(
                id = t.optString("id"),
                title = t.optString("title"),
                due = t.optString("due"),
                done = t.optBoolean("done")
            )
        }
        return all.filter { !it.done && it.due.isNotEmpty() && it.due <= today }
            .sortedBy { it.due }
    }

    fun complete(context: Context, id: String) {
        authed(context, "/api/tasks/${URLEncoder.encode(id, "UTF-8")}/complete", "POST", "{}")
    }

    fun addToday(context: Context, title: String) {
        val body = JSONObject()
            .put("title", title)
            .put("due", LocalDate.now().toString())
            .toString()
        authed(context, "/api/tasks", "POST", body)
    }
}
