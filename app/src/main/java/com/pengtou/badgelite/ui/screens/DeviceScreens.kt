package com.pengtou.badgelite.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pengtou.badgelite.R
import com.pengtou.badgelite.protocol.BadgeProtocol
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.intervalLabel
import com.pengtou.badgelite.ui.isHdPreviewWidth
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.GifBadgePill
import com.pengtou.badgelite.ui.theme.GifCircleImage
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.SettingTile
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.DevicePageScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    onRequestBleScan: () -> Unit,
    onRequestBleReconnect: () -> Unit
) {
    if (!state.connected) {
        Text(state.bleInfo, fontSize = 15.sp, color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
        if (state.speedResult.isNotEmpty()) {
            Text(state.speedResult, fontSize = 14.sp, color = BadgeColors.Pink, modifier = Modifier.align(Alignment.Start))
        }
        if (state.bound.isNotEmpty()) {
            PrimaryActionButton("重新连接", onClick = onRequestBleReconnect)
        } else {
            PrimaryActionButton("搜索附近的吧唧", onClick = onRequestBleScan)
        }
        state.devices.forEach { d ->
            SettingRow(d.name.ifEmpty { "附近的吧唧" }, "${d.rssi} dBm") { vm.connectDevice(d) }
        }
        val bleBusy = state.devices.isNotEmpty() ||
            state.bleInfo.startsWith("正在") ||
            state.bleInfo.startsWith("请核对")
        if (bleBusy) {
            TextButton(onClick = { vm.ble.disconnect() }) {
                Text("停止连接", color = BadgeColors.Muted)
            }
        }
    } else {
        val busy = state.operation || state.sending || state.testing
        val bat = state.status?.battery ?: -1
        val batText = if (bat < 0) "读取状态" else "$bat%" + if (state.status?.charging == true) " · 充电中" else ""
        SettingRow(state.selectedName.ifEmpty { "吧唧" }, batText, enabled = !busy) { vm.control("") }

        DeviceSectionLabel("设备配置")
        val carouselRowShape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(carouselRowShape)
                .background(BadgeColors.Panels)
                .border(1.dp, BadgeColors.PanelBorder, carouselRowShape)
                .clickable(enabled = !busy) { vm.toggleIntervalPicker() }
                .padding(horizontal = 17.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("自动轮播", color = BadgeColors.TextMain, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = intervalLabel(state.status?.carousel ?: 0) + if (state.intervalOpen) "  −" else "  ›",
                color = BadgeColors.Muted,
                fontSize = 14.sp
            )
        }
        if (state.intervalOpen) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(0, 5, 6, 10, 30, 60, 300).forEach { sec ->
                    val selected = state.status?.carousel == sec
                    Button(
                        onClick = { vm.selectCarouselInterval(sec) },
                        enabled = !busy,
                        border = if (selected) null else secondaryButtonBorder(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) BadgeColors.PrimaryBtn else BadgeColors.SecondarySurface,
                            contentColor = if (selected) Color.White else BadgeColors.TextMain,
                            disabledContainerColor = if (selected) {
                                BadgeColors.PrimaryBtn.copy(alpha = 0.45f)
                            } else {
                                BadgeColors.SecondarySurface.copy(alpha = 0.55f)
                            },
                            disabledContentColor = if (selected) {
                                Color.White.copy(alpha = 0.6f)
                            } else {
                                BadgeColors.Muted.copy(alpha = 0.6f)
                            }
                        )
                    ) { Text(intervalLabel(sec)) }
                }
            }
        }
        if (state.bound.isNotEmpty()) {
            SettingRow("设备网络", "加密连接", enabled = !busy) { vm.openNetworkPage() }
        }

        DeviceSectionLabel("蓝牙测速与诊断")
        if (state.speedResult.isNotEmpty()) {
            Text(
                text = state.speedResult,
                fontSize = 13.sp,
                color = BadgeColors.Pink,
                modifier = Modifier.align(Alignment.Start)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SettingTile(
                label = "发图测速",
                value = if (state.testing && !state.testingRead) "${state.sentPercent}%" else "手机 → 吧唧",
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { vm.testSpeed() }
            SettingTile(
                label = "回读测速",
                value = if (state.testing && state.testingRead) "${state.sentPercent}%" else "吧唧 → 手机",
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { vm.testReadSpeed() }
        }

        TextButton(enabled = !state.testing, onClick = { vm.ble.disconnect() }) {
            Text("断开连接", color = BadgeColors.Pink)
        }
    }

    if (state.bound.isNotEmpty()) {
        TextButton(enabled = !state.sending, onClick = { vm.requestForgetDevice() }) {
            Text("忘记设备", color = BadgeColors.Muted)
        }
    }
}

@Composable
private fun ColumnScope.DeviceSectionLabel(text: String) {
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
fun ColumnScope.DeviceGalleryEditScreen(state: BadgeUiState, vm: BadgeViewModel) {
    val slot = state.editSlot
    if (slot <= 0) return
    val preview = state.previews[slot]
    val editGifFile = state.previewGifPaths[slot]?.let { File(it) }?.takeIf { it.isFile }
    val editIsG2 = slot in state.g2CoverSlots
    var lightboxOpen by rememberSaveable(slot) { mutableStateOf(false) }
    if (editGifFile != null || preview != null) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (editGifFile != null) {
                Box(
                    modifier = Modifier
                        .size(158.dp)
                        .clickable { lightboxOpen = true }
                ) {
                    GifCircleImage(
                        file = editGifFile,
                        maxEdgePx = 466,
                        modifier = Modifier.fillMaxSize()
                    )
                    GifBadgePill(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(158.dp)
                        .clickable { lightboxOpen = true }
                ) {
                    Image(
                        bitmap = preview!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                    )
                    if (editIsG2) {
                        GifCoverPill(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                        )
                    }
                }
            }
            Text(
                text = if (editIsG2) "大动图（蓝牙暂仅同步封面）· 点击查看大图" else "点击图片查看大图",
                color = BadgeColors.Muted,
                fontSize = 12.sp
            )
        }
    }
    if (lightboxOpen) {
        DeviceImageLightbox(
            initialSlot = slot,
            state = state,
            vm = vm,
            onDismiss = { lightboxOpen = false },
            onManage = null
        )
    }
    if (state.hdProgress >= 0) {
        Text("读取高清图 ${state.hdProgress}%", color = BadgeColors.Muted)
    } else if (!isHdPreviewWidth(preview?.width ?: 0)) {
        Button(
            onClick = { vm.readOriginalHd() },
            enabled = !state.operation,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
        ) { Text("从吧唧读取高清图") }
    }
    BadgeTextField(
        value = state.slotDraft,
        onValueChange = { vm.updateSlotDraft(it) },
        placeholder = "请输入作品名称"
    )
    PrimaryActionButton("保存名称", enabled = !state.operation) { vm.renameDeviceItem() }
    val items = vm.deviceItems()
    val idx = items.indexOf(slot)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = { vm.moveDeviceItem(slot, -1) },
            enabled = !state.operation && idx > 0,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(
                containerColor = BadgeColors.SecondarySurface,
                contentColor = BadgeColors.TextMain,
                disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
            )
        ) { Text("向前移") }
        Button(
            onClick = { vm.moveDeviceItem(slot, 1) },
            enabled = !state.operation && idx >= 0 && idx < items.size - 1,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(
                containerColor = BadgeColors.SecondarySurface,
                contentColor = BadgeColors.TextMain,
                disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
            )
        ) { Text("向后移") }
    }
    TextButton(enabled = !state.operation && !state.sending, onClick = { vm.requestDeleteDeviceItem(slot) }) {
        Text("删除设备图片", color = BadgeColors.Pink)
    }
}

