package com.scluzlep.syncclipboard.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.scluzlep.syncclipboard.BuildConfig
import com.scluzlep.syncclipboard.model.PaletteStyleOption
import com.scluzlep.syncclipboard.model.ThemeMode
import com.scluzlep.syncclipboard.ui.theme.SyncInnerShape
import com.scluzlep.syncclipboard.ui.theme.SyncThemeExtras
import com.scluzlep.syncclipboard.ui.theme.paletteStyleDescription
import com.scluzlep.syncclipboard.ui.theme.paletteStyleLabel
import com.scluzlep.syncclipboard.ui.theme.themeModeLabel
import com.scluzlep.syncclipboard.ui.viewmodel.MainViewModel
import com.scluzlep.syncclipboard.ui.viewmodel.UpdateUiState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.roundToInt

private const val GITHUB_REPO_URL = "https://github.com/Scluzlep/syncclipboard-Xposed"
private const val GITHUB_RELEASES_URL = "https://github.com/Scluzlep/syncclipboard-Xposed/releases"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    viewModel: MainViewModel,
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val cfg by viewModel.configFlow.collectAsState()
    val svc by viewModel.xposedServiceState.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val actionFeedback by viewModel.actionFeedback.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshInstallPermissionState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val colors = MiuixTheme.colorScheme
    val statusColors = SyncThemeExtras.statusColors
    val supportsSystemMonet = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    var pendingExportIncludePasswords by remember { mutableStateOf<Boolean?>(null) }
    var showExportChoiceDialog by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val includePwd = pendingExportIncludePasswords ?: false
        pendingExportIncludePasswords = null
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val payload = viewModel.exportConfigJson(includePasswords = includePwd)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            }
            viewModel.setFeedback("已导出配置文件" + if (includePwd) "（含密码）" else "（已脱敏）")
        }.onFailure { err ->
            viewModel.setFeedback("导出失败：${err.message ?: err.javaClass.simpleName}")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            } ?: error("无法读取所选文件")
            viewModel.importConfigJson(raw)
        }.onFailure { err ->
            viewModel.setFeedback("导入失败：${err.message ?: err.javaClass.simpleName}")
        }
    }

    val lsposedVersionText = if (svc.isServiceBound) {
        val fwName = svc.frameworkName.ifBlank { "LSPosed" }
        val fwVer = svc.frameworkVersion.trim()
        val base = if (fwVer.isNotBlank()) "$fwName $fwVer" else fwName
        if (svc.apiVersion > 0) "$base (API ${svc.apiVersion})" else base
    } else {
        "未连接"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 20.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "sync_limits_title") {
            SmallTitle(
                text = "同步限制与息屏策略",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "sync_limits_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "自动下载大小上限",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceContainer
                        )
                        SyncStatusBadge(
                            text = "${cfg.autoDownloadMaxSizeMb} MB",
                            containerColor = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(5, 20, 50, 100, 500).forEach { mb ->
                            SyncFilterChip(
                                label = "${mb} MB",
                                selected = cfg.autoDownloadMaxSizeMb == mb,
                                onClick = { viewModel.setAutoDownloadMaxSizeMb(mb) }
                            )
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )

                SyncSwitchItem(
                    title = "图片自动写入系统剪贴板",
                    summary = "接收远端图片后通过 FileProvider 授权 SystemUI 写入剪贴板",
                    checked = cfg.writeImageToClipboard,
                    onCheckedChange = viewModel::setWriteImageToClipboard,
                    showDivider = true
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "息屏断开 SignalR 延迟",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceContainer
                        )
                        SyncStatusBadge(
                            text = if (cfg.screenOffDisconnectDelaySec == 0) {
                                "0s · 不断连"
                            } else {
                                "${cfg.screenOffDisconnectDelaySec}s"
                            },
                            containerColor = if (cfg.screenOffDisconnectDelaySec == 0) {
                                statusColors.okContainer
                            } else {
                                statusColors.neutralContainer
                            },
                            contentColor = if (cfg.screenOffDisconnectDelaySec == 0) {
                                statusColors.onOkContainer
                            } else {
                                statusColors.onNeutralContainer
                            }
                        )
                    }
                    Text(
                        text = "默认 0 秒（息屏持续保持长连接，依靠 Doze/eBPF 白名单与 15s 心跳收发，不弹剪贴板浮窗）",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(0 to "0s (不断连)", 30 to "30s", 60 to "60s", 300 to "300s").forEach { (sec, label) ->
                            SyncFilterChip(
                                label = label,
                                selected = cfg.screenOffDisconnectDelaySec == sec,
                                onClick = { viewModel.setScreenOffDisconnectDelaySec(sec) }
                            )
                        }
                    }
                }
            }
        }

        item(key = "otp_title") {
            SmallTitle(
                text = "验证码捕获 (OTP)",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "otp_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                SyncSwitchItem(
                    title = "自动捕获通知验证码",
                    summary = "默认开启：在 system_server 入队脱敏前提取验证码并同步（10s 同哈希防双传）",
                    checked = cfg.otpCaptureEnabled,
                    onCheckedChange = viewModel::setOtpCaptureEnabled,
                    showDivider = true
                )
                SyncSwitchItem(
                    title = "验证码同时写入本机剪贴板",
                    summary = "写入时标记 EXTRA_IS_SENSITIVE 敏感字段，便于其他设备与本机直接粘贴",
                    checked = cfg.writeOtpToClipboard,
                    enabled = cfg.otpCaptureEnabled,
                    onCheckedChange = viewModel::setWriteOtpToClipboard,
                    showDivider = false
                )
            }
        }

        item(key = "theme_title") {
            SmallTitle(
                text = "外观与莫奈取色",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "theme_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "主题模式",
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceContainer
                    )
                    val modes = ThemeMode.entries
                    SyncSegmentedControl(
                        options = modes.map { themeModeLabel(it) },
                        selectedIndex = modes.indexOf(cfg.themeMode).coerceAtLeast(0),
                        onSelected = { idx -> viewModel.setThemeMode(modes[idx]) }
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )

                SyncSwitchItem(
                    title = "莫奈取色",
                    summary = if (supportsSystemMonet) {
                        "随系统壁纸自动取色"
                    } else {
                        "系统低于 Android 12，使用 HyperOS 默认蓝"
                    },
                    checked = cfg.monetEnabled,
                    onCheckedChange = viewModel::setMonetEnabled,
                    showDivider = true
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "配色风格",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceContainer
                        )
                        SyncStatusBadge(
                            text = paletteStyleLabel(cfg.paletteStyle),
                            containerColor = if (cfg.monetEnabled) colors.primaryContainer else statusColors.neutralContainer,
                            contentColor = if (cfg.monetEnabled) colors.onPrimaryContainer else statusColors.onNeutralContainer
                        )
                    }

                    if (!cfg.monetEnabled) {
                        Text(
                            text = "已关闭莫奈取色，当前使用默认 HyperOS 蓝，开启后生效",
                            style = MiuixTheme.textStyles.footnote1,
                            color = colors.onSurfaceVariantSummary
                        )
                    }

                    val styles = PaletteStyleOption.entries
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        styles.chunked(3).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowItems.forEach { style ->
                                    val selected = cfg.paletteStyle == style
                                    Surface(
                                        onClick = { viewModel.setPaletteStyle(style) },
                                        modifier = Modifier.weight(1f),
                                        shape = SyncInnerShape,
                                        color = if (selected) colors.primaryContainer else colors.surfaceVariant,
                                        border = if (selected) {
                                            BorderStroke(1.dp, colors.primary)
                                        } else {
                                            BorderStroke(0.5.dp, colors.dividerLine)
                                        }
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = paletteStyleLabel(style),
                                                style = MiuixTheme.textStyles.footnote1,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = style.name,
                                                style = MiuixTheme.textStyles.footnote2,
                                                color = if (selected) {
                                                    colors.onPrimaryContainer.copy(alpha = 0.8f)
                                                } else {
                                                    colors.onSurfaceVariantSummary
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = SyncInnerShape,
                        color = colors.surfaceVariant
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "配色预览 · ${paletteStyleDescription(cfg.paletteStyle)}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.onSurfaceVariantSummary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ColorSwatchItem("主色", colors.primary)
                                ColorSwatchItem("主容器", colors.primaryContainer)
                                ColorSwatchItem("辅色", colors.secondary)
                                ColorSwatchItem("强调色", colors.tertiaryContainer)
                                ColorSwatchItem("卡片", colors.surfaceContainerHigh)
                            }
                        }
                    }
                }
            }
        }

        item(key = "app_config_title") {
            SmallTitle(
                text = "桌面入口与配置备份",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "app_config_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                SyncSwitchItem(
                    title = "隐藏桌面图标",
                    summary = "禁用 LauncherAlias 桌面入口（仍可通过 LSPosed 模块页或控制中心磁贴打开）",
                    checked = cfg.hideLauncherIcon,
                    onCheckedChange = viewModel::setHideLauncherIcon,
                    showDivider = true
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { showExportChoiceDialog = true },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                color = colors.secondaryContainer,
                                contentColor = colors.onSecondaryContainer
                            )
                        ) {
                            Text(
                                text = "导出配置 JSON",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSecondaryContainer
                            )
                        }
                        Button(
                            onClick = {
                                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary()
                        ) {
                            Text(
                                text = "导入配置 JSON",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onPrimary
                            )
                        }
                    }

                    if (actionFeedback.isNotBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = SyncInnerShape,
                            color = statusColors.infoContainer
                        ) {
                            Text(
                                text = actionFeedback,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MiuixTheme.textStyles.footnote1,
                                color = statusColors.onInfoContainer
                            )
                        }
                    }
                }
            }
        }

        item(key = "update_title") {
            SmallTitle(
                text = "版本更新",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "update_card") {
            AppUpdateCard(
                updateState = updateState,
                onCheckUpdates = viewModel::checkForUpdates,
                onStartDownload = viewModel::startUpdateDownload,
                onCancelDownload = viewModel::cancelUpdateDownload,
                onInstallOrGrant = viewModel::installDownloadedUpdateOrRequestPermission,
                onOpenReleasesPage = { url ->
                    runCatching { uriHandler.openUri(url) }
                }
            )
        }

        item(key = "about_title") {
            SmallTitle(
                text = "关于",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            )
        }

        item(key = "about_card") {
            Card(modifier = Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "软件名称",
                    summary = "SyncClipboard Xposed"
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )
                BasicComponent(
                    title = "软件版本",
                    summary = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )
                BasicComponent(
                    title = "模块开发者",
                    summary = "Scluzlep"
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )
                BasicComponent(
                    title = "GitHub",
                    summary = GITHUB_REPO_URL,
                    onClick = {
                        runCatching { uriHandler.openUri(GITHUB_REPO_URL) }
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp,
                    color = colors.dividerLine
                )
                BasicComponent(
                    title = "LSPosed 版本",
                    summary = lsposedVersionText
                )
            }
        }
    }

    if (showExportChoiceDialog) {
        Dialog(onDismissRequest = { showExportChoiceDialog = false }) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(CardDefaults.CornerRadius),
                color = colors.surfaceContainer,
                border = BorderStroke(0.5.dp, colors.dividerLine)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "导出配置 JSON",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceContainer
                    )
                    Text(
                        text = "请选择导出时是否包含服务器节点密码/Token。脱敏配置再次导入时会自动保留本机已有节点的密码。",
                        style = MiuixTheme.textStyles.body2,
                        color = colors.onSurfaceVariantSummary
                    )
                    Button(
                        onClick = {
                            showExportChoiceDialog = false
                            pendingExportIncludePasswords = false
                            exportLauncher.launch("syncclipboard-config-redacted.json")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary()
                    ) {
                        Text("脱敏导出（不含密码）", fontSize = 13.sp, color = colors.onPrimary)
                    }
                    Button(
                        onClick = {
                            showExportChoiceDialog = false
                            pendingExportIncludePasswords = true
                            exportLauncher.launch("syncclipboard-config-full.json")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            color = statusColors.warningContainer,
                            contentColor = statusColors.onWarningContainer
                        )
                    ) {
                        Text("完整导出（含密码）", fontSize = 13.sp, color = statusColors.onWarningContainer)
                    }
                    Button(
                        onClick = { showExportChoiceDialog = false },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            color = colors.secondaryContainer,
                            contentColor = colors.onSecondaryContainer
                        )
                    ) {
                        Text("取消", fontSize = 13.sp, color = colors.onSecondaryContainer)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUpdateCard(
    updateState: UpdateUiState,
    onCheckUpdates: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallOrGrant: () -> Unit,
    onOpenReleasesPage: (String) -> Unit
) {
    val colors = MiuixTheme.colorScheme
    val statusColors = SyncThemeExtras.statusColors

    val (badgeText, badgeBg, badgeFg) = when (updateState) {
        UpdateUiState.Idle -> Triple("点击检查", statusColors.neutralContainer, statusColors.onNeutralContainer)
        UpdateUiState.Checking -> Triple("检查中", statusColors.infoContainer, statusColors.onInfoContainer)
        is UpdateUiState.UpToDate -> Triple("已是最新", statusColors.okContainer, statusColors.onOkContainer)
        is UpdateUiState.UpdateAvailable -> Triple(
            "有新版本 ${updateState.result.latest.tagName}",
            colors.primaryContainer,
            colors.onPrimaryContainer
        )
        is UpdateUiState.Downloading -> {
            val pct = (updateState.progressFraction * 100f).roundToInt().coerceIn(0, 100)
            Triple("下载中 $pct%", statusColors.infoContainer, statusColors.onInfoContainer)
        }
        is UpdateUiState.ReadyToInstall -> Triple("SHA-256 校验通过", statusColors.okContainer, statusColors.onOkContainer)
        is UpdateUiState.Error -> Triple("更新异常", statusColors.errorContainer, statusColors.onErrorContainer)
    }

    val releaseInfo = when (updateState) {
        is UpdateUiState.UpToDate -> updateState.result.latest
        is UpdateUiState.UpdateAvailable -> updateState.result.latest
        is UpdateUiState.Downloading -> updateState.release
        is UpdateUiState.ReadyToInstall -> updateState.release
        is UpdateUiState.Error -> updateState.latestRelease
        UpdateUiState.Idle, UpdateUiState.Checking -> null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "当前版本 v${BuildConfig.VERSION_NAME}",
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceContainer
                )
                Text(
                    text = "Build ${BuildConfig.VERSION_CODE} · GitHub Releases 自动校验",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary
                )
            }
            SyncStatusBadge(
                text = badgeText,
                containerColor = badgeBg,
                contentColor = badgeFg
            )
        }

        if (releaseInfo != null) {
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerLine)
            Spacer(modifier = Modifier.height(10.dp))

            SyncKeyValueRow(label = "最新版本", value = releaseInfo.tagName)
            if (releaseInfo.apkSizeBytes > 0L) {
                Spacer(modifier = Modifier.height(4.dp))
                SyncKeyValueRow(
                    label = "安装包",
                    value = "${releaseInfo.apkName} · ${formatApkSize(releaseInfo.apkSizeBytes)}"
                )
            }
            val shaLabel = when {
                updateState is UpdateUiState.ReadyToInstall -> "已通过 64 位 SHA-256 校验"
                !releaseInfo.sha256SumsUrl.isNullOrBlank() -> "将使用 SHA256SUMS.txt 严格校验"
                !releaseInfo.assetSha256Hex.isNullOrBlank() -> "将使用 Release Digest SHA-256 校验"
                else -> "缺少 SHA-256 校验信息（安全拦截安装）"
            }
            Spacer(modifier = Modifier.height(4.dp))
            SyncKeyValueRow(
                label = "完整性校验",
                value = shaLabel,
                valueColor = if (updateState is UpdateUiState.ReadyToInstall) {
                    statusColors.ok
                } else {
                    colors.onSurfaceContainer
                }
            )
        }

        if (updateState is UpdateUiState.Downloading) {
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(updateState.progressFraction.coerceIn(0.02f, 1f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.primary)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            val totalLabel = if (updateState.totalBytes > 0L) {
                formatApkSize(updateState.totalBytes)
            } else {
                "未知大小"
            }
            Text(
                text = "已下载 ${formatApkSize(updateState.downloadedBytes)} / $totalLabel",
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary
            )
        }

        if (releaseInfo != null && releaseInfo.notes.isNotBlank() &&
            (updateState is UpdateUiState.UpdateAvailable || updateState is UpdateUiState.ReadyToInstall)
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = SyncInnerShape,
                color = colors.surfaceVariant
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 150.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "更新说明",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceContainer
                    )
                    Text(
                        text = releaseInfo.notes.trim(),
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary
                    )
                }
            }
        }

        if (updateState is UpdateUiState.Error) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = SyncInnerShape,
                color = statusColors.errorContainer
            ) {
                Text(
                    text = updateState.message,
                    modifier = Modifier.padding(10.dp),
                    style = MiuixTheme.textStyles.footnote1,
                    color = statusColors.onErrorContainer
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        when (updateState) {
            UpdateUiState.Idle,
            UpdateUiState.Checking,
            is UpdateUiState.UpToDate -> {
                Button(
                    onClick = onCheckUpdates,
                    enabled = updateState !is UpdateUiState.Checking,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary()
                ) {
                    Text(
                        text = if (updateState is UpdateUiState.Checking) "正在检查更新…" else "检查更新",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onPrimary
                    )
                }
            }

            is UpdateUiState.UpdateAvailable -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onCheckUpdates,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            color = colors.secondaryContainer,
                            contentColor = colors.onSecondaryContainer
                        )
                    ) {
                        Text("重新检查", fontSize = 13.sp, color = colors.onSecondaryContainer)
                    }
                    Button(
                        onClick = onStartDownload,
                        modifier = Modifier.weight(1.2f),
                        colors = ButtonDefaults.buttonColorsPrimary()
                    ) {
                        Text(
                            text = "下载并更新",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onPrimary
                        )
                    }
                }
            }

            is UpdateUiState.Downloading -> {
                Button(
                    onClick = onCancelDownload,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        color = statusColors.warningContainer,
                        contentColor = statusColors.onWarningContainer
                    )
                ) {
                    Text(
                        text = "取消下载",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusColors.onWarningContainer
                    )
                }
            }

            is UpdateUiState.ReadyToInstall -> {
                Button(
                    onClick = onInstallOrGrant,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary()
                ) {
                    Text(
                        text = if (updateState.canInstallPackages) "立即安装" else "授权安装未知应用",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onPrimary
                    )
                }
            }

            is UpdateUiState.Error -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onCheckUpdates,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            color = colors.secondaryContainer,
                            contentColor = colors.onSecondaryContainer
                        )
                    ) {
                        Text("检查更新", fontSize = 13.sp, color = colors.onSecondaryContainer)
                    }
                    if (updateState.latestRelease != null) {
                        Button(
                            onClick = onStartDownload,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary()
                        ) {
                            Text("下载并更新", fontSize = 13.sp, color = colors.onPrimary)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                text = "打开 Release 页面",
                onClick = { onOpenReleasesPage(releaseInfo?.htmlUrl?.takeIf { it.isNotBlank() } ?: GITHUB_RELEASES_URL) },
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

private fun formatApkSize(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

@Composable
private fun ColorSwatchItem(label: String, swatchColor: Color) {
    val colors = MiuixTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(swatchColor)
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            fontFamily = FontFamily.Default,
            color = colors.onSurfaceVariantSummary
        )
    }
}
