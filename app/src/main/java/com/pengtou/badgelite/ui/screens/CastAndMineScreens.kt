package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.BuildConfig
import com.pengtou.badgelite.R
import com.pengtou.badgelite.data.storage.AppThemeMode
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.formatStorageSize
import com.pengtou.badgelite.ui.theme.BackLinkButton
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.SettingTile
import com.pengtou.badgelite.ui.theme.WorkCircleImage
import com.pengtou.badgelite.ui.theme.insetBorder
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder

@Composable
fun ColumnScope.CastPanelScreen(state: BadgeUiState, vm: BadgeViewModel) {
    Box(modifier = Modifier.fillMaxWidth()) {
        BackLinkButton { vm.closeCast() }
    }
    Text("万人同频", fontSize = 25.sp, color = BadgeColors.TextPrimary)
    if (state.castImageId >= 0) {
        WorkCircleImage(id = state.castImageId, photos = state.photos, modifier = Modifier.fillMaxWidth(0.72f))
    }
    if (state.castPreparing || state.castActive) {
        Text(
            text = if (state.castPreparing) "正在准备同频图片…" else "正在同频…",
            fontSize = 16.sp,
            color = BadgeColors.TextPrimary
        )
        if (state.castCount > 0) {
            Text("已送达 ${state.castCount} 台", fontSize = 16.sp, color = BadgeColors.Pink)
        }
        if (state.castHint) {
            Text("暂未收到吧唧回应，请稍后重试", fontSize = 13.sp, color = BadgeColors.Muted, lineHeight = 21.sp)
        }
        PrimaryActionButton("停止同频") { vm.stopCast(showResult = true) }
    } else if (state.castDone) {
        Text("同频已结束，已送达 ${state.castCount} 台", fontSize = 16.sp, color = BadgeColors.TextPrimary)
        PrimaryActionButton("完成") { vm.closeCast() }
    }
}

