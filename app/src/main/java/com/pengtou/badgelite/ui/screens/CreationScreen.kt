package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.R
import com.pengtou.badgelite.data.image.BadgeFrameStyle
import com.pengtou.badgelite.protocol.AiGenerateOptions
import com.pengtou.badgelite.protocol.AiImageQuality
import com.pengtou.badgelite.protocol.AiImageShape
import com.pengtou.badgelite.protocol.AiImageSize
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.protocol.AiWatermarkMode
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.insetBorder
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder
import kotlin.math.max

@Composable
fun ColumnScope.CreationScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit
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
            // 拖拽与双指缩放过程中的瞬时值保存在本地快照中，手势全部抬起时一次性同步给 ViewModel。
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
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var changed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.none { it.pressed }) break
                                val st = latestState
                                if (st.cropBusy || frameWidthPx <= 0f) continue

                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (zoomChange != 1f || panChange != Offset.Zero) {
                                    val prevZoom = zoom.floatValue
                                    val nextZoom = (prevZoom * zoomChange).coerceIn(1f, 3f)
                                    val scaleFactor = if (prevZoom > 0f) nextZoom / prevZoom else 1f
                                    val (maxX, maxY) = cropShiftBounds(nextZoom, st.cropRatio)
                                    zoom.floatValue = nextZoom
                                    shiftX.floatValue = (shiftX.floatValue * scaleFactor + panChange.x / frameWidthPx)
                                        .coerceIn(-maxX, maxX)
                                    shiftY.floatValue = (shiftY.floatValue * scaleFactor + panChange.y / frameWidthPx)
                                        .coerceIn(-maxY, maxY)
                                    changed = true
                                    event.changes.forEach { it.consume() }
                                }
                            }
                            val st = latestState
                            if (changed && !st.cropBusy) {
                                vm.commitCropTransform(zoom.floatValue, shiftX.floatValue, shiftY.floatValue)
                            }
                        }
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
                if (state.frameStyle != BadgeFrameStyle.NONE) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val sw = size.minDimension * 0.06f
                        val radius = (size.minDimension - sw) / 2f
                        when (state.frameStyle) {
                            BadgeFrameStyle.NONE -> Unit
                            BadgeFrameStyle.WHITE -> drawCircle(
                                color = Color.White,
                                radius = radius,
                                style = Stroke(width = sw)
                            )
                            BadgeFrameStyle.SILVER -> drawCircle(
                                brush = Brush.linearGradient(
                                    colorStops = arrayOf(
                                        0f to Color(0xFFFFFFFF),
                                        0.38f to Color(0xFFB6BECB),
                                        0.72f to Color(0xFFEFF3F8),
                                        1f to Color(0xFF8D96A6)
                                    ),
                                    start = Offset.Zero,
                                    end = Offset(size.width, size.height)
                                ),
                                radius = radius,
                                style = Stroke(width = sw)
                            )
                            BadgeFrameStyle.ROSE -> drawCircle(
                                brush = Brush.linearGradient(
                                    colorStops = arrayOf(
                                        0f to Color(0xFFFFA6BD),
                                        0.36f to Color(0xFFE6486E),
                                        0.72f to Color(0xFFFF7FA2),
                                        1f to Color(0xFFC2254E)
                                    ),
                                    start = Offset.Zero,
                                    end = Offset(size.width, size.height)
                                ),
                                radius = radius,
                                style = Stroke(width = sw)
                            )
                            BadgeFrameStyle.GOLD -> drawCircle(
                                brush = Brush.linearGradient(
                                    colorStops = arrayOf(
                                        0f to Color(0xFFFFF4CC),
                                        0.38f to Color(0xFFC89B42),
                                        0.72f to Color(0xFFFCE49E),
                                        1f to Color(0xFFA97B29)
                                    ),
                                    start = Offset.Zero,
                                    end = Offset(size.width, size.height)
                                ),
                                radius = radius,
                                style = Stroke(width = sw)
                            )
                        }
                    }
                }
            }

            Text(
                text = "单指拖动位置 · 双指捏合缩放",
                fontSize = 13.sp,
                color = BadgeColors.Muted
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CropToolButton(
                    label = "旋转 90°",
                    enabled = !state.cropBusy,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.rotateCrop90() }
                )
                CropToolButton(
                    label = "左右翻转",
                    enabled = !state.cropBusy,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.flipCropHorizontal() }
                )
                CropToolButton(
                    label = "重置",
                    enabled = !state.cropBusy,
                    accent = true,
                    modifier = Modifier.weight(0.8f),
                    onClick = { vm.resetCrop() }
                )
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

            Text(
                text = "边框样式",
                fontSize = 14.sp,
                color = BadgeColors.Muted,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BadgeFrameStyle.entries.forEach { style ->
                    val active = state.frameStyle == style
                    val chipShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(chipShape)
                            .background(if (active) BadgeColors.StyleActive else BadgeColors.Panels)
                            .border(
                                width = 1.dp,
                                color = if (active) BadgeColors.StyleActiveBorder else BadgeColors.PanelBorder,
                                shape = chipShape
                            )
                            .selectable(
                                selected = active,
                                enabled = !state.cropBusy,
                                role = Role.RadioButton,
                                onClick = { vm.setFrameStyle(style) }
                            )
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FrameStyleSwatch(style)
                        Text(
                            text = style.label,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                            color = if (active) BadgeColors.StyleActiveText else BadgeColors.Muted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            BadgeTextField(
                value = state.cropName,
                onValueChange = { vm.updateCropName(it) },
                placeholder = "作品名称（选填，留空自动命名）",
                enabled = !state.cropBusy
            )

            PrimaryActionButton(
                label = if (state.cropBusy) "保存中…" else "保存到收藏",
                enabled = !state.cropBusy
            ) {
                vm.saveCroppedWork(sendImmediately = false)
            }
            Button(
                onClick = { vm.saveCroppedWork(sendImmediately = true) },
                enabled = !state.cropBusy && !state.operation && !state.sending,
                shape = RoundedCornerShape(14.dp),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.Pink,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text("保存并发送到吧唧", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                TextButton(enabled = !state.cropBusy, onClick = onPickPhoto) {
                    Text("重选相册", color = BadgeColors.Muted)
                }
                TextButton(enabled = !state.cropBusy, onClick = onTakePhoto) {
                    Text("重新拍照", color = BadgeColors.Muted)
                }
            }
        } else {
            Image(
                painter = painterResource(R.drawable.ic_plus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(BadgeColors.Muted),
                modifier = Modifier.padding(top = 56.dp).size(70.dp)
            )
            Text("裁成适合吧唧的圆形图片", color = BadgeColors.Muted, modifier = Modifier.padding(bottom = 18.dp))
            PrimaryActionButton("从相册选择", onClick = onPickPhoto)
            Button(
                onClick = onTakePhoto,
                shape = RoundedCornerShape(14.dp),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text("拍照制作", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            TextButton(onClick = { vm.loadSampleToCrop() }) {
                Text("用主题图试试", color = BadgeColors.Muted)
            }
        }
    } else {
        var paramsExpanded by rememberSaveable { mutableStateOf(false) }
        var modelPickerOpen by rememberSaveable { mutableStateOf(false) }
        val options = state.aiOptions
        val activeModel = state.activeModel.ifBlank { state.model }.ifBlank { AiProtocol.DEFAULT_MODEL }

        // 模型选择栏：点击切换模型；右侧齿轮直达 AI 服务设置
        val barShape = RoundedCornerShape(12.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(barShape)
                .background(BadgeColors.Panels)
                .border(1.dp, BadgeColors.PanelBorder, barShape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "模型",
                fontSize = 13.sp,
                color = BadgeColors.Muted
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !state.generating && !state.configuring) {
                        if (state.configured) modelPickerOpen = true else vm.showAiConfig()
                    }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (state.configured) activeModel else "未配置，点击设置",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (state.configured) BadgeColors.TextPrimary else BadgeColors.Pink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (state.configured) {
                    Text(
                        text = if (state.aiModels.size > 1) "切换（${state.aiModels.size}）" else "切换",
                        fontSize = 12.sp,
                        color = BadgeColors.Pink,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            TextButton(
                enabled = !state.generating && !state.configuring,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                onClick = { vm.showAiConfig() }
            ) {
                Text("设置", fontSize = 12.sp, color = BadgeColors.Muted, maxLines = 1, softWrap = false)
            }
        }

        if (modelPickerOpen && state.configured) {
            AiModelSelectDialog(
                models = state.aiModels,
                activeModel = activeModel,
                onSelect = {
                    vm.selectActiveModel(it)
                    modelPickerOpen = false
                },
                onAdd = { vm.addAiModel(it) },
                onRemove = { vm.removeAiModel(it) },
                onOpenSettings = {
                    modelPickerOpen = false
                    vm.showAiConfig()
                },
                onDismiss = { modelPickerOpen = false }
            )
        }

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
                        .height(44.dp)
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

        AiGenerateParamsCard(
            options = options,
            expanded = paramsExpanded,
            enabled = !state.generating,
            onToggleExpand = { paramsExpanded = !paramsExpanded },
            onSelectSize = { vm.setAiImageSize(it) },
            onSelectShape = { vm.setAiImageShape(it) },
            onSelectWatermark = { vm.setAiWatermarkMode(it) },
            onSelectQuality = { vm.setAiImageQuality(it) }
        )

        PrimaryActionButton(
            label = when {
                state.generating -> "生成中…"
                state.configured -> "生成我的吧唧"
                else -> "设置 AI 服务"
            },
            enabled = !state.generating
        ) { vm.generateAiImage() }
        Text(
            text = "风格与参数可选 · 每次生成 1 张，可能扣费。仅发送文字描述与所选参数。",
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
private fun AiGenerateParamsCard(
    options: AiGenerateOptions,
    expanded: Boolean,
    enabled: Boolean,
    onToggleExpand: () -> Unit,
    onSelectSize: (AiImageSize) -> Unit,
    onSelectShape: (AiImageShape) -> Unit,
    onSelectWatermark: (AiWatermarkMode) -> Unit,
    onSelectQuality: (AiImageQuality) -> Unit
) {
    val cardShape = RoundedCornerShape(14.dp)
    val summary = buildString {
        append(options.size.shortLabel)
        append(" · ")
        append(options.shape.label)
        if (options.watermark != AiWatermarkMode.DEFAULT) {
            append(" · ")
            append(options.watermark.label)
        }
        if (options.quality != AiImageQuality.AUTO) {
            append(" · ")
            append(options.quality.label)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onToggleExpand),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "生图参数",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = BadgeColors.TextPrimary
            )
            Text(
                text = summary,
                fontSize = 12.sp,
                color = BadgeColors.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (expanded) "收起" else "展开",
                fontSize = 13.sp,
                color = BadgeColors.Pink
            )
        }

        if (expanded) {
            // 分辨率（2 行 × 2 列，吧唧固定方形输出，只提供方形尺寸）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("分辨率", fontSize = 12.sp, color = BadgeColors.Muted)
                val sizeRows = AiImageSize.entries.chunked(2)
                sizeRows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowItems.forEach { size ->
                            ParamOptionChip(
                                label = size.shortLabel,
                                selected = options.size == size,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectSize(size) }
                            )
                        }
                    }
                }
            }

            // 构图形状（2 行 × 2 列）
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("构图形状", fontSize = 12.sp, color = BadgeColors.Muted)
                val shapeRows = AiImageShape.entries.chunked(2)
                shapeRows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowItems.forEach { shape ->
                            ParamOptionChip(
                                label = shape.label,
                                selected = options.shape == shape,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectShape(shape) }
                            )
                        }
                    }
                }
            }

            // 水印控制
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("水印控制", fontSize = 12.sp, color = BadgeColors.Muted)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiWatermarkMode.entries.forEach { mode ->
                        ParamOptionChip(
                            label = mode.label,
                            selected = options.watermark == mode,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { onSelectWatermark(mode) }
                        )
                    }
                }
            }

            // 画质
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("画面质量", fontSize = 12.sp, color = BadgeColors.Muted)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiImageQuality.entries.forEach { quality ->
                        ParamOptionChip(
                            label = quality.label,
                            selected = options.quality == quality,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { onSelectQuality(quality) }
                        )
                    }
                }
            }

            Text(
                text = "“默认”不额外传递该字段以兼容所有接口；若部分服务商报参数不支持，生成时会自动降级重试。",
                fontSize = 11.sp,
                color = BadgeColors.Muted,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun AiModelSelectDialog(
    models: List<String>,
    activeModel: String,
    onSelect: (String) -> Unit,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    var newModel by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BadgeColors.Panels,
        titleContentColor = BadgeColors.TextPrimary,
        textContentColor = BadgeColors.TextMain,
        title = {
            Text("选择生图模型", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BadgeTextField(
                        value = newModel,
                        onValueChange = { newModel = it },
                        placeholder = "添加模型名称",
                        modifier = Modifier.weight(1f),
                        inset = true
                    )
                    Button(
                        onClick = {
                            val trimmed = newModel.trim()
                            if (trimmed.isNotEmpty()) {
                                onAdd(trimmed)
                                newModel = ""
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = insetBorder(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BadgeColors.InsetSurface,
                            contentColor = BadgeColors.Pink
                        ),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text("添加", fontSize = 13.sp, maxLines = 1, softWrap = false)
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                ) {
                    items(models, key = { it }) { modelId ->
                        val active = modelId == activeModel
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(modelId) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (active) "●" else "○",
                                fontSize = 13.sp,
                                color = if (active) BadgeColors.Pink else BadgeColors.Muted
                            )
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
                            if (models.size > 1) {
                                TextButton(
                                    onClick = { onRemove(modelId) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("删除", fontSize = 12.sp, color = BadgeColors.Muted)
                                }
                            }
                        }
                        HorizontalDivider(color = BadgeColors.InsetBorder.copy(alpha = 0.5f))
                    }
                }

                TextButton(
                    onClick = onOpenSettings,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                ) {
                    Text("去 AI 服务设置 ›", fontSize = 13.sp, color = BadgeColors.Pink)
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
private fun ParamOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            // 该选项框嵌在「生图参数」卡片内，未选中态必须使用卡片内嵌色，
            // 否则深色模式下会与卡片背景同色而完全看不见。
            .background(if (selected) BadgeColors.StyleActive else BadgeColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (selected) BadgeColors.StyleActiveBorder else BadgeColors.InsetBorder,
                shape = shape
            )
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) BadgeColors.StyleActiveText else BadgeColors.Muted,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CropToolButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(11.dp),
        border = secondaryButtonBorder(),
        colors = ButtonDefaults.buttonColors(
            containerColor = BadgeColors.SecondarySurface,
            contentColor = if (accent) BadgeColors.Pink else BadgeColors.TextPrimary,
            disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
            disabledContentColor = BadgeColors.Muted
        ),
        modifier = modifier.height(40.dp)
    ) {
        Text(label, fontSize = 13.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun FrameStyleSwatch(style: BadgeFrameStyle) {
    val ringColor = when (style) {
        BadgeFrameStyle.NONE -> BadgeColors.Muted.copy(alpha = 0.5f)
        BadgeFrameStyle.WHITE -> Color.White
        BadgeFrameStyle.SILVER -> Color(0xFFB6BECB)
        BadgeFrameStyle.ROSE -> Color(0xFFE6486E)
        BadgeFrameStyle.GOLD -> Color(0xFFD6A84E)
    }
    Box(
        modifier = Modifier
            .size(14.dp)
            .clip(CircleShape)
            .border(
                width = if (style == BadgeFrameStyle.NONE) 1.dp else 2.5.dp,
                color = ringColor,
                shape = CircleShape
            )
    )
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
