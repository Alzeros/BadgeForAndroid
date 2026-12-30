package com.pengtou.badgelite.ui

import android.graphics.Bitmap
import com.pengtou.badgelite.data.image.BadgeFrameStyle
import com.pengtou.badgelite.data.storage.AppThemeMode
import com.pengtou.badgelite.data.storage.LocalStorageStats
import com.pengtou.badgelite.data.storage.ThemeCategory
import com.pengtou.badgelite.protocol.AiGenerateOptions
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.protocol.BadgeDevice
import com.pengtou.badgelite.protocol.BadgeStatus
import com.pengtou.badgelite.protocol.NearbyNetwork
import com.pengtou.badgelite.protocol.PictureMeta
import com.pengtou.badgelite.protocol.UpdateRelease

data class ConfirmDialogState(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val destructive: Boolean = false,
    val onConfirm: () -> Unit
)

data class BadgeUiState(
    // 持久化本地状态
    val current: Int = 0,
    val favorites: List<Int> = emptyList(),
    val photos: List<String> = emptyList(),
    val workNames: List<String> = emptyList(),
    val intervalSeconds: Int = 6,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,

    // 导航与一级/二级页标志
    val tab: Int = 0,
    val detail: Int = -1,
    val editingName: Boolean = false,
    val draftName: String = "",
    val deviceOpen: Boolean = false,
    val galleryOpen: Boolean = false,
    val replacing: Boolean = false,
    val editSlot: Int = 0,
    val slotDraft: String = "",
    val networkPage: Boolean = false,
    val settingsOpen: Boolean = false,
    val privacyOpen: Boolean = false,
    val castOpen: Boolean = false,

    // BLE 与设备状态
    val connected: Boolean = false,
    val bound: String = "",
    val selectedName: String = "",
    val bleInfo: String = "请在吧唧上从顶部下拉，打开蓝牙传图。",
    val devices: List<BadgeDevice> = emptyList(),
    val status: BadgeStatus? = null,
    val order: List<Int> = emptyList(),
    val previews: Map<Int, Bitmap> = emptyMap(),
    val previewGifPaths: Map<Int, String> = emptyMap(),
    val g2CoverSlots: Set<Int> = emptySet(),
    val metadata: Map<Int, PictureMeta> = emptyMap(),
    val syncMessage: String = "",
    val hdProgress: Int = -1,
    val homeHdProgress: Int = -1,
    val lastImage: Bitmap? = null,
    val lastGifPath: String? = null,
    val lastName: String = "",
    val intervalOpen: Boolean = false,

    // 传输与批量发送
    val operation: Boolean = false,
    val sending: Boolean = false,
    val testing: Boolean = false,
    val testingRead: Boolean = false,
    val speedResult: String = "",
    val transferBytes: Int = 0,
    val sentPercent: Int = 0,
    val selecting: Boolean = false,
    val selected: List<Int> = emptyList(),
    val batchIndex: Int = 0,
    val batchResult: String = "",

    // 吧唧配网页
    val ssid: String = "",
    val passphrase: String = "",
    val networkInfo: String = "",
    val nearby: List<NearbyNetwork> = emptyList(),
    val scanHint: String = "",

    // 万人同频（idle / opening / casting / draining / done / failed）
    val castTimedReveal: Boolean = false,
    val castPhase: String = "idle",
    val castCode: String = "",
    val castSeconds: Int = 0,
    val castCount: Int = 0,
    val castReady: Int = 0,
    val castDisplayOnly: Boolean = false,
    val castErrors: Int = 0,
    val castImageId: Int = -1,

    // 图库搜索与筛选
    val filter: Int = 0,
    val themeCategory: ThemeCategory = ThemeCategory.ALL,
    val query: String = "",
    val exporting: Boolean = false,

    // 创作：相册裁剪与 AI 生图
    val creationMode: Int = 0,
    val cropBitmap: Bitmap? = null,
    val cropGifPath: String? = null,
    val cropGifSizeBytes: Long = 0L,
    val cropZoom: Float = 1f,
    val cropRatio: Float = 1f,
    val cropShiftX: Float = 0f,
    val cropShiftY: Float = 0f,
    val cropRotation: Float = 0f,
    val frameStyle: BadgeFrameStyle = BadgeFrameStyle.NONE,
    val cropName: String = "",
    val cropTransformed: Boolean = false,
    val cropBusy: Boolean = false,

    /** 仅表示用户自己保存了自定义 AI 服务配置，与随包内置服务完全独立。 */
    val configured: Boolean = false,
    /** true 表示随包内置的生图服务可用，仅在创作页直接调用，不暴露到设置页。 */
    val presetAvailable: Boolean = false,
    /** 创作页当前是否选中内置的预置生图模型。 */
    val usePresetModel: Boolean = false,
    val configuring: Boolean = false,
    val savedUrl: String = "",
    val address: String = "",
    val model: String = "",
    val draftKey: String = "",
    /** 用户已保存、并在创作页下拉框展示的生图模型列表。 */
    val aiModels: List<String> = emptyList(),
    /** AI 服务设置页正在编辑的已勾选模型草稿列表，保存后写入 aiModels。 */
    val draftAiModels: List<String> = emptyList(),
    /** 创作页当前选中的生图模型；为空时回退到配置里保存的模型。 */
    val activeModel: String = "",
    val fetchingModels: Boolean = false,
    val availableModels: List<String> = emptyList(),
    val modelsHint: String = "",
    val aiOptions: AiGenerateOptions = AiGenerateOptions(),
    val styleIndex: Int = -1,
    val idea: String = "",
    val generating: Boolean = false,
    val feedback: String = "",
    val generatedBitmap: Bitmap? = null,

    // 应用更新
    val updateChecking: Boolean = false,
    val updateChecked: Boolean = false,
    val updateRelease: UpdateRelease? = null,
    val updateDialogVisible: Boolean = false,
    val updateDownloading: Boolean = false,
    val updateProgress: Int = 0,

    // 隐私与本机存储统计
    val storageStats: LocalStorageStats = LocalStorageStats(),
    val storageBusy: Boolean = false,

    // 弹窗
    val dialog: ConfirmDialogState? = null
)