@Composable
fun ColumnScope.AiSettingsScreen(state: BadgeUiState, vm: BadgeViewModel) {
    var showKey by rememberSaveable { mutableStateOf(false) }
    var modelPickerOpen by rememberSaveable { mutableStateOf(false) }
    val normalizedEndpoint = remember(state.address) { AiProtocol.endpoint(state.address) }
    val sameSavedEndpoint = state.configured && normalizedEndpoint.isNotEmpty() && normalizedEndpoint == state.savedUrl
    val cardShape = RoundedCornerShape(16.dp)
    val busy = state.configuring || state.fetchingModels

    // 标题行：返回、标题、配置状态压在同一行，省掉单独的一行返回按钮
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BackLinkButton(label = "‹", enabled = !state.configuring) { vm.closeAiConfig() }
        Text(
            text = "AI 服务设置",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = BadgeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (state.configured) BadgeColors.StyleActive else BadgeColors.SecondarySurface)
                .border(
                    width = 1.dp,
                    color = if (state.configured) BadgeColors.StyleActiveBorder else BadgeColors.PanelBorder,
                    shape = RoundedCornerShape(999.dp)
                )
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = when {
                    state.presetOnly -> "预置"
                    state.configured -> "已配置"
                    else -> "未配置"
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (state.configured) BadgeColors.StyleActiveText else BadgeColors.Muted
            )
        }
    }

    // 分组卡片 1：接口与密钥（标签与输入框同行，进一步压缩纵向空间）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "服务地址",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = BadgeColors.Muted,
                modifier = Modifier.width(58.dp)
            )
            BadgeTextField(
                value = state.address,
                onValueChange = { vm.updateAiAddress(it) },
                placeholder = "https://example.com/v1",
                enabled = !busy,
                modifier = Modifier.weight(1f),
                inset = true
            )
        }
        Text(
            text = when {
                state.address.isBlank() -> "填写 OpenAI 兼容 HTTPS 地址，可只填到 /v1"
                normalizedEndpoint.isEmpty() -> "地址格式无效，请使用不含参数的 HTTPS 链接"
                else -> "生图接口：$normalizedEndpoint"
            },
            fontSize = 12.sp,
            color = if (state.address.isNotBlank() && normalizedEndpoint.isEmpty()) BadgeColors.Danger else BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "API Key",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = BadgeColors.Muted,
                modifier = Modifier.width(58.dp)
            )
            BadgeTextField(
                value = state.draftKey,
                onValueChange = { vm.updateAiDraftKey(it) },
                placeholder = if (sameSavedEndpoint) "留空保留原密钥" else "粘贴服务密钥（sk-…）",
                enabled = !busy,
                modifier = Modifier.weight(1f),
                inset = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        onClick = { showKey = !showKey }
                    ) {
                        Text(
                            text = if (showKey) "隐藏" else "显示",
                            fontSize = 13.sp,
                            color = BadgeColors.Pink
                        )
                    }
                }
            )
        }
        if (sameSavedEndpoint && state.draftKey.isEmpty()) {
            Text(
                text = if (state.presetOnly) {
                    "当前使用随包预置的生图服务，无需填写；保存后会改为本机配置"
                } else {
                    "密钥已加密保存在本机，更换服务地址后需重新填写"
                },
                fontSize = 12.sp,
                color = BadgeColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // 分组卡片 2：生图模型与拉取列表
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "生图模型",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = BadgeColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { vm.fetchAiModels() },
                enabled = !busy && normalizedEndpoint.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                border = insetBorder(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.InsetSurface,
                    contentColor = BadgeColors.Pink,
                    disabledContainerColor = BadgeColors.InsetSurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.height(34.dp)
            ) {
                Text(
                    text = if (state.fetchingModels) "获取中…" else "获取模型",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        BadgeTextField(
            value = state.model,
            onValueChange = { vm.updateAiModel(it) },
            placeholder = AiProtocol.DEFAULT_MODEL,
            enabled = !state.configuring,
            inset = true
        )

        if (state.modelsHint.isNotEmpty()) {
            Text(
                text = state.modelsHint,
                fontSize = 12.sp,
                color = if (state.availableModels.isNotEmpty()) BadgeColors.Pink else BadgeColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (state.availableModels.isNotEmpty()) {
            val previewModels = remember(state.availableModels) { state.availableModels.take(4) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                previewModels.forEach { modelId ->
                    val selected = state.model.trim() == modelId
                    val itemShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(itemShape)
                            .background(if (selected) BadgeColors.StyleActive else BadgeColors.InsetSurface)
                            .border(
                                width = 1.dp,
                                color = if (selected) BadgeColors.StyleActiveBorder else BadgeColors.InsetBorder,
                                shape = itemShape
                            )
                            .clickable(enabled = !state.configuring) { vm.selectAiModel(modelId) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = modelId,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) BadgeColors.StyleActiveText else BadgeColors.TextMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (AiProtocol.isLikelyImageModel(modelId)) {
                            Text(
                                text = "生图",
                                fontSize = 11.sp,
                                color = BadgeColors.Pink
                            )
                        }
                        if (selected) {
                            Text(
                                text = "✓",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = BadgeColors.Pink
                            )
                        }
                    }
                }
                if (state.availableModels.size > previewModels.size) {
                    TextButton(
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        onClick = { modelPickerOpen = true },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(
                            text = "查看全部 ${state.availableModels.size} 个并搜索 ›",
                            fontSize = 13.sp,
                            color = BadgeColors.Pink
                        )
                    }
                }
            }
        }
    }

    // 底部操作：清除与保存并排，不再单独占一行。
    // 仅使用预置服务时本机没有可清除的自定义配置，隐藏清除入口。
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val showClear = state.configured && !state.presetOnly
        if (showClear) {
            Button(
                onClick = { vm.requestClearAiService() },
                enabled = !busy,
                shape = RoundedCornerShape(14.dp),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.Danger,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Text("清除配置", fontSize = 15.sp, maxLines = 1, softWrap = false)
            }
        }
        PrimaryActionButton(
            label = if (state.configuring) "保存中…" else "保存设置",
            enabled = !busy,
            modifier = Modifier.weight(if (showClear) 1.4f else 1f),
            height = 48.dp
        ) {
            vm.applyAiConfig()
        }
    }

    // 模型列表被清空（重新拉取失败 / 更换地址）时同步收起弹窗，
    // 否则下次拿到任何非空列表都会让弹窗自己冒出来。
    LaunchedEffect(state.availableModels.isEmpty()) {
        if (state.availableModels.isEmpty()) modelPickerOpen = false
    }

    if (modelPickerOpen && state.availableModels.isNotEmpty()) {
        AiModelPickerDialog(
            models = state.availableModels,
            currentModel = state.model.trim(),
            onSelect = {
                vm.selectAiModel(it)
                modelPickerOpen = false
            },
            onDismiss = { modelPickerOpen = false }
        )
    }
}

@Composable
private fun AiModelPickerDialog(
    models: List<String>,
    currentModel: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val imageOnlyCount = remember(models) { models.count { AiProtocol.isLikelyImageModel(it) } }
    var imageOnly by remember(models) { mutableStateOf(imageOnlyCount > 0) }

    val filtered = remember(models, search, imageOnly) {
        val kw = search.trim().lowercase()
        models.filter { id ->
            val passType = !imageOnly || AiProtocol.isLikelyImageModel(id)
            val passSearch = kw.isEmpty() || id.lowercase().contains(kw)
            passType && passSearch
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BadgeColors.Panels,
        titleContentColor = BadgeColors.TextPrimary,
        textContentColor = BadgeColors.TextMain,
        title = {
            Text(
                text = "选择生图模型（${models.size}）",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BadgeTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = "搜索模型名称",
                    inset = true
                )
                if (imageOnlyCount in 1 until models.size) {
                    SegmentedControl(
                        labels = listOf("推荐生图 ($imageOnlyCount)", "全部 (${models.size})"),
                        selectedIndex = if (imageOnly) 0 else 1,
                        onSelect = { imageOnly = (it == 0) },
                        inset = true
                    )
                }
                if (filtered.isEmpty()) {
                    Text(
                        text = "没有匹配的模型",
                        fontSize = 14.sp,
                        color = BadgeColors.Muted,
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                    ) {
                        items(filtered, key = { it }) { modelId ->
                            val active = modelId == currentModel
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(modelId) }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = modelId,
                                    fontSize = 14.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) BadgeColors.Pink else BadgeColors.TextMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (AiProtocol.isLikelyImageModel(modelId)) {
                                    Text("生图", fontSize = 11.sp, color = BadgeColors.Pink)
                                }
                                if (active) {
                                    Text("✓", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = BadgeColors.Pink)
                                }
                            }
                            HorizontalDivider(color = BadgeColors.InsetBorder.copy(alpha = 0.5f))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = BadgeColors.Muted)
            }
        }
    )
}

@Composable
fun ColumnScope.TapPlaceholderScreen() {
    // 空状态：图标 + 标题 + 说明 + 状态标签成组居中，与其它模块页的视觉重心保持一致
    Image(
        painter = painterResource(R.drawable.ic_tap),
        contentDescription = null,
        colorFilter = ColorFilter.tint(BadgeColors.Muted),
        modifier = Modifier.size(96.dp)
    )
    Text("碰一碰，换吧唧", color = BadgeColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Text(
        text = "双方确认后才会交换图片。\n添加好友需要另行同意。",
        textAlign = TextAlign.Center,
        color = BadgeColors.Muted,
        fontSize = 14.sp,
        lineHeight = 22.sp
    )
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(BadgeColors.StyleActive)
            .border(1.dp, BadgeColors.StyleActiveBorder, RoundedCornerShape(999.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(
            text = "功能未接入",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = BadgeColors.StyleActiveText
        )
    }
}

@Composable
fun ColumnScope.MineScreen(state: BadgeUiState, vm: BadgeViewModel) {
    var themePickerOpen by rememberSaveable { mutableStateOf(false) }

    SettingRow("我的设备", if (state.connected) "已连接" else "未连接", height = 56.dp) { vm.openDevice() }
    SettingRow(
        "AI 服务设置",
        when {
            state.generating -> "生成中"
            state.presetOnly -> "预置可用"
            state.configured -> "已配置"
            else -> "未配置"
        },
        enabled = !state.configuring && !state.generating,
        height = 56.dp
    ) { vm.showAiConfig() }

    val themeRowShape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(themeRowShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, themeRowShape)
            .clickable { themePickerOpen = !themePickerOpen }
            .padding(horizontal = 17.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "外观主题",
            fontSize = 16.sp,
            color = BadgeColors.TextMain,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "${state.themeMode.label}  ${if (themePickerOpen) "−" else "›"}",
            fontSize = 14.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (themePickerOpen) {
        val modes = AppThemeMode.entries
        SegmentedControl(
            labels = modes.map { it.label },
            selectedIndex = modes.indexOf(state.themeMode).coerceAtLeast(0),
            onSelect = { idx -> vm.setThemeMode(modes[idx]) }
        )
    }

    SettingRow("家长守护", "未接入", height = 56.dp) { vm.note("内容审核与使用时段尚未接入") }
    SettingRow("隐私与数据", "本机存储", height = 56.dp) { vm.openPrivacyPage() }
    val updateValue = when {
        state.updateChecking -> "检查中…"
        state.updateDownloading -> "下载中 ${state.updateProgress}%"
        state.updateRelease != null -> "发现 v${state.updateRelease.version}"
        state.updateChecked -> "已是最新"
        else -> "点击检查"
    }
    SettingRow(
        "检查更新",
        updateValue,
        enabled = !state.updateChecking && !state.updateDownloading,
        height = 56.dp
    ) { vm.checkUpdate() }
    Text(
        text = "当前版本 v${BuildConfig.VERSION_NAME}",
        color = BadgeColors.Muted,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
    )
}

@Composable
fun ColumnScope.PrivacyDataScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    onOpenAppSettings: () -> Unit
) {
    val stats = state.storageStats
    val busy = state.storageBusy || state.operation || state.sending
    val cardShape = RoundedCornerShape(14.dp)

    // 标题行：返回与标题同行
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BackLinkButton(label = "‹", enabled = !state.storageBusy) { vm.closePrivacyPage() }
        Text(
            text = "隐私与数据",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = BadgeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }

    // 本机数据处理说明：四条原则压成 2×2 网格
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "数据处理原则",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = BadgeColors.TextPrimary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrivacyCell(
                title = "相册与作品",
                detail = "仅本机裁剪保存，不上传",
                modifier = Modifier.weight(1f)
            )
            PrivacyCell(
                title = "AI 密钥",
                detail = "硬件密钥库加密保存",
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrivacyCell(
                title = "设备连接",
                detail = "仅手机与已配对吧唧",
                modifier = Modifier.weight(1f)
            )
            PrivacyCell(
                title = "版本更新",
                detail = "仅拉取公开版本与安装包",
                modifier = Modifier.weight(1f)
            )
        }
    }

    // 本机存储占用：三项并排成一行
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "本机存储占用",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = BadgeColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatStorageSize(stats.totalBytes),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = BadgeColors.Pink
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StorageStatCell(
                label = "自建作品",
                value = "${stats.workCount} 张",
                sub = formatStorageSize(stats.worksBytes),
                modifier = Modifier.weight(1f)
            )
            StorageStatCell(
                label = "预览缓存",
                value = "${stats.previewCacheCount} 张",
                sub = formatStorageSize(stats.previewCacheBytes),
                modifier = Modifier.weight(1f)
            )
            StorageStatCell(
                label = "更新包",
                value = formatStorageSize(stats.updateCacheBytes),
                sub = "",
                modifier = Modifier.weight(1f)
            )
        }
    }

    // 操作入口：2×2 磁贴
    val hasWorks = stats.workCount > 0 || state.photos.any { it.isNotEmpty() }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingTile(
            label = "清理缓存",
            value = if (state.storageBusy) "清理中…" else formatStorageSize(stats.clearableCacheBytes),
            enabled = !busy && !state.updateDownloading,
            modifier = Modifier.weight(1f)
        ) { vm.requestClearCache() }
        SettingTile(
            label = "系统权限",
            value = "蓝牙与安装",
            modifier = Modifier.weight(1f)
        ) { onOpenAppSettings() }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingTile(
            label = "清除 AI 密钥",
            value = when {
                state.presetOnly -> "使用预置"
                state.configured -> "已保存"
                else -> "未配置"
            },
            enabled = state.configured && !state.presetOnly && !state.configuring && !state.generating,
            modifier = Modifier.weight(1f)
        ) { vm.requestClearAiService() }
        SettingTile(
            label = "清空自建作品",
            value = if (hasWorks) "${stats.workCount} 张可删除" else "暂无作品",
            enabled = hasWorks && !busy && !state.cropBusy,
            danger = true,
            modifier = Modifier.weight(1f)
        ) { vm.requestClearAllWorks() }
    }
}

@Composable
private fun PrivacyCell(title: String, detail: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(BadgeColors.InsetSurface)
            .border(1.dp, BadgeColors.InsetBorder, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = BadgeColors.TextMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = detail,
            fontSize = 12.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StorageStatCell(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(BadgeColors.InsetSurface)
            .border(1.dp, BadgeColors.InsetBorder, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = BadgeColors.TextMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sub.isNotEmpty()) {
            Text(
                text = sub,
                fontSize = 11.sp,
                color = BadgeColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
