package dev.freezerx.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.root.RomDebloatManager
import dev.freezerx.app.root.RootFreezerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RomDebloatModalSheet(
    visible: Boolean,
    rootController: RootFreezerController,
    hasProAccess: Boolean = false,
    onOpenActivation: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalFreezerPalette.current
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<RomDebloatManager.ScanResult?>(null) }
    var selectedPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var disableVendorFreezer by remember { mutableStateOf(false) }
    var expandedCats by remember { mutableStateOf(setOf("ads_telemetry", "bloat_stubs", "quickapp")) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    fun runScan(forceCloud: Boolean) {
        loading = true
        statusMsg = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                RomDebloatManager.scanDevice(
                    context = context,
                    root = rootController,
                    allowCloud = hasProAccess,
                    forceCloudRefresh = forceCloud && hasProAccess,
                )
            }
            scan = res
            val saved = RomDebloatManager.getSavedSelection(context)
            val validSet = res.items.filter { it.lockedReason == null }.map { it.packageName }.toSet()
            selectedPkgs = if (saved.isNotEmpty()) {
                saved.intersect(validSet)
            } else {
                res.items.filter { it.tier == "safe" && it.lockedReason == null }.map { it.packageName }.toSet()
            }
            disableVendorFreezer = RomDebloatManager.getSavedDisableVendorFreezer(context) ||
                (res.rom.hasVendorFreezerTweak && !res.rom.vendorFreezerActive && res.moduleInstalled)
            loading = false
        }
    }

    LaunchedEffect(visible) {
        if (visible && scan == null) {
            runScan(forceCloud = false)
        }
    }

    val grouped = remember(scan?.items) { scan?.items?.groupBy { it.categoryKey }.orEmpty() }

    FreezerModalSheet(
        visible = visible,
        title = "ROM 专属精简 & 防冲突 (Beta)",
        onDismiss = { if (!busy) onDismiss() },
    ) {
        if (loading || scan == null) {
            item {
                LiquidGlassCard(radius = 22.dp, contentPadding = 18.dp) {
                    Text(
                        "正在扫描当前 ROM 与可安全精简的系统预装…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondaryContent,
                    )
                }
            }
            return@FreezerModalSheet
        }

        val current = scan!!

        // 1. ROM Detection & Safety Guard Card
        item(key = "debloat-header") {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            current.rom.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${current.rulesSource} v${current.rulesVersion} · 本机匹配 ${current.items.size} 项",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = (if (current.moduleInstalled) palette.success else palette.accent).copy(alpha = 0.16f),
                    ) {
                        Text(
                            if (current.moduleInstalled) "模块已部署" else "未部署",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (current.moduleInstalled) palette.success else palette.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "安全保障：采用独立模块 freezerx_debloat（不碰 freezerx_helper），内置 355 条防卡米红线硬锁死 + 3 次未开机自动回滚看门狗。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                if (current.rolledBackNotice) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "提示：看门狗检测到上次启动未完成，已自动停用精简模块保护系统正常开机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF9F0A),
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (current.rom.hasVendorFreezerTweak) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = palette.separator)
                    Spacer(Modifier.height(8.dp))
                    GlassSwitchLine(
                        title = "关闭厂商自带墓碑（推荐）",
                        subtitle = current.rom.vendorFreezerDesc,
                        checked = disableVendorFreezer,
                        onCheckedChange = { disableVendorFreezer = it },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    LiquidActionButton(
                        compact = true,
                        enabled = !busy,
                        onClick = {
                            selectedPkgs = current.items
                                .filter { it.tier == "safe" && it.lockedReason == null }
                                .map { it.packageName }
                                .toSet()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("全选安全档", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    LiquidActionButton(
                        compact = true,
                        enabled = !busy,
                        onClick = { selectedPkgs = emptySet() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("清空选择", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    LiquidActionButton(
                        compact = true,
                        enabled = !busy && !loading,
                        onClick = {
                            if (!hasProAccess) {
                                onDismiss()
                                onOpenActivation()
                            } else {
                                runScan(forceCloud = true)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (hasProAccess) "刷新云端库" else "云端库 · Pro",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // 2. Categorized Debloat Items
        val catOrder = listOf(
            "ads_telemetry",
            "bloat_stubs",
            "quickapp",
            "vendor_ai",
            "car_interconnect",
            "vendor_cloud",
            "duplicate_apps",
            "misc_bloat",
        )
        for (catKey in catOrder) {
            val entries = grouped[catKey].orEmpty()
            if (entries.isEmpty()) continue
            val catTitle = current.categoryNames[catKey] ?: catKey
            val expanded = catKey in expandedCats
            val selectable = entries.filter { it.lockedReason == null }
            val chosenCount = selectable.count { it.packageName in selectedPkgs }

            item(key = "cat-hdr-$catKey") {
                Surface(
                    shape = ContinuousRoundedRectangle(18.dp),
                    color = palette.elevatedBackground.copy(alpha = if (palette.isDark) 0.78f else 0.90f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedCats = if (expanded) expandedCats - catKey else expandedCats + catKey
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                catTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.content,
                            )
                            Text(
                                "已选 $chosenCount / ${entries.size} 项 · 点击${if (expanded) "收起" else "展开"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.secondaryContent,
                            )
                        }
                        if (selectable.isNotEmpty()) {
                            val allSel = chosenCount == selectable.size
                            LiquidActionButton(
                                compact = true,
                                onClick = {
                                    val ids = selectable.map { it.packageName }.toSet()
                                    selectedPkgs = if (allSel) selectedPkgs - ids else selectedPkgs + ids
                                },
                            ) {
                                Text(if (allSel) "全不选" else "本类全选", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }

            if (expanded) {
                items(entries, key = { "deb-${it.packageName}" }) { entry ->
                    val locked = entry.lockedReason != null
                    val checked = !locked && entry.packageName in selectedPkgs
                    Surface(
                        shape = ContinuousRoundedRectangle(14.dp),
                        color = palette.elevatedBackground.copy(alpha = if (palette.isDark) 0.62f else 0.78f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !locked && !busy) {
                                selectedPkgs = if (checked) selectedPkgs - entry.packageName else selectedPkgs + entry.packageName
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = !locked && !busy,
                                onCheckedChange = { on ->
                                    selectedPkgs = if (on) selectedPkgs + entry.packageName else selectedPkgs - entry.packageName
                                },
                            )
                            Spacer(Modifier.width(4.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        entry.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = if (locked) palette.secondaryContent else palette.content,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    val isSafe = entry.tier == "safe"
                                    Surface(
                                        shape = CircleShape,
                                        color = (if (isSafe) palette.success else Color(0xFFFF9F0A)).copy(alpha = 0.15f),
                                    ) {
                                        Text(
                                            if (isSafe) "安全" else "进阶",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isSafe) palette.success else Color(0xFFFF9F0A),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    entry.packageName,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = palette.secondaryContent,
                                )
                                entry.lockedReason?.let { reason ->
                                    Text(
                                        reason,
                                        fontSize = 11.sp,
                                        color = Color(0xFFFF9F0A),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Action & Cloud Co-build Footer Card
        item(key = "debloat-actions") {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                LiquidActionButton(
                    enabled = !busy,
                    prominent = true,
                    onClick = {
                        busy = true
                        statusMsg = null
                        val chosen = current.items.filter { it.packageName in selectedPkgs && it.lockedReason == null }
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                RomDebloatManager.applyDebloatModule(
                                    context = context,
                                    root = rootController,
                                    rom = current.rom,
                                    selectedItems = chosen,
                                    disableVendorFreezer = disableVendorFreezer,
                                )
                            }
                            res.onSuccess { msg ->
                                statusError = false
                                statusMsg = msg
                                scan = current.copy(moduleInstalled = true, rolledBackNotice = false)
                            }.onFailure { err ->
                                statusError = true
                                statusMsg = "应用失败：${err.message ?: "请检查 Root 权限"}"
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            busy -> if (current.moduleInstalled) "正在实时同步精简清单…" else "正在首次安装精简底座模块…"
                            current.moduleInstalled -> "实时同步增减（无需重刷模块 · 已选 ${selectedPkgs.size} 项）"
                            else -> "首次安装精简模块（已选 ${selectedPkgs.size} 项）"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    LiquidActionButton(
                        compact = true,
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusMsg = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    RomDebloatManager.restoreAllDebloat(context, rootController)
                                }
                                res.onSuccess { msg ->
                                    statusError = false
                                    statusMsg = msg
                                    selectedPkgs = emptySet()
                                    disableVendorFreezer = false
                                    scan = current.copy(moduleInstalled = false, rolledBackNotice = false)
                                }.onFailure { err ->
                                    statusError = true
                                    statusMsg = "恢复失败：${err.message}"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("一键恢复全部", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    LiquidActionButton(
                        compact = true,
                        enabled = !busy && current.unknownSystemPackages.isNotEmpty(),
                        onClick = {
                            busy = true
                            statusMsg = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    RomDebloatManager.reportUnknownPackages(current.rom, current.unknownSystemPackages)
                                }
                                res.onSuccess { msg ->
                                    statusError = false
                                    statusMsg = msg
                                }.onFailure { err ->
                                    statusError = true
                                    statusMsg = err.message ?: "上报失败"
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "上报未知系统包 (${current.unknownSystemPackages.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                statusMsg?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusError) Color(0xFFFF453A) else palette.success,
                    )
                }
            }
        }
    }
}
