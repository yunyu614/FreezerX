package dev.freezerx.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val changelog: String,
    val downloadUrl: String,
)

/**
 * Lightweight, non-intrusive update checker:
 *  - Primary: self-hosted Cloudflare Pages (`https://freezerx.liancan.top/version.json`, direct in China).
 *  - Fallback: GitHub Pages `version.json` and GitHub Releases API (`yunyu614/FreezerX`).
 *  - Throttles automatic checks to once every 6 hours and respects user "暂不更新 / 忽略此版本".
 */
object UpdateChecker {
    private const val PREF = "freezerx_update"
    private const val KEY_LAST_CHECK = "last_check_ts"
    private const val KEY_IGNORED_VER = "ignored_version"
    private const val AUTO_CHECK_INTERVAL_MS = 12L * 3_600_000L

    @Volatile
    private var dismissedThisSession: String? = null

    private const val PRIMARY_VERSION_JSON = "https://freezerx.liancan.top/version.json"
    private const val GITHUB_LATEST_API = "https://api.github.com/repos/yunyu614/FreezerX/releases/latest"
    private const val PAGES_VERSION_JSON = "https://yunyu614.github.io/FreezerX/version.json"
    private const val RELEASES_PAGE = "https://freezerx.liancan.top/"

    fun isAllowedPayAssetUrl(url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host == "freezerx.liancan.top" || host == "yunyu614.github.io"
    }

