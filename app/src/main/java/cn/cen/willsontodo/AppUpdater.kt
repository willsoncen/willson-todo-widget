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
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
    private const val MAX_APK_BYTES = 50L * 1024 * 1024
    private const val MIN_APK_BYTES = 1024L * 1024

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
            // 不信任 JSON 里的 browser_download_url，统一硬编码拼接本仓库下载地址
            return ReleaseInfo(vc, tag, "$DOWNLOAD_PREFIX$tag/$APK_NAME")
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
        // 纵深防御：即便 ReleaseInfo 来源被污染，也只下本仓库的包
        if (!info.apkUrl.startsWith(DOWNLOAD_PREFIX)) {
            throw Exception("更新下载地址不合法，已放弃")
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // 清掉上次中断留下的半成品
        dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
        val out = File(dir, "willson-todo-${info.tag}.apk")
        val tmp = File(dir, "willson-todo-${info.tag}.apk.part")
        var conn: HttpURLConnection? = null
        try {
            conn = openDownloadConnection(info.apkUrl)
            val total = conn.contentLengthLong
            if (total > MAX_APK_BYTES) throw Exception("安装包异常（过大），已放弃")
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK_BYTES) {
                            throw Exception("安装包异常（超过 50MB 上限），已放弃")
                        }
                        output.write(buf, 0, n)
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
            conn?.disconnect()
        }
        if (tmp.length() < MIN_APK_BYTES) {
            tmp.delete(); throw Exception("下载的安装包异常（太小），已放弃")
        }
        verifyApk(context, tmp, info.versionCode)
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) { tmp.delete(); throw Exception("保存安装包失败") }
        // 清理旧版本 APK，只留刚下好的这一份
        dir.listFiles()?.filter { it != out }?.forEach { it.delete() }
        return out
    }

    /**
     * 手动跟随重定向：GitHub 下载会 302 到 *.githubusercontent.com，
     * 只允许 https 且目标域在 github.com / *.githubusercontent.com 内。
     */
    private fun openDownloadConnection(startUrl: String): HttpURLConnection {
        var url = URL(startUrl)
        repeat(5) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "WillsonTodo-Android")
            }
            val code = conn.responseCode
            if (code in 200..299) return conn
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw Exception("下载重定向无目标 (HTTP $code)")
                val next = URL(url, location)
                val host = next.host.lowercase()
                if (next.protocol != "https" ||
                    !(host == "github.com" || host.endsWith(".githubusercontent.com"))
                ) {
                    throw Exception("下载重定向到不允许的域名（$host），已放弃")
                }
                url = next
            } else {
                conn.disconnect()
                throw Exception("下载失败 (HTTP $code)")
            }
        }
        throw Exception("下载重定向次数过多，已放弃")
    }

    /**
     * 校验待装 APK：包名一致、版本比本机新（给了 expectedVersionCode 时还须
     * 与预期一致）、单一签名者且证书与本机一致。下载后与 install 前都跑，
     * 防 pending_apk 指向的文件在等待授权期间被替换。不符抛异常并删文件。
     */
    internal fun verifyApk(context: Context, apk: File, expectedVersionCode: Int? = null) {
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
        if (!isNewer(archiveVc, currentVersionCode(context)) ||
            (expectedVersionCode != null && archiveVc != expectedVersionCode)
        ) {
            apk.delete()
            throw Exception("安装包版本 v$archiveVc 与预期不符，已放弃")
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
            val signingInfo = info.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) return null
            signingInfo.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION") info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        if (certs.size != 1) return null
        return MessageDigest.getInstance("SHA-256").digest(certs[0])
            .joinToString("") { b -> "%02x".format(b) }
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

    /**
     * 经 FileProvider 拉起系统安装器覆盖安装。调用前先确认 canInstall。
     * 安装前再验一次包（pending_apk 等待授权期间文件可能被替换），
     * 校验不过抛异常、删文件，绝不拉起安装。
     */
    fun install(context: Context, apk: File) {
        verifyApk(context, apk)
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
