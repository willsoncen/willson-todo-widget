package cn.cen.willsontodo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * App 内自更新：查 GitHub Releases 最新版（tag 形如 v<versionCode>，如 v5），
 * 有新版则 App 内下载 APK 到 cache，校验包名/版本号/签名证书与本机一致后，
 * 经 FileProvider 拉起系统安装器覆盖安装。
 *
 * 主路径走 github.com/releases/latest 的 302 跳转拿 tag，不占 GitHub API
 * 未登录限额（60 次/小时/IP）；失败时回落 api.github.com。
 */
object AppUpdater {
    private const val REPO = "willsoncen/willson-todo-widget"
    private const val APK_NAME = "willson-todo.apk"

    data class ReleaseInfo(val versionCode: Int, val tag: String, val apkUrl: String)

    /** 纯逻辑：远端 versionCode 大于本机才算有新版（可单测）。 */
    fun isNewer(remoteVersionCode: Int, currentVersionCode: Int): Boolean =
        remoteVersionCode > currentVersionCode

    /** 纯逻辑：从 tag 解析 versionCode，只认 v<数字>（可单测）。 */
    fun parseTagVersionCode(tag: String): Int? =
        Regex("^v(\\d+)$").matchEntire(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    fun currentVersionCode(context: Context): Int {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }

    fun currentVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"

    /** 查最新 Release。网络/解析失败抛 Exception（带可读原因），调用方提示用户。 */
    fun checkLatest(): ReleaseInfo {
        try {
            return checkViaRedirect()
        } catch (e: Exception) {
            return try {
                checkViaApi()
            } catch (e2: Exception) {
                throw Exception("检查更新失败：${e.message}；备用接口：${e2.message}")
            }
        }
    }

    private fun checkViaRedirect(): ReleaseInfo {
        val conn = (URL("https://github.com/$REPO/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("User-Agent", "WillsonTodo-Android")
        }
        try {
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
                ?: throw Exception("GitHub 未返回最新版跳转 (HTTP $code)")
            val tag = location.substringAfter("/tag/", "").substringBefore("/")
                .substringBefore("?").trim()
            val vc = parseTagVersionCode(tag)
                ?: throw Exception("最新版标记「$tag」无法识别版本号")
            return ReleaseInfo(vc, tag,
                "https://github.com/$REPO/releases/download/$tag/$APK_NAME")
        } finally {
            conn.disconnect()
        }
    }

    private fun checkViaApi(): ReleaseInfo {
        val conn = (URL("https://api.github.com/repos/$REPO/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "WillsonTodo-Android")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw Exception("GitHub API HTTP $code")
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = o.optString("tag_name")
            val vc = parseTagVersionCode(tag)
                ?: throw Exception("最新版标记「$tag」无法识别版本号")
            val assets = o.optJSONArray("assets")
            var url: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name") == APK_NAME) {
                        url = a.optString("browser_download_url"); break
                    }
                }
            }
            return ReleaseInfo(vc, tag,
                url ?: "https://github.com/$REPO/releases/download/$tag/$APK_NAME")
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 下载 APK 到 cache/updates/，校验包名、版本号、签名证书与本机一致。
     * 任一不符抛 Exception 且删除文件，绝不拉起安装。
     */
    fun download(context: Context, info: ReleaseInfo,
                 onProgress: (percent: Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "willson-todo-${info.tag}.apk")
        val tmp = File(dir, "willson-todo-${info.tag}.apk.part")
        val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "WillsonTodo-Android")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw Exception("下载失败 (HTTP $code)")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
        if (tmp.length() < 1024 * 1024) {
            tmp.delete(); throw Exception("下载的安装包异常（太小），已放弃")
        }
        verifyApk(context, tmp, info)
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) { tmp.delete(); throw Exception("保存安装包失败") }
        return out
    }

    private fun verifyApk(context: Context, apk: File, info: ReleaseInfo) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28)
            PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: run { apk.delete(); throw Exception("下载的不是有效安装包，已放弃") }
        if (archive.packageName != context.packageName) {
            apk.delete(); throw Exception("安装包包名不符（${archive.packageName}），已放弃")
        }
        val archiveVc = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode.toInt()
            else @Suppress("DEPRECATION") archive.versionCode
        if (archiveVc != info.versionCode || !isNewer(archiveVc, currentVersionCode(context))) {
            apk.delete()
            throw Exception("安装包版本 v$archiveVc 与预期 ${info.tag} 不符，已放弃")
        }
        val mine = signerSha256(pm.getPackageInfo(context.packageName, flags))
        val theirs = signerSha256(archive)
        if (mine == null || theirs == null || mine != theirs) {
            apk.delete()
            throw Exception("安装包签名与本机不一致，为安全已放弃安装")
        }
    }

    private fun signerSha256(info: PackageInfo): String? {
        val certs: List<ByteArray> = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION") info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        if (certs.isEmpty()) return null
        val md = MessageDigest.getInstance("SHA-256")
        return certs.sortedBy { it.size }
            .joinToString(",") { md.digest(it).joinToString("") { b -> "%02x".format(b) } }
    }

    /** Android 8+ 是否已授权本 App 安装未知应用。 */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** 跳系统设置页授权「安装未知应用」（首次自更新时用，授权一次长期有效）。 */
    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** 经 FileProvider 拉起系统安装器覆盖安装。调用前先确认 canInstall。 */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
