package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.R
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.SettingRow
import kotlin.math.max

@Composable
fun ColumnScope.CreationScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    onPickPhoto: () -> Unit
) {
    SegmentedControl(
        labels = listOf("相册裁剪", "AI 生图"),
        selectedIndex = state.creationMode,
        onSelect = { vm.setCreationMode(it) }
    )

    if (state.creationMode == 0) {
        val bmp = state.cropBitmap
        if (bmp != null) {
            val latestState by rememberUpdatedState(state)
            var frameWidthPx by remember { mutableFloatStateOf(0f) }
            // 拖拽与缩放过程中的瞬时值只保存在本地快照状态中，仅由 graphicsLayer、
            // pointerInput 与缩放滑块读取，不逐帧回写 ViewModel；手势结束时提交一次。
            val shiftX = remember(bmp) { mutableFloatStateOf(state.cropShiftX) }
            val shiftY = remember(bmp) { mutableFloatStateOf(state.cropShiftY) }
            val zoom = remember(bmp) { mutableFloatStateOf(state.cropZoom) }
            LaunchedEffect(state.cropZoom, state.cropShiftX, state.cropShiftY, state.cropBusy) {
                zoom.floatValue = state.cropZoom
                shiftX.floatValue = state.cropShiftX
                shiftY.floatValue = state.cropShiftY
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth(0.78f)
                    .aspectRatio(1f)
                    .clip(CircleShape)
                    .background(BadgeColors.SecondarySurface)
                    .onSizeChanged { frameWidthPx = it.width.toFloat() }
                    .pointerInput(bmp) {
                        detectDragGestures(
                            onDragStart = {
                                val st = latestState
                                shiftX.floatValue = st.cropShiftX
                                shiftY.floatValue = st.cropShiftY
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val st = latestState
                                if (!st.cropBusy && frameWidthPx > 0f) {
                                    val (maxX, maxY) = cropShiftBounds(zoom.floatValue, st.cropRatio)
                                    shiftX.floatValue = (shiftX.floatValue + dragAmount.x / frameWidthPx).coerceIn(-maxX, maxX)
                                    shiftY.floatValue = (shiftY.floatValue + dragAmount.y / frameWidthPx).coerceIn(-maxY, maxY)
                                }
                            },
                            onDragEnd = {
                                val st = latestState
                                if (!st.cropBusy) vm.moveCrop(shiftX.floatValue, shiftY.floatValue)
                            },
                            onDragCancel = {
                                val st = latestState
                                if (!st.cropBusy) vm.moveCrop(shiftX.floatValue, shiftY.floatValue)
                            }
                        )
                    }
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val z = zoom.floatValue
                            scaleX = z * max(1f, state.cropRatio)
                            scaleY = z * max(1f, 1f / state.cropRatio)
                            translationX = shiftX.floatValue * size.width
                            translationY = shiftY.floatValue * size.height
                        }
                )
                if (state.whiteEdge) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val sw = size.minDimension * 0.06f
                        drawCircle(
                            color = Color.White,
                            radius = (size.minDimension - sw) / 2f,
                            style = Stroke(width = sw)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("拖动图片调整位置", fontSize = 14.sp, color = BadgeColors.Muted)
                Spacer(modifier = Modifier.weight(1f))
                TextButton(enabled = !state.cropBusy, onClick = { vm.resetCrop() }) {
                    Text("重置位置", color = BadgeColors.Pink)
                }
            }
            CropZoomSlider(
                zoom = zoom,
                enabled = !state.cropBusy,
                onZoomChange = { raw ->
                    // 以已提交的 VM 状态为基准一次性计算，结果与 BadgeViewModel.resizeCrop 完全一致。
                    val st = latestState
                    val clamped = raw.coerceIn(1f, 3f)
                    val factor = clamped / st.cropZoom
                    val (dx, dy) = cropShiftBounds(clamped, st.cropRatio)
                    zoom.floatValue = clamped
                    shiftX.floatValue = (st.cropShiftX * factor).coerceIn(-dx, dx)
                    shiftY.floatValue = (st.cropShiftY * factor).coerceIn(-dy, dy)
                },
                onZoomCommit = { vm.resizeCrop(it) }
            )
            SettingRow("白色描边", if (state.whiteEdge) "已开启" else "已关闭") { vm.toggleWhiteEdge() }
            PrimaryActionButton(if (state.cropBusy) "保存中…" else "保存到收藏", enabled = !state.cropBusy) {
                vm.saveCroppedWork()
            }
            TextButton(onClick = onPickPhoto) {
                Text("重新选图", color = BadgeColors.Muted)
            }
        } else {
            Image(
                painter = painterResource(R.drawable.ic_plus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(BadgeColors.Muted),
                modifier = Modifier.padding(top = 70.dp).size(70.dp)
            )
            Text("裁成适合吧唧的圆形图片", color = BadgeColors.Muted, modifier = Modifier.padding(bottom = 24.dp))
            PrimaryActionButton("从相册选择", onClick = onPickPhoto)
            TextButton(onClick = { vm.loadSampleToCrop() }) {
                Text("用主题图试试", color = BadgeColors.Muted)
            }
        }
    } else {
        BadgeTextField(
            value = state.idea,
            onValueChange = { vm.updateIdea(it) },
            placeholder = "描述你想要的吧唧画面…",
            enabled = !state.generating,
            singleLine = false,
            minLines = 4,
            modifier = Modifier.height(118.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            AiProtocol.STYLES.forEachIndexed { idx, label ->
                val active = state.styleIndex == idx
                val chipShape = RoundedCornerShape(12.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(chipShape)
                        .background(if (active) BadgeColors.StyleActive else BadgeColors.Panels)
                        .border(
                            width = 1.dp,
                            color = if (active) BadgeColors.StyleActiveBorder else BadgeColors.PanelBorder,
                            shape = chipShape
                        )
                        .selectable(
                            selected = active,
                            enabled = !state.generating,
                            role = Role.Tab,
                            onClick = { vm.toggleStyle(idx) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = 14.sp,
                        color = if (active) BadgeColors.StyleActiveText else BadgeColors.Muted,
                        maxLines = 1
                    )
                }
            }
        }
        PrimaryActionButton(
            label = when {
                state.generating -> "生成中…"
                state.configured -> "生成我的吧唧"
                else -> "设置 AI 服务"
            },
            enabled = !state.generating
        ) { vm.generateAiImage() }
        Text(
            text = "风格可选 · 每次生成 1 张，可能扣费。仅发送文字描述。",
            fontSize = 13.sp,
            color = BadgeColors.Muted,
            lineHeight = 21.sp
        )
        if (state.feedback.isNotEmpty()) {
            Text(text = state.feedback, fontSize = 14.sp, color = BadgeColors.Pink)
        }
        val gen = state.generatedBitmap
        if (gen != null && !state.generating) {
            Image(
                bitmap = gen.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth(0.74f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp))
            )
            PrimaryActionButton("调整圆框并收藏") { vm.useGeneratedForCrop() }
        }
    }
}

@Composable
private fun CropZoomSlider(
    zoom: MutableFloatState,
    enabled: Boolean,
    onZoomChange: (Float) -> Unit,
    onZoomCommit: (Float) -> Unit
) {
    Slider(
        value = zoom.floatValue,
        onValueChange = onZoomChange,
        onValueChangeFinished = { onZoomCommit(zoom.floatValue) },
        valueRange = 1f..3f,
        enabled = enabled,
        colors = SliderDefaults.colors(
            thumbColor = BadgeColors.Pink,
            activeTrackColor = BadgeColors.Pink,
            inactiveTrackColor = BadgeColors.SliderInactiveTrack
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

private fun cropShiftBounds(zoom: Float, ratio: Float): Pair<Float, Float> {
    val dx = (zoom * max(1f, ratio) - 1f) / 2f
    val dy = (zoom * max(1f, 1f / ratio) - 1f) / 2f
    return dx to dy
}
