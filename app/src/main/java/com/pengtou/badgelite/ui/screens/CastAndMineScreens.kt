package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.SettingTile
import com.pengtou.badgelite.ui.theme.WorkCircleImage
import com.pengtou.badgelite.ui.theme.insetBorder
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder

@Composable
fun ColumnScope.CastPanelScreen(state: BadgeUiState, vm: BadgeViewModel) {
    if (state.castImageId >= 0) {
        WorkCircleImage(id = state.castImageId, photos = state.photos, modifier = Modifier.fillMaxWidth(0.56f))
        Text(
            text = vm.workName(state.castImageId),
            fontSize = 17.sp,
            color = BadgeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }

    when (state.castPhase) {
        "casting" -> {
            Text(
                text = "核对码  ${state.castCode}   ·   ${state.castSeconds} 秒",
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = BadgeColors.Pink,
                textAlign = TextAlign.Center
            )
            Text(
                text = "在各台吧唧下拉打开 Cast，数字一致再点 OK。",
                fontSize = 13.sp,
                color = BadgeColors.Muted,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "已送达 ${state.castCount} 台" + if (state.castTimedReveal) "    已就绪 ${state.castReady} 台" else "",
                fontSize = 18.sp,
                color = BadgeColors.TextPrimary,
                textAlign = TextAlign.Center
            )
            if (state.castTimedReveal) {
                PrimaryActionButton(
                    label = "统一揭晓 · ${state.castReady} 台",
                    enabled = state.castReady > 0
                ) { vm.showCast() }
                Text(
                    text = "只揭晓已就绪的设备，超时会取消。",
                    fontSize = 13.sp,
                    color = BadgeColors.Muted,
                    textAlign = TextAlign.Center
                )
            }
            if (state.castSeconds <= 22 && state.castReady == 0 && state.castCount == 0) {
                Text(
                    text = "暂无回应，请检查设备是否已加入相同的局域网并打开 Cast。",
                    fontSize = 13.sp,
                    color = BadgeColors.Muted,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Button(
                onClick = { vm.stopCast() },
                modifier = Modifier.fillMaxWidth(),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextPrimary
                )
            ) { Text("停止同频") }
        }

        "opening", "draining" -> {
            Text(
                text = if (state.castPhase == "opening") "正在准备同频图片…" else "正在核对送达结果…",
                fontSize = 15.sp,
                color = BadgeColors.Muted,
                textAlign = TextAlign.Center
            )
        }

        else -> {
            if (state.castPhase == "done") {
                Text(
                    text = "同频已结束，已送达 ${state.castCount} 台",
                    fontSize = 16.sp,
                    color = BadgeColors.Pink,
                    textAlign = TextAlign.Center
                )
            } else if (state.castPhase == "failed") {
                Text(
                    text = "同频暂不可用，请检查连接后重试。已送达 ${state.castCount} 台",
                    fontSize = 15.sp,
                    color = BadgeColors.Pink,
                    lineHeight = 21.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("统一揭晓", fontSize = 17.sp, color = BadgeColors.TextPrimary)
                Switch(
                    checked = state.castTimedReveal,
                    onCheckedChange = { vm.setCastTimedReveal(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = BadgeColors.Pink,
                        uncheckedThumbColor = BadgeColors.Muted,
                        uncheckedTrackColor = BadgeColors.SecondarySurface,
                        uncheckedBorderColor = BadgeColors.PanelBorder
                    )
                )
            }
            Text(
                text = if (state.castTimedReveal) "等大家就绪后，点击一次统一揭晓。" else "每台吧唧确认后立即展示，轻触屏幕恢复原图。",
                fontSize = 13.sp,
                color = BadgeColors.Muted,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "测试版仅限可信局域网。组内其他人也可能下载本图，请勿发送私密内容。",
                fontSize = 13.sp,
                color = BadgeColors.Muted,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "默认临时展示。长按吧唧上的图片收藏到本机图库，轻触退出。",
                fontSize = 13.sp,
                color = BadgeColors.Muted,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            PrimaryActionButton("开始同频 · 30 秒") { vm.startCast() }
        }
    }

    if (state.castDisplayOnly && state.castPhase == "casting") {
        Text(
            text = "图片超过图库单张大小限制，本次仅可临时展示。",
            fontSize = 14.sp,
            color = BadgeColors.Pink,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (state.castErrors > 0) {
        Text(
            text = "未确认请求 ${state.castErrors} 次，含重复尝试。",
            fontSize = 14.sp,
            color = BadgeColors.Muted,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun AiConfigStatusBadge(state: BadgeUiState) {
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
            text = if (state.configured) "已配置" else "未配置",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (state.configured) BadgeColors.StyleActiveText else BadgeColors.Muted
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.AiSettingsScreen(state: BadgeUiState, vm: BadgeViewModel) {
    var showKey by rememberSaveable { mutableStateOf(false) }
    var modelPickerOpen by rememberSaveable { mutableStateOf(false) }
    val normalizedEndpoint = remember(state.address) { AiProtocol.endpoint(state.address) }
    val sameSavedEndpoint = state.configured && normalizedEndpoint.isNotEmpty() && normalizedEndpoint == state.savedUrl
    val cardShape = RoundedCornerShape(16.dp)
    val busy = state.configuring || state.fetchingModels

    // 分组卡片 1：接口与密钥（标签在输入框上方、整行宽度，避免长地址被截断）
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "服务地址",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = BadgeColors.Muted
        )
        BadgeTextField(
            value = state.address,
            onValueChange = { vm.updateAiAddress(it) },
            placeholder = "https://example.com/v1",
            enabled = !busy,
            inset = true
        )
        val addressTrimmed = state.address.trim()
        val addressHint = when {
            addressTrimmed.isEmpty() -> "填写 OpenAI 兼容 HTTPS 地址，可只填到 /v1"
            normalizedEndpoint.isEmpty() -> "地址格式无效，请使用不含参数的 HTTPS 链接"
            normalizedEndpoint != addressTrimmed -> "生图接口：$normalizedEndpoint"
            else -> ""
        }
        if (addressHint.isNotEmpty()) {
            Text(
                text = addressHint,
                fontSize = 12.sp,
                color = if (addressTrimmed.isNotEmpty() && normalizedEndpoint.isEmpty()) BadgeColors.Danger else BadgeColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Text(
            text = "API Key",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = BadgeColors.Muted,
            modifier = Modifier.padding(top = 4.dp)
        )
        BadgeTextField(
            value = state.draftKey,
            onValueChange = { vm.updateAiDraftKey(it) },
            placeholder = if (sameSavedEndpoint) "留空保留原密钥" else "粘贴服务密钥（sk-…）",
            enabled = !busy,
            inset = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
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
        if (sameSavedEndpoint && state.draftKey.isEmpty()) {
            Text(
                text = "密钥已加密保存在本机，更换服务地址后需重新填写",
                fontSize = 12.sp,
                color = BadgeColors.Muted,
                lineHeight = 17.sp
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BadgeTextField(
                value = state.model,
                onValueChange = { vm.updateAiModel(it) },
                placeholder = "输入模型名后点添加",
                enabled = !state.configuring,
                inset = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { vm.addDraftAiModel() },
                enabled = !state.configuring && state.model.trim().isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                border = insetBorder(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.InsetSurface,
                    contentColor = BadgeColors.Pink,
                    disabledContainerColor = BadgeColors.InsetSurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.height(48.dp)
            ) {
                Text("添加", fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
            }
        }

        if (state.draftAiModels.isNotEmpty()) {
            Text(
                text = "已添加到创作页（${state.draftAiModels.size}）· 保存后出现在下拉框",
                fontSize = 12.sp,
                color = BadgeColors.Muted
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.draftAiModels.forEach { modelId ->
                    val chipShape = RoundedCornerShape(9.dp)
                    Row(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(BadgeColors.StyleActive)
                            .border(1.dp, BadgeColors.StyleActiveBorder, chipShape)
                            .clickable(enabled = !state.configuring) { vm.removeDraftAiModel(modelId) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = modelId,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = BadgeColors.StyleActiveText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "×",
                            fontSize = 13.sp,
                            color = BadgeColors.Pink
                        )
                    }
                }
            }
        }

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
                    val added = modelId in state.draftAiModels
                    val itemShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(itemShape)
                            .background(if (added) BadgeColors.StyleActive else BadgeColors.InsetSurface)
                            .border(
                                width = 1.dp,
                                color = if (added) BadgeColors.StyleActiveBorder else BadgeColors.InsetBorder,
                                shape = itemShape
                            )
                            .clickable(enabled = !state.configuring) { vm.toggleDraftAiModel(modelId) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = modelId,
                            fontSize = 13.sp,
                            fontWeight = if (added) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (added) BadgeColors.StyleActiveText else BadgeColors.TextMain,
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
                        Text(
                            text = if (added) "✓ 已添加" else "+ 添加",
                            fontSize = 12.sp,
                            fontWeight = if (added) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (added) BadgeColors.Pink else BadgeColors.Muted
                        )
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

    // 底部操作：仅在用户保存过自定义配置时显示「清除配置」
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val showClear = state.configured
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
            selectedModels = state.draftAiModels,
            onToggle = { vm.toggleDraftAiModel(it) },
            onDismiss = { modelPickerOpen = false }
        )
    }
}

@Composable
private fun AiModelPickerDialog(
    models: List<String>,
    selectedModels: List<String>,
    onToggle: (String) -> Unit,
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
                text = "勾选要添加的模型（已选 ${selectedModels.size}）",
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
                            val added = modelId in selectedModels
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggle(modelId) }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = modelId,
                                    fontSize = 14.sp,
                                    fontWeight = if (added) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (added) BadgeColors.Pink else BadgeColors.TextMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (AiProtocol.isLikelyImageModel(modelId)) {
                                    Text("生图", fontSize = 11.sp, color = BadgeColors.Pink)
                                }
                                Text(
                                    text = if (added) "✓ 已添加" else "+ 添加",
                                    fontSize = 12.sp,
                                    fontWeight = if (added) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (added) BadgeColors.Pink else BadgeColors.Muted
                                )
                            }
                            HorizontalDivider(color = BadgeColors.InsetBorder.copy(alpha = 0.5f))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = BadgeColors.Pink)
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
    val heroShape = RoundedCornerShape(16.dp)
    val groupShape = RoundedCornerShape(16.dp)
    val bat = state.status?.battery ?: -1
    val deviceName = state.selectedName.ifEmpty { "吧唧" }
    val deviceTitle = "设备管理"
    val deviceSubtitle = when {
        state.connected -> if (bat >= 0) "$deviceName · 电量 $bat% · 配网与测速" else "$deviceName · 配网、轮播间隔与测速"
        state.bound.isNotEmpty() -> "$deviceName · 离线 · 配网与蓝牙诊断"
        else -> "搜索配对、网络配置与蓝牙测速"
    }

    // 设备状态入口卡：承接顶部标题，避免下方列表悬在空屏中央
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(heroShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, heroShape)
            .clickable { vm.openDevice() }
            .padding(horizontal = 15.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(if (state.connected) BadgeColors.StyleActive else BadgeColors.SecondarySurface),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_device),
                contentDescription = null,
                modifier = Modifier.size(34.dp).alpha(if (state.connected) 1f else 0.78f)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = deviceTitle,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = BadgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = deviceSubtitle,
                fontSize = 12.sp,
                color = BadgeColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (state.connected) BadgeColors.StyleActive else BadgeColors.InsetSurface)
                .border(
                    width = 1.dp,
                    color = if (state.connected) BadgeColors.StyleActiveBorder else BadgeColors.InsetBorder,
                    shape = RoundedCornerShape(999.dp)
                )
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = when {
                    state.connected -> "已连接"
                    state.bound.isNotEmpty() -> "离线"
                    else -> "未连接"
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (state.connected) BadgeColors.StyleActiveText else BadgeColors.Pink
            )
        }
    }

    // 分组 1：偏好与服务
    MineSectionLabel("偏好与服务")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(groupShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, groupShape)
    ) {
        GroupedSettingRow(
            label = "AI 服务设置",
            value = when {
                state.generating -> "生成中"
                state.configured -> "已配置"
                else -> "未配置"
            },
            enabled = !state.configuring && !state.generating
        ) { vm.showAiConfig() }
        MineGroupDivider()
        GroupedSettingRow(
            label = "外观主题",
            value = state.themeMode.label,
            indicator = if (themePickerOpen) "−" else "›"
        ) { themePickerOpen = !themePickerOpen }
        if (themePickerOpen) {
            val modes = AppThemeMode.entries
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            ) {
                SegmentedControl(
                    labels = modes.map { it.label },
                    selectedIndex = modes.indexOf(state.themeMode).coerceAtLeast(0),
                    onSelect = { idx -> vm.setThemeMode(modes[idx]) },
                    inset = true,
                    itemHeight = 38.dp
                )
            }
        }
    }

    // 分组 2：安全与关于
    MineSectionLabel("安全与关于")
    val updateValue = when {
        state.updateChecking -> "检查中…"
        state.updateDownloading -> "下载中 ${state.updateProgress}%"
        state.updateRelease != null -> "发现 v${state.updateRelease.version}"
        state.updateChecked -> "已是最新"
        else -> "点击检查"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(groupShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, groupShape)
    ) {
        GroupedSettingRow(
            label = "家长守护",
            value = "未接入"
        ) { vm.note("内容审核与使用时段尚未接入") }
        MineGroupDivider()
        GroupedSettingRow(
            label = "隐私与数据",
            value = "本机存储"
        ) { vm.openPrivacyPage() }
        MineGroupDivider()
        GroupedSettingRow(
            label = "检查更新",
            value = updateValue,
            enabled = !state.updateChecking && !state.updateDownloading
        ) { vm.checkUpdate() }
    }

    Text(
        text = "当前版本 v${BuildConfig.VERSION_NAME}",
        color = BadgeColors.Muted,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
    )
}

@Composable
private fun ColumnScope.MineSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = BadgeColors.Muted,
        modifier = Modifier
            .align(Alignment.Start)
            .padding(start = 6.dp, top = 6.dp)
    )
}

@Composable
private fun MineGroupDivider() {
    HorizontalDivider(
        color = BadgeColors.InsetBorder.copy(alpha = 0.45f),
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}

@Composable
private fun GroupedSettingRow(
    label: String,
    value: String,
    indicator: String = "›",
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            color = BadgeColors.TextMain,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$value  $indicator",
            fontSize = 14.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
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
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrivacyCell(
                title = "相册与作品",
                detail = "仅本机裁剪保存，不上传",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            PrivacyCell(
                title = "AI 密钥",
                detail = "硬件密钥库加密保存",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrivacyCell(
                title = "设备连接",
                detail = "仅手机与已配对吧唧",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            PrivacyCell(
                title = "版本更新",
                detail = "仅拉取公开版本与安装包",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }

    // 本机存储占用：三项并排成一行，等高对齐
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
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StorageStatCell(
                label = "自建作品",
                value = "${stats.workCount} 张",
                sub = formatStorageSize(stats.worksBytes),
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            StorageStatCell(
                label = "预览缓存",
                value = "${stats.previewCacheCount} 张",
                sub = formatStorageSize(stats.previewCacheBytes),
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            StorageStatCell(
                label = "更新包",
                value = formatStorageSize(stats.updateCacheBytes),
                sub = if (stats.updateCacheBytes > 0L) "可清理" else "无文件",
                modifier = Modifier.weight(1f).fillMaxHeight()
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
            value = if (state.configured) "已保存" else "未配置",
            enabled = state.configured && !state.configuring && !state.generating,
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
