package com.pengtou.badgelite.ui.screens

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.R
import com.pengtou.badgelite.protocol.BadgeProtocol
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.intervalLabel
import com.pengtou.badgelite.ui.theme.BackLinkButton
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.DevicePageScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    onRequestBleScan: () -> Unit,
    onRequestBleReconnect: () -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        BackLinkButton(enabled = !state.testing) { vm.closeDevice() }
    }
    Text("我的设备", fontSize = 26.sp, color = BadgeColors.TextPrimary, modifier = Modifier.align(Alignment.Start))
    Text(state.bleInfo, fontSize = 15.sp, color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
    if (state.speedResult.isNotEmpty()) {
        Text(state.speedResult, fontSize = 14.sp, color = BadgeColors.Pink, modifier = Modifier.align(Alignment.Start))
    }

    if (!state.connected) {
        if (state.bound.isNotEmpty()) {
            PrimaryActionButton("重新连接", onClick = onRequestBleReconnect)
        } else {
            PrimaryActionButton("搜索附近的吧唧", onClick = onRequestBleScan)
        }
        state.devices.forEach { d ->
            SettingRow(d.name.ifEmpty { "附近的吧唧" }, "${d.rssi} dBm") { vm.connectDevice(d) }
        }
        TextButton(onClick = { vm.ble.disconnect() }) {
            Text("停止连接", color = BadgeColors.Muted)
        }
    } else {
        val busy = state.operation || state.sending || state.testing
        val bat = state.status?.battery ?: -1
        val batText = if (bat < 0) "读取状态" else "$bat%" + if (state.status?.charging == true) " · 充电中" else ""
        SettingRow(state.selectedName.ifEmpty { "吧唧" }, batText, enabled = !busy) { vm.control("") }
        SettingRow("蓝牙测速", if (state.testing) "${state.sentPercent}%" else "不覆盖图片", enabled = !busy) { vm.testSpeed() }
        if (state.bound.isNotEmpty()) {
            SettingRow("设备网络", "加密连接", enabled = !busy) { vm.openNetworkPage() }
        }
        SettingRow("设备图库", "${vm.deviceItems().size} 张", enabled = !busy) { vm.openDeviceGallery() }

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

        val br = state.status?.brightness ?: -1
        if (br >= 0) {
            var sliderValue by remember { mutableFloatStateOf(br.toFloat().coerceIn(20f, 100f)) }
            LaunchedEffect(br, busy) {
                if (!busy) sliderValue = br.toFloat().coerceIn(20f, 100f)
            }
            Text("屏幕亮度 ${sliderValue.roundToInt()}%", color = BadgeColors.Muted, modifier = Modifier.align(Alignment.Start))
            Slider(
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
                steps = 15,
                colors = SliderDefaults.colors(
                    thumbColor = BadgeColors.Pink,
                    activeTrackColor = BadgeColors.Pink,
                    inactiveTrackColor = BadgeColors.SliderInactiveTrack
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        val muted = state.status?.muted ?: -1
        if (muted >= 0) {
            SettingRow("静音", if (muted == 1) "开" else "关", enabled = !busy) {
                vm.control(if (muted == 1) "M0" else "M1")
            }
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
fun ColumnScope.DeviceGalleryEditScreen(state: BadgeUiState, vm: BadgeViewModel) {
    Box(modifier = Modifier.fillMaxWidth()) {
        BackLinkButton { vm.closeSlotEditOrGallery() }
    }
    val slot = state.editSlot
    if (slot <= 0) return
    val preview = state.previews[slot]
    Text("修改设备作品名", color = BadgeColors.TextPrimary, fontSize = 22.sp)
    if (preview != null) {
        Image(
            bitmap = preview.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(158.dp).clip(CircleShape)
        )
    }
    if (state.hdProgress >= 0) {
        Text("读取高清图 ${state.hdProgress}%", color = BadgeColors.Muted)
    } else if ((preview?.width ?: 0) < 466) {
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
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "back", span = { GridItemSpan(maxLineSpan) }) {
            Box(modifier = Modifier.fillMaxWidth()) {
                BackLinkButton { vm.closeSlotEditOrGallery() }
            }
        }
        item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
            CenteredRow {
                Text(if (state.replacing) "选择要替换的图片" else "设备图库", color = BadgeColors.TextPrimary, fontSize = 23.sp)
            }
        }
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
                    Button(
                        onClick = { vm.syncPictures() },
                        enabled = !state.operation,
                        border = secondaryButtonBorder(),
                        colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
                    ) { Text("刷新预览") }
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
                title = vm.titleForSlot(slot),
                slotTitle = BadgeProtocol.slotStateLabel(state.status, slot),
                replacing = state.replacing,
                detail = state.detail,
                operation = state.operation
            )
        }
    }
}

@Composable
private fun CenteredRow(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        content()
    }
}

@Composable
private fun DeviceSlotCard(
    slot: Int,
    vm: BadgeViewModel,
    preview: Bitmap?,
    title: String,
    slotTitle: String,
    replacing: Boolean,
    detail: Int,
    operation: Boolean
) {
    val cardShape = RoundedCornerShape(18.dp)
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
        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(98.dp).clip(CircleShape)
            )
        } else {
            Image(
                painter = painterResource(R.drawable.ic_device),
                contentDescription = null,
                modifier = Modifier.size(98.dp).alpha(if (BadgeColors.IsDark) 0.45f else 0.72f)
            )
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
fun ColumnScope.DeviceNetworkScreen(state: BadgeUiState, vm: BadgeViewModel) {
    Box(modifier = Modifier.fillMaxWidth()) {
        BackLinkButton { vm.closeNetworkPage() }
    }
    Text("吧唧网络", fontSize = 25.sp, color = BadgeColors.TextPrimary, modifier = Modifier.align(Alignment.Start))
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
