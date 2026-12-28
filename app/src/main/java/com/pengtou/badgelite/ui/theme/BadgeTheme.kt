package com.pengtou.badgelite.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Immutable
data class BadgePalette(
    val isDark: Boolean,
    val bg: Color,
    val barBg: Color,
    val barBorder: Color,
    val panels: Color,
    val panelBorder: Color,
    val insetSurface: Color,
    val insetBorder: Color,
    val card: Color,
    val secondarySurface: Color,
    val secondaryBorder: Color,
    val primaryBtn: Color,
    val primaryBtnEnd: Color,
    val primaryBtnShadow: Color,
    val segmentTrack: Color,
    val segmentActive: Color,
    val segmentActiveText: Color,
    val styleActive: Color,
    val styleActiveText: Color,
    val styleActiveBorder: Color,
    val pink: Color,
    val muted: Color,
    val textPrimary: Color,
    val textMain: Color,
    val textTitle: Color,
    val danger: Color,
    val sliderInactiveTrack: Color,
    val ringGradient: List<Color>,
    val ringShadow: Color
)

val DarkBadgePalette = BadgePalette(
    isDark = true,
    bg = Color(0xFF121219),
    barBg = Color(0xFF1B1923),
    barBorder = Color.Transparent,
    panels = Color(0xFF241F2B),
    panelBorder = Color.Transparent,
    // 卡片内嵌控件：比卡片更深并带可见描边，避免与卡片同色导致输入框/选项框边界消失。
    insetSurface = Color(0xFF17141C),
    insetBorder = Color(0xFF3A3144),
    card = Color(0xFF1C1922),
    secondarySurface = Color(0xFF241F2B),
    secondaryBorder = Color.Transparent,
    primaryBtn = Color(0xFFAB2D45),
    primaryBtnEnd = Color(0xFFAB2D45),
    primaryBtnShadow = Color.Transparent,
    segmentTrack = Color(0xFF241F2B),
    segmentActive = Color(0xFF502536),
    segmentActiveText = Color(0xFFFFCAD4),
    styleActive = Color(0xFF652A40),
    styleActiveText = Color(0xFFFFD5DE),
    styleActiveBorder = Color.Transparent,
    pink = Color(0xFFFF98A8),
    muted = Color(0xFFC0B5C7),
    textPrimary = Color.White,
    textMain = Color(0xFFF4EDF5),
    textTitle = Color(0xFFEFEDF3),
    danger = Color(0xFFD73B50),
    sliderInactiveTrack = Color(0xFF3A3144),
    ringGradient = listOf(
        Color(0xFFEBDDE4),
        Color(0xFF342536),
        Color(0xFFA45769),
        Color(0xFFD8C6D5)
    ),
    ringShadow = Color(0x4FAB2C46)
)

val LightBadgePalette = BadgePalette(
    isDark = false,
    bg = Color(0xFFF8F3F6),
    barBg = Color(0xFFFFFFFF),
    barBorder = Color(0xFFEDE1E9),
    panels = Color(0xFFFFFFFF),
    panelBorder = Color(0xFFEBE0E9),
    insetSurface = Color(0xFFF8F3F6),
    insetBorder = Color(0xFFEBE0E9),
    card = Color(0xFFFFFFFF),
    secondarySurface = Color(0xFFFCEEF3),
    secondaryBorder = Color(0xFFF0D4DF),
    primaryBtn = Color(0xFFE6486E),
    primaryBtnEnd = Color(0xFFCC2E56),
    primaryBtnShadow = Color(0x38DC3860),
    segmentTrack = Color(0xFFECE2EA),
    segmentActive = Color(0xFFFFFFFF),
    segmentActiveText = Color(0xFFC92A52),
    styleActive = Color(0xFFFFE5EE),
    styleActiveText = Color(0xFFB82148),
    styleActiveBorder = Color(0xFFE66B8B),
    pink = Color(0xFFD6335C),
    muted = Color(0xFF6E5E73),
    textPrimary = Color(0xFF1E1621),
    textMain = Color(0xFF2B2130),
    textTitle = Color(0xFF231A28),
    danger = Color(0xFFD92B45),
    sliderInactiveTrack = Color(0xFFEAD9E3),
    ringGradient = listOf(
        Color(0xFFFFFFFF),
        Color(0xFFF3D5E0),
        Color(0xFFE47B97),
        Color(0xFFFCEFF4)
    ),
    ringShadow = Color(0x36DC3860)
)

val LocalBadgePalette = staticCompositionLocalOf { DarkBadgePalette }

