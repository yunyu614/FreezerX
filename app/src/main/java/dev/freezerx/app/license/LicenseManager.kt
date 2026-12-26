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

data class OrderStatusResult(
    val found: Boolean = false,
    val status: String = "",
    val orderId: Long = 0L,
    val orderRef: String = "",
    val issuedCode: String = "",
    val adminNote: String = "",
    val autoActivated: Boolean = false,
)

data class CloudBackupEntry(
    val backupDate: String,
    val updatedAt: Long,
    val bytes: Int,
)

data class LicenseState(
    val isPro: Boolean = false,
    val tier: String = "免费版",
    val licenseId: String = "",
    val deviceCode: String = "",
    val isHardwareBound: Boolean = false,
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
 * Hybrid online + offline Ed25519 license verifier with hardware-level device binding
 * and automatic restore after reinstall or ROM flashing.
 */
class LicenseManager private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("freezerx_license", Context.MODE_PRIVATE)
    val legacyDeviceCode: String = computeLegacyDeviceCode(context)

    @Volatile
    private var hwDeviceCode: String? = prefs.getString(KEY_HW_DEVICE_CODE, null)?.takeIf { it.isNotBlank() }

    @Volatile
    private var rootTokenWriter: ((String?) -> Unit)? = null

    val deviceCode: String
        get() = hwDeviceCode ?: legacyDeviceCode

    val isHardwareBound: Boolean
        get() = hwDeviceCode != null

    val isTampered: Boolean = !verifyAppSignature(context)

    private val _state = MutableStateFlow(loadSaved())
    val state: StateFlow<LicenseState> = _state.asStateFlow()

    private val _autoCloudBackupEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CLOUD_BACKUP, true))
    val autoCloudBackupEnabled: StateFlow<Boolean> = _autoCloudBackupEnabled.asStateFlow()

    fun setAutoCloudBackupEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CLOUD_BACKUP, enabled).apply()
        _autoCloudBackupEnabled.value = enabled
    }

    /** Silently backs up rules to cloud at most once per calendar day when Pro & auto-backup is on. */
    suspend fun maybeRunDailyAutoBackup(configJsonProvider: () -> String) {
        if (!_state.value.isPro || !_autoCloudBackupEnabled.value) return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        if (prefs.getString(KEY_LAST_AUTO_BACKUP_DATE, null) == today) return
        val json = runCatching { configJsonProvider() }.getOrNull().orEmpty()
        if (json.isBlank() || json.length > 131_072) return
        saveCloudBackup(json).onSuccess {
            prefs.edit().putString(KEY_LAST_AUTO_BACKUP_DATE, today).apply()
        }
    }

    fun setRootTokenWriter(writer: (String?) -> Unit) {
        rootTokenWriter = writer
    }

    private fun parseJsonSafe(respText: String): JSONObject? =
        runCatching { JSONObject(respText.trim()) }.getOrNull()

    private fun friendlyHttpError(status: Int, respText: String, json: JSONObject?, fallback: String): String {
        val serverErr = json?.optString("error", "")?.takeIf { it.isNotBlank() }
        if (serverErr != null) return serverErr
        val trimmed = respText.trim()
        return if (trimmed.startsWith("error", ignoreCase = true) || trimmed.startsWith("<")) {
            "网络节点连接异常 (HTTP $status)，若开启了代理/VPN 请切换节点或关闭后重试"
        } else {
            "$fallback (HTTP $status)"
        }
    }

    suspend fun activateAuto(rawCode: String): Result<LicenseState> = withContext(Dispatchers.IO) {
        val trimmed = rawCode.trim()
        if (trimmed.startsWith("FX1.")) {
            return@withContext activateOfflineToken(trimmed)
        }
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
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", trimmed.uppercase())
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalArgumentException(friendlyHttpError(status, respText, json, "激活失败"))
            }
            val ticket = json.optString("ticket", "")
            activateOfflineToken(ticket).getOrThrow()
        }
    }

    fun activateOfflineToken(token: String, persistToRoot: Boolean = true): Result<LicenseState> {
        val clean = token.trim()
        val parsed = verifyToken(clean)
            ?: return Result.failure(IllegalArgumentException("激活码无效或与本机设备码不匹配"))
        prefs.edit().putString(KEY_TOKEN, clean).apply()
        if (persistToRoot) {
            runCatching { rootTokenWriter?.invoke(clean) }
        }
        _state.value = parsed.copy(trialRemainingMs = computeTrialRemainingMs())
        return Result.success(_state.value)
    }

    fun clearLicense() {
        prefs.edit().remove(KEY_TOKEN).apply()
        runCatching { rootTokenWriter?.invoke(null) }
        _state.value = loadSaved()
    }

    /**
     * Queries the cloud server by hardware/legacy deviceCode to automatically restore Pro
     * authorization after ROM flashing or reinstall, with zero manual code entry.
     */
    suspend fun restoreFromCloud(): Result<LicenseState?> = withContext(Dispatchers.IO) {
        if (isTampered) return@withContext Result.success(null)
        if (ACTIVATION_API_URL.isBlank()) return@withContext Result.success(null)
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/restore").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "云端校验失败"))
            }
            if (!json.optBoolean("found", false)) {
                return@runCatching null
            }
            val ticket = json.optString("ticket", "")
            if (ticket.isBlank()) return@runCatching null
            activateOfflineToken(ticket, persistToRoot = true).getOrNull()
        }
    }

    /**
     * Called once root is available: upgrades to hardware-level deviceCode, restores offline
     * backup token from `/data/adb/freezerx/.fx_license` if present, and falls back to cloud
     * `/api/restore` (or migrates a legacy ANDROID_ID ticket to the hardware deviceCode).
     */
    suspend fun syncRootHardwareAndRestore(hwSerial: String?, rootSavedToken: String?) {
        val cleanSerial = hwSerial?.trim().orEmpty()
        if (cleanSerial.length >= 6 &&
            !cleanSerial.equals("unknown", ignoreCase = true) &&
            !cleanSerial.all { it == '0' }
        ) {
            val computed = computeHardwareDeviceCode(cleanSerial)
            if (computed != hwDeviceCode) {
                hwDeviceCode = computed
                prefs.edit().putString(KEY_HW_DEVICE_CODE, computed).apply()
                _state.value = loadSaved()
            }
        }

        // 1. Offline restore from /data/adb backup (covers uninstall + reinstall without network).
        if (!_state.value.isPro && !rootSavedToken.isNullOrBlank()) {
            activateOfflineToken(rootSavedToken, persistToRoot = false)
        }

        // 2. If locally Pro and /data/adb backup was missing, write backup now.
        val localSaved = prefs.getString(KEY_TOKEN, null)
        if (_state.value.isPro && !localSaved.isNullOrBlank() && rootSavedToken.isNullOrBlank()) {
            runCatching { rootTokenWriter?.invoke(localSaved) }
        }

        // 3. Auto-restore from cloud after ROM flash, or silently migrate legacy token to hardware ID.
        val needsCloudRestore = !_state.value.isPro
        val needsHardwareMigration = _state.value.isPro &&
            hwDeviceCode != null &&
            !localSaved.isNullOrBlank() &&
            tokenDevice(localSaved)?.equals(hwDeviceCode, ignoreCase = true) != true

        if (needsCloudRestore || needsHardwareMigration) {
            restoreFromCloud()
        }
    }

    /**
     * Submits a manual Alipay order reference for admin review & device-bound code issuance.
     */
    suspend fun submitOrder(orderRef: String, contact: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanRef = orderRef.trim()
        if (cleanRef.length < 2) {
            return@withContext Result.failure(IllegalArgumentException("请填写有效的订单号或付款备注"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/order/submit").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("orderRef", cleanRef)
                put("contact", contact.trim())
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalArgumentException(friendlyHttpError(status, respText, json, "提交失败"))
            }
            if (json.optBoolean("alreadyActivated", false)) {
                restoreFromCloud()
                return@runCatching json.optString("message", "本机已有有效 Pro 授权，已尝试自动恢复")
            }
            val orderId = json.optLong("orderId", 0L)
            val updated = json.optBoolean("updated", false)
            if (updated) {
                "已更新待审核订单 #$orderId，作者核实后将自动绑定本机并下发激活码。"
            } else {
                "订单 #$orderId 已提交！作者核实收款后会绑定本机并下发激活码，稍后点「查询审核状态」即可自动解锁。"
            }
        }
    }

    /**
     * Checks latest manual order approval status. If approved, automatically activates Pro
     * using the signed Ed25519 ticket and returns the issued FX code for user safekeeping.
     */
    suspend fun checkOrderStatus(): Result<OrderStatusResult> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/order/status").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "查询失败"))
            }
            if (!json.optBoolean("found", false)) {
                return@runCatching OrderStatusResult(found = false)
            }
            val orderStatus = json.optString("status", "")
            val issuedCode = json.optString("issuedCode", "")
            val ticket = json.optString("ticket", "")
            var autoActivated = false
            if (orderStatus == "approved" && ticket.isNotBlank()) {
                autoActivated = activateOfflineToken(ticket, persistToRoot = true).isSuccess
            }
            OrderStatusResult(
                found = true,
                status = orderStatus,
                orderId = json.optLong("orderId", 0L),
                orderRef = json.optString("orderRef", ""),
                issuedCode = issuedCode,
                adminNote = json.optString("adminNote", ""),
                autoActivated = autoActivated,
            )
        }
    }

    private fun currentTokenDeviceCode(): String =
        prefs.getString(KEY_TOKEN, null)?.let { tokenDevice(it) }.orEmpty()

    /**
     * Pro Cloud Backup: saves current JSON rules to Cloudflare D1 bound to this Pro license
     * (<= 128 KB per entry, rolling 3 latest backup days, never expires when idle).
     */
    suspend fun saveCloudBackup(configJson: String): Result<String> = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!cur.isPro || cur.licenseId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("云备份仅限已激活的 Pro 授权使用"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/backup/save").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("tokenDeviceCode", currentTokenDeviceCode())
                put("configJson", configJson)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "云备份失败"))
            }
            val bytes = json.optInt("bytes", configJson.length)
            val date = json.optString("backupDate", "")
            val kept = json.optInt("keptDays", 1)
            "规则已备份至云端（$date · ${String.format(java.util.Locale.US, "%.1f", bytes / 1024.0)} KB，已保存最近 $kept 个备份日）"
        }
    }

    /** Lists up to 3 latest backup days stored in Cloudflare D1 for this Pro license. */
    suspend fun listCloudBackups(): Result<List<CloudBackupEntry>> = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!cur.isPro || cur.licenseId.isBlank()) {
            return@withContext Result.success(emptyList())
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/backup/list").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("tokenDeviceCode", currentTokenDeviceCode())
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "获取云备份列表失败"))
            }
            val arr = json.optJSONArray("backups") ?: return@runCatching emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val d = o.optString("backupDate", "")
                    if (d.isNotBlank()) {
                        add(
                            CloudBackupEntry(
                                backupDate = d,
                                updatedAt = o.optLong("updatedAt", 0L),
                                bytes = o.optInt("bytes", 0),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * Pro Cloud Restore: loads JSON rules for a specific backupDate (or latest if blank).
     */
    suspend fun loadCloudBackup(backupDate: String = ""): Result<String> = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!cur.isPro || cur.licenseId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("云恢复仅限已激活的 Pro 授权使用"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/backup/load").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("tokenDeviceCode", currentTokenDeviceCode())
                if (backupDate.isNotBlank()) put("backupDate", backupDate)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "云恢复失败"))
            }
            if (!json.optBoolean("found", false)) {
                throw IllegalStateException("云端暂无该授权的备份记录")
            }
            json.optString("configJson", "").takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("云端备份内容为空")
        }
    }

    /** Deletes a specific backupDate snapshot or clears all cloud backups when backupDate is blank. */
    suspend fun deleteCloudBackup(backupDate: String = ""): Result<String> = withContext(Dispatchers.IO) {
        val cur = _state.value
        if (!cur.isPro || cur.licenseId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("仅限已激活的 Pro 授权管理云备份"))
        }
        runCatching {
            val conn = (URL("$ACTIVATION_API_URL/api/backup/delete").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("tokenDeviceCode", currentTokenDeviceCode())
                if (backupDate.isNotBlank()) put("backupDate", backupDate)
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalStateException(friendlyHttpError(status, respText, json, "删除云备份失败"))
            }
            if (backupDate.isBlank()) {
                prefs.edit().remove(KEY_LAST_AUTO_BACKUP_DATE).apply()
                "已清空全部云端备份记录"
            } else {
                "已删除 $backupDate 的云端快照"
            }
        }
    }

    /**
     * Self-service device unbind (for switching to a new phone; 1x per 30 days).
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
                setRequestProperty("User-Agent", "FreezerX-Client/1.4.0")
            }
            val body = JSONObject().apply {
                put("code", cur.licenseId)
                put("deviceCode", deviceCode)
                put("legacyDeviceCode", legacyDeviceCode)
                put("tokenDeviceCode", currentTokenDeviceCode())
            }.toString()
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val respText = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            val json = parseJsonSafe(respText)
            if (status !in 200..299 || json == null) {
                throw IllegalArgumentException(friendlyHttpError(status, respText, json, "解绑失败"))
            }
            clearLicense()
            "已成功解绑本机！更换新手机后可直接使用原激活码 ${cur.licenseId} 重新激活。"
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
                isHardwareBound = isHardwareBound,
                trialRemainingMs = 0L,
                gatingEnforced = true,
            )
        }
        val trialRem = computeTrialRemainingMs()
        val saved = prefs.getString(KEY_TOKEN, null)
        if (!saved.isNullOrBlank()) {
            verifyToken(saved)?.let { return it.copy(trialRemainingMs = trialRem) }
        }
        return LicenseState(
            deviceCode = deviceCode,
            isHardwareBound = isHardwareBound,
            trialRemainingMs = trialRem,
        )
    }

    private fun tokenDevice(token: String): String? = runCatching {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "FX1") return null
        val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        JSONObject(String(payloadBytes, Charsets.UTF_8)).optString("dev", "")
    }.getOrNull()

    private fun verifyToken(token: String): LicenseState? {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "FX1") return null
        return runCatching {
            val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val sigBytes = Base64.decode(parts[2], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val pubBytes = Base64.decode(ED25519_PUBLIC_KEY_SPKI_B64, Base64.DEFAULT)
            if (!Ed25519Verifier.verify(pubBytes, payloadBytes, sigBytes)) return null

            val json = JSONObject(String(payloadBytes, Charsets.UTF_8))
            val dev = json.optString("dev", "")
            val validDevice = dev.isEmpty() || dev == "*" ||
                dev.equals(deviceCode, ignoreCase = true) ||
                dev.equals(legacyDeviceCode, ignoreCase = true)
            if (!validDevice) return null
            val exp = json.optLong("exp", 0L)
            if (exp > 0L && System.currentTimeMillis() > exp) return null

            LicenseState(
                isPro = true,
                tier = json.optString("tier", "Pro 永久版"),
                licenseId = json.optString("id", "PRO"),
                deviceCode = deviceCode,
                isHardwareBound = isHardwareBound,
                expireAt = exp,
                gatingEnforced = PRO_GATING_ENFORCED,
            )
        }.getOrNull()
    }

    companion object {
        private const val KEY_TOKEN = "signed_token"
        private const val KEY_HW_DEVICE_CODE = "hw_device_code"
        private const val KEY_FIRST_INSTALL_TS = "first_install_ts"
        private const val KEY_MAX_SEEN_TS = "max_seen_ts"
        private const val KEY_AUTO_CLOUD_BACKUP = "auto_cloud_backup"
        private const val KEY_LAST_AUTO_BACKUP_DATE = "last_auto_backup_date"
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

        private fun computeLegacyDeviceCode(context: Context): String {
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty()
            val raw = "$androidId:${Build.BOARD}:${Build.MODEL}:FreezerX-v1"
            val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            return hash.take(6).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
        }

        private fun computeHardwareDeviceCode(hwSerial: String): String {
            val raw = "${hwSerial.uppercase()}:${Build.BOARD}:FreezerX-HW-v2"
            val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            return hash.take(6).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
        }
    }
}
