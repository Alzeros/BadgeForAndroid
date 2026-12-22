package com.pengtou.badgelite.data

import com.pengtou.badgelite.data.ai.AiImageClient
import com.pengtou.badgelite.data.ai.AiVaultStore
import com.pengtou.badgelite.data.ai.GenerateResult
import com.pengtou.badgelite.data.ai.ModelsResult
import com.pengtou.badgelite.data.ai.ResponseTooLargeException
import com.pengtou.badgelite.data.ai.VaultKeyProvider
import com.pengtou.badgelite.protocol.AiGenerateOptions
import com.pengtou.badgelite.protocol.AiImageQuality
import com.pengtou.badgelite.protocol.AiImageShape
import com.pengtou.badgelite.protocol.AiImageSize
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.protocol.AiServiceConfig
import com.pengtou.badgelite.protocol.AiWatermarkMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AiDataTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryAesKeyProvider(
        var failOnGet: Boolean = false,
        var failOnCreate: Boolean = false,
        var failOnDelete: Boolean = false
    ) : VaultKeyProvider {
        var secretKey: SecretKey? = null
        var deleteCount: Int = 0

        override fun getKey(): SecretKey? {
            if (failOnGet) throw KeyStoreException("simulated keystore locked")
            return secretKey
        }

        override fun getOrCreateKey(): SecretKey {
            if (failOnCreate) throw KeyStoreException("simulated keystore locked")
            secretKey?.let { return it }
            val generated = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            secretKey = generated
            return generated
        }

        override fun deleteKey() {
            deleteCount++
            if (failOnDelete) throw KeyStoreException("simulated delete error")
            secretKey = null
        }
    }

    @Test
    fun vaultStoreRoundTripOverwriteAndForgetWithJceAes256Key() = runTest {
        val dir = tmp.newFolder("vault_roundtrip")
        val keyProvider = InMemoryAesKeyProvider()
        val vault = AiVaultStore(dir, keyProvider)

        // Initially absent -> returns null without creating a key
        assertNull(vault.readService())
        assertNull(keyProvider.secretKey)

        val first = AiServiceConfig(
            url = AiProtocol.DEFAULT_URL,
            model = AiProtocol.DEFAULT_MODEL,
            key = "sk-first-secret-key-123456"
        )
        vault.storeService(first)
        assertNotNull(keyProvider.secretKey)

        val vaultFile = File(dir, AiVaultStore.VAULT_FILENAME)
        assertTrue(vaultFile.isFile)
        val firstRaw = vaultFile.readBytes()
        assertTrue(firstRaw.size > AiVaultStore.IV_LEN + AiVaultStore.TAG_BITS / 8)
        // Plaintext secret and URL must never appear on disk
        val firstRawText = String(firstRaw, Charsets.ISO_8859_1)
        assertFalse(firstRawText.contains(first.key))
        assertFalse(firstRawText.contains(first.url))
        assertFalse(firstRawText.contains(first.model))
        // No leftover .tmp files
        assertEquals(listOf(AiVaultStore.VAULT_FILENAME), dir.list()?.toList())

        assertEquals(first, vault.readService())

        // Overwrite with a new config -> fresh random IV and updated plaintext
        val second = AiServiceConfig(
            url = "https://api.example.com/v1/images/generations",
            model = "gpt-image-1",
            key = "sk-second-secret-key-987654"
        )
        vault.storeService(second)
        val secondRaw = vaultFile.readBytes()
        assertFalse(
            firstRaw.copyOfRange(0, AiVaultStore.IV_LEN)
                .contentEquals(secondRaw.copyOfRange(0, AiVaultStore.IV_LEN))
        )
        assertEquals(second, vault.readService())
        assertEquals(listOf(AiVaultStore.VAULT_FILENAME), dir.list()?.toList())

        // Forget deletes file and key cleanly; idempotent when repeated
        vault.forgetService()
        assertFalse(vaultFile.exists())
        assertNull(keyProvider.secretKey)
        assertEquals(1, keyProvider.deleteCount)
        assertNull(vault.readService())

        vault.forgetService()
        assertNull(vault.readService())
    }

    @Test
    fun vaultStoreRejectsTamperingTruncationMissingKeyAndMapsKeystoreErrors() = runTest {
        val dir = tmp.newFolder("vault_tamper")
        val keyProvider = InMemoryAesKeyProvider()
        val vault = AiVaultStore(dir, keyProvider)

        val config = AiServiceConfig(
            url = AiProtocol.DEFAULT_URL,
            model = AiProtocol.DEFAULT_MODEL,
            key = "sk-tamper-test-key-123456"
        )
        vault.storeService(config)
        val vaultFile = File(dir, AiVaultStore.VAULT_FILENAME)
        val validBytes = vaultFile.readBytes()

        // 1. Flip a bit in ciphertext/tag -> AEAD failure mapped to "安全存储不可用"
        val flippedCipher = validBytes.clone()
        flippedCipher[flippedCipher.lastIndex] = (flippedCipher[flippedCipher.lastIndex].toInt() xor 0x01).toByte()
        vaultFile.writeBytes(flippedCipher)
        assertVaultReadUnavailable(vault)

        // 2. Flip a bit in IV -> AEAD failure mapped to "安全存储不可用"
        val flippedIv = validBytes.clone()
        flippedIv[0] = (flippedIv[0].toInt() xor 0x80).toByte()
        vaultFile.writeBytes(flippedIv)
        assertVaultReadUnavailable(vault)

        // 3. Truncated file (< IV + tag + 1) -> mapped to "安全存储不可用"
        vaultFile.writeBytes(validBytes.copyOfRange(0, AiVaultStore.IV_LEN + 8))
        assertVaultReadUnavailable(vault)

        // 4. Restore valid file, but remove key -> mapped to "安全存储不可用"
        vaultFile.writeBytes(validBytes)
        val originalKey = keyProvider.secretKey
        keyProvider.secretKey = null
        assertVaultReadUnavailable(vault)

        // 5. Restore key -> valid file reads again
        keyProvider.secretKey = originalKey
        assertEquals(config, vault.readService())

        // 5b. File present but Keystore getKey() throws -> mapped to "安全存储不可用"
        keyProvider.failOnGet = true
        try {
            assertVaultReadUnavailable(vault)
        } finally {
            keyProvider.failOnGet = false
        }

        // 6. Store failure (simulated locked keystore) maps to unlock message and preserves existing file
        keyProvider.failOnCreate = true
        try {
            vault.storeService(config.copy(model = "should-not-write"))
            fail("Expected IllegalStateException on locked keystore")
        } catch (e: IllegalStateException) {
            assertEquals("安全存储写入失败，请解锁后重试", e.message)
        }
        keyProvider.failOnCreate = false
        assertEquals(config, vault.readService())
        assertEquals(listOf(AiVaultStore.VAULT_FILENAME), dir.list()?.toList())

        // 7. Forget ignores keystore errors cleanly while still deleting the vault file
        keyProvider.failOnDelete = true
        vault.forgetService()
        assertFalse(vaultFile.exists())
        assertNull(vault.readService())
    }

    @Test
    fun vaultStoreRejectsOversizedConfigWithoutCorruptingExistingVault() = runTest {
        val dir = tmp.newFolder("vault_oversized")
        val keyProvider = InMemoryAesKeyProvider()
        val vault = AiVaultStore(dir, keyProvider)

        val existing = AiServiceConfig(
            url = AiProtocol.DEFAULT_URL,
            model = AiProtocol.DEFAULT_MODEL,
            key = "sk-existing-secret-123456"
        )
        vault.storeService(existing)

        val oversized = AiServiceConfig(
            url = AiProtocol.DEFAULT_URL,
            model = AiProtocol.DEFAULT_MODEL,
            key = "k".repeat(70_000)
        )
        try {
            vault.storeService(oversized)
            fail("Expected IllegalStateException for oversized vault config")
        } catch (e: IllegalStateException) {
            assertEquals("安全存储写入失败，请解锁后重试", e.message)
        }

        assertEquals(existing, vault.readService())
        assertEquals(listOf(AiVaultStore.VAULT_FILENAME), dir.list()?.toList())
    }

    @Test
    fun vaultStorePropagatesCancellationException() = runBlocking {
        val dir = tmp.newFolder("vault_cancel")
        val keyProvider = InMemoryAesKeyProvider()
        val vault = AiVaultStore(dir, keyProvider)
        val config = AiServiceConfig(AiProtocol.DEFAULT_URL, AiProtocol.DEFAULT_MODEL, "sk-cancel-12345678")
        vault.storeService(config)

        // Direct cancellation inside keyProvider is rethrown, never wrapped as IllegalStateException
        val cancellingProvider = object : VaultKeyProvider {
            override fun getKey(): SecretKey? = throw CancellationException("read cancelled")
            override fun getOrCreateKey(): SecretKey = throw CancellationException("store cancelled")
            override fun deleteKey() = throw CancellationException("forget cancelled")
        }
        val cancellingVault = AiVaultStore(dir, cancellingProvider)
        try {
            cancellingVault.readService()
            fail("Expected CancellationException from readService")
        } catch (_: CancellationException) {
            // expected
        }
        try {
            cancellingVault.storeService(config)
            fail("Expected CancellationException from storeService")
        } catch (_: CancellationException) {
            // expected
        }
        try {
            cancellingVault.forgetService()
            fail("Expected CancellationException from forgetService")
        } catch (_: CancellationException) {
            // expected
        }
    }

    private suspend fun assertVaultReadUnavailable(vault: AiVaultStore) {
        try {
            vault.readService()
            fail("Expected IllegalStateException for corrupted/unavailable vault")
        } catch (e: IllegalStateException) {
            assertEquals("安全存储不可用", e.message)
        }
    }

    @Test
    fun aiImageClientDefaultOkHttpSettingsMatchSecurityRequirements() {
        val client = AiImageClient.buildDefaultClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertFalse(client.retryOnConnectionFailure)
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(240_000, client.readTimeoutMillis)
        assertEquals(30_000, client.writeTimeoutMillis)
        assertEquals(24 * 1024 * 1024, AiImageClient.MAX_RESPONSE_BYTES)
    }

    @Test
    fun aiImageClientEncodesRequestDtoWithDefaults() {
        val encoded = AiImageClient.encodeRequestBody("gpt-image-2.5-sunburst", "宇航员橘猫")
        val obj = Json.parseToJsonElement(encoded) as JsonObject
        assertEquals("gpt-image-2.5-sunburst", obj["model"]?.jsonPrimitive?.content)
        assertEquals("宇航员橘猫", obj["prompt"]?.jsonPrimitive?.content)
        assertEquals("1024x1024", obj["size"]?.jsonPrimitive?.content)
        assertEquals(1, obj["n"]?.jsonPrimitive?.int)
    }

    @Test
    fun aiImageClientParsesB64JsonAndHandlesMissingOrInvalidJson() {
        val valid = """{"created":1700000000,"data":[{"b64_json":"iVBORw0KGgo=","revised_prompt":"cat"}]}"""
        assertEquals("iVBORw0KGgo=", AiImageClient.parseB64Json(valid))

        assertNull(AiImageClient.parseB64Json("""{"data":[]}"""))
        assertNull(AiImageClient.parseB64Json("""{"data":[{"url":"https://example.com/a.png"}]}"""))
        assertNull(AiImageClient.parseB64Json("""{"data":[{"b64_json":""}]}"""))
        assertNull(AiImageClient.parseB64Json("""{"data":[{"b64_json":null}]}"""))
        assertNull(AiImageClient.parseB64Json("""{"error":{"code":"moderation_blocked"}}"""))

        try {
            AiImageClient.parseB64Json("<html>bad gateway</html>")
            fail("Expected SerializationException for non-JSON body")
        } catch (_: SerializationException) {
            // expected
        }
    }

    @Test
    fun aiImageClientReadLimitedEnforcesExactByteCap() = runTest {
        val exact = ByteArray(1024) { (it % 251).toByte() }
        assertArrayEquals(exact, AiImageClient.readLimited(ByteArrayInputStream(exact), 1024))
        assertArrayEquals(ByteArray(0), AiImageClient.readLimited(ByteArrayInputStream(ByteArray(0)), 1024))

        val overByOne = ByteArray(1025) { 0x5A }
        try {
            AiImageClient.readLimited(ByteArrayInputStream(overByOne), 1024)
            fail("Expected ResponseTooLargeException when stream exceeds limit")
        } catch (_: ResponseTooLargeException) {
            // expected
        }

        // Verify the production 24 MiB cap rejects 24 MiB + 1 byte without allocating the full stream
        val twentyFourMiBPlusOne = AiImageClient.MAX_RESPONSE_BYTES + 1
        var remaining = twentyFourMiBPlusOne
        val syntheticStream = object : java.io.InputStream() {
            override fun read(): Int = if (remaining > 0) {
                remaining--
                'A'.code
            } else {
                -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val chunk = minOf(len, remaining)
                b.fill('A'.code.toByte(), off, off + chunk)
                remaining -= chunk
                return chunk
            }
        }
        try {
            AiImageClient.readLimited(syntheticStream, AiImageClient.MAX_RESPONSE_BYTES)
            fail("Expected ResponseTooLargeException for > 24 MiB response")
        } catch (_: ResponseTooLargeException) {
            // expected
        }
    }

    @Test
    fun aiImageClientRejectsNonHttpsOrUnnormalizedUrlBeforeSendingRequest() = runTest {
        val requestCount = AtomicInteger(0)
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount.incrementAndGet()
                chain.proceed(chain.request())
            }
            .build()
        val client = AiImageClient(okHttp) { null }

        val badConfigs = listOf(
            AiServiceConfig("http://insecure.example.com/v1/images/generations", "m", "sk-secret-12345678"),
            AiServiceConfig("", "m", "sk-secret-12345678"),
            AiServiceConfig("https://api.example.com/v1", "m", "sk-secret-12345678"),
            AiServiceConfig("https://api.example.com/v1/images/generations/", "m", "sk-secret-12345678"),
            AiServiceConfig("https://api.example.com/v1/images/generations?token=1", "m", "sk-secret-12345678")
        )

        for (bad in badConfigs) {
            val result = client.generate(bad, "cat")
            assertTrue("Expected Failure for ${bad.url}", result is GenerateResult.Failure)
            assertEquals("请重新配置 AI 服务", (result as GenerateResult.Failure).message)
        }
        assertEquals(0, requestCount.get())
    }

    @Test
    fun aiImageClientRejectsInvalidKeyBeforeSendingRequest() = runTest {
        val requestCount = AtomicInteger(0)
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount.incrementAndGet()
                chain.proceed(chain.request())
            }
            .build()
        val client = AiImageClient(okHttp) { null }

        val badKeys = listOf(
            "short",
            "sk-with space-12345678",
            "sk-with-newline-12345678\n",
            "k".repeat(1025)
        )
        for (badKey in badKeys) {
            val result = client.generate(
                AiServiceConfig(AiProtocol.DEFAULT_URL, AiProtocol.DEFAULT_MODEL, badKey),
                "cat"
            )
            assertTrue("Expected Failure for invalid key", result is GenerateResult.Failure)
            assertEquals("请重新配置 AI 服务", (result as GenerateResult.Failure).message)
        }
        assertEquals(0, requestCount.get())
    }

    private fun validTestConfig() = AiServiceConfig(
        url = AiProtocol.DEFAULT_URL,
        model = AiProtocol.DEFAULT_MODEL,
        key = "sk-live-secret-12345678"
    )

    @Test
    fun aiImageClientHandlesHttpErrorsAndMissingB64Json() = runBlocking {
        val validConfig = validTestConfig()

        // 1. Non-200 response masks secret and skips onReading
        val capturedRequest = AtomicReference<Request?>()
        val capturedBody = AtomicReference<String?>()
        val errorClient = makeClient(
            interceptor = Interceptor { chain ->
                val req = chain.request()
                capturedRequest.set(req)
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody.set(buf.readUtf8())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body(
                        """{"error":{"message":"Invalid key ${validConfig.key}"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
        )
        var onReadingCalled = false
        val errResult = errorClient.generate(validConfig, "宇航员橘猫") { onReadingCalled = true }
        assertFalse(onReadingCalled)
        assertTrue(errResult is GenerateResult.Failure)
        val errMsg = (errResult as GenerateResult.Failure).message
        assertTrue(errMsg.contains("401"))
        assertFalse(errMsg.contains(validConfig.key))
        assertEquals("Bearer ${validConfig.key}", capturedRequest.get()?.header("Authorization"))
        assertTrue(capturedBody.get()!!.contains(""""size":"1024x1024""""))
        assertTrue(capturedBody.get()!!.contains(""""n":1"""))

        // 2. HTTP 200 with missing b64_json invokes onReading and delegates to describeFailure
        val missingB64Client = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"error":{"code":"moderation_blocked","request_id":"req_abc123456789"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        onReadingCalled = false
        val missingRes = missingB64Client.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertTrue(missingRes is GenerateResult.Failure)
        assertTrue((missingRes as GenerateResult.Failure).message.contains("安全审核"))
    }

    @Test
    fun aiImageClientDecodesValidBase64IncludingAsciiWhitespaceAndMapsMalformedPayloadsToParseError() = runBlocking {
        val validConfig = validTestConfig()

        // 3. HTTP 200 with valid b64_json passes decoded bytes to bitmapDecoder; null bitmap maps to parse error
        val expectedPngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val b64 = Base64.getEncoder().encodeToString(expectedPngHeader)
        val decodedBytesRef = AtomicReference<ByteArray?>()
        val decodeNullClient = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"$b64"}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            },
            bitmapDecoder = { bytes ->
                decodedBytesRef.set(bytes)
                null
            }
        )
        var onReadingCalled = false
        val decodeRes = decodeNullClient.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertArrayEquals(expectedPngHeader, decodedBytesRef.get())
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), decodeRes)

        // 3a. b64_json containing ASCII whitespace (JSON-escaped \n, \r, \t, and space) decodes cleanly
        val wrappedImage = ByteArray(64) { ((it * 7 + 3) and 0xFF).toByte() }
        val wrappedB64 = Base64.getEncoder().encodeToString(wrappedImage)
        val wrappedB64WithWhitespace = buildString {
            append(wrappedB64.substring(0, 8)).append("\\n")
            append(wrappedB64.substring(8, 20)).append("\\r\\n")
            append(wrappedB64.substring(20, 32)).append("\\t")
            append(wrappedB64.substring(32, 40)).append(' ')
            append(wrappedB64.substring(40))
        }
        val wrappedDecodedRef = AtomicReference<ByteArray?>()
        val whitespaceB64Client = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"$wrappedB64WithWhitespace"}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            },
            bitmapDecoder = { bytes ->
                wrappedDecodedRef.set(bytes)
                null
            }
        )
        onReadingCalled = false
        val whitespaceRes = whitespaceB64Client.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertArrayEquals(wrappedImage, wrappedDecodedRef.get())
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), whitespaceRes)

        // 3b. HTTP 200 with malformed JSON or invalid base64 maps to parse error
        val badJsonClient = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("<html>proxy error</html>".toResponseBody("text/html".toMediaType()))
                    .build()
            }
        )
        onReadingCalled = false
        val badJsonRes = badJsonClient.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), badJsonRes)

        val badB64Client = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"!!!not-valid-base64!!!"}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        onReadingCalled = false
        val badB64Res = badB64Client.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), badB64Res)

        val junkEmbeddedB64Client = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[{"b64_json":"iVBOR*w0KGgo="}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        onReadingCalled = false
        val junkB64Res = junkEmbeddedB64Client.generate(validConfig, "test") { onReadingCalled = true }
        assertTrue(onReadingCalled)
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), junkB64Res)
    }

    @Test
    fun aiImageClientRejectsOversizedResponsesBeforeOnReading() = runBlocking {
        val validConfig = validTestConfig()

        // 4. Response exceeding 24 MiB (both Content-Length fast-fail and chunked stream) is rejected before onReading
        val sourceReadCalled = AtomicBoolean(false)
        val sourceClosed = AtomicBoolean(false)
        val oversizedHeaderClient = makeClient(
            interceptor = Interceptor { chain ->
                val oversizedBody = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = AiImageClient.MAX_RESPONSE_BYTES + 1L
                    override fun source(): BufferedSource = object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            sourceReadCalled.set(true)
                            return -1L
                        }

                        override fun timeout(): Timeout = Timeout.NONE
                        override fun close() {
                            sourceClosed.set(true)
                        }
                    }.buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedBody)
                    .build()
            }
        )
        var onReadingCalled = false
        val oversizedHeaderRes = oversizedHeaderClient.generate(validConfig, "test") { onReadingCalled = true }
        assertFalse(onReadingCalled)
        assertFalse("Expected Content-Length > 24 MiB to fail fast without reading body", sourceReadCalled.get())
        assertTrue("Expected oversized response body to be closed", sourceClosed.get())
        assertEquals(GenerateResult.Failure("网络异常或请求超时，请先核对用量再重试"), oversizedHeaderRes)

        val oversizedClient = makeClient(
            interceptor = Interceptor { chain ->
                val oversizedBody = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource {
                        var left = AiImageClient.MAX_RESPONSE_BYTES + 1L
                        return object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (left <= 0L) return -1L
                                val n = minOf(byteCount, left, 16_384L).toInt()
                                sink.write(ByteArray(n) { 'x'.code.toByte() })
                                left -= n
                                return n.toLong()
                            }

                            override fun timeout(): Timeout = Timeout.NONE
                            override fun close() {}
                        }.buffer()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedBody)
                    .build()
            }
        )
        onReadingCalled = false
        val oversizedRes = oversizedClient.generate(validConfig, "test") { onReadingCalled = true }
        assertFalse(onReadingCalled)
        assertEquals(GenerateResult.Failure("网络异常或请求超时，请先核对用量再重试"), oversizedRes)
    }

    @Test
    fun aiImageClientAbortsInFlightCallOnCoroutineCancellation() = runBlocking {
        val validConfig = validTestConfig()

        // 5. Coroutine cancellation aborts in-flight OkHttp call (waiting for headers) and rethrows CancellationException
        val entered = CompletableDeferred<Unit>()
        val callCanceled = AtomicBoolean(false)
        val interceptorDone = CountDownLatch(1)
        val slowClient = makeClient(
            interceptor = Interceptor { chain ->
                entered.complete(Unit)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!chain.call().isCanceled() && System.nanoTime() < deadline) {
                    Thread.sleep(10)
                }
                callCanceled.set(chain.call().isCanceled())
                interceptorDone.countDown()
                throw IOException("Canceled")
            }
        )
        val caughtCancellation = AtomicBoolean(false)
        val job = launch(Dispatchers.Default) {
            try {
                slowClient.generate(validConfig, "slow prompt")
            } catch (e: CancellationException) {
                caughtCancellation.set(true)
                throw e
            }
        }
        withTimeout(5_000L) { entered.await() }
        job.cancel()
        job.join()
        assertTrue("Interceptor did not finish in time", interceptorDone.await(5, TimeUnit.SECONDS))
        assertTrue("Expected coroutine to observe CancellationException", caughtCancellation.get())
        assertTrue("Expected OkHttp call to be cancelled on coroutine cancel", callCanceled.get())

        // 6. Coroutine cancellation during body streaming also aborts OkHttp call immediately
        val bodyReadStarted = CompletableDeferred<Unit>()
        val bodyCallCanceled = AtomicBoolean(false)
        val bodyReadDone = CountDownLatch(1)
        val streamingClient = makeClient(
            interceptor = Interceptor { chain ->
                val call = chain.call()
                val slowBody = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource {
                        return object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                bodyReadStarted.complete(Unit)
                                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                                while (!call.isCanceled() && System.nanoTime() < deadline) {
                                    Thread.sleep(10)
                                }
                                bodyCallCanceled.set(call.isCanceled())
                                bodyReadDone.countDown()
                                throw IOException("Stream canceled")
                            }

                            override fun timeout(): Timeout = Timeout.NONE
                            override fun close() {}
                        }.buffer()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(slowBody)
                    .build()
            }
        )
        val caughtBodyCancellation = AtomicBoolean(false)
        val streamJob = launch(Dispatchers.Default) {
            try {
                streamingClient.generate(validConfig, "streaming prompt")
            } catch (e: CancellationException) {
                caughtBodyCancellation.set(true)
                throw e
            }
        }
        withTimeout(5_000L) { bodyReadStarted.await() }
        streamJob.cancel()
        streamJob.join()
        assertTrue("Body reader did not finish in time", bodyReadDone.await(5, TimeUnit.SECONDS))
        assertTrue("Expected CancellationException during body read", caughtBodyCancellation.get())
        assertTrue("Expected OkHttp call to be cancelled during body read", bodyCallCanceled.get())
    }

    @Test
    fun aiImageClientEncodesGenerateOptionsAndOmitsDefaults() {
        val defaultBody = AiImageClient.encodeRequestBody("m1", "prompt")
        val defaultObj = Json.parseToJsonElement(defaultBody) as JsonObject
        assertEquals("1024x1024", defaultObj["size"]?.jsonPrimitive?.content)
        assertFalse(defaultObj.containsKey("quality"))
        assertFalse(defaultObj.containsKey("watermark"))

        val customBody = AiImageClient.encodeRequestBody(
            model = "SenseNova-u1.6",
            prompt = "猫",
            options = AiGenerateOptions(
                size = AiImageSize.S2048,
                shape = AiImageShape.SQUARE,
                watermark = AiWatermarkMode.OFF,
                quality = AiImageQuality.HD
            )
        )
        val customObj = Json.parseToJsonElement(customBody) as JsonObject
        assertEquals("2048x2048", customObj["size"]?.jsonPrimitive?.content)
        assertEquals("hd", customObj["quality"]?.jsonPrimitive?.content)
        assertEquals("false", customObj["watermark"]?.jsonPrimitive?.content)
    }

    @Test
    fun aiImageClientParsesModelIdsAndImageUrlsSafely() {
        val standard = """{"object":"list","data":[{"id":"gpt-4o"},{"id":"flux-schnell"},{"id":"SenseNova-u1.6"}]}"""
        assertEquals(listOf("gpt-4o", "flux-schnell", "SenseNova-u1.6"), AiImageClient.parseModelIds(standard))

        val altModels = """{"models":[{"name":"kolors-v1"},{"name":"dall-e-3"}]}"""
        assertEquals(listOf("kolors-v1", "dall-e-3"), AiImageClient.parseModelIds(altModels))

        val stringArray = """["sdxl-turbo","gpt-image-1"]"""
        assertEquals(listOf("sdxl-turbo", "gpt-image-1"), AiImageClient.parseModelIds(stringArray))
        assertNull(AiImageClient.parseModelIds("<html>err</html>"))

        assertEquals(
            "https://cdn.example.com/img.png",
            AiImageClient.parseImageUrl("""{"data":[{"url":"https://cdn.example.com/img.png"}]}""")
        )
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"http://insecure.example.com/img.png"}]}"""))
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://cdn.example.com/bad url.png"}]}"""))
        // 客户端 SSRF 防护：拒绝内网 / 回环 / 链路本地目标与内嵌凭据
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://192.168.1.1/admin"}]}"""))
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://127.0.0.1:8443/internal"}]}"""))
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://169.254.169.254/latest"}]}"""))
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://router.local/img.png"}]}"""))
        assertNull(AiImageClient.parseImageUrl("""{"data":[{"url":"https://user:pw@cdn.example.com/img.png"}]}"""))
    }

    @Test
    fun aiImageClientRetriesWithoutExtendedFieldsWhenStrictEndpointRejectsThem() = runBlocking {
        val validConfig = validTestConfig()
        val bodies = mutableListOf<String>()
        val client = makeClient(
            interceptor = Interceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                val body = buffer.readUtf8()
                bodies.add(body)
                if (body.contains("\"watermark\"") || body.contains("\"quality\"")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Bad Request")
                        .body(
                            """{"error":{"message":"Unknown parameter: 'watermark'"}}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """{"data":[{"b64_json":"${Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))}"}]}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            },
            bitmapDecoder = { null }
        )

        val options = AiGenerateOptions(
            size = AiImageSize.S2048,
            shape = AiImageShape.SQUARE,
            watermark = AiWatermarkMode.OFF,
            quality = AiImageQuality.HD
        )
        val result = client.generate(validConfig, "猫", options)

        // 第一次带扩展字段被拒，第二次自动降级重试
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("\"watermark\":false"))
        assertTrue(bodies[0].contains("\"quality\":\"hd\""))
        assertFalse(bodies[1].contains("watermark"))
        assertFalse(bodies[1].contains("quality"))
        // 降级后服务端正常返回，图片由 bitmapDecoder 解码（此处返回 null 触发解析失败分支）
        assertEquals(GenerateResult.Failure("图片解析失败，请检查服务返回内容"), result)
    }

    @Test
    fun aiImageClientDoesNotRetryWhenModerationBlockedOrNoExtendedFields() = runBlocking {
        val validConfig = validTestConfig()
        val callCount = AtomicInteger(0)
        val moderationClient = makeClient(
            interceptor = Interceptor { chain ->
                callCount.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body(
                        """{"error":{"code":"moderation_blocked","request_id":"req_abc123456789"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
        )
        val res = moderationClient.generate(
            validConfig,
            "猫",
            AiGenerateOptions(watermark = AiWatermarkMode.OFF)
        )
        assertEquals(1, callCount.get())
        assertTrue(res is GenerateResult.Failure)
        assertTrue((res as GenerateResult.Failure).message.contains("安全审核"))

        val plainCount = AtomicInteger(0)
        val plainClient = makeClient(
            interceptor = Interceptor { chain ->
                plainCount.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"message":"bad model"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        plainClient.generate(validConfig, "猫")
        assertEquals(1, plainCount.get())
    }

    @Test
    fun aiImageClientFetchModelsNormalizesEndpointSortsImageFirstAndMasksErrors() = runBlocking {
        val capturedUrl = AtomicReference<String?>()
        val capturedAuth = AtomicReference<String?>()
        val okClient = makeClient(
            interceptor = Interceptor { chain ->
                capturedUrl.set(chain.request().url.toString())
                capturedAuth.set(chain.request().header("Authorization"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"data":[{"id":"gpt-4o"},{"id":"SenseNova-u1.6"},{"id":"flux-pro"}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
        )
        val res = okClient.fetchModels("https://api.vtry.de/v1/images/generations", "sk-test-models-12345")
        assertEquals("https://api.vtry.de/v1/models", capturedUrl.get())
        assertEquals("Bearer sk-test-models-12345", capturedAuth.get())
        assertTrue(res is ModelsResult.Success)
        assertEquals(listOf("flux-pro", "SenseNova-u1.6", "gpt-4o"), (res as ModelsResult.Success).models)

        val secretKey = "sk-secret-models-99999"
        val errClient = makeClient(
            interceptor = Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"error":{"message":"Bad key $secretKey"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        val errRes = errClient.fetchModels("https://api.vtry.de/v1", secretKey)
        assertTrue(errRes is ModelsResult.Failure)
        val errMsg = (errRes as ModelsResult.Failure).message
        assertTrue(errMsg.contains("获取模型失败（401）"))
        assertFalse(errMsg.contains(secretKey))
    }

    private fun makeClient(
        interceptor: Interceptor,
        bitmapDecoder: (ByteArray) -> android.graphics.Bitmap? = { null }
    ): AiImageClient {
        val okHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(interceptor)
            .build()
        return AiImageClient(okHttp, bitmapDecoder)
    }
}
