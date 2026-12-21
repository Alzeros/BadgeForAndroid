package com.pengtou.badgelite.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    }
}
