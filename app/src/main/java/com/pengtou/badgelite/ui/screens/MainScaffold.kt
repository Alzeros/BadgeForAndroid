package com.pengtou.badgelite.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pengtou.badgelite.BuildConfig
import com.pengtou.badgelite.R
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.theme.BackIconButton
import com.pengtou.badgelite.ui.theme.BadgeColors
import com.pengtou.badgelite.ui.theme.SearchIconButton
import com.pengtou.badgelite.ui.theme.secondaryButtonBorder

private val TAB_LABELS = listOf("吧唧", "图库", "创作", "碰一碰", "我的")
private val TAB_ICONS = listOf(
    R.drawable.ic_device,
    R.drawable.ic_grid,
    R.drawable.ic_plus,
    R.drawable.ic_tap,
    R.drawable.ic_user
)

@Composable
fun MainScaffold(
    vm: BadgeViewModel,
    onRequestBleScan: () -> Unit,
    onRequestBleReconnect: () -> Unit,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val galleryGridState = rememberLazyGridState()
    val deviceGalleryGridState = rememberLazyGridState()
    var gallerySearchOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.tab) {
        if (state.tab != 1) gallerySearchOpen = false
    }

    val pageKey = listOf(
        state.castOpen, state.networkPage, state.galleryOpen, state.editSlot,
        state.deviceOpen, state.settingsOpen, state.privacyOpen, state.editingName,
        state.detail, state.tab, state.creationMode
    )
    LaunchedEffect(pageKey) {
        scrollState.scrollTo(0)
        galleryGridState.scrollToItem(0)
        deviceGalleryGridState.scrollToItem(0)
    }

    val interceptBack = vm.hasPendingBack()

    BackHandler(enabled = interceptBack) { vm.onBackPress() }

    val themeCount = LocalWorksLogic.THEME_TITLES.size
    val subpageHeader: SubpageHeader? = when {
        state.castOpen -> SubpageHeader("万人同频", backEnabled = true) { vm.closeCast() }
        state.networkPage -> SubpageHeader("吧唧网络", backEnabled = true) { vm.closeNetworkPage() }
        state.galleryOpen && state.editSlot > 0 ->
            SubpageHeader("修改设备作品名", backEnabled = true) { vm.closeSlotEditOrGallery() }
        state.galleryOpen -> SubpageHeader(
            title = if (state.replacing) "选择要替换的图片" else "设备图库",
            backEnabled = true
        ) { vm.closeSlotEditOrGallery() }
        state.deviceOpen -> SubpageHeader("设备管理", backEnabled = !state.testing) { vm.closeDevice() }
        state.settingsOpen -> SubpageHeader("AI 服务设置", backEnabled = !state.configuring) { vm.closeAiConfig() }
        state.privacyOpen -> SubpageHeader("隐私与数据", backEnabled = !state.storageBusy) { vm.closePrivacyPage() }
        state.detail >= 0 && state.editingName && state.detail >= themeCount ->
            SubpageHeader("重命名作品", backEnabled = true) { vm.cancelRenameWork() }
        state.detail >= 0 -> SubpageHeader("作品详情", backEnabled = !state.sending) { vm.closeDetail() }
        else -> null
    }

    val galleryGrid = subpageHeader == null && state.tab == 1 &&
        !(state.sending && state.selected.isNotEmpty())
    val deviceGalleryGrid = !state.castOpen && !state.networkPage &&
        state.galleryOpen && state.editSlot == 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BadgeColors.Bg)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .imePadding()
    ) {
        // 顶部栏：二级页直接切换为「返回箭头 + 标题」，不再与内容区叠加双层标题
        if (subpageHeader != null) {
            BadgeSubpageTopBar(
                title = subpageHeader.title,
                backEnabled = subpageHeader.backEnabled,
                onBack = subpageHeader.onBack,
                trailing = if (state.settingsOpen) {
                    { AiConfigStatusBadge(state) }
                } else {
                    null
                }
            )
        } else {
            val searchVisible = gallerySearchOpen || state.query.isNotEmpty()
            BadgeTopBar(
                showMultiSelect = state.tab == 1 && !state.sending,
                searchActive = searchVisible,
                onToggleSearch = {
                    if (searchVisible) {
                        gallerySearchOpen = false
                        vm.updateQuery("")
                    } else {
                        gallerySearchOpen = true
                    }
                },
                selecting = state.selecting,
                operation = state.operation,
                vm = vm
            )
        }

        // 主内容区：图库列表使用懒加载网格，其余页面使用统一样式的滚动列。
        // BoxWithConstraints 拿到可用高度，供首页按屏高自适应徽章尺寸，
        // 保证小屏手机上也能一屏显示完整页内容。
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val contentHeight = maxHeight
            when {
                galleryGrid -> GalleryGridScreen(
                    state = state,
                    vm = vm,
                    title = TAB_LABELS[1],
                    gridState = galleryGridState,
                    searchOpen = gallerySearchOpen || state.query.isNotEmpty(),
                    onCloseSearch = {
                        gallerySearchOpen = false
                        vm.updateQuery("")
                    }
                )
                deviceGalleryGrid -> DeviceGalleryGridScreen(
                    state = state,
                    vm = vm,
                    gridState = deviceGalleryGridState
                )
                else -> {
                    val isTabPage = subpageHeader == null && !(state.tab == 1 && state.sending)
                    val titleBlockHeight = if (isTabPage) 43.dp else 0.dp
                    val topPad = if (subpageHeader != null) 10.dp else 8.dp
                    val bottomPad = if (subpageHeader != null) 20.dp else 14.dp
                    val bodyMinHeight = (contentHeight - topPad - bottomPad - titleBlockHeight).coerceAtLeast(0.dp)
                    // 仅空状态（碰一碰）、吧唧主屏（无候选列表时）及批量发送聚焦页垂直居中；
                    // 二级页、创作页与「我的」设置页固定顶对齐，避免标题下方出现大段空白。
                    val centerBody = (isTabPage && ((state.tab == 0 && (state.connected || state.devices.isEmpty())) || state.tab == 3)) ||
                        (subpageHeader == null && state.tab == 1 && state.sending)

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(start = 20.dp, end = 20.dp, top = topPad, bottom = bottomPad),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (isTabPage) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = TAB_LABELS[state.tab],
                                    color = BadgeColors.TextPrimary,
                                    fontSize = 25.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                if (state.tab == 0 && (state.connected || state.bound.isNotEmpty())) {
                                    val pillShape = RoundedCornerShape(999.dp)
                                    Box(
                                        modifier = Modifier
                                            .clip(pillShape)
                                            .background(BadgeColors.Panels)
                                            .border(1.dp, BadgeColors.PanelBorder, pillShape)
                                            .clickable { vm.openDevice() }
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = "设备管理 ›",
                                            color = BadgeColors.TextMain,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (centerBody) Modifier.heightIn(min = bodyMinHeight) else Modifier),
                            contentAlignment = if (centerBody) Alignment.Center else Alignment.TopCenter
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                when {
                                    state.castOpen -> CastPanelScreen(state, vm)
                                    state.networkPage -> DeviceNetworkScreen(state, vm)
                                    state.galleryOpen -> DeviceGalleryEditScreen(state, vm)
                                    state.deviceOpen -> DevicePageScreen(state, vm, onRequestBleScan, onRequestBleReconnect)
                                    state.settingsOpen -> AiSettingsScreen(state, vm)
                                    state.privacyOpen -> PrivacyDataScreen(state, vm, onOpenAppSettings)
                                    state.detail >= 0 -> DetailScreen(state, vm)
                                    state.tab == 0 -> HomeScreen(state, vm, bodyMinHeight, onRequestBleScan, onRequestBleReconnect)
                                    state.tab == 1 -> GallerySendingScreen(state, vm)
                                    state.tab == 2 -> CreationScreen(state, vm, onPickPhoto, onTakePhoto)
                                    state.tab == 3 -> TapPlaceholderScreen()
                                    else -> MineScreen(state, vm)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 批量发送 / 批量删除底部操作条
        if (state.selecting && !state.sending && !state.deviceOpen && !state.castOpen) {
            val themeCount = LocalWorksLogic.THEME_TITLES.size
            val deletableCount = state.selected.count { it >= themeCount && it in state.favorites }
            BatchSendBar(
                batchResult = state.batchResult,
                selectedCount = state.selected.size,
                deletableCount = deletableCount,
                enabled = state.selected.isNotEmpty() && !state.operation && !state.storageBusy,
                vm = vm
            )
        }

        // 底部 5 Tab 栏
        BadgeBottomBar(selectedTab = state.tab, vm = vm)
    }

    // 通用确认弹窗
    state.dialog?.let { dlg ->
        AlertDialog(
            onDismissRequest = { vm.dismissDialog() },
            containerColor = BadgeColors.Panels,
            titleContentColor = BadgeColors.TextPrimary,
            textContentColor = BadgeColors.Muted,
            title = { Text(dlg.title) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(dlg.message)
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissDialog() }) {
                    Text("取消", color = BadgeColors.Muted)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.dismissDialog()
                    dlg.onConfirm()
                }) {
                    Text(
                        text = dlg.confirmLabel,
                        color = if (dlg.destructive) BadgeColors.Danger else BadgeColors.Pink
                    )
                }
            }
        )
    }

    // 应用更新弹窗
    val release = state.updateRelease
    if (state.updateDialogVisible && release != null) {
        val downloading = state.updateDownloading
        AlertDialog(
            onDismissRequest = { vm.dismissUpdateDialog() },
            containerColor = BadgeColors.Panels,
            titleContentColor = BadgeColors.TextPrimary,
            textContentColor = BadgeColors.Muted,
            title = { Text("发现新版本 v${release.version}") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("当前版本 v${BuildConfig.VERSION_NAME}")
                    if (release.notes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(release.notes)
                    }
                    if (downloading) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("正在下载 ${state.updateProgress}%…", color = BadgeColors.Pink)
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !downloading, onClick = { vm.dismissUpdateDialog() }) {
                    Text("稍后", color = BadgeColors.Muted)
                }
            },
            confirmButton = {
                TextButton(enabled = !downloading, onClick = { vm.downloadUpdate() }) {
                    Text(
                        text = if (downloading) "下载中 ${state.updateProgress}%" else "立即更新",
                        color = if (downloading) BadgeColors.Muted else BadgeColors.Pink
                    )
                }
            }
        )
    }
}

