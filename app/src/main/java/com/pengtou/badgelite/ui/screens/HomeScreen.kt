package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.pengtou.badgelite.ui.intervalLabel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeSlider
import com.pengtou.badgelite.ui.theme.GifCircleImage
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.SettingTile
import com.pengtou.badgelite.ui.theme.WorkCircleImage
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder
import java.io.File
import kotlin.math.roundToInt

/**
 * 「吧唧」主控制台页（三态，尽量一屏不滚）：
 * - 已连接：当前圆图（点击看大图/滑动切图）、切图/轮播、换一张/设备图库、亮度与静音快捷控制；
 * - 已绑定但离线：上次同步图 + 一键重新连接 + 逛逛图库；
 * - 未绑定：直接搜索附近吧唧并点连，同时保留本地图库圆图预览。
 */
@Composable
fun ColumnScope.HomeScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    maxHeight: Dp = Dp.Unspecified,
    onRequestBleScan: () -> Unit = {},
    onRequestBleReconnect: () -> Unit = {}
) {
    val busy = state.operation || state.sending || state.testing
    val br = state.status?.brightness ?: -1
    val muted = state.status?.muted ?: -1
    val hasHwCard = state.connected && (br >= 0 || muted >= 0)
    val isBoundOffline = !state.connected && state.bound.isNotEmpty()
    val isUnbound = !state.connected && state.bound.isEmpty()

    val subtitle = when {
        state.connected -> {
            val name = state.selectedName.ifEmpty { "吧唧" }
            val bat = state.status?.battery ?: -1
            val batText = if (bat >= 0) "$bat%" + if (state.status?.charging == true) " · 充电中" else "" else "读取电量中"
            "$name · 已连接 · $batText"
        }
        isBoundOffline -> "离线 · ${state.bleInfo}"
        else -> state.bleInfo
    }
    Text(
        text = subtitle,
        fontSize = 14.sp,
        color = BadgeColors.Muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .align(Alignment.Start)
            .then(
                if (state.connected && !busy) {
                    Modifier.clickable { vm.control("") }
                } else {
                    Modifier
                }
            )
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
    var lightboxOpen by rememberSaveable { mutableStateOf(false) }

    val showingLocalPreview = !state.connected && !(state.bound.isNotEmpty() && state.lastImage != null)

    val badgeSize = remember(maxHeight, state.connected, hasHwCard, isBoundOffline, state.devices.size) {
        when {
            maxHeight == Dp.Unspecified -> if (state.connected) 220.dp else 240.dp
            state.connected -> {
                val chrome = if (hasHwCard) 280.dp else 192.dp
                (maxHeight - chrome).coerceIn(136.dp, 236.dp)
            }
            isBoundOffline -> (maxHeight - 210.dp).coerceIn(140.dp, 260.dp)
            state.devices.isNotEmpty() -> 110.dp
            else -> (maxHeight - 190.dp).coerceIn(140.dp, 240.dp)
        }
    }

    val curSlot = state.status?.slot ?: 0
    val connectedPreview = if (state.connected) state.previews[curSlot] else null
    val connectedGifFile = if (state.connected) {
        state.previewGifPaths[curSlot]?.let { File(it) }?.takeIf { it.isFile }
    } else {
        null
    }
    val lastGifFile = if (state.bound.isNotEmpty()) {
        state.lastGifPath?.let { File(it) }?.takeIf { it.isFile }
    } else {
        null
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
                if (connectedGifFile != null) {
                    Box(modifier = innerModifier.clickable { lightboxOpen = true }) {
                        GifCircleImage(
                            file = connectedGifFile,
                            maxEdgePx = 466,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else if (connectedPreview != null) {
                    Image(
                        bitmap = connectedPreview.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = innerModifier.clickable { lightboxOpen = true }
                    )
                } else {
                    Box(
                        modifier = innerModifier
                            .background(BadgeColors.SecondarySurface)
                            .clickable { vm.openDeviceGallery() },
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
            lastGifFile != null -> {
                GifCircleImage(
                    file = lastGifFile,
                    maxEdgePx = 466,
                    modifier = innerModifier
                )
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

    if (lightboxOpen && state.connected && curSlot > 0) {
        DeviceImageLightbox(
            initialSlot = curSlot,
            state = state,
            vm = vm,
            onDismiss = { lightboxOpen = false },
            onManage = null
        )
    }

    val modeLabel = if (state.connected && state.homeHdProgress < 0 && curSlot in state.g2CoverSlots) {
        "GIF 封面"
    } else {
        homeModeLabel(
            connected = state.connected,
            hasBoundLastImage = state.bound.isNotEmpty() && (state.lastImage != null || lastGifFile != null),
            homeHdProgress = state.homeHdProgress
        )
    }
    val mainTitle = when {
        state.connected -> vm.titleForSlot(curSlot)
        state.bound.isNotEmpty() && state.lastImage != null -> state.lastName
        else -> LocalWorksLogic.workTitle(state.current, state.workNames)
    }

    if (!isUnbound || state.devices.isEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = mainTitle,
                color = BadgeColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = modeLabel,
                color = if (state.connected && state.homeHdProgress >= 0) BadgeColors.Pink else BadgeColors.Muted,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    when {
        state.connected -> {
            val deviceItems = vm.deviceItems()
            val canStep = !busy && deviceItems.size > 1
            val carouselSec = state.status?.carousel ?: 0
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
                    modifier = Modifier.weight(1f).height(38.dp)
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
                    modifier = Modifier.weight(1f).height(38.dp)
                ) {
                    Text(
                        text = if (carouselSec > 0) "暂停 · ${intervalLabel(carouselSec)}" else "轮播",
                        maxLines = 1,
                        softWrap = false
                    )
                }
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
                    modifier = Modifier.weight(1f).height(38.dp)
                ) { Text("下一张", maxLines = 1, softWrap = false) }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingTile(
                    label = "换一张",
                    value = "从图库挑选",
                    modifier = Modifier.weight(1f)
                ) {
                    vm.setFilter(0)
                    vm.goTab(1)
                }
                SettingTile(
                    label = "设备图库",
                    value = "已存 ${deviceItems.size} 张",
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) { vm.openDeviceGallery() }
            }

            if (hasHwCard) {
                val cardShape = RoundedCornerShape(14.dp)
                var sliderValue by remember { mutableFloatStateOf(br.toFloat().coerceIn(20f, 100f)) }
                LaunchedEffect(br, busy) {
                    if (!busy && br >= 0) sliderValue = br.toFloat().coerceIn(20f, 100f)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(BadgeColors.Panels)
                        .border(1.dp, BadgeColors.PanelBorder, cardShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (br >= 0) "屏幕亮度 ${sliderValue.roundToInt()}%" else "声音控制",
                            color = BadgeColors.TextMain,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                        if (muted >= 0) {
                            val isMuted = muted == 1
                            val muteShape = RoundedCornerShape(999.dp)
                            Box(
                                modifier = Modifier
                                    .alpha(if (busy) 0.55f else 1f)
                                    .clip(muteShape)
                                    .background(if (isMuted) BadgeColors.StyleActive else BadgeColors.InsetSurface)
                                    .border(
                                        width = 1.dp,
                                        color = if (isMuted) BadgeColors.StyleActiveBorder else BadgeColors.InsetBorder,
                                        shape = muteShape
                                    )
                                    .clickable(enabled = !busy) {
                                        vm.control(if (isMuted) "M0" else "M1")
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (isMuted) "静音：开" else "静音：关",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isMuted) BadgeColors.StyleActiveText else BadgeColors.Muted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    if (br >= 0) {
                        BadgeSlider(
                            value = sliderValue,
                            onValueChange = { sliderValue = (it / 5f).roundToInt() * 5f },
                            onValueChangeFinished = {
                                vm.control("B${sliderValue.roundToInt()}")
                                if (!vm.ui.value.operation) {
                                    sliderValue = br.toFloat().coerceIn(20f, 100f)
                                }
                            },
                            enabled = !busy,
                            valueRange = 20f..100f,
                            steps = 15
                        )
                    }
                }
            }
        }
        isBoundOffline -> {
            PrimaryActionButton("重新连接", height = 48.dp, onClick = onRequestBleReconnect)
            val bleBusy = state.bleInfo.startsWith("正在") || state.bleInfo.startsWith("请核对")
            if (bleBusy) {
                TextButton(onClick = { vm.ble.disconnect() }) {
                    Text("停止连接", color = BadgeColors.Muted)
                }
            }
            SettingRow("逛逛图库", "本地预览与收藏", height = 50.dp) {
                vm.setFilter(0)
                vm.goTab(1)
            }
        }
        else -> {
            PrimaryActionButton("搜索附近的吧唧", height = 48.dp, onClick = onRequestBleScan)
            state.devices.forEach { d ->
                SettingRow(d.name.ifEmpty { "附近的吧唧" }, "${d.rssi} dBm", height = 52.dp) {
                    vm.connectDevice(d)
                }
            }
            val bleBusy = state.devices.isNotEmpty() ||
                state.bleInfo.startsWith("正在") ||
                state.bleInfo.startsWith("请核对")
            if (bleBusy) {
                TextButton(onClick = { vm.ble.disconnect() }) {
                    Text("停止搜索", color = BadgeColors.Muted)
                }
            }
        }
    }
}
