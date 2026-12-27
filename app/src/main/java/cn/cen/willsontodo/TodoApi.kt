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
            "approved" -> {
                val cookie = r.setCookies.firstOrNull { it.startsWith("arm_gate_session=") }
                    ?: throw Exception("已确认但未收到会话，请重试")
                cookie.substringAfter("arm_gate_session=").substringBefore(";")
            }
            else -> throw Exception("登录请求已过期，请重新发起")
        }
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
