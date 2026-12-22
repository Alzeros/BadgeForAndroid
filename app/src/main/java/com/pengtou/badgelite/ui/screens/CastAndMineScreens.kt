package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import com.pengtou.badgelite.ui.theme.BackLinkButton
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.WorkCircleImage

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
    Box(modifier = Modifier.fillMaxWidth()) {
        BackLinkButton(enabled = !state.configuring) { vm.closeAiConfig() }
    }
    Text("AI 服务设置", fontSize = 26.sp, color = BadgeColors.TextPrimary, modifier = Modifier.align(Alignment.Start))
    Text("服务地址", color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
    BadgeTextField(
        value = state.address,
        onValueChange = { vm.updateAiAddress(it) },
        placeholder = "https://www.xsf1.cc/v1"
    )
    Text("模型名称", color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
    BadgeTextField(
        value = state.model,
        onValueChange = { vm.updateAiModel(it) },
        placeholder = AiProtocol.DEFAULT_MODEL
    )
    Text("API Key", color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
    BadgeTextField(
        value = state.draftKey,
        onValueChange = { vm.updateAiDraftKey(it) },
        placeholder = if (state.configured && AiProtocol.endpoint(state.address) == state.savedUrl) "已保存，留空保留原密钥" else "粘贴服务密钥",
        visualTransformation = PasswordVisualTransformation()
    )
    Text(
        text = "仅填写可信的 HTTPS 生图接口，需返回 b64_json。密钥保存在本机安全存储中，更换地址需重新填写。",
        color = BadgeColors.Muted,
        fontSize = 13.sp,
        lineHeight = 21.sp,
        modifier = Modifier.align(Alignment.Start)
    )
    PrimaryActionButton(if (state.configuring) "保存中…" else "保存设置", enabled = !state.configuring) {
        vm.applyAiConfig()
    }
    if (state.configured) {
        TextButton(enabled = !state.configuring, onClick = { vm.requestClearAiService() }) {
            Text("清除本机配置", color = BadgeColors.Pink)
        }
    }
}

@Composable
fun ColumnScope.TapPlaceholderScreen() {
    Image(
        painter = painterResource(R.drawable.ic_tap),
        contentDescription = null,
        colorFilter = ColorFilter.tint(BadgeColors.Muted),
        modifier = Modifier.padding(top = 70.dp).size(100.dp)
    )
    Text("碰一碰，换吧唧", color = BadgeColors.TextPrimary, fontSize = 23.sp)
    Text(
        text = "双方确认后才会交换图片。\n添加好友需要另行同意。",
        textAlign = TextAlign.Center,
        color = BadgeColors.Muted,
        lineHeight = 26.sp
    )
    Text("碰一碰未接入", color = BadgeColors.Pink)
}

@Composable
fun ColumnScope.MineScreen(state: BadgeUiState, vm: BadgeViewModel) {
    var themePickerOpen by rememberSaveable { mutableStateOf(false) }

    SettingRow("我的设备", if (state.connected) "已连接" else "未连接") { vm.openDevice() }
    SettingRow(
        "AI 服务设置",
        when {
            state.generating -> "生成中"
            state.configured -> "已配置"
            else -> "未配置"
        },
        enabled = !state.configuring && !state.generating
    ) { vm.showAiConfig() }

    val themeRowShape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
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

    SettingRow("家长守护", "未接入") { vm.note("内容审核与使用时段尚未接入") }
    SettingRow("隐私设置", "本机存储") { vm.note("照片只在本机裁剪，不上传至网络") }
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
        enabled = !state.updateChecking && !state.updateDownloading
    ) { vm.checkUpdate() }
    Text(
        text = "当前版本 v${BuildConfig.VERSION_NAME}",
        color = BadgeColors.Muted,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp)
    )
}
