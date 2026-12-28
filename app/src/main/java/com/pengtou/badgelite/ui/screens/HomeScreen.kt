package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.homeModeLabel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.WorkCircleImage
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder

@Composable
fun ColumnScope.HomeScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    maxHeight: Dp = Dp.Unspecified
) {
    val themeCount = LocalWorksLogic.THEME_TITLES.size
    val subtitle = when {
        state.connected -> {
            val bat = state.status?.battery ?: -1
            "已连接  ·  " + if (bat >= 0) "$bat%" else "读取电量中"
        }
        state.bound.isNotEmpty() -> "离线 · ${state.bleInfo}"
        state.current in 0 until LocalWorksLogic.LEGACY_THEME_COUNT -> "精选主题  ·  五条悟"
        state.current in LocalWorksLogic.LEGACY_THEME_COUNT until themeCount -> "精选主题  ·  创意图库"
        else -> "我的收藏  ·  自定义作品"
    }
    Text(
        text = subtitle,
        fontSize = 14.sp,
        color = BadgeColors.Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.Start)
    )

    val ringColors = BadgeColors.RingGradient
    val ringBrush = remember(ringColors) {
        Brush.linearGradient(
            0.0f to ringColors[0],
            0.43f to ringColors[1],
            0.84f to ringColors[2],
            1.0f to ringColors[3]
        )
    }
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val swipeThreshold = remember(density) { with(density) { 35.dp.toPx() } }

    val showingLocalPreview = !state.connected && !(state.bound.isNotEmpty() && state.lastImage != null)

    // 页头由 MainScaffold 统一渲染，这里只算本页面自身占用的固定高度
    // （副标题 + 模式标签 + 标题 + 按钮 + 设备行 + 间距），剩余空间全部留给圆形徽章。
    val chrome = if (state.connected) 268.dp else 218.dp
    val badgeSize = remember(maxHeight, chrome) {
        if (maxHeight == Dp.Unspecified) 300.dp
        else (maxHeight - chrome).coerceIn(140.dp, 320.dp)
    }

    Box(
        modifier = Modifier
            .size(badgeSize)
            .shadow(
                elevation = 16.dp,
                shape = CircleShape,
                ambientColor = BadgeColors.RingShadow,
                spotColor = BadgeColors.RingShadow
            )
            .clip(CircleShape)
            .background(ringBrush)
            .pointerInput(state.connected, showingLocalPreview, swipeThreshold) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                    onDragEnd = {
                        if (kotlin.math.abs(dragAccum) >= swipeThreshold) {
                            val dir = if (dragAccum < 0f) 1 else -1
                            when {
                                state.connected -> vm.stepPicture(dir)
                                showingLocalPreview -> vm.stepLocalPreview(dir)
                            }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val innerModifier = Modifier
            .fillMaxSize(0.96f)
            .clip(CircleShape)
        when {
            state.connected -> {
                val curSlot = state.status?.slot ?: 0
                val bmp = state.previews[curSlot]
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = innerModifier
                    )
                } else {
                    Box(
                        modifier = innerModifier.background(BadgeColors.SecondarySurface).clickable { vm.openDeviceGallery() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "正在同步或点击读取吧唧图片",
                            color = BadgeColors.TextPrimary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                    }
                }
            }
            state.bound.isNotEmpty() && state.lastImage != null -> {
                Image(
                    bitmap = state.lastImage.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = innerModifier
                )
            }
            else -> WorkCircleImage(id = state.current, photos = state.photos, modifier = innerModifier)
        }
    }

    val modeLabel = homeModeLabel(
        connected = state.connected,
        hasBoundLastImage = state.bound.isNotEmpty() && state.lastImage != null,
        homeHdProgress = state.homeHdProgress
    )
    val mainTitle = when {
        state.connected -> vm.titleForSlot(state.status?.slot ?: 0)
        state.bound.isNotEmpty() && state.lastImage != null -> state.lastName
        else -> LocalWorksLogic.workTitle(state.current, state.workNames)
    }
    Text(text = modeLabel, color = BadgeColors.Muted, fontSize = 13.sp)
    Text(
        text = mainTitle,
        color = BadgeColors.TextPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )

    if (state.connected) {
        val canStep = !state.operation && !state.sending && vm.deviceItems().size > 1
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { vm.stepPicture(-1) },
                enabled = canStep,
                border = secondaryButtonBorder(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextMain,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
                ),
                modifier = Modifier.weight(1f)
            ) { Text("上一张", maxLines = 1, softWrap = false) }
            Button(
                onClick = { vm.toggleHomeCarousel() },
                enabled = canStep,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.PrimaryBtn,
                    contentColor = Color.White,
                    disabledContainerColor = BadgeColors.PrimaryBtn.copy(alpha = 0.45f),
                    disabledContentColor = Color.White.copy(alpha = 0.6f)
                ),
                modifier = Modifier.weight(1f)
            ) { Text(if ((state.status?.carousel ?: 0) > 0) "暂停" else "轮播", maxLines = 1, softWrap = false) }
            Button(
                onClick = { vm.stepPicture(1) },
                enabled = canStep,
                border = secondaryButtonBorder(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextMain,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
                ),
                modifier = Modifier.weight(1f)
            ) { Text("下一张", maxLines = 1, softWrap = false) }
        }
    }

    PrimaryActionButton("换一张", height = 48.dp) {
        vm.setFilter(0)
        vm.goTab(1)
    }
    SettingRow("我的吧唧", if (state.connected) "已连接" else "未连接", height = 52.dp) { vm.openDevice() }
}
