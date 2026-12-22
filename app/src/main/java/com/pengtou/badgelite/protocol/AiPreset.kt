package com.pengtou.badgelite.protocol

import com.pengtou.badgelite.BuildConfig

/**
 * 随包发布的预置生图服务配置。
 *
 * 地址与模型名是公开信息，直接随包；模型名固定写 `ImageModel`，
 * 由自建 API 站做路由，后续更换底层生图模型时只需改服务端指向，应用无需发版。
 *
 * 密钥在构建时由 `BADGE_AI_PRESET_KEY` 环境变量（CI 用 GitHub Secrets 注入）
 * 或仓库外的 `ai.properties` 注入，未注入时本对象不可用，应用回退为「用户自行配置」。
 *
 * 注意：注入的密钥会以字符串常量形式存在于 APK 中，可被反编译提取。
 * 请在 API 站侧为其配置独立额度与限流，并定期轮换。
 */
object AiPreset {
    val url: String = BuildConfig.AI_PRESET_URL.trim()
    val model: String = BuildConfig.AI_PRESET_MODEL.trim()
    val key: String = BuildConfig.AI_PRESET_KEY.trim()

    /** 归一化后的生图接口地址，空串表示地址无效。 */
    private val normalizedUrl: String = AiProtocol.endpoint(url)

    /** 仅当地址、模型名与密钥都合法时才视为可用。 */
    val isAvailable: Boolean
        get() = normalizedUrl.isNotEmpty() &&
            model.isNotEmpty() &&
            !model.any { it.isWhitespace() } &&
            AiProtocol.isValidKey(key)

    fun toServiceConfig(): AiServiceConfig? =
        if (isAvailable) AiServiceConfig(url = normalizedUrl, model = model, key = key) else null
}