@Composable
fun DeviceGalleryGridScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    gridState: LazyGridState
) {
    val slots = vm.deviceItems()
    val freeCount = ((state.status?.available?.size ?: 0) - slots.size).coerceAtLeast(0)
    var lightboxSlot by rememberSaveable { mutableIntStateOf(0) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "summary", span = { GridItemSpan(maxLineSpan) }) {
            CenteredRow {
                Text(
                    text = if (state.connected) "已存 ${slots.size} 张 · 空闲 $freeCount 个位置" else "请重新连接设备",
                    color = BadgeColors.Muted
                )
            }
        }
        if (state.status?.thumbnail == true && state.connected) {
            item(key = "sync", span = { GridItemSpan(maxLineSpan) }) {
                CenteredRow {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { vm.syncPictures() },
                            enabled = !state.operation,
                            border = secondaryButtonBorder(),
                            colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
                        ) { Text("刷新预览") }
                        if (state.status?.qr == true || state.status?.thumbBurst == true) {
                            val hasLowRes = slots.any { !isHdPreviewWidth(state.previews[it]?.width ?: 0) }
                            Button(
                                onClick = { vm.syncPictures(hd = true) },
                                enabled = !state.operation && hasLowRes,
                                border = secondaryButtonBorder(),
                                colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
                            ) { Text(if (hasLowRes) "同步高清" else "已是高清") }
                        }
                    }
                }
            }
            if (state.syncMessage.isNotEmpty()) {
                item(key = "syncMessage", span = { GridItemSpan(maxLineSpan) }) {
                    CenteredRow {
                        Text(state.syncMessage, color = BadgeColors.Muted, fontSize = 13.sp)
                    }
                }
            }
        }
        items(items = slots, key = { it }) { slot ->
            DeviceSlotCard(
                slot = slot,
                vm = vm,
                preview = state.previews[slot],
                gifPath = state.previewGifPaths[slot],
                isG2Cover = slot in state.g2CoverSlots,
                title = vm.titleForSlot(slot),
                slotTitle = BadgeProtocol.slotStateLabel(state.status, slot),
                replacing = state.replacing,
                detail = state.detail,
                operation = state.operation,
                onOpenPreview = { lightboxSlot = slot }
            )
        }
    }
    if (lightboxSlot > 0) {
        DeviceImageLightbox(
            initialSlot = lightboxSlot,
            state = state,
            vm = vm,
            onDismiss = { lightboxSlot = 0 },
            onManage = if (state.replacing) null else { selectedSlot ->
                lightboxSlot = 0
                vm.openSlotEdit(selectedSlot)
            }
        )
    }
}

