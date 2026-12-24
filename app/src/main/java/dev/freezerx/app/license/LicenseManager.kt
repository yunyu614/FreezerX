package dev.freezerx.app.license

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class LicenseState(
    val isPro: Boolean = false,
    val tier: String = "免费版",
    val licenseId: String = "",
    val deviceCode: String = "",
    val expireAt: Long = 0L,
    val trialRemainingMs: Long = 0L,
    val gatingEnforced: Boolean = LicenseManager.PRO_GATING_ENFORCED,
) {
    val isInTrial: Boolean get() = !isPro && trialRemainingMs > 0L
    val trialRemainingDays: Int get() = ((trialRemainingMs + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(0)
    val hasProAccess: Boolean get() = isPro || !gatingEnforced || isInTrial
    val displayStatus: String
        get() = when {
            isPro -> tier
            isInTrial -> "全功能试用 · 剩 ${trialRemainingDays} 天"
            else -> "免费版（高级功能需激活）"
        }
}

/**
 * Hybrid online + offline Ed25519 license verifier.
 *
 * Supports two activation formats seamlessly:
 *  1. Short online activation code (`FX-XXXX-XXXX-XXXX`): calls the Cloudflare Worker `/api/activate`
 *     which binds the code to this device and returns an Ed25519-signed offline ticket (`FX1...`).
 *  2. Direct offline signed ticket (`FX1.<payload>.<sig>`): verified 100% locally via Ed25519.
 */
class LicenseManager private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("freezerx_license", Context.MODE_PRIVATE)
    val deviceCode: String = computeDeviceCode(context)

    val isTampered: Boolean = !verifyAppSignature(context)

    private val _state = MutableStateFlow(loadSaved())
    val state: StateFlow<LicenseState> = _state.asStateFlow()

    suspend fun activateAuto(rawCode: String): Result<LicenseState> = withContext(Dispatchers.IO) {
        val trimmed = rawCode.trim()
        if (trimmed.startsWith("FX1.")) {
            return@withContext activateOfflineToken(trimmed)
        }
        // Online short code (e.g. FX-ABCD-1234-EFGH) -> exchange for signed Ed25519 ticket
        if (ACTIVATION_API_URL.isBlank()) {
            return@withContext Result.failure(IllegalStateException("尚未配置在线激活服务器地址（可先使用 FX1 离线激活码）"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/activate").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject().apply {
                put("code", trimmed.uppercase())
                put("deviceCode", deviceCode)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = JSONObject(respText.ifBlank { "{}" })
            if (status !in 200..299) {
                throw IllegalArgumentException(json.optString("error", "激活失败 (HTTP $status)"))
            }
            val ticket = json.optString("ticket", "")
            activateOfflineToken(ticket).getOrThrow()
        }
    }

    fun activateOfflineToken(token: String): Result<LicenseState> {
        val parsed = verifyToken(token.trim(), deviceCode)
            ?: return Result.failure(IllegalArgumentException("激活码无效或与本机设备码不匹配"))
        prefs.edit().putString(KEY_TOKEN, token.trim()).apply()
        _state.value = parsed
        return Result.success(parsed)
    }

    fun clearLicense() {
        prefs.edit().remove(KEY_TOKEN).apply()
        _state.value = loadSaved()
    }

    /**
     * Self-service device unbind (for flashing a new ROM or switching phones; 1x per 30 days).
     */
    suspend fun unbindCurrentDevice(): Result<String> = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!cur.isPro || cur.licenseId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("当前未激活在线授权"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/unbind").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = JSONObject(respText.ifBlank { "{}" })
            if (status !in 200..299) {
                throw IllegalArgumentException(json.optString("error", "解绑失败 (HTTP $status)"))
            }
            clearLicense()
            "已成功解绑本机！刷机或换机后可直接使用原激活码 ${cur.licenseId} 重新激活。"
        }
    }

    /**
     * Merges a root-persisted trial start timestamp (stored outside /data/data so uninstall+reinstall
     * cannot reset the 7-day trial clock). Always keeps the earliest legitimate start time.
     */
    fun syncRootTrialAnchor(rootAnchorTs: Long) {
        if (rootAnchorTs <= 0L) return
        val curFirst = prefs.getLong(KEY_FIRST_INSTALL_TS, 0L)
        if (curFirst == 0L || rootAnchorTs < curFirst) {
            prefs.edit().putLong(KEY_FIRST_INSTALL_TS, rootAnchorTs).apply()
            _state.value = loadSaved()
        }
    }

    fun getFirstInstallTs(): Long {
        val existing = prefs.getLong(KEY_FIRST_INSTALL_TS, 0L)
        if (existing > 0L) return existing
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_FIRST_INSTALL_TS, now).putLong(KEY_MAX_SEEN_TS, now).apply()
        return now
    }

    private fun computeTrialRemainingMs(): Long {
        val now = System.currentTimeMillis()
        val firstTs = prefs.getLong(KEY_FIRST_INSTALL_TS, 0L).let { existing ->
            if (existing > 0L) existing else now.also {
                prefs.edit().putLong(KEY_FIRST_INSTALL_TS, it).putLong(KEY_MAX_SEEN_TS, it).apply()
            }
        }
        val maxSeen = maxOf(prefs.getLong(KEY_MAX_SEEN_TS, firstTs), now)
        if (maxSeen > prefs.getLong(KEY_MAX_SEEN_TS, 0L)) {
            prefs.edit().putLong(KEY_MAX_SEEN_TS, maxSeen).apply()
        }
        return (firstTs + TRIAL_DURATION_MS - maxSeen).coerceAtLeast(0L)
    }

    private fun loadSaved(): LicenseState {
        if (isTampered) {
            return LicenseState(
                isPro = false,
                tier = "检测到非官方重打包签名",
                deviceCode = deviceCode,
                trialRemainingMs = 0L,
                gatingEnforced = true,
            )
        }
        val trialRem = computeTrialRemainingMs()
        val saved = prefs.getString(KEY_TOKEN, null)
        if (!saved.isNullOrBlank()) {
            verifyToken(saved, deviceCode)?.let { return it.copy(trialRemainingMs = trialRem) }
        }
        return LicenseState(deviceCode = deviceCode, trialRemainingMs = trialRem)
    }

    private fun verifyToken(token: String, expectedDevice: String): LicenseState? {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "FX1") return null
        return runCatching {
            val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val sigBytes = Base64.decode(parts[2], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val pubBytes = Base64.decode(ED25519_PUBLIC_KEY_SPKI_B64, Base64.DEFAULT)
            if (!Ed25519Verifier.verify(pubBytes, payloadBytes, sigBytes)) return null

            val json = JSONObject(String(payloadBytes, Charsets.UTF_8))
            val dev = json.optString("dev", "")
            if (dev.isNotEmpty() && dev != "*" && !dev.equals(expectedDevice, ignoreCase = true)) return null
            val exp = json.optLong("exp", 0L)
            if (exp > 0L && System.currentTimeMillis() > exp) return null

            LicenseState(
                isPro = true,
                tier = json.optString("tier", "Pro 永久版"),
                licenseId = json.optString("id", "PRO"),
                deviceCode = expectedDevice,
                expireAt = exp,
                gatingEnforced = PRO_GATING_ENFORCED,
            )
        }.getOrNull()
    }

    companion object {
        private const val KEY_TOKEN = "signed_token"
        private const val KEY_FIRST_INSTALL_TS = "first_install_ts"
        private const val KEY_MAX_SEEN_TS = "max_seen_ts"
        private const val TRIAL_DURATION_MS = 7L * 86_400_000L

        const val PRO_GATING_ENFORCED = true

        /** Live Cloudflare Workers + D1 activation backend on custom domain (direct in China). */
        const val ACTIVATION_API_URL = "https://api.liancan.top"

        private const val ED25519_PUBLIC_KEY_SPKI_B64 =
            "MCowBQYDK2VwAyEAH9v397NfCJPYUmvytYKTTEzgbuOxMPZyh0Jlse1ewMc="

        @Volatile
        private var instance: LicenseManager? = null

        fun get(context: Context): LicenseManager = instance ?: synchronized(this) {
            instance ?: LicenseManager(context.applicationContext).also { instance = it }
        }

        /** Official Release Signing Certificate SHA-256 (anti-repackaging protection). */
        private const val RELEASE_CERT_SHA256 =
            "E943F3056BE92976B1659B8305FCB9EDDAEEF51EC62F267073526E2404576920"

        private fun verifyAppSignature(context: Context): Boolean {
            // Allow debug builds during local testing; strictly enforce official signature on Release builds.
            val isDebuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            if (isDebuggable) return true
            return runCatching {
                val info = context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
                )
                val sigs = info.signingInfo?.apkContentsSigners ?: return false
                sigs.any { sig ->
                    val sha = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                        .joinToString("") { "%02X".format(it) }
                    sha.equals(RELEASE_CERT_SHA256, ignoreCase = true)
                }
            }.getOrDefault(false)
        }

        private fun computeDeviceCode(context: Context): String {
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty()
            val raw = "$androidId:${Build.BOARD}:${Build.MODEL}:FreezerX-v1"
            val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            return hash.take(6).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
        }
    }
}
