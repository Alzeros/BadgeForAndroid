package com.pengtou.badgelite.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.data.storage.ThemeCategory
import com.pengtou.badgelite.ui.BadgeUiState
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.BadgeTextField
import com.pengtou.badgelite.ui.theme.GifBadgePill
import com.pengtou.badgelite.ui.theme.PrimaryActionButton
import com.pengtou.badgelite.ui.theme.SegmentedControl
import com.pengtou.badgelite.ui.theme.SettingRow
import com.pengtou.badgelite.ui.theme.WorkCircleImage
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder
import com.pengtou.badgelite.ui.transferInfoText

@Composable
fun ColumnScope.GallerySendingScreen(state: BadgeUiState, vm: BadgeViewModel) {
    if (state.selected.isEmpty()) return
    val activeId = state.selected.getOrElse(state.batchIndex) { state.selected.first() }
    WorkCircleImage(id = activeId, photos = state.photos, modifier = Modifier.fillMaxWidth(0.6f))
    Text(
        text = "第 ${state.batchIndex + 1} / ${state.selected.size} 张 · ${state.sentPercent}%",
        color = BadgeColors.TextPrimary,
        fontSize = 16.sp
    )
    val total = (state.selected.size * 100f).coerceAtLeast(1f)
    val progress = ((state.batchIndex * 100 + state.sentPercent) / total).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { progress },
        color = BadgeColors.Pink,
        trackColor = BadgeColors.SliderInactiveTrack,
        modifier = Modifier.fillMaxWidth()
    )
    Text(
        text = if (state.sentPercent == 100) "等待吧唧确认…" else transferInfoText(state.transferBytes),
        color = BadgeColors.Muted,
        fontSize = 14.sp
    )
    Button(
        onClick = { vm.cancelUpload() },
        border = secondaryButtonBorder(),
        colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
    ) { Text("停止批量发送") }
}

@Composable
fun GalleryGridScreen(
    state: BadgeUiState,
    vm: BadgeViewModel,
    title: String,
    gridState: LazyGridState,
    searchOpen: Boolean = false,
    onCloseSearch: () -> Unit = {}
) {
    val ids = vm.filteredGalleryIds()
    Column(modifier = Modifier.fillMaxSize()) {
        // 仅在点击顶栏搜索图标或存在搜索词时展开紧凑搜索条，避免常驻挤占图库可视区。
        if (searchOpen) {
            GallerySearchBar(
                query = state.query,
                onQueryChange = { vm.updateQuery(it) },
                onClose = onCloseSearch
            )
        }
        // 标题、分段开关与分类标签全部放进网格头部随列表滚走，浏览时只保留单行顶栏。
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = if (searchOpen) 6.dp else 8.dp,
                bottom = 22.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = title,
                        color = BadgeColors.TextPrimary,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SegmentedControl(
                        labels = listOf("主题图库", "我的收藏"),
                        selectedIndex = state.filter,
                        onSelect = { vm.setFilter(it) },
                        itemHeight = 38.dp
                    )
                    if (state.filter == 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ThemeCategory.entries.forEach { category ->
                                val active = state.themeCategory == category
                                val chipShape = RoundedCornerShape(9.dp)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                        .clip(chipShape)
                                        .background(if (active) BadgeColors.StyleActive else BadgeColors.Panels)
                                        .border(
                                            width = 1.dp,
                                            color = if (active) BadgeColors.StyleActiveBorder else BadgeColors.PanelBorder,
                                            shape = chipShape
                                        )
                                        .selectable(
                                            selected = active,
                                            role = Role.Tab,
                                            onClick = { vm.setThemeCategory(category) }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = category.label,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                        color = if (active) BadgeColors.StyleActiveText else BadgeColors.Muted,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (ids.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (state.query.isNotEmpty()) "没有匹配的作品" else "点开一张主题图，收藏到这里",
                            color = BadgeColors.Muted,
                            modifier = Modifier.padding(vertical = 30.dp)
                        )
                    }
                }
            } else {
                items(items = ids, key = { it }) { id ->
                    GalleryCard(
                        id = id,
                        vm = vm,
                        photos = state.photos,
                        selecting = state.selecting,
                        selectedIndex = if (state.selecting) state.selected.indexOf(id) else -1,
                        name = LocalWorksLogic.workTitle(id, state.workNames)
                    )
                }
            }
        }
    }
}