object BadgeColors {
    val IsDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.isDark
    val Bg: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.bg
    val BarBg: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.barBg
    val BarBorder: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.barBorder
    val Panels: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.panels
    val PanelBorder: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.panelBorder
    val InsetSurface: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.insetSurface
    val InsetBorder: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.insetBorder
    val Card: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.card
    val SecondarySurface: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.secondarySurface
    val SecondaryBorder: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.secondaryBorder
    val PrimaryBtn: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.primaryBtn
    val PrimaryBtnEnd: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.primaryBtnEnd
    val PrimaryBtnShadow: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.primaryBtnShadow
    val SegmentTrack: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.segmentTrack
    val SegmentActive: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.segmentActive
    val SegmentActiveText: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.segmentActiveText
    val StyleActive: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.styleActive
    val StyleActiveText: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.styleActiveText
    val StyleActiveBorder: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.styleActiveBorder
    val Pink: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.pink
    val Muted: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.muted
    val TextPrimary: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.textPrimary
    val TextMain: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.textMain
    val TextTitle: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.textTitle
    val Danger: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.danger
    val SliderInactiveTrack: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.sliderInactiveTrack
    val RingGradient: List<Color>
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.ringGradient
    val RingShadow: Color
        @Composable @ReadOnlyComposable get() = LocalBadgePalette.current.ringShadow
}

@Composable
fun secondaryButtonBorder(): BorderStroke? =
    if (BadgeColors.SecondaryBorder != Color.Transparent) {
        BorderStroke(1.dp, BadgeColors.SecondaryBorder)
    } else {
        null
    }

/** 卡片内嵌控件专用描边：深色模式下也始终可见。 */
@Composable
fun insetBorder(): BorderStroke = BorderStroke(1.dp, BadgeColors.InsetBorder)

@Composable
fun BadgeTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkBadgePalette else LightBadgePalette
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.primaryBtn,
            secondary = palette.pink,
            background = palette.bg,
            surface = palette.panels,
            onPrimary = Color.White,
            onBackground = palette.textMain,
            onSurface = palette.textMain
        )
    } else {
        lightColorScheme(
            primary = palette.primaryBtn,
            secondary = palette.pink,
            background = palette.bg,
            surface = palette.panels,
            onPrimary = Color.White,
            onBackground = palette.textMain,
            onSurface = palette.textMain
        )
    }
    CompositionLocalProvider(LocalBadgePalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}

