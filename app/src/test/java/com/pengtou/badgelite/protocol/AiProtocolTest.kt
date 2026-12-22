package com.pengtou.badgelite.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProtocolTest {
    @Test
    fun endpointValidatesHttpsAndNormalizesV1Suffix() {
        assertEquals("https://www.xsf1.cc/v1/images/generations", AiProtocol.endpoint("https://www.xsf1.cc/v1/"))
        assertEquals("https://api.example.com/v1/images/generations", AiProtocol.endpoint("  https://api.example.com/v1/images  "))
        assertEquals("https://api.example.com:8443/custom", AiProtocol.endpoint("https://api.example.com:8443/custom"))
        assertEquals("", AiProtocol.endpoint("http://insecure.example.com/v1"))
        assertEquals("", AiProtocol.endpoint("https://api.example.com/v1?foo=bar"))
    }

    @Test
    fun endpointAndModelsEndpointStayConsistentForEveryAcceptedForm() {
        // 「获取模型」能识别的写法，生图接口必须归一化到同一条路径，
        // 否则会出现拉取模型成功但生图永远 404 的情况。
        val inputs = listOf(
            "https://api.vtry.de",
            "https://api.vtry.de/v1",
            "https://api.vtry.de/v1/images",
            "https://api.vtry.de/v1/images/generations",
            "https://api.vtry.de/v1/models",
            "https://api.example.com/openai/v1/images/generations"
        )
        for (input in inputs) {
            val generate = AiProtocol.endpoint(input)
            val models = AiProtocol.modelsEndpoint(input)
            assertTrue("endpoint should accept $input", generate.isNotEmpty())
            assertTrue("modelsEndpoint should accept $input", models.isNotEmpty())
            assertTrue("generate endpoint must be normalized for $input", generate.endsWith("/images/generations"))
            assertTrue("models endpoint must be normalized for $input", models.endsWith("/models"))
            // 二者必须指向同一个 API 根路径
            assertEquals(
                generate.removeSuffix("/images/generations"),
                models.removeSuffix("/models")
            )
            // 归一化结果必须幂等，保存后再次校验不会变化
            assertEquals(generate, AiProtocol.endpoint(generate))
        }

        assertEquals("https://api.vtry.de/v1/images/generations", AiProtocol.endpoint("https://api.vtry.de/v1/models"))
        assertEquals("https://api.vtry.de/v1/images/generations", AiProtocol.endpoint("https://api.vtry.de"))
    }

    @Test
    fun endpointRejectsMalformedPortsHostsAndTraversalSegments() {
        assertEquals("", AiProtocol.endpoint("https://api.example.com:99999/v1"))
        assertEquals("", AiProtocol.endpoint("https://api.example.com:0/v1"))
        assertEquals("", AiProtocol.endpoint("https://api.example.com:080/v1"))
        assertEquals("", AiProtocol.endpoint("https://../v1"))
        assertEquals("", AiProtocol.endpoint("https://.example.com/v1"))
        assertEquals("", AiProtocol.endpoint("https://api.example.com/v1/.."))
        assertEquals("", AiProtocol.modelsEndpoint("https://api.example.com:70000/v1"))
    }

    @Test
    fun isPublicImageHostBlocksLoopbackPrivateAndReservedTargets() {
        assertTrue(AiProtocol.isPublicImageHost("cdn.example.com"))
        assertTrue(AiProtocol.isPublicImageHost("8.8.8.8"))
        assertTrue(AiProtocol.isPublicImageHost("203.0.113.10"))

        assertFalse(AiProtocol.isPublicImageHost("127.0.0.1"))
        assertFalse(AiProtocol.isPublicImageHost("10.1.2.3"))
        assertFalse(AiProtocol.isPublicImageHost("172.16.0.1"))
        assertTrue(AiProtocol.isPublicImageHost("172.32.0.1"))
        assertFalse(AiProtocol.isPublicImageHost("192.168.1.1"))
        assertFalse(AiProtocol.isPublicImageHost("169.254.169.254"))
        assertFalse(AiProtocol.isPublicImageHost("100.64.0.1"))
        assertFalse(AiProtocol.isPublicImageHost("0.0.0.0"))
        assertFalse(AiProtocol.isPublicImageHost("224.0.0.1"))
        assertFalse(AiProtocol.isPublicImageHost("999.1.1.1"))
        assertFalse(AiProtocol.isPublicImageHost("localhost"))
        assertFalse(AiProtocol.isPublicImageHost("printer.local"))
        assertFalse(AiProtocol.isPublicImageHost("intranet"))
        assertFalse(AiProtocol.isPublicImageHost("[::1]"))
        assertFalse(AiProtocol.isPublicImageHost(""))
    }

    @Test
    fun describeFailureMasksSecretsAndFormatsModerationBlocked() {
        val secret = "sk-secret-key-999999999"
        val body = """{"error":{"code":"moderation_blocked","message":"Blocked with Bearer $secret","request_id":"req_abc123456789"}}"""
        val msg = AiProtocol.describeFailure(400, body, secret)
        assertTrue(msg.contains("安全审核"))
        assertTrue(msg.contains("req_abc123456789"))
        assertFalse(msg.contains(secret))

        val authErr = AiProtocol.describeFailure(401, "<html>unauthorized</html>", secret)
        assertTrue(authErr.contains("401"))
        assertTrue(authErr.contains("请检查密钥和模型权限"))
    }

    @Test
    fun describeFailureHandlesEmptyStringsNonStringErrorAndArrayDetail() {
        val emptyMsgBody = """{"error":{"message":"","type":"invalid_request_error"}}"""
        val emptyMsgErr = AiProtocol.describeFailure(400, emptyMsgBody, "")
        assertTrue(emptyMsgErr.contains("invalid_request_error"))

        val emptyRootMsgBody = """{"message":"","detail":"quota exhausted"}"""
        val emptyRootMsgErr = AiProtocol.describeFailure(429, emptyRootMsgBody, "")
        assertTrue(emptyRootMsgErr.contains("quota exhausted"))

        val emptyErrorReqIdBody = """{"request_id":"req_top_12345678","error":{"code":"moderation_blocked","request_id":""}}"""
        val emptyErrorReqIdErr = AiProtocol.describeFailure(400, emptyErrorReqIdBody, "")
        assertTrue(emptyErrorReqIdErr.contains("安全审核"))
        assertTrue(emptyErrorReqIdErr.contains("req_top_12345678"))

        val nonStringErrorBody = """{"error":false,"message":"oops"}"""
        val nonStringErrorMsg = AiProtocol.describeFailure(500, nonStringErrorBody, "")
        assertTrue(nonStringErrorMsg.contains("oops"))
        assertFalse(nonStringErrorMsg.contains("false"))

        val arrayDetailBody = """{"detail":[{"loc":["body"],"msg":"field required"}]}"""
        val arrayDetailMsg = AiProtocol.describeFailure(400, arrayDetailBody, "")
        assertEquals("生成失败（400）\n请求被拒绝，服务未说明原因。请核对模型和接口地址。", arrayDetailMsg)
    }

    @Test
    fun isValidKeyValidatesPrintableAsciiLengthBounds() {
        assertTrue(AiProtocol.isValidKey("sk-12345678"))
        assertTrue(AiProtocol.isValidKey("a".repeat(1024)))
        assertFalse(AiProtocol.isValidKey("1234567"))
        assertFalse(AiProtocol.isValidKey("sk-1234 5678"))
        assertFalse(AiProtocol.isValidKey("sk-密钥123456"))
        assertFalse(AiProtocol.isValidKey("a".repeat(1025)))
    }

    @Test
    fun describeFailureMasksSecretsOnNonModerationErrors() {
        val rawKey = "my-raw-api-key-98765"
        val bearerToken = "tok_abc_123"
        val skToken = "sk-live-secret999"
        val longToken = "abcdefghijklmnopqrstuvwxyz012345"
        val body = """{"error":{"message":"failed key=$rawKey auth=Bearer $bearerToken alt=$skToken trace=$longToken"}}"""

        val msg = AiProtocol.describeFailure(500, body, rawKey)
        assertTrue(msg.contains("[已隐藏]"))
        assertFalse(msg.contains(rawKey))
        assertFalse(msg.contains(bearerToken))
        assertFalse(msg.contains(skToken))
        assertFalse(msg.contains(longToken))
    }

    @Test
    fun describeFailureExtractsModerationRequestIdFromTextAndRejectsKeyLeak() {
        val textIdBody = """{"error":{"code":"moderation_blocked","message":"Policy violation (request_id: req_fromtext1234)"}}"""
        val textIdMsg = AiProtocol.describeFailure(400, textIdBody, "sk-other-key")
        assertTrue(textIdMsg.contains("安全审核"))
        assertTrue(textIdMsg.contains("请求编号：req_fromtext1234"))

        val leakingKey = "abcd1234"
        val leakingBody = """{"error":{"code":"moderation_blocked","request_id":"req_${leakingKey}9999"}}"""
        val leakingMsg = AiProtocol.describeFailure(400, leakingBody, leakingKey)
        assertTrue(leakingMsg.contains("安全审核"))
        assertFalse(leakingMsg.contains("请求编号"))
        assertFalse(leakingMsg.contains(leakingKey))
    }

    @Test
    fun aiServiceConfigSerializesAndDeserializesRoundTripAndRedactsToString() {
        val original = AiServiceConfig(
            url = AiProtocol.DEFAULT_URL,
            model = AiProtocol.DEFAULT_MODEL,
            key = "sk-test-12345678"
        )
        val encoded = Json.encodeToString(original)
        val decoded = Json.decodeFromString<AiServiceConfig>(encoded)
        assertEquals(original, decoded)
        assertEquals(
            "AiServiceConfig(url=${AiProtocol.DEFAULT_URL}, model=${AiProtocol.DEFAULT_MODEL}, key=***)",
            original.toString()
        )
        assertFalse(original.toString().contains("sk-test-12345678"))
    }

    @Test
    fun buildPromptAppendsStyleAndCircularHint() {
        val p0 = AiProtocol.buildPrompt("宇航员橘猫", -1)
        assertEquals("宇航员橘猫。方形构图，主体居中，适合圆形徽章，重要内容避开四角。", p0)
        val p1 = AiProtocol.buildPrompt("宇航员橘猫", 0)
        assertTrue(p1.contains("风格：动漫插画"))

        val p2 = AiProtocol.buildPrompt(
            idea = "机甲少女",
            styleIndex = 2,
            shape = AiImageShape.STICKER,
            watermark = AiWatermarkMode.OFF
        )
        assertTrue(p2.contains("徽章贴纸") || p2.contains("圆形贴纸"))
        assertTrue(p2.contains("无水印"))
    }

    @Test
    fun modelsEndpointDerivesOpenAiModelsUrlAcrossForms() {
        assertEquals("https://api.vtry.de/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de/v1/images/generations"))
        assertEquals("https://api.vtry.de/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de/v1/images/"))
        assertEquals("https://api.vtry.de/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de/v1"))
        assertEquals("https://api.vtry.de/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de"))
        assertEquals("https://api.vtry.de/openai/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de/openai/v1/images/generations"))
        assertEquals("https://api.vtry.de/v1/models", AiProtocol.modelsEndpoint("https://api.vtry.de/v1/models"))
        assertEquals("", AiProtocol.modelsEndpoint("http://api.vtry.de/v1"))
        assertEquals("", AiProtocol.modelsEndpoint("https://api.vtry.de/v1?x=1"))
    }

    @Test
    fun imageSizesAreAllSquareBecauseBadgeOutputIsFixedCircle() {
        // 吧唧固定输出 466×466 圆形图，非方形分辨率一律不提供
        assertEquals(4, AiImageSize.entries.size)
        for (size in AiImageSize.entries) {
            val parts = size.apiValue.split("x")
            assertEquals("size must be WxH", 2, parts.size)
            val w = parts[0].toIntOrNull()
            val h = parts[1].toIntOrNull()
            assertNotNull("width must be numeric for ${size.name}", w)
            assertNotNull("height must be numeric for ${size.name}", h)
            assertEquals("${size.name} must be square", w, h)
            assertTrue("${size.name} must be at least the 466px badge edge", w!! >= 466)
        }
        assertEquals(AiImageSize.S1024, AiGenerateOptions().size)
    }

    @Test
    fun sortModelsForImagePrioritizesImageModelsAndDeduplicates() {
        val sorted = AiProtocol.sortModelsForImage(
            listOf("gpt-4o", "flux-pro", "SenseNova-u1.6", "claude-3", "flux-pro", "bad model", "")
        )
        assertEquals(listOf("flux-pro", "SenseNova-u1.6", "claude-3", "gpt-4o"), sorted)
        assertTrue(AiProtocol.isLikelyImageModel("SenseNova-u1.6"))
        assertTrue(AiProtocol.isLikelyImageModel("gpt-image-1"))
        assertFalse(AiProtocol.isLikelyImageModel("gpt-4o"))
    }
}
