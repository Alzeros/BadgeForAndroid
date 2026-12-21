package com.pengtou.badgelite.data.update

import com.pengtou.badgelite.protocol.UpdateProtocol
import com.pengtou.badgelite.protocol.UpdateRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

sealed class UpdateCheckResult {
    data class Success(val release: UpdateRelease) : UpdateCheckResult()
    data class Failure(val message: String) : UpdateCheckResult()
}

sealed class DownloadResult {
    data class Success(val file: File) : DownloadResult()
    data class Failure(val message: String) : DownloadResult()
}

/** 检查 GitHub Releases 最新版本并下载 APK 安装包。 */
class AppUpdateClient internal constructor(
    private val client: OkHttpClient
) {
    constructor() : this(defaultClient)

    suspend fun fetchLatest(currentVersion: String): UpdateCheckResult {
        val request = Request.Builder()
            .url(UpdateProtocol.LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "BadgeForAndroid/$currentVersion")
            .get()
            .build()
        return try {
            awaitCall(request) { response ->
                val code = response.code
                if (code == 200) {
                    val body = response.body?.string().orEmpty()
                    val release = UpdateProtocol.parseLatestRelease(body)
                    if (release == null) {
                        UpdateCheckResult.Failure("检查更新失败，请稍后重试")
                    } else {
                        UpdateCheckResult.Success(release)
                    }
                } else {
                    UpdateCheckResult.Failure(
                        when (code) {
                            404 -> "暂未获取到版本信息"
                            403, 429 -> "检查更新过于频繁，请稍后重试"
                            else -> "检查更新失败（$code）"
                        }
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            UpdateCheckResult.Failure("网络异常，请检查网络后重试")
        } catch (_: Throwable) {
            UpdateCheckResult.Failure("检查更新失败，请稍后重试")
        }
    }

    /**
     * 下载 APK 到 [dest]。先写入 `<dest>.tmp`，校验通过后再替换目标文件。
     * [onProgress] 可能在后台线程回调，百分比范围 0..100。
     */
    suspend fun download(
        apkUrl: String,
        dest: File,
        onProgress: (Int) -> Unit
    ): DownloadResult {
        if (!apkUrl.startsWith("https://")) {
            return DownloadResult.Failure("下载地址无效")
        }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        if (tmp.exists()) tmp.delete()
        val request = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "BadgeForAndroid")
            .get()
            .build()
        return try {
            awaitCall(request) { response ->
                val body = response.body
                if (response.code != 200 || body == null) {
                    UpdateDownloadError
                } else {
                    val total = body.contentLength()
                    var read = 0L
                    var lastPercent = -1
                    body.byteStream().use { input ->
                        tmp.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                read += count
                                if (total > 0) {
                                    val percent = ((read * 100L) / total).toInt().coerceIn(0, 100)
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        onProgress(percent)
                                    }
                                }
                            }
                        }
                    }
                    if (read <= 0 || (total > 0 && read != total)) {
                        tmp.delete()
                        return@awaitCall DownloadResult.Failure("下载失败，请检查网络后重试")
                    }
                    val header = ByteArray(2)
                    val headerRead = tmp.inputStream().use { it.read(header) }
                    // APK 本质是 ZIP 包，以 "PK" 魔数开头
                    val isZip = headerRead == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
                    if (!isZip) {
                        tmp.delete()
                        return@awaitCall DownloadResult.Failure("安装包校验失败，请稍后重试")
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.delete()
                        return@awaitCall DownloadResult.Failure("保存安装包失败，请稍后重试")
                    }
                    onProgress(100)
                    DownloadResult.Success(dest)
                }
            }.let { result ->
                if (result is DownloadResult.Failure) tmp.delete()
                result
            }
        } catch (ce: CancellationException) {
            tmp.delete()
            throw ce
        } catch (_: IOException) {
            tmp.delete()
            DownloadResult.Failure("下载失败，请检查网络后重试")
        } catch (_: Throwable) {
            tmp.delete()
            DownloadResult.Failure("下载失败，请检查网络后重试")
        }
    }

    private suspend fun <T> awaitCall(request: Request, block: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = try {
                        Result.success(response.use(block))
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    if (cont.isActive) cont.resumeWith(outcome)
                }
            })
        }

    private companion object {
        val UpdateDownloadError = DownloadResult.Failure("下载失败，请检查网络后重试")

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