    fun currentVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    fun currentVersionCode(context: Context): Int = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
    }.getOrDefault(100)

    fun ignoreVersion(context: Context, versionName: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_IGNORED_VER, versionName).apply()
    }

    fun dismissForSession(versionName: String) {
        dismissedThisSession = versionName
    }

    /**
     * Checks for a newer release.
     * @param force true for manual "检查更新" (bypasses 30m throttle & ignored version).
     */
    suspend fun check(context: Context, force: Boolean = false): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < AUTO_CHECK_INTERVAL_MS) {
            return@withContext Result.success(null)
        }

        val curName = currentVersionName(context)
        val curCode = currentVersionCode(context)

        // Query all stable update sources and pick the highest stable release so a stale version.json
        // never hides a newer GitHub stable release. Beta / pre-release builds are intentionally excluded.
        val candidates = listOfNotNull(
            fetchFromVersionJson(PRIMARY_VERSION_JSON),
            fetchFromVersionJson(PAGES_VERSION_JSON),
            fetchFromGitHubReleases(),
        ).filter { !isPreRelease(it.versionName) }

        val remote = candidates.maxWithOrNull { a, b ->
            val cmp = compareSemver(a.versionName, b.versionName)
            if (cmp != 0) cmp else a.versionCode.compareTo(b.versionCode)
        } ?: return@withContext if (force) {
            Result.failure(IllegalStateException("暂时无法连接更新服务器，请稍后再试"))
        } else {
            // Do not record KEY_LAST_CHECK on network failure so the next resume retries immediately.
            Result.success(null)
        }

        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

        val semverCmp = compareSemver(remote.versionName, curName)
        val isNewer = when {
            semverCmp > 0 -> true
            semverCmp < 0 -> false
            else -> remote.versionCode > curCode && curCode > 0
        }
        if (!isNewer) return@withContext Result.success(null)

        if (!force && (prefs.getString(KEY_IGNORED_VER, null) == remote.versionName || dismissedThisSession == remote.versionName)) {
            return@withContext Result.success(null)
        }
        Result.success(remote)
    }

    private fun fetchFromVersionJson(url: String): UpdateInfo? = runCatching {
        val text = httpGet(url) ?: return null
        val json = JSONObject(text)
        val ver = json.optString("versionName", "").trim().removePrefix("v")
        if (ver.isBlank()) return null
        UpdateInfo(
            versionName = ver,
            versionCode = json.optInt("versionCode", 0),
            changelog = json.optString("changelog", "包含性能优化与问题修复。"),
            downloadUrl = json.optString("downloadUrl", RELEASES_PAGE).ifBlank { RELEASES_PAGE },
        )
    }.getOrNull()

    private fun fetchFromGitHubReleases(): UpdateInfo? = runCatching {
        val text = httpGet(GITHUB_LATEST_API) ?: return null
        val json = JSONObject(text)
        val tag = json.optString("tag_name", "").trim().removePrefix("v")
        if (tag.isBlank()) return null
        var apkUrl = json.optString("html_url", RELEASES_PAGE)
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name", "")
                val dl = a.optString("browser_download_url", "")
                if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                    apkUrl = dl
                    break
                }
            }
        }
        UpdateInfo(
            versionName = tag,
            versionCode = 0,
            changelog = json.optString("body", "").ifBlank { "包含性能优化与问题修复。" },
            downloadUrl = apkUrl,
        )
    }.getOrNull()

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6_000
            readTimeout = 6_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "FreezerX-Updater/1.0")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    internal fun isPreRelease(version: String): Boolean {
        val clean = version.trim().removePrefix("v").removePrefix("V")
        return '-' in clean && clean.substringAfter('-').isNotBlank()
    }

    /**
     * Full SemVer comparison supporting pre-release suffixes:
     * e.g. 2.1.0-alpha.1 < 2.1.0-beta.1 < 2.1.0-beta.2 < 2.1.0-rc.1 < 2.1.0 (stable).
     */
    internal fun compareSemver(a: String, b: String): Int {
        val cleanA = a.trim().removePrefix("v").removePrefix("V")
        val cleanB = b.trim().removePrefix("v").removePrefix("V")
        val baseA = cleanA.substringBefore('-')
        val baseB = cleanB.substringBefore('-')
        val preA = cleanA.substringAfter('-', "")
        val preB = cleanB.substringAfter('-', "")

        val pa = baseA.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = baseB.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        // Stable release (no pre-release suffix) is ALWAYS newer than any pre-release of the same base version.
        if (preA.isEmpty() && preB.isEmpty()) return 0
        if (preA.isEmpty()) return 1
        if (preB.isEmpty()) return -1

        fun preRank(pre: String): Pair<Int, Int> {
            val lower = pre.lowercase()
            val stage = when {
                lower.startsWith("alpha") -> 1
                lower.startsWith("beta") -> 2
                lower.startsWith("rc") -> 3
                else -> 0
            }
            val num = lower.filter(Char::isDigit).toIntOrNull() ?: 0
            return stage to num
        }
        val (sa, na) = preRank(preA)
        val (sb, nb) = preRank(preB)
        return if (sa != sb) sa.compareTo(sb) else na.compareTo(nb)
    }

    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "freezerx.liancan.top",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "yunyu614.github.io",
    )

    internal fun isAllowedDownloadUrl(rawUrl: String): Boolean {
        val parsed = runCatching { URL(rawUrl) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host in ALLOWED_DOWNLOAD_HOSTS || host.endsWith(".githubusercontent.com")
    }

    private fun signingCertSha256s(signers: Array<android.content.pm.Signature>?): Set<String> {
        if (signers.isNullOrEmpty()) return emptySet()
        return signers.mapTo(HashSet()) { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02X".format(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractCertSha256s(info: android.content.pm.PackageInfo): Set<String> {
        val fromSigningInfo = info.signingInfo?.let { si ->
            signingCertSha256s(si.apkContentsSigners).ifEmpty {
                signingCertSha256s(si.signingCertificateHistory)
            }
        }.orEmpty()
        if (fromSigningInfo.isNotEmpty()) return fromSigningInfo
        return signingCertSha256s(info.signatures)
    }

    @Suppress("DEPRECATION")
    private fun verifyDownloadedApk(context: Context, apkFile: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw IllegalStateException("安装包解析失败，文件可能已损坏")

        if (archiveInfo.packageName != context.packageName) {
            throw IllegalStateException("安装包应用 ID 不匹配，已拦截安装")
        }

        val currentInfo = pm.getPackageInfo(context.packageName, flags)
        if (archiveInfo.longVersionCode < currentInfo.longVersionCode) {
            throw IllegalStateException("安装包版本低于当前版本，已拦截降级安装")
        }

        val installedSigs = extractCertSha256s(currentInfo)
        val archiveSigs = extractCertSha256s(archiveInfo)
        if (installedSigs.isEmpty() || archiveSigs.isEmpty() || installedSigs.intersect(archiveSigs).isEmpty()) {
            throw IllegalStateException("安装包签名证书与当前应用不一致，已拦截安装")
        }
    }

    /**
     * Downloads an update APK directly into cache/updates/ with live byte progress,
     * without invoking Root or an external browser.
     */
    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isAllowedDownloadUrl(downloadUrl)) {
                throw IllegalStateException("更新下载地址不在受信任的 HTTPS 域名白名单内")
            }
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, "FreezerX-update.apk")
            val tmpFile = File(dir, "FreezerX-update.tmp.apk")
            var currentUrl = downloadUrl
            var conn: HttpURLConnection? = null
            try {
                var hops = 0
                while (true) {
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 10_000
                        readTimeout = 20_000
                        setRequestProperty("User-Agent", "FreezerX-Updater/2.1.5")
                    }
                    conn = c
                    val code = c.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val loc = c.getHeaderField("Location")
                            ?: throw IllegalStateException("下载重定向缺少目标地址 (HTTP $code)")
                        val resolved = URL(URL(currentUrl), loc).toString()
                        c.disconnect()
                        conn = null
                        if (!isAllowedDownloadUrl(resolved)) {
                            throw IllegalStateException("重定向目标不在受信任的 HTTPS 域名白名单内")
                        }
                        if (++hops > 5) throw IllegalStateException("下载重定向次数过多")
                        currentUrl = resolved
                        continue
                    }
                    if (code !in 200..299) {
                        throw IllegalStateException("下载失败 (HTTP $code)")
                    }
                    break
                }
                val activeConn = conn ?: throw IllegalStateException("下载连接异常")
                val total = activeConn.contentLengthLong
                if (total > MAX_APK_BYTES) {
                    throw IllegalStateException("安装包体积超过 50 MB 上限，已中止下载")
                }
                var downloaded = 0L
                var checkedMagic = false
                var lastProgressAt = 0L
                activeConn.inputStream.use { input ->
                    tmpFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            if (!checkedMagic) {
                                checkedMagic = true
                                if (n < 2 || buf[0] != 0x50.toByte() || buf[1] != 0x4B.toByte()) {
                                    throw IllegalStateException("下载内容不是有效的 APK 安装包，请检查网络或稍后重试")
                                }
                            }
                            downloaded += n
                            if (downloaded > MAX_APK_BYTES) {
                                throw IllegalStateException("安装包体积超过 50 MB 上限，已中止下载")
                            }
                            output.write(buf, 0, n)
                            val now = System.currentTimeMillis()
                            if (now - lastProgressAt >= 150L) {
                                lastProgressAt = now
                                onProgress(downloaded, total)
                            }
                        }
                    }
                }
                onProgress(downloaded, total)
                if (downloaded < 200_000L) {
                    tmpFile.delete()
                    throw IllegalStateException("安装包体积异常，请稍后重试")
                }
                runCatching { verifyDownloadedApk(context, tmpFile) }.onFailure { err ->
                    tmpFile.delete()
                    throw err
                }
                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
                outFile
            } finally {
                conn?.disconnect()
            }
        }
    }

    /** Launches Android's standard package installer for the downloaded APK. */
    fun installApk(context: Context, apkFile: File): Result<Unit> = runCatching {
        verifyDownloadedApk(context, apkFile)
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(permIntent) }.onFailure {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            throw IllegalStateException("请先允许 FreezerX 安装未知来源应用，授权后再次点击安装")
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addCategory(Intent.CATEGORY_DEFAULT)
            clipData = android.content.ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
