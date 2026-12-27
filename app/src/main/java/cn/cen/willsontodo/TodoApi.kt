package cn.cen.willsontodo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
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

data class TodoTask(
    val id: String,
    val title: String,
    val due: String,
    val done: Boolean,
    val domain: String = "inbox",
    val priority: String = "normal",
    val createdAt: String = "",
    val completedAt: String = "",
    // v9 三件套契约字段（服务端未上线时缺失为空串，客户端容错不崩）
    val deletedAt: String = "",
    val remindAt: String = "",
    val repeatRule: String = ""
) {
    val isDeleted: Boolean get() = deletedAt.isNotBlank()
    val normalizedRepeat: String
        get() = repeatRule.trim().lowercase().takeIf { it in setOf("daily", "weekly", "monthly") } ?: ""
    fun normalizedDomain(): String {
        val d = domain.trim().lowercase()
        return when {
            d == "life" || d == "family" -> "life"
            d == "work" || d == "career" || d == "daily" -> "work"
            d == "learning" || d == "study" -> "learning"
            else -> "inbox"
        }
    }
}

class AuthExpiredException : Exception("登录已过期")

/** auth-gate 会话令牌：Android Keystore AES-GCM 加密后存 SharedPreferences，明文不落盘。 */
object SecureStore {
    private const val PREFS = "secure_store"
    private const val KEY_ALIAS = "willson_todo_session_key"
    private const val PREF_TOKEN = "session_token_enc"
    private const val PREF_PENDING_LOGIN = "pending_login_enc"
    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun existingKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            ks.getKey(KEY_ALIAS, null) as? SecretKey
        } catch (_: Exception) {
            null
        }
    }

    private fun loadOrCreateKey(forceRecreate: Boolean = false): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (forceRecreate) {
            try {
                if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
            } catch (_: Exception) {
                // 忽略旧条目删除异常，继续重建
            }
        } else {
            try {
                (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            } catch (_: Exception) {
                try { ks.deleteEntry(KEY_ALIAS) } catch (_: Exception) {}
            }
        }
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

    private fun encrypt(plain: String): String {
        fun doEncrypt(secretKey: SecretKey): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ct, Base64.NO_WRAP)
        }
        return try {
            doEncrypt(loadOrCreateKey(forceRecreate = false))
        } catch (_: Exception) {
            // Keystore 条目偶发失效/损坏时重建一次再加密
            doEncrypt(loadOrCreateKey(forceRecreate = true))
        }
    }

    private fun decrypt(packed: String): String? {
        return try {
            val parts = packed.split(":", limit = 2)
            if (parts.size != 2) return null
            val secretKey = existingKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, secretKey,
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun saveToken(context: Context, token: String) {
        val clean = token.trim()
        require(clean.isNotEmpty()) { "会话令牌为空" }
        synchronized(lock) {
            val packed = encrypt(clean)
            if (!prefs(context).edit().putString(PREF_TOKEN, packed).commit()) {
                throw IllegalStateException("保存会话失败")
            }
        }
    }

    /** 原子落盘新会话令牌并清除待确认登录记录，避免切后台/杀进程导致状态不一致。 */
    fun saveTokenAndClearPending(context: Context, token: String) {
        val clean = token.trim()
        require(clean.isNotEmpty()) { "会话令牌为空" }
        synchronized(lock) {
            val packed = encrypt(clean)
            val ok = prefs(context).edit()
                .putString(PREF_TOKEN, packed)
                .remove(PREF_PENDING_LOGIN)
                .commit()
            if (!ok) throw IllegalStateException("保存会话失败")
        }
    }

    fun token(context: Context): String? {
        synchronized(lock) {
            val packed = prefs(context).getString(PREF_TOKEN, null) ?: return null
            return decrypt(packed)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove(PREF_TOKEN).commit()
        }
    }

    /** 仅当当前保存的令牌仍等于 expectedToken 时清理，防止旧请求的 401/302 误删刚登录的新令牌。 */
    fun clearIfMatches(context: Context, expectedToken: String) {
        synchronized(lock) {
            if (token(context) == expectedToken) {
                prefs(context).edit().remove(PREF_TOKEN).commit()
            }
        }
    }

    /** 加密持久化进行中的手机确认登录请求（含 poll_secret），切微信期间被杀进程后回 App 仍可赎回。 */
    fun savePendingLogin(context: Context, req: TodoApi.LoginRequest) {
        synchronized(lock) {
            val json = JSONObject()
                .put("id", req.id)
                .put("secret", req.secret)
                .put("code", req.code)
                .put("expires_at", req.expiresAtMs)
                .toString()
            val packed = encrypt(json)
            prefs(context).edit().putString(PREF_PENDING_LOGIN, packed).commit()
        }
    }

    fun pendingLogin(context: Context): TodoApi.LoginRequest? {
        synchronized(lock) {
            val packed = prefs(context).getString(PREF_PENDING_LOGIN, null) ?: return null
            val raw = decrypt(packed) ?: run {
                prefs(context).edit().remove(PREF_PENDING_LOGIN).apply()
                return null
            }
            return try {
                val o = JSONObject(raw)
                val id = o.optString("id")
                val secret = o.optString("secret")
                val code = o.optString("code")
                val expiresAt = o.optLong("expires_at", 0L)
                if (id.isBlank() || secret.isBlank() || code.isBlank()) {
                    prefs(context).edit().remove(PREF_PENDING_LOGIN).apply()
                    null
                } else {
                    TodoApi.LoginRequest(id, secret, code, expiresAt)
                }
            } catch (_: Exception) {
                prefs(context).edit().remove(PREF_PENDING_LOGIN).apply()
                null
            }
        }
    }

    fun clearPendingLogin(context: Context, expectedId: String? = null) {
        synchronized(lock) {
            if (expectedId != null) {
                val cur = pendingLogin(context)
                if (cur != null && cur.id != expectedId) return
            }
            prefs(context).edit().remove(PREF_PENDING_LOGIN).commit()
        }
    }
}

object TodoApi {
    private const val AUTH_BASE = "https://auth.arm.202237.xyz"
    private const val TODO_BASE = "https://calendar.arm.202237.xyz/auth/todo"
    private val SET_COOKIE_SESSION_REGEX = Regex("(?:^|,\\s*)arm_gate_session=([^;,\\s]+)")
    private val pollLock = Any()

    private data class Resp(val code: Int, val body: String, val setCookies: List<String>)

    private fun request(
        url: String,
        method: String = "GET",
        jsonBody: String? = null,
        cookieToken: String? = null,
        connectTimeoutMs: Int = 10000,
        readTimeoutMs: Int = 15000
    ): Resp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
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
        return try {
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val cookies = conn.headerFields.entries
                .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                .flatMap { it.value.orEmpty() }
            Resp(code, body, cookies)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractError(body: String, code: Int, fallback: String): String {
        val msg = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
        return if (msg.isNotBlank()) msg else "$fallback ($code)"
    }

    /**
     * 从多条 Set-Cookie（如 arm_gate_session + auth_hint）中提取非空 arm_gate_session 值；
     * 兼容多头乱序、代理按逗号合并以及前置清空 Cookie（arm_gate_session=; Max-Age=0）。
     */
    internal fun extractSessionCookie(setCookies: List<String>): String? {
        var found: String? = null
        for (raw in setCookies) {
            for (m in SET_COOKIE_SESSION_REGEX.findAll(raw.trimStart())) {
                val value = m.groupValues[1].trim()
                if (value.isNotEmpty()) {
                    found = value
                }
            }
        }
        return found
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
    data class LoginRequest(
        val id: String,
        val secret: String,
        val code: String,
        val expiresAtMs: Long = System.currentTimeMillis() + 120_000L
    )

    sealed interface PollResult {
        data object Pending : PollResult
        data class Approved(val token: String) : PollResult
        data object AlreadyLoggedIn : PollResult
        data object Expired : PollResult
    }

    fun startLogin(): LoginRequest {
        val r = request("$AUTH_BASE/api/auth/qr/start", "POST", "{}")
        if (r.code != 200) throw Exception(extractError(r.body, r.code, "发起登录失败"))
        val o = JSONObject(r.body)
        val secret = o.optString("poll_secret").ifBlank { o.getString("secret") }
        val expiresInSec = o.optLong("expires_in", 120L).coerceIn(30L, 600L)
        return LoginRequest(
            id = o.getString("id"),
            secret = secret,
            code = o.getString("code"),
            expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L
        )
    }

    /** 发起手机确认登录并立刻落盘待确认凭据，防止切后台期间 Activity 销毁丢失。 */
    fun startAndSaveLogin(context: Context): LoginRequest {
        val req = startLogin()
        SecureStore.savePendingLogin(context.applicationContext, req)
        return req
    }

    /**
     * 查询一次手机确认状态（POST JSON 携带 id + poll_secret/secret）。
     * 瞬态网络/5xx 抛 IOException 供调用方重试；expired/used 返回 Expired。
     */
    fun pollLogin(req: LoginRequest): PollResult {
        val body = JSONObject()
            .put("id", req.id)
            .put("poll_secret", req.secret)
            .put("secret", req.secret)
            .toString()
        val r = request(
            url = "$AUTH_BASE/api/auth/qr/status",
            method = "POST",
            jsonBody = body,
            connectTimeoutMs = 6000,
            readTimeoutMs = 8000
        )
        if (r.code != 200) throw IOException(extractError(r.body, r.code, "登录状态查询失败"))
        val o = JSONObject(r.body)
        return when (o.optString("status")) {
            "pending" -> PollResult.Pending
            "approved" -> {
                val token = extractSessionCookie(r.setCookies)
                    ?: throw IllegalStateException("已确认但未收到会话，请重试")
                PollResult.Approved(token)
            }
            "expired", "used" -> PollResult.Expired
            else -> throw IOException("登录状态响应异常：${o.optString("status")}")
        }
    }

    /**
     * 串行查询并立即原子落盘会话：qr/status 在服务端为一次性消费，
     * 串行加锁防止并发竞争；拿到 token 后在返回前同步落盘，即使调用协程随后被取消也不丢登录态。
     */
    fun pollAndSaveLogin(context: Context, req: LoginRequest): PollResult {
        val appCtx = context.applicationContext
        synchronized(pollLock) {
            if (SecureStore.token(appCtx) != null) {
                SecureStore.clearPendingLogin(appCtx)
                return PollResult.AlreadyLoggedIn
            }
            val res = pollLogin(req)
            when (res) {
                is PollResult.Approved -> SecureStore.saveTokenAndClearPending(appCtx, res.token)
                PollResult.Expired -> SecureStore.clearPendingLogin(appCtx, req.id)
                PollResult.Pending, PollResult.AlreadyLoggedIn -> Unit
            }
            return res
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
            SecureStore.clearIfMatches(context, token)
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
    /** 带状态码的请求结果，供 v9 新接口多端点容错（404/405 时换下一条）。 */
    private data class AuthedResp(val code: Int, val json: JSONObject)

    private fun authedRaw(context: Context, path: String, method: String = "GET", body: String? = null): AuthedResp {
        val token = SecureStore.token(context) ?: throw AuthExpiredException()
        val r = request("$TODO_BASE$path", method, body, token)
        if (r.code == 401 || r.code == 302 || r.code == 303) {
            SecureStore.clearIfMatches(context, token)
            throw AuthExpiredException()
        }
        saveRotatedCookie(context, r)
        val json = try { JSONObject(r.body.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        return AuthedResp(r.code, json)
    }

    private fun authed(context: Context, path: String, method: String = "GET", body: String? = null): JSONObject {
        val r = authedRaw(context, path, method, body)
        if (r.code !in 200..299) throw Exception("请求失败 (${r.code})")
        return r.json
    }

    /** 可空字符串字段容错：缺失 / JSON null / 字面 "null" 都归一为空串。 */
    private fun optClean(t: JSONObject, key: String): String {
        if (!t.has(key) || t.isNull(key)) return ""
        val v = t.optString(key).trim()
        return if (v.equals("null", ignoreCase = true)) "" else v
    }

    private fun parseTask(t: JSONObject): TodoTask = TodoTask(
        id = t.optString("id"),
        title = t.optString("title").ifBlank { t.optString("text") },
        due = optClean(t, "due"),
        done = t.optBoolean("done") || t.optString("status") == "done",
        domain = t.optString("domain", "inbox").ifBlank { "inbox" },
        priority = t.optString("priority", "normal").ifBlank { "normal" },
        createdAt = optClean(t, "created_at"),
        completedAt = optClean(t, "completed_at"),
        deletedAt = optClean(t, "deleted_at"),
        remindAt = optClean(t, "remind_at"),
        repeatRule = optClean(t, "repeat_rule")
    )

    private fun parseTaskList(o: JSONObject): List<TodoTask> {
        val arr: JSONArray = o.optJSONArray("tasks") ?: o.optJSONArray("trash")
            ?: o.optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { parseTask(it) }
        }
    }

    fun allTasks(context: Context, includeDone: Boolean = true): List<TodoTask> {
        val flag = if (includeDone) "1" else "0"
        val o = authed(context, "/api/tasks?include_done=$flag")
        // 软删任务不进主列表（服务端若混在列表里也滤掉）
        return parseTaskList(o).filter { !it.isDeleted }
    }

    /**
     * 回收站列表。服务端接口并行开发中，按约定顺序容错尝试：
     * include_deleted 查询 → /api/tasks/trash → deleted=1。
     * 全部失败/未上线时返回空列表（不崩，界面显示空回收站）。
     */
    fun trashTasks(context: Context): List<TodoTask> {
        val attempts = listOf(
            "/api/tasks?include_done=1&include_deleted=1",
            "/api/tasks/trash",
            "/api/tasks?include_done=1&deleted=1"
        )
        for (path in attempts) {
            try {
                val r = authedRaw(context, path)
                if (r.code in 200..299) {
                    val all = parseTaskList(r.json)
                    // 专用回收站端点返回的即已删项（字段缺失也认）；查询参数路线按 deleted_at 过滤
                    val deleted = if (path.contains("/trash")) {
                        all.map { if (it.isDeleted) it else it.copy(deletedAt = it.createdAt.ifBlank { "deleted" }) }
                    } else {
                        all.filter { it.isDeleted }
                    }
                    if (deleted.isNotEmpty()) return deleted.sortedByDescending { it.deletedAt }
                    // 第一条返回 200 但无已删项：可能回收站真空，也可能参数被旧服务端忽略，
                    // 继续试下一条；都试完仍空才认定为空。
                }
            } catch (e: AuthExpiredException) {
                throw e
            } catch (_: Exception) {
                // 换下一条
            }
        }
        return emptyList()
    }

    fun todayTasks(context: Context): List<TodoTask> {
        val today = LocalDate.now().toString()
        return allTasks(context, includeDone = true)
            .filter { !it.done && it.due.isNotEmpty() && it.due <= today }
            .sortedBy { it.due }
    }

    fun complete(context: Context, id: String) {
        authed(context, "/api/tasks/${URLEncoder.encode(id, "UTF-8")}/complete", "POST", "{}")
    }

    fun reopen(context: Context, id: String) {
        authed(context, "/api/tasks/${URLEncoder.encode(id, "UTF-8")}/reopen", "POST", "{}")
    }

    /** v9 起删除为软删除（服务端置 deleted_at，进回收站可恢复）。 */
    fun deleteTask(context: Context, id: String) {
        authed(context, "/api/tasks/${URLEncoder.encode(id, "UTF-8")}/delete", "POST", "{}")
    }

    /** 从回收站恢复。容错顺序：POST /restore → PATCH deleted_at=null。 */
    fun restoreTask(context: Context, id: String) {
        val enc = URLEncoder.encode(id, "UTF-8")
        val r = authedRaw(context, "/api/tasks/$enc/restore", "POST", "{}")
        if (r.code in 200..299) return
        if (r.code != 404 && r.code != 405) throw Exception("恢复失败 (${r.code})")
        val body = JSONObject().put("deleted_at", JSONObject.NULL).toString()
        val r2 = authedRaw(context, "/api/tasks/$enc", "PATCH", body)
        if (r2.code !in 200..299) throw Exception("恢复失败 (${r2.code})")
    }

    /** 彻底删除（不可恢复）。容错顺序：POST /purge → DELETE → POST /delete?permanent=1。 */
    fun purgeTask(context: Context, id: String) {
        val enc = URLEncoder.encode(id, "UTF-8")
        val attempts = listOf(
            Triple("/api/tasks/$enc/purge", "POST", "{}"),
            Triple("/api/tasks/$enc", "DELETE", null),
            Triple("/api/tasks/$enc/delete?permanent=1", "POST", "{}")
        )
        var lastCode = 0
        for ((path, method, body) in attempts) {
            val r = authedRaw(context, path, method, body)
            if (r.code in 200..299) return
            lastCode = r.code
            if (r.code != 404 && r.code != 405) break
        }
        throw Exception("彻底删除失败 ($lastCode)")
    }

    fun addTask(
        context: Context,
        title: String,
        due: String = "",
        domain: String = "inbox",
        remindAt: String = "",
        repeatRule: String = ""
    ): TodoTask? {
        val body = JSONObject()
            .put("title", title)
            .put("due", due)
            .put("domain", domain.ifBlank { "inbox" })
        // 契约字段：空值显式传 null（清提醒/不重复），服务端未上线时忽略未知字段
        body.put("remind_at", remindAt.ifBlank { JSONObject.NULL })
        body.put("repeat_rule", repeatRule.ifBlank { JSONObject.NULL })
        val res = authed(context, "/api/tasks", "POST", body.toString())
        val t = res.optJSONObject("task")
        return if (t != null) parseTask(t) else null
    }

    fun editTask(
        context: Context,
        id: String,
        title: String,
        due: String,
        remindAt: String = "",
        repeatRule: String = ""
    ): TodoTask? {
        val body = JSONObject()
            .put("title", title)
            .put("due", due)
        body.put("remind_at", remindAt.ifBlank { JSONObject.NULL })
        body.put("repeat_rule", repeatRule.ifBlank { JSONObject.NULL })
        val res = authed(context, "/api/tasks/${URLEncoder.encode(id, "UTF-8")}", "PATCH", body.toString())
        val t = res.optJSONObject("task")
        return if (t != null) parseTask(t) else null
    }

    fun addToday(context: Context, title: String) {
        addTask(context, title, LocalDate.now().toString(), "inbox")
    }
}