private data class SubpageHeader(
    val title: String,
    val backEnabled: Boolean,
    val onBack: () -> Unit
)

@Composable
private fun BadgeSubpageTopBar(
    title: String,
    backEnabled: Boolean,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(start = 10.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        BackIconButton(enabled = backEnabled, onClick = onBack)
        Text(
            text = title,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = BadgeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}

@Composable
private fun BadgeTopBar(
    showMultiSelect: Boolean,
    searchActive: Boolean,
    onToggleSearch: () -> Unit,
    selecting: Boolean,
    operation: Boolean,
    vm: BadgeViewModel
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = 18.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Image(
            painter = painterResource(R.drawable.ic_infinity),
            contentDescription = null,
            colorFilter = ColorFilter.tint(BadgeColors.Pink),
            modifier = Modifier.size(32.dp)
        )
        Text(
            text = "碰个头",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = BadgeColors.TextTitle
        )
        if (showMultiSelect) {
            Spacer(modifier = Modifier.weight(1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SearchIconButton(
                    active = searchActive,
                    onClick = onToggleSearch
                )
                TextButton(enabled = !operation, onClick = { vm.toggleSelecting() }) {
                    Text(if (selecting) "取消多选" else "多选", color = BadgeColors.Pink)
                }
            }
        }
    }
}

@Composable
private fun BatchSendBar(
    batchResult: String,
    selectedCount: Int,
    deletableCount: Int,
    enabled: Boolean,
    vm: BadgeViewModel
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (batchResult.isNotEmpty()) {
            Text(batchResult, color = BadgeColors.Muted, fontSize = 14.sp)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (deletableCount > 0) {
                Button(
                    onClick = { vm.requestBatchDeleteSelected() },
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    border = secondaryButtonBorder(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BadgeColors.SecondarySurface,
                        contentColor = BadgeColors.Danger,
                        disabledContainerColor = BadgeColors.SecondarySurface.copy(alpha = 0.55f),
                        disabledContentColor = BadgeColors.Muted.copy(alpha = 0.6f)
                    ),
                    modifier = Modifier.weight(0.95f).height(48.dp)
                ) {
                    Text("删除自建（$deletableCount）", maxLines = 1, softWrap = false)
                }
            }
            Button(
                onClick = { vm.planBatch() },
                enabled = enabled,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BadgeColors.PrimaryBtn,
                    contentColor = Color.White,
                    disabledContainerColor = BadgeColors.PrimaryBtn.copy(alpha = 0.45f),
                    disabledContentColor = Color.White.copy(alpha = 0.6f)
                ),
                modifier = Modifier.weight(1.3f).height(48.dp)
            ) {
                Text(
                    text = if (selectedCount > 0) {
                        if (deletableCount > 0) "发送到吧唧（$selectedCount）"
                        else "发送到吧唧（$selectedCount 张）"
                    } else {
                        "请选择要发送的图片"
                    },
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun BadgeBottomBar(
    selectedTab: Int,
    vm: BadgeViewModel
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(BadgeColors.BarBg)
            .navigationBarsPadding()
    ) {
        if (BadgeColors.BarBorder != Color.Transparent) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(BadgeColors.BarBorder)
            )
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            TAB_LABELS.forEachIndexed { idx, label ->
                val active = selectedTab == idx
                val tint = if (active) BadgeColors.Pink else BadgeColors.Muted
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { vm.goTab(idx) }
                        .padding(top = 9.dp, bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Image(
                        painter = painterResource(TAB_ICONS[idx]),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(tint),
                        modifier = Modifier.size(30.dp)
                    )
                    Text(text = label, fontSize = 13.sp, color = tint)
                    Box(
                        modifier = Modifier
                            .width(17.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (active) BadgeColors.Pink else Color.Transparent)
                    )
                }
            }
        }
    }
}