@Composable
private fun CenteredRow(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        content()
    }
}

@Composable
private fun GifCoverPill(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xB8000000))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "GIF 封面",
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun DeviceSlotCard(
    slot: Int,
    vm: BadgeViewModel,
    preview: Bitmap?,
    gifPath: String?,
    isG2Cover: Boolean,
    title: String,
    slotTitle: String,
    replacing: Boolean,
    detail: Int,
    operation: Boolean,
    onOpenPreview: () -> Unit
) {
    val cardShape = RoundedCornerShape(18.dp)
    val gifFile = gifPath?.let { File(it) }?.takeIf { it.isFile }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Card)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val previewClick = Modifier.clickable { onOpenPreview() }
        Box(modifier = Modifier.size(98.dp).then(previewClick)) {
            when {
                gifFile != null -> {
                    GifCircleImage(
                        file = gifFile,
                        maxEdgePx = 240,
                        modifier = Modifier.fillMaxSize()
                    )
                    GifBadgePill(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp)
                    )
                }
                preview != null -> {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                    )
                    if (isG2Cover) {
                        GifCoverPill(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(2.dp)
                        )
                    }
                }
                else -> {
                    Image(
                        painter = painterResource(R.drawable.ic_device),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                            .alpha(if (BadgeColors.IsDark) 0.45f else 0.72f)
                    )
                }
            }
        }
        Text(
            text = title,
            color = BadgeColors.TextPrimary,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    if (replacing) vm.confirmSendToSlot(detail, slot)
                    else vm.control("S$slot")
                },
                enabled = !operation,
                border = secondaryButtonBorder(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
            ) {
                Text(
                    text = if (replacing) "替换" else if (slotTitle == "展示中") "展示中" else "展示",
                    fontSize = 13.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (!replacing) {
                TextButton(
                    enabled = !operation,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    onClick = { vm.openSlotEdit(slot) }
                ) {
                    Text(
                        text = "管理",
                        color = BadgeColors.Muted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
internal fun DeviceImageLightbox(
    initialSlot: Int,
    state: BadgeUiState,
    vm: BadgeViewModel,
    onDismiss: () -> Unit,
    onManage: ((Int) -> Unit)?
) {
    val slots = vm.deviceItems()
    if (slots.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val initialIndex = slots.indexOf(initialSlot).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { slots.size })
    val currentSlot = slots.getOrElse(pagerState.currentPage) { slots.first() }
    val currentPreview = state.previews[currentSlot]
    val currentGifFile = state.previewGifPaths[currentSlot]?.let { File(it) }?.takeIf { it.isFile }
    val isCurrentG2 = currentSlot in state.g2CoverSlots
    val currentLabel = BadgeProtocol.slotStateLabel(state.status, currentSlot)
    var circleMask by rememberSaveable { mutableStateOf(true) }
    val resText = when {
        currentGifFile != null -> "GIF 动图"
        currentPreview == null -> "未同步预览"
        isCurrentG2 -> "${currentPreview.width}×${currentPreview.height} · 大动图仅封面"
        isHdPreviewWidth(currentPreview.width) -> "${currentPreview.width}×${currentPreview.height}"
        else -> "${currentPreview.width}×${currentPreview.height} 缩略图"
    }
    val maskShape = if (circleMask) CircleShape else RoundedCornerShape(16.dp)
    val bgInteraction = remember { MutableInteractionSource() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(
                    interactionSource = bgInteraction,
                    indication = null,
                    onClick = onDismiss
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = vm.titleForSlot(currentSlot),
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${pagerState.currentPage + 1} / ${slots.size} · $resText",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = { circleMask = !circleMask },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (circleMask) "方形" else "圆形",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 14.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "关闭",
                            color = Color.White,
                            fontSize = 14.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { page ->
                    val slot = slots[page]
                    val bmp = state.previews[slot]
                    var zoomed by remember(page) { mutableStateOf(false) }
                    LaunchedEffect(pagerState.currentPage) {
                        if (pagerState.currentPage != page) zoomed = false
                    }
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.90f)
                                .aspectRatio(1f)
                                .clip(maskShape)
                                .border(1.dp, Color.White.copy(alpha = 0.22f), maskShape)
                                .background(Color.White.copy(alpha = 0.06f))
                                .pointerInput(page) {
                                    detectTapGestures(
                                        onTap = {},
                                        onDoubleTap = { zoomed = !zoomed }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val slotGifFile = state.previewGifPaths[slot]?.let { File(it) }?.takeIf { it.isFile }
                            if (slotGifFile != null) {
                                GifCircleImage(
                                    file = slotGifFile,
                                    maxEdgePx = 466,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val scale = if (zoomed) 1.8f else 1f
                                            scaleX = scale
                                            scaleY = scale
                                        }
                                )
                            } else if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val scale = if (zoomed) 1.8f else 1f
                                            scaleX = scale
                                            scaleY = scale
                                        }
                                )
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(
                                        painter = painterResource(R.drawable.ic_device),
                                        contentDescription = null,
                                        modifier = Modifier.size(72.dp).alpha(0.55f)
                                    )
                                    Text(
                                        text = "暂未同步预览图",
                                        color = Color.White.copy(alpha = 0.65f),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (state.replacing) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    vm.confirmSendToSlot(state.detail, currentSlot)
                                },
                                enabled = !state.operation,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BadgeColors.PrimaryBtn,
                                    contentColor = Color.White
                                )
                            ) {
                                Text("替换此槽位", maxLines = 1, softWrap = false)
                            }
                        } else {
                            Button(
                                onClick = { vm.control("S$currentSlot") },
                                enabled = !state.operation && state.connected,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BadgeColors.PrimaryBtn,
                                    contentColor = Color.White
                                )
                            ) {
                                Text(
                                    text = if (currentLabel == "展示中") "展示中" else "展示",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            if (state.hdProgress >= 0) {
                                Text(
                                    text = "读取高清 ${state.hdProgress}%",
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 13.sp
                                )
                            } else if ((state.status?.qr == true || state.status?.thumbBurst == true) && !isHdPreviewWidth(currentPreview?.width ?: 0)) {
                                Button(
                                    onClick = { vm.readOriginalHd(currentSlot) },
                                    enabled = !state.operation && state.connected,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.16f),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Text("读取高清", maxLines = 1, softWrap = false)
                                }
                            }
                            if (onManage != null) {
                                Button(
                                    onClick = { onManage(currentSlot) },
                                    enabled = !state.operation,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.16f),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Text("管理", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                    Text(
                        text = if (slots.size > 1) "左右滑动切换 · 双击放大" else "双击放大",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
fun ColumnScope.DeviceNetworkScreen(state: BadgeUiState, vm: BadgeViewModel) {
    Text(
        text = state.networkInfo.ifEmpty { "正在读取网络状态…" },
        color = BadgeColors.Muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.Start)
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = { vm.refreshNetworkStatus() },
            enabled = !state.operation,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(
                containerColor = BadgeColors.SecondarySurface,
                contentColor = BadgeColors.TextMain,
                disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
            )
        ) { Text("刷新状态") }
        Button(
            onClick = { vm.scanNetworks() },
            enabled = !state.operation,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
        ) { Text("扫描附近网络") }
    }
    Text(
        text = "输入 2.4 GHz 网络信息，密码仅通过已配对的加密蓝牙发送。",
        color = BadgeColors.Muted,
        modifier = Modifier.align(Alignment.Start)
    )
    BadgeTextField(
        value = state.ssid,
        onValueChange = { vm.updateSsid(it) },
        placeholder = "网络名称"
    )
    BadgeTextField(
        value = state.passphrase,
        onValueChange = { vm.updatePassphrase(it) },
        placeholder = "网络密码",
        visualTransformation = PasswordVisualTransformation()
    )
    PrimaryActionButton("连接此网络", enabled = !state.operation) { vm.requestJoinNetwork() }
    if (state.scanHint.isNotEmpty()) {
        Text(state.scanHint, color = BadgeColors.Muted, fontSize = 13.sp, modifier = Modifier.align(Alignment.Start))
    }
    state.nearby.forEach { ap ->
        val apShape = RoundedCornerShape(12.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(apShape)
                .background(BadgeColors.Panels)
                .border(1.dp, BadgeColors.PanelBorder, apShape)
                .clickable { vm.selectNearbyNetwork(ap) }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = ap.name,
                color = BadgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${if (ap.secure) "加密" else "开放"} · ${ap.signal} dBm",
                color = BadgeColors.Muted,
                fontSize = 13.sp
            )
        }
    }
}
