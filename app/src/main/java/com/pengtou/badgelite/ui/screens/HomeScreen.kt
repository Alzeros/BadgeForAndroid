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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.WorkCircleImage

@Composable
fun ColumnScope.HomeScreen(state: BadgeUiState, vm: BadgeViewModel) {
    val subtitle = when {
        state.connected -> {
            val bat = state.status?.battery ?: -1
            "已连接  ·  " + if (bat >= 0) "$bat%" else "读取电量中"
        }
        state.bound.isNotEmpty() -> "离线 · ${state.bleInfo}"
        else -> "五条悟  ·  赤与无下限"
    }
    Text(
        text = subtitle,
        fontSize = 14.sp,
        color = BadgeColors.Muted,
        modifier = Modifier.padding(top = 12.dp)
    )

    val ringBrush = remember {
        Brush.linearGradient(
            0.0f to Color(0xFFEBDDE4),
            0.43f to Color(0xFF342536),
            0.84f to Color(0xFFA45769),
            1.0f to Color(0xFFD8C6D5)
        )
    }
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val swipeThreshold = remember(density) { with(density) { 35.dp.toPx() } }

    Spacer(modifier = Modifier.height(6.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth(0.91f)
            .widthIn(max = 338.dp)
            .aspectRatio(1f)
            .shadow(elevation = 16.dp, shape = CircleShape, ambientColor = Color(0x4FAB2C46), spotColor = Color(0x4FAB2C46))
            .clip(CircleShape)
            .background(ringBrush)
            .pointerInput(state.connected, swipeThreshold) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                    onDragEnd = {
                        if (state.connected && kotlin.math.abs(dragAccum) >= swipeThreshold) {
                            vm.stepPicture(if (dragAccum < 0f) 1 else -1)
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
                        modifier = innerModifier.background(BadgeColors.Card).clickable { vm.openDevice() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = "打开设备图库同步预览", color = Color.White, fontSize = 15.sp)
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
    Spacer(modifier = Modifier.height(6.dp))

    val modeLabel = when {
        state.connected -> "正在展示"
        state.bound.isNotEmpty() && state.lastImage != null -> "上次同步"
        else -> "手机预览"
    }
    val mainTitle = when {
        state.connected -> vm.titleForSlot(state.status?.slot ?: 0)
        state.bound.isNotEmpty() && state.lastImage != null -> state.lastName
        else -> vm.workName(state.current)
    }
    Text(text = modeLabel, color = BadgeColors.Muted, fontSize = 13.sp)
    Text(text = mainTitle, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)

    if (state.connected) {
        val canStep = !state.operation && !state.sending && vm.deviceItems().size > 1
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { vm.stepPicture(-1) },
                enabled = canStep,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.Panels),
                modifier = Modifier.weight(1f)
            ) { Text("上一张", maxLines = 1, softWrap = false) }
            Button(
                onClick = { vm.toggleHomeCarousel() },
                enabled = canStep,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.PrimaryBtn),
                modifier = Modifier.weight(1f)
            ) { Text(if ((state.status?.carousel ?: 0) > 0) "暂停" else "轮播", maxLines = 1, softWrap = false) }
            Button(
                onClick = { vm.stepPicture(1) },
                enabled = canStep,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.Panels),
                modifier = Modifier.weight(1f)
            ) { Text("下一张", maxLines = 1, softWrap = false) }
        }
    }

    PrimaryActionButton("换一张") {
        vm.setFilter(0)
        vm.goTab(1)
    }
    SettingRow("我的吧唧", if (state.connected) "已连接" else "未连接") { vm.openDevice() }
}
