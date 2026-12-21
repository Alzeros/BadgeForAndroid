package com.pengtou.badgelite.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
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

object BadgeColors {
    val Bg = Color(0xFF121219)
    val BarBg = Color(0xFF1B1923)
    val Panels = Color(0xFF241F2B)
    val Card = Color(0xFF1C1922)
    val PrimaryBtn = Color(0xFFAB2D45)
    val SegmentActive = Color(0xFF502536)
    val SegmentActiveText = Color(0xFFFFCAD4)
    val StyleActive = Color(0xFF652A40)
    val StyleActiveText = Color(0xFFFFD5DE)
    val Pink = Color(0xFFFF98A8)
    val Muted = Color(0xFFC0B5C7)
    val TextMain = Color(0xFFF4EDF5)
    val TextTitle = Color(0xFFEFEDF3)
    val Danger = Color(0xFFD73B50)
}

@Composable
fun BadgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = BadgeColors.PrimaryBtn,
            secondary = BadgeColors.Pink,
            background = BadgeColors.Bg,
            surface = BadgeColors.Panels,
            onPrimary = Color.White,
            onBackground = BadgeColors.TextMain,
            onSurface = BadgeColors.TextMain
        ),
        content = content
    )
}

@Composable
fun PrimaryActionButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(15.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = BadgeColors.PrimaryBtn,
            contentColor = Color.White,
            disabledContainerColor = BadgeColors.PrimaryBtn.copy(alpha = 0.45f),
            disabledContentColor = Color.White.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
    ) {
        Text(text = label, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun BackLinkButton(
    label: String = "‹ 返回",
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = BadgeColors.Pink.copy(alpha = if (enabled) 1f else 0.4f),
            fontSize = 16.sp
        )
    }
}

@Composable
fun SettingRow(
    label: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(14.dp))
            .background(BadgeColors.Panels)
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

@Composable
fun SegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(BadgeColors.Panels)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) BadgeColors.SegmentActive else Color.Transparent)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(idx) }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 15.sp,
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
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        placeholder = { Text(text = placeholder, color = BadgeColors.Muted) },
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(12.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BadgeColors.Panels,
            unfocusedContainerColor = BadgeColors.Panels,
            disabledContainerColor = BadgeColors.Panels.copy(alpha = 0.6f),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            disabledTextColor = BadgeColors.Muted,
            cursorColor = BadgeColors.Pink,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent
        ),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
fun WorkCircleImage(
    id: Int,
    photos: List<String>,
    modifier: Modifier = Modifier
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
            .background(BadgeColors.Card)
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
