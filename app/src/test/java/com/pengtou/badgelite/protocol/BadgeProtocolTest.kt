package com.pengtou.badgelite.protocol

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BadgeProtocolTest {
    @Test
    fun parseStatusSupportsV1AndV2Bitmaps() {
        val v1 = BadgeProtocol.parseStatus("ST bat=85 chg=1 slot=2 occ=1,2 br=70 mute=0 car=10 thumb=1 meta=1 auth=1 jpg=1 mini=48 qr=1 kind=0 len=0 cap=0")
        assertEquals(85, v1.battery)
        assertTrue(v1.charging)
        assertEquals(2, v1.slot)
        assertEquals("1,2", v1.occupied)
        assertEquals(listOf(1, 2, 3), v1.available)
        assertEquals(1, v1.auth)
        assertEquals(48, v1.mini)
        assertTrue(v1.qr)
        assertTrue(v1.jpg)

        val v2 = BadgeProtocol.parseStatus("ST v=2 bat=60 chg=0 slot=5 used=000015 avail=0000ff br=50 mute=1 car=0 thumb=1 meta=1 auth=1 jpg=1")
        assertEquals(2, v2.version)
        assertEquals("1,3,5", v2.occupied)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), v2.available)
        assertFalse(v2.thumbBurst)

        val burst = BadgeProtocol.parseStatus("ST v=2 used=000001 avail=000007 auth=1 thumb=1 qr=1 tb=1")
        assertTrue(burst.thumbBurst)
        assertEquals("T13,0,16", BadgeProtocol.buildThumbBurstCommand(13, 0))
        assertEquals("T1,238,32", BadgeProtocol.buildThumbBurstCommand(1, 238, 32))
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildThumbBurstCommand(0, 0, 16) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildThumbBurstCommand(1, -1, 16) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildThumbBurstCommand(1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildThumbBurstCommand(1, 0, 33) }

        val v2Empty = BadgeProtocol.parseStatus("ST v=2 used=000000 avail=000007 auth=1")
        assertEquals("-", v2Empty.occupied)
        assertEquals(listOf(1, 2, 3), v2Empty.available)

        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseStatus("ST v=2 used=000003 avail=000001")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseStatus("ST v=2 avail=000001")
        }
    }

    @Test
    fun expectedAckCoversAllCommandsAndRejectsInvalid() {
        assertEquals("OK select 24", BadgeProtocol.expectedAck("S24"))
        assertEquals("OK clear 3", BadgeProtocol.expectedAck("D3"))
        assertEquals("OK carousel 0", BadgeProtocol.expectedAck("R0"))
        assertEquals("OK carousel 300", BadgeProtocol.expectedAck("R300"))
        assertEquals("OK brightness 20", BadgeProtocol.expectedAck("B20"))
        assertEquals("OK brightness 100", BadgeProtocol.expectedAck("B100"))
        assertEquals("OK mute 1", BadgeProtocol.expectedAck("M1"))
        assertEquals("OK exit", BadgeProtocol.expectedAck("E"))
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.expectedAck("S25") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.expectedAck("S0") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.expectedAck("B15") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.expectedAck("R3601") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.expectedAck("X") }
    }

    @Test
    fun nameHexAndParseInfoRoundTripUtf8() {
        val hex = BadgeProtocol.nameToHex("五条悟")
        val meta = BadgeProtocol.parseInfo("OK info 4 a1b2c3d4 $hex", 4)
        assertEquals(4, meta.slot)
        assertEquals("a1b2c3d4", meta.crc)
        assertEquals("五条悟", meta.name)

        val unnamed = BadgeProtocol.parseInfo("OK info 1 00112233 -", 1)
        assertEquals("", unnamed.name)

        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.nameToHex("") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.nameToHex("bad\nname") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.nameToHex("a".repeat(73)) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.parseInfo("OK info 2 a1b2c3d4 $hex", 4) }
    }

    @Test
    fun orderAndWifiParsersMatchHarmonySpec() {
        assertEquals(listOf(3, 1, 12), BadgeProtocol.parseOrder("OK order 030112"))
        assertEquals(emptyList<Int>(), BadgeProtocol.parseOrder("OK order"))
        assertEquals("O=030112", BadgeProtocol.buildOrderCommand(listOf(3, 1, 12)))

        val ssidB64 = Base64.getEncoder().encodeToString("Home24G".toByteArray())
        val ap = BadgeProtocol.parseWifiScanLine("OK ap tok2 3 -55 1 $ssidB64", oldToken = "tok1", currentToken = "")
        assertEquals("tok2", ap.token)
        assertEquals(3, ap.count)
        assertEquals("Home24G", ap.network?.name)
        assertEquals(-55, ap.network?.signal)
        assertTrue(ap.network?.secure == true)

        val hidden = BadgeProtocol.parseWifiScanLine("OK ap tok2 3 -70 0 -", oldToken = "tok1", currentToken = "tok2")
        assertNull(hidden.network)

        assertEquals("已连接 · Home24G", BadgeProtocol.parseWifiStatusLine("OK wifi 3 0 $ssidB64"))
        assertEquals("未配置 · ", BadgeProtocol.parseWifiStatusLine("OK wifi 1 0 -"))

        val joinCmd = BadgeProtocol.buildWifiJoinCommand("Home24G", "12345678")
        assertTrue(joinCmd.startsWith("W="))
        assertFalse(joinCmd.contains("12345678"))

        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("Home24G", "short")
        }
    }

    @Test
    fun batchSlotPlanningAndOrderedItemsAndThumbnailHeaderWork() {
        val status = BadgeProtocol.parseStatus("ST v=2 slot=2 used=000007 avail=00001f auth=1")
        // available: 1..5; occupied: 1,2,3 (displayed=2); free: 4,5
        assertEquals(listOf(3, 1, 2), BadgeProtocol.deviceOrderedItems(status, listOf(3, 99, 1)))

        val plan = BadgeProtocol.planBatchSlots(status, listOf(10, 11, 12, 13, 14))
        assertEquals(listOf(4, 5, 1, 3, 2), plan.map { it.slot })
        assertEquals(listOf(true, true, false, false, false), plan.map { it.isFree })

        // Valid 0x54 thumbnail packet: slot=2, offset=0, total=4608 (0x1200), payload=100 bytes
        val pkt = ByteArray(6 + 100)
        pkt[0] = 0x54; pkt[1] = 2
        pkt[2] = 0x00; pkt[3] = 0x00
        pkt[4] = 0x00; pkt[5] = 0x12
        assertEquals(4608, BadgeProtocol.parseThumbnailHeader(pkt, expectedSlot = 2, expectedOffset = 0, previousTotal = 0))
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(pkt, expectedSlot = 3, expectedOffset = 0, previousTotal = 0)
        }
    }

    @Test
    fun macValidationWorks() {
        assertTrue(BadgeProtocol.isValidMac("AA:BB:CC:DD:EE:FF"))
        assertTrue(BadgeProtocol.isValidMac("01:23:45:67:89:ab"))
        assertFalse(BadgeProtocol.isValidMac("not-a-mac"))
    }

    @Test
    fun edgeCasesForOrderWifiThumbnailSlotsAndBondRef() {
        // Order rejects malformed prefix and odd-length payloads
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.parseOrder("ERR order") }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.parseOrder("OK order 123") }

        // Wi-Fi scan edge cases: count=0, busy, stale token, changed token, out-of-range count, control chars
        val emptyScan = BadgeProtocol.parseWifiScanLine("OK ap tok2 0", oldToken = "tok1", currentToken = "")
        assertEquals("tok2", emptyScan.token)
        assertEquals(0, emptyScan.count)
        assertNull(emptyScan.network)

        val ctrlB64 = Base64.getEncoder().encodeToString("bad\nssid".toByteArray())
        val ctrlAp = BadgeProtocol.parseWifiScanLine("OK ap tok2 1 -60 1 $ctrlB64", oldToken = "tok1", currentToken = "")
        assertNull(ctrlAp.network)

        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap busy", oldToken = "tok1", currentToken = "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap tok1 1 -60 1 -", oldToken = "tok1", currentToken = "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap tok3 1 -60 1 -", oldToken = "tok1", currentToken = "tok2")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap tok2 17 -60 1 -", oldToken = "tok1", currentToken = "")
        }

        // Wi-Fi status unknown state and invalid format
        assertEquals("未知 · ", BadgeProtocol.parseWifiStatusLine("OK wifi 99 0 -"))
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiStatusLine("ERR wifi")
        }

        // Wi-Fi join rejects empty SSID, >32 byte SSID, >63 byte passphrase
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("", "12345678")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("a".repeat(33), "12345678")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("Home24G", "p".repeat(64))
        }

        // parseInfo rejects invalid UTF-8 bytes
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseInfo("OK info 1 a1b2c3d4 ff", 1)
        }

        // Thumbnail header edge cases: bad magic, changed previousTotal, overflow past total, invalid length
        val badMagic = ByteArray(6 + 10).apply { this[0] = 0x53; this[1] = 1; this[4] = 64 }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(badMagic, expectedSlot = 1, expectedOffset = 0, previousTotal = 0)
        }
        val secondChunk = ByteArray(6 + 100).apply {
            this[0] = 0x54; this[1] = 2
            this[2] = 100; this[3] = 0
            this[4] = 0x00; this[5] = 0x12 // 4608
        }
        assertEquals(4608, BadgeProtocol.parseThumbnailHeader(secondChunk, expectedSlot = 2, expectedOffset = 100, previousTotal = 4608))
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(secondChunk, expectedSlot = 2, expectedOffset = 100, previousTotal = 4000)
        }

        // Batch planning errors and slotStateLabel unknown
        val unknownStatus = BadgeProtocol.parseStatus("ST bat=50")
        assertEquals("状态未知", BadgeProtocol.slotStateLabel(unknownStatus, 1))
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.planBatchSlots(unknownStatus, listOf(1))
        }
        val smallStatus = BadgeProtocol.parseStatus("ST v=2 slot=1 used=000001 avail=000003 auth=1")
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.planBatchSlots(smallStatus, listOf(1, 2, 3))
        }

        // BondRef serialization round-trip
        val bond = BondRef(id = "AA:BB:CC:DD:EE:FF", name = "我的吧唧")
        val encoded = Json.encodeToString(bond)
        assertEquals(bond, Json.decodeFromString<BondRef>(encoded))
    }

    @Test
    fun parseStatusPreservesMissingSentinelsAndNumberFieldRequiresAsciiDigits() {
        val explicitZeros = BadgeProtocol.parseStatus("ST bat=85 kind=0 len=0 cap=0")
        assertEquals(0, explicitZeros.kind)
        assertEquals(0, explicitZeros.len)
        assertEquals(0, explicitZeros.cap)

        val missing = BadgeProtocol.parseStatus("ST bat=85")
        assertEquals(-1, missing.kind)
        assertEquals(-1, missing.len)
        assertEquals(-1, missing.cap)

        assertEquals(42, BadgeProtocol.numberField("ST bat=42", "bat"))
        assertEquals(-1, BadgeProtocol.numberField("ST bat=\u0662", "bat"))
        assertEquals(-1, BadgeProtocol.numberField("ST bat=\uFF15", "bat"))
        assertEquals(-1, BadgeProtocol.numberField("ST bat=-1", "bat"))
        assertEquals(-1, BadgeProtocol.numberField("ST bat=", "bat"))
    }

    @Test
    fun buildOrderCommandValidatesRangeDuplicatesAndLimit() {
        assertEquals("O=", BadgeProtocol.buildOrderCommand(emptyList()))
        val all24 = (1..24).toList()
        assertEquals(
            "O=010203040506070809101112131415161718192021222324",
            BadgeProtocol.buildOrderCommand(all24)
        )
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildOrderCommand(listOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildOrderCommand(listOf(25)) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildOrderCommand(listOf(-1)) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildOrderCommand(listOf(1, 2, 1)) }
        assertThrows(IllegalArgumentException::class.java) { BadgeProtocol.buildOrderCommand((1..25).toList()) }
    }

    @Test
    fun wifiJoinAndParsersHandleEncodingBoundariesControlCharsAndMalformedBase64() {
        val expectedSsidB64 = Base64.getEncoder().encodeToString("Home24G".toByteArray(Charsets.UTF_8))
        val expectedPassB64 = Base64.getEncoder().encodeToString("12345678".toByteArray(Charsets.UTF_8))
        assertEquals(
            "W=$expectedSsidB64,$expectedPassB64",
            BadgeProtocol.buildWifiJoinCommand("Home24G", "12345678")
        )

        // UTF-8 byte boundary: 10 Chinese chars (30 bytes) + 2 ASCII bytes = 32 bytes OK; + 3 ASCII bytes = 33 bytes fails
        val ssid32Bytes = "一二三四五六七八九十ab"
        assertEquals(32, ssid32Bytes.toByteArray(Charsets.UTF_8).size)
        assertTrue(BadgeProtocol.buildWifiJoinCommand(ssid32Bytes, "p".repeat(63)).startsWith("W="))
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("${ssid32Bytes}c", "12345678")
        }

        // Control chars rejected in SSID and passphrase
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("Home\n24G", "12345678")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.buildWifiJoinCommand("Home24G", "1234\r5678")
        }

        // 4-token busy line hits token == "busy" branch
        val busyEx = assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap busy 0", oldToken = "tok1", currentToken = "")
        }
        assertEquals("scan", busyEx.message)

        // Malformed Base64 in scan and status lines
        val scanB64Ex = assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiScanLine("OK ap tok2 1 -55 1 !!!not-base64!!!", oldToken = "tok1", currentToken = "")
        }
        assertEquals("scan", scanB64Ex.message)

        val statusB64Ex = assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseWifiStatusLine("OK wifi 3 0 !!!not-base64!!!")
        }
        assertEquals("读取网络状态失败", statusB64Ex.message)

        // Control chars and invalid UTF-8 in status SSID sanitized to empty string
        val ctrlStatusB64 = Base64.getEncoder().encodeToString("Home\u0007Net".toByteArray(Charsets.UTF_8))
        assertEquals("已连接 · ", BadgeProtocol.parseWifiStatusLine("OK wifi 3 0 $ctrlStatusB64"))
        val badUtf8B64 = Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
        assertEquals("已连接 · ", BadgeProtocol.parseWifiStatusLine("OK wifi 3 0 $badUtf8B64"))
    }

    @Test
    fun parseThumbnailHeaderChecksAllBoundariesAndUnsignedBytes() {
        fun makePacket(payloadSize: Int, slot: Int, offset: Int, total: Int): ByteArray =
            ByteArray(6 + payloadSize).apply {
                this[0] = 0x54
                this[1] = (slot and 0xFF).toByte()
                this[2] = (offset and 0xFF).toByte()
                this[3] = ((offset ushr 8) and 0xFF).toByte()
                this[4] = (total and 0xFF).toByte()
                this[5] = ((total ushr 8) and 0xFF).toByte()
            }

        // High-bit unsigned byte unpacking: offset=200 (0xC8 0x00), total=65516 (0xEC 0xFF), max payload=244
        val highBitPkt = makePacket(payloadSize = 244, slot = 24, offset = 200, total = 65516)
        assertEquals(0xC8.toByte(), highBitPkt[2])
        assertEquals(0xEC.toByte(), highBitPkt[4])
        assertEquals(0xFF.toByte(), highBitPkt[5])
        assertEquals(
            65516,
            BadgeProtocol.parseThumbnailHeader(highBitPkt, expectedSlot = 24, expectedOffset = 200, previousTotal = 65516)
        )

        // Min valid total=64, payload=64
        val minTotalPkt = makePacket(payloadSize = 64, slot = 1, offset = 0, total = 64)
        assertEquals(64, BadgeProtocol.parseThumbnailHeader(minTotalPkt, expectedSlot = 1, expectedOffset = 0, previousTotal = 0))

        // packet.size <= 6 (empty payload and truncated header)
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(makePacket(payloadSize = 0, slot = 1, offset = 0, total = 64), 1, 0, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(ByteArray(5) { 0x54 }, 1, 0, 0)
        }

        // payload length > 244
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(makePacket(payloadSize = 245, slot = 1, offset = 0, total = 500), 1, 0, 0)
        }

        // total < 64 (63) and total > 65516 (65517)
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(makePacket(payloadSize = 10, slot = 1, offset = 0, total = 63), 1, 0, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(makePacket(payloadSize = 10, slot = 1, offset = 0, total = 65517), 1, 0, 0)
        }

        // expectedOffset + length > total (overflow past total)
        assertThrows(IllegalArgumentException::class.java) {
            BadgeProtocol.parseThumbnailHeader(makePacket(payloadSize = 50, slot = 2, offset = 60, total = 100), 2, 60, 100)
        }
    }

    @Test
    fun verifySelectedSlotRequiresExactSlotIncludingNotMinusOne() {
        BadgeProtocol.verifySelectedSlot(5, 5)
        val wrongSlot = assertThrows(IllegalStateException::class.java) {
            BadgeProtocol.verifySelectedSlot(3, 5)
        }
        assertEquals("当前槽位未确认", wrongSlot?.message)
        val unknownSlot = assertThrows(IllegalStateException::class.java) {
            BadgeProtocol.verifySelectedSlot(-1, 5)
        }
        assertEquals("当前槽位未确认", unknownSlot?.message)
    }
}
