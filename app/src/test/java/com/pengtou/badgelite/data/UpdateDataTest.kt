package com.pengtou.badgelite.data

import com.pengtou.badgelite.data.update.AppUpdateClient
import com.pengtou.badgelite.data.update.DownloadResult
import com.pengtou.badgelite.data.update.UpdateCheckResult
import com.pengtou.badgelite.protocol.UpdateProtocol
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class UpdateDataTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun clientReturning(
        code: Int,
        bodyBytes: ByteArray,
        contentType: String = "application/json",
        capturedRequest: AtomicReference<okhttp3.Request?>? = null,
        onRequest: (() -> Unit)? = null
    ): AppUpdateClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedRequest?.set(req)
                onRequest?.invoke()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(bodyBytes.toResponseBody(contentType.toMediaType()))
                    .build()
            }
            .build()
        return AppUpdateClient(okHttp)
    }

    private fun releaseJson(): String = """
        {
          "tag_name": "v0.2.0",
          "body": "新版本说明",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "BadgeForAndroid-v0.2.0.apk",
              "browser_download_url": "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.2.0/BadgeForAndroid-v0.2.0.apk"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun fetchLatestReturnsParsedReleaseAndSendsHeaders() = runTest {
        val reqRef = AtomicReference<okhttp3.Request?>()
        val client = clientReturning(200, releaseJson().toByteArray(), capturedRequest = reqRef)
        val result = client.fetchLatest("0.1.0")
        assertTrue(result is UpdateCheckResult.Success)
        val release = (result as UpdateCheckResult.Success).release
        assertEquals("0.2.0", release.version)
        assertEquals(
            "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.2.0/BadgeForAndroid-v0.2.0.apk",
            release.apkUrl
        )
        val req = reqRef.get()!!
        assertEquals(UpdateProtocol.LATEST_RELEASE_API, req.url.toString())
        assertEquals("application/vnd.github+json", req.header("Accept"))
        assertEquals("BadgeForAndroid/0.1.0", req.header("User-Agent"))
    }

    @Test
    fun fetchLatestMapsErrorStatusesToFriendlyMessages() = runTest {
        val notFound = clientReturning(404, "{}".toByteArray()).fetchLatest("0.1.0")
        assertTrue(notFound is UpdateCheckResult.Failure)
        assertEquals("暂未获取到版本信息", (notFound as UpdateCheckResult.Failure).message)

        val limited = clientReturning(403, "{}".toByteArray()).fetchLatest("0.1.0")
        assertTrue(limited is UpdateCheckResult.Failure)
        assertEquals("检查更新过于频繁，请稍后重试", (limited as UpdateCheckResult.Failure).message)

        val serverError = clientReturning(500, "{}".toByteArray()).fetchLatest("0.1.0")
        assertTrue(serverError is UpdateCheckResult.Failure)
        assertTrue((serverError as UpdateCheckResult.Failure).message.contains("500"))
    }

    @Test
    fun fetchLatestRejectsMalformedBody() = runTest {
        val result = clientReturning(200, "not-json".toByteArray()).fetchLatest("0.1.0")
        assertTrue(result is UpdateCheckResult.Failure)
        assertEquals("检查更新失败，请稍后重试", (result as UpdateCheckResult.Failure).message)
    }

    @Test
    fun downloadWritesApkAndReportsProgress() = runTest {
        val apkBytes = "PK\u0003\u0004".toByteArray() + ByteArray(64 * 1024) { (it % 251).toByte() }
        val client = clientReturning(
            200,
            apkBytes,
            contentType = "application/vnd.android.package-archive"
        )
        val dest = tmp.newFolder("updates").resolve("badge-update.apk")
        val progress = mutableListOf<Int>()
        val result = client.download(
            "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.2.0/BadgeForAndroid-v0.2.0.apk",
            dest
        ) { progress.add(it) }
        assertTrue(result is DownloadResult.Success)
        assertEquals(dest, (result as DownloadResult.Success).file)
        assertTrue(dest.exists())
        assertEquals(apkBytes.size.toLong(), dest.length())
        assertFalse(dest.resolveSibling("badge-update.apk.tmp").exists())
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })
    }

    @Test
    fun downloadRejectsNonHttpsUrl() = runTest {
        val called = AtomicInteger(0)
        val client = clientReturning(200, ByteArray(4), onRequest = { called.incrementAndGet() })
        val dest = tmp.newFolder("updates").resolve("a.apk")
        val result = client.download("http://example.com/a.apk", dest) {}
        assertTrue(result is DownloadResult.Failure)
        assertEquals(0, called.get())
        assertFalse(dest.exists())
    }

    @Test
    fun downloadRejectsNonZipPayloadAndCleansTemp() = runTest {
        val client = clientReturning(200, "<html>error</html>".toByteArray(), contentType = "text/html")
        val dest = tmp.newFolder("updates").resolve("badge-update.apk")
        val result = client.download("https://example.com/bad.apk", dest) {}
        assertTrue(result is DownloadResult.Failure)
        assertEquals("安装包校验失败，请稍后重试", (result as DownloadResult.Failure).message)
        assertFalse(dest.exists())
        assertFalse(dest.resolveSibling("badge-update.apk.tmp").exists())
    }

    @Test
    fun downloadHandlesHttpError() = runTest {
        val client = clientReturning(404, ByteArray(0))
        val dest = tmp.newFolder("updates").resolve("badge-update.apk")
        val result = client.download("https://example.com/missing.apk", dest) {}
        assertTrue(result is DownloadResult.Failure)
        assertEquals("下载失败，请检查网络后重试", (result as DownloadResult.Failure).message)
        assertFalse(dest.exists())
    }
}