@Composable
fun PrimaryActionButton(
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 52.dp,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(15.dp)
    val startColor = BadgeColors.PrimaryBtn
    val endColor = BadgeColors.PrimaryBtnEnd
    val shadowColor = BadgeColors.PrimaryBtnShadow
    val brush = Brush.horizontalGradient(
        colors = if (enabled) {
            listOf(startColor, endColor)
        } else {
            listOf(startColor.copy(alpha = 0.45f), endColor.copy(alpha = 0.45f))
        }
    )
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = Color.White.copy(alpha = 0.65f)
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (enabled && shadowColor != Color.Transparent) {
                    Modifier.shadow(
                        elevation = 8.dp,
                        shape = shape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(brush)
    ) {
        Text(text = label, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

@Composable
fun BackIconButton(
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val color = BadgeColors.TextPrimary.copy(alpha = if (enabled) 1f else 0.35f)
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "返回" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val path = Path().apply {
                moveTo(size.width * 0.62f, size.height * 0.23f)
                lineTo(size.width * 0.34f, size.height * 0.50f)
                lineTo(size.width * 0.62f, size.height * 0.77f)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

@Composable
fun SearchIconButton(
    active: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (active) BadgeColors.Pink else BadgeColors.TextTitle
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (active) "关闭搜索" else "搜索作品" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val stroke = Stroke(
                width = 2.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val radius = size.minDimension * 0.31f
            val center = Offset(size.width * 0.44f, size.height * 0.44f)
            drawCircle(color = color, radius = radius, center = center, style = stroke)
            drawLine(
                color = color,
                start = Offset(center.x + radius * 0.72f, center.y + radius * 0.72f),
                end = Offset(size.width * 0.86f, size.height * 0.86f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BadgeSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val activeTrack = BadgeColors.Pink.copy(alpha = if (enabled) 1f else 0.4f)
    val inactiveTrack = BadgeColors.SliderInactiveTrack.copy(alpha = if (enabled) 1f else 0.5f)
    val thumbColor = BadgeColors.Pink.copy(alpha = if (enabled) 1f else 0.45f)
    Slider(
        value = value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        modifier = modifier.fillMaxWidth(),
        thumb = {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .shadow(
                        elevation = if (enabled) 3.dp else 0.dp,
                        shape = CircleShape,
                        ambientColor = BadgeColors.RingShadow,
                        spotColor = BadgeColors.RingShadow
                    )
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(2.dp, thumbColor, CircleShape)
            )
        },
        track = { sliderState ->
            val fraction = sliderState.coercedValueAsFraction.coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(inactiveTrack)
            ) {
                if (fraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(activeTrack)
                    )
                }
            }
        }
    )
}

@Composable
fun SettingRow(
    label: String,
    value: String,
    enabled: Boolean = true,
    height: androidx.compose.ui.unit.Dp = 60.dp,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 17.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            color = BadgeColors.TextMain,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (value.isEmpty()) "›" else "$value  ›",
            fontSize = 14.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 双列操作磁贴：用于把多条设置项压进两行，避免整页需要滚动。
 * 标题在上、当前状态在下，危险操作以警示色标注。
 */
@Composable
fun SettingTile(
    label: String,
    value: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(13.dp)
    Column(
        modifier = modifier
            .height(58.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(BadgeColors.Panels)
            .border(1.dp, BadgeColors.PanelBorder, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = if (danger) BadgeColors.Danger else BadgeColors.TextMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            fontSize = 12.sp,
            color = BadgeColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    inset: Boolean = false,
    itemHeight: androidx.compose.ui.unit.Dp = 48.dp
) {
    val shape = RoundedCornerShape(13.dp)
    val isDark = BadgeColors.IsDark
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (inset) BadgeColors.InsetSurface else BadgeColors.SegmentTrack)
            .border(
                width = 1.dp,
                color = if (inset) BadgeColors.InsetBorder else BadgeColors.PanelBorder,
                shape = shape
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            val itemShape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(itemHeight)
                    .then(
                        if (active && !isDark) {
                            Modifier.shadow(
                                elevation = 3.dp,
                                shape = itemShape,
                                ambientColor = Color(0x1F8F4A62),
                                spotColor = Color(0x1F8F4A62)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clip(itemShape)
                    .background(if (active) BadgeColors.SegmentActive else Color.Transparent)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(idx) }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 15.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) BadgeColors.SegmentActiveText else BadgeColors.Muted
                )
            }
        }
    }
}

@Composable
fun BadgeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingIcon: (@Composable () -> Unit)? = null,
    inset: Boolean = false
) {
    val shape = RoundedCornerShape(12.dp)
    val container = if (inset) BadgeColors.InsetSurface else BadgeColors.Panels
    val borderColor = if (inset) BadgeColors.InsetBorder else BadgeColors.PanelBorder
    TextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp),
        placeholder = { Text(text = placeholder, color = BadgeColors.Muted, fontSize = 14.sp) },
        trailingIcon = trailingIcon,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container,
            disabledContainerColor = container.copy(alpha = 0.6f),
            focusedTextColor = BadgeColors.TextPrimary,
            unfocusedTextColor = BadgeColors.TextPrimary,
            disabledTextColor = BadgeColors.Muted,
            cursorColor = BadgeColors.Pink,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent
        ),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, shape)
    )
}

@Composable
fun WorkCircleImage(
    id: Int,
    photos: List<String>,
    modifier: Modifier = Modifier,
    maxGifEdgePx: Int = 466
) {
    if (id in ImageProcessor.THEME_DRAWABLES.indices) {
        Image(
            painter = painterResource(ImageProcessor.THEME_DRAWABLES[id]),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .aspectRatio(1f)
                .clip(CircleShape)
        )
        return
    }
    val context = LocalContext.current
    val filename = photos.getOrNull(id - ImageProcessor.THEME_DRAWABLES.size)
    val filesDir = context.filesDir
    if (LocalWorksLogic.isGifWorkFilename(filename)) {
        GifCircleImage(
            file = File(filesDir, filename!!),
            maxEdgePx = maxGifEdgePx,
            modifier = modifier
        )
        return
    }
    val loaded by produceState<LoadedWorkBitmap>(
        initialValue = LoadedWorkBitmap(id, filename, filename?.let { WorkBitmapCache.get(it) }),
        key1 = id,
        key2 = filename
    ) {
        if (value.id == id && value.filename == filename && value.bitmap != null) return@produceState
        value = LoadedWorkBitmap(id, filename, loadWorkBitmap(filesDir, filename))
    }
    val bmp = loaded.takeIf { it.id == id && it.filename == filename }?.bitmap
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(BadgeColors.SecondarySurface)
    ) {
        bmp?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private suspend fun loadWorkBitmap(filesDir: File, filename: String?): Bitmap? {
    if (!LocalWorksLogic.isValidWorkFilename(filename)) return null
    val name = filename ?: return null
    WorkBitmapCache.get(name)?.let { return it }
    return withContext(Dispatchers.IO) {
        WorkBitmapCache.get(name) ?: run {
            val file = File(filesDir, name)
            val decoded = if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
            if (decoded != null) WorkBitmapCache.put(name, decoded)
            decoded
        }
    }
}

private data class LoadedWorkBitmap(
    val id: Int,
    val filename: String?,
    val bitmap: Bitmap?
)