@Composable
private fun GallerySearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (query.isEmpty()) focusRequester.requestFocus()
    }
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .clip(shape)
                .background(BadgeColors.Panels)
                .border(1.dp, BadgeColors.PanelBorder, shape)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "搜索作品",
                    color = BadgeColors.Muted,
                    fontSize = 14.sp,
                    maxLines = 1
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = BadgeColors.TextPrimary,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(BadgeColors.Pink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )
        }
        TextButton(
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            onClick = {
                keyboard?.hide()
                onClose()
            }
        ) {
            Text("取消", color = BadgeColors.Muted, fontSize = 14.sp, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun GalleryCard(
    id: Int,
    vm: BadgeViewModel,
    photos: List<String>,
    selecting: Boolean,
    selectedIndex: Int,
    name: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { vm.selectGalleryItem(id) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            WorkCircleImage(
                id = id,
                photos = photos,
                modifier = Modifier.fillMaxWidth(),
                maxGifEdgePx = 240
            )
            if (LocalWorksLogic.isGifWork(id, photos)) {
                GifBadgePill(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                )
            }
            if (selecting) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(if (selectedIndex >= 0) BadgeColors.PrimaryBtn else BadgeColors.SecondarySurface)
                        .border(1.dp, BadgeColors.Pink, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (selectedIndex >= 0) "${selectedIndex + 1}" else "",
                        color = Color.White,
                        fontSize = 13.sp
                    )
                }
            }
        }
        Text(
            text = name,
            color = BadgeColors.TextTitle,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ColumnScope.DetailScreen(state: BadgeUiState, vm: BadgeViewModel) {
    val id = state.detail
    val themeCount = LocalWorksLogic.THEME_TITLES.size
    if (state.editingName && id >= themeCount) {
        BadgeTextField(
            value = state.draftName,
            onValueChange = { vm.updateDraftName(it) },
            placeholder = "输入作品名称，最多 24 个字符",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { vm.saveWorkName() })
        )
        PrimaryActionButton("保存名称") { vm.saveWorkName() }
        TextButton(onClick = { vm.cancelRenameWork() }) {
            Text("取消", color = BadgeColors.Muted)
        }
        return
    }

    WorkCircleImage(id = id, photos = state.photos, modifier = Modifier.fillMaxWidth(0.82f))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = LocalWorksLogic.workTitle(id, state.workNames),
            fontSize = 22.sp,
            color = BadgeColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (id >= themeCount && !state.sending) {
            TextButton(onClick = { vm.openRenameWork() }) {
                Text("重命名", color = BadgeColors.Pink)
            }
        }
    }
    if (state.sending) {
        LinearProgressIndicator(
            progress = { (state.sentPercent / 100f).coerceIn(0f, 1f) },
            color = BadgeColors.Pink,
            trackColor = BadgeColors.SliderInactiveTrack,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = if (state.sentPercent == 100) "等待吧唧确认…" else "${transferInfoText(state.transferBytes)} · ${state.sentPercent}%",
            color = BadgeColors.Muted
        )
        Button(
            onClick = { vm.cancelUpload() },
            enabled = state.sentPercent < 100,
            border = secondaryButtonBorder(),
            colors = ButtonDefaults.buttonColors(containerColor = BadgeColors.SecondarySurface, contentColor = BadgeColors.Pink)
        ) { Text("取消传输") }
        Text("请勿断开蓝牙", color = BadgeColors.Muted)
    } else {
        val isGif = LocalWorksLogic.isGifWork(id, state.photos)
        PrimaryActionButton(
            label = if (isGif) "发送到我的吧唧（GIF 同步待接入）" else "发送到我的吧唧",
            enabled = !state.operation && !isGif
        ) { vm.chooseSlotAndSend(id) }
        PrimaryActionButton(
            label = if (isGif) "万人同频（暂不支持 GIF）" else "万人同频",
            enabled = !state.operation && !state.sending && !isGif
        ) { vm.openCast(id) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { vm.exportWorkToGallery(id) },
                enabled = !state.operation && !state.exporting,
                shape = RoundedCornerShape(12.dp),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextPrimary,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.weight(1f).height(46.dp)
            ) {
                Text(if (state.exporting) "导出中…" else "保存到相册", fontSize = 14.sp, maxLines = 1)
            }
            Button(
                onClick = { vm.shareWorkImage(id) },
                enabled = !state.operation && !state.exporting,
                shape = RoundedCornerShape(12.dp),
                border = secondaryButtonBorder(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.SecondarySurface,
                    contentColor = BadgeColors.TextPrimary,
                    disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                    disabledContentColor = BadgeColors.Muted
                ),
                modifier = Modifier.weight(1f).height(46.dp)
            ) {
                Text(if (isGif) "分享动图" else "分享图片", fontSize = 14.sp, maxLines = 1)
            }
        }
        SettingRow("设为首页预览", "仅手机", enabled = !state.operation) { vm.setHomePreview(id) }
        if (id < themeCount) {
            val isFav = id in state.favorites
            SettingRow(if (isFav) "取消收藏" else "收藏", "") { vm.toggleFavoriteTheme(id) }
        } else {
            TextButton(onClick = { vm.requestDeleteWork(id) }) {
                Text("删除作品", color = BadgeColors.Pink, fontSize = 16.sp)
            }
        }
    }
}
