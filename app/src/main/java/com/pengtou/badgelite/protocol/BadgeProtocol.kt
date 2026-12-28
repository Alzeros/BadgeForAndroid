package com.pengtou.badgelite.protocol

import kotlinx.serialization.Serializable
import java.util.Base64
import java.util.Locale
import java.util.UUID

data class BadgeDevice(
    val id: String,
    val name: String,
    val rssi: Int
)

@Serializable
data class BondRef(
    val id: String,
    val name: String
)

data class PictureMeta(
    val slot: Int,
    val crc: String,
    val name: String
)

data class NearbyNetwork(
    val name: String,
    val signal: Int,
    val secure: Boolean
)

data class BadgeStatus(
    val battery: Int,
    val charging: Boolean,
    val slot: Int,
    val occupied: String,
    val available: List<Int>,
    val brightness: Int,
    val muted: Int,
    val carousel: Int,
    val thumbnail: Boolean,
    val metadata: Boolean,
    val version: Int = 1,
    val kind: Int = -1,
    val len: Int = -1,
    val cap: Int = -1,
    val jpg: Boolean = false,
    val mini: Int = -1,
    val qr: Boolean = false,
    val auth: Int = -1,
    val thumbBurst: Boolean = false
)

data class BatchSlotAssignment(
    val workId: Int,
    val slot: Int,
    val isFree: Boolean
)

data class ScanApResult(
    val token: String,
    val count: Int,
    val network: NearbyNetwork?
)

object BadgeProtocol {
    const val MSPX_UUID_STR = "4d505853-0001-4000-8000-6c696e6b6267"
    const val MUSE_UUID_STR = "7fdd3d1c-38ea-46cf-8b46-314ecf5f240c"
    const val CMD_UUID_STR = "4d505853-0002-4000-8000-6c696e6b6267"
    const val DAT_UUID_STR = "4d505853-0003-4000-8000-6c696e6b6267"
    const val STA_UUID_STR = "4d505853-0004-4000-8000-6c696e6b6267"
    const val CCCD_UUID_STR = "00002902-0000-1000-8000-00805f9b34fb"

    val MSPX_UUID: UUID = UUID.fromString(MSPX_UUID_STR)
    val MUSE_UUID: UUID = UUID.fromString(MUSE_UUID_STR)
    val CMD_UUID: UUID = UUID.fromString(CMD_UUID_STR)
    val DAT_UUID: UUID = UUID.fromString(DAT_UUID_STR)
    val STA_UUID: UUID = UUID.fromString(STA_UUID_STR)
    val CCCD_UUID: UUID = UUID.fromString(CCCD_UUID_STR)

    const val CMD_ORDER_GET = "O?"
    const val ACK_ORDER_GET = "OK order"
    const val ACK_ORDER_SET = "OK sorted"
    const val CMD_NET_SCAN = "WS"
    const val ACK_NET_SCAN = "OK scan "
    const val ACK_NET_AP = "OK ap "
    const val CMD_NET_STATUS = "W?"
    const val ACK_NET_STATUS = "OK wifi "
    const val ACK_NET_JOIN = "OK joining"
    const val THUMB_BURST_WINDOW = 16

    private val MAC_REGEX = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$", RegexOption.IGNORE_CASE)
    private val OCC_REGEX = Regex("(?:^| )occ=(-|[123](?:,[123]){0,2})(?: |$)")
    private val USED_REGEX = Regex("(?:^| )used=([0-9a-f]{6})(?: |$)", RegexOption.IGNORE_CASE)
    private val AVAIL_REGEX = Regex("(?:^| )avail=([0-9a-f]{6})(?: |$)", RegexOption.IGNORE_CASE)
    private val CTRL_CHARS = Regex("[\\x00-\\x1f\\x7f]")
    private val INFO_REGEX = Regex("^OK info ([1-9]|1\\d|2[0-4]) ([0-9a-f]{8}) (-|(?:[0-9a-fA-F]{2}){1,72})$")
    private val ORDER_REGEX = Regex("^(\\d\\d){0,24}$")
    private val CMD_SELECT_REGEX = Regex("^S([1-9]|1\\d|2[0-4])$")
    private val CMD_DELETE_REGEX = Regex("^D([1-9]|1\\d|2[0-4])$")
    private val CMD_CAROUSEL_REGEX = Regex("^R(0|[1-9]\\d{0,3})$")
    private val CMD_BRIGHTNESS_REGEX = Regex("^B([2-9]\\d|100)$")
    private val CMD_MUTE_REGEX = Regex("^M[01]$")
    private val WIFI_STATE_NAMES = listOf("已关闭", "未配置", "连接中", "已连接", "连接失败", "不在范围内")

    fun isValidMac(id: String): Boolean = MAC_REGEX.matches(id)

    fun numberField(line: String, key: String): Int {
        val prefix = "$key="
        val token = line.split(' ').firstOrNull { it.startsWith(prefix) } ?: return -1
        val value = token.substring(prefix.length)
        return if (value.isNotEmpty() && value.all { it in '0'..'9' }) value.toIntOrNull() ?: -1 else -1
    }

    fun parseStatus(line: String): BadgeStatus {
        var occupied = OCC_REGEX.find(line)?.groupValues?.getOrNull(1).orEmpty()
        var available = listOf(1, 2, 3)
        val version = numberField(line, "v")
        if (version == 2) {
            val usedHex = USED_REGEX.find(line)?.groupValues?.getOrNull(1)
            val availHex = AVAIL_REGEX.find(line)?.groupValues?.getOrNull(1)
            if (usedHex == null || availHex == null) {
                throw IllegalArgumentException("设备图库状态不完整，请重新连接")
            }
            val mask = usedHex.toInt(16)
            val capacity = availHex.toInt(16)
            if ((mask and capacity) != mask) {
                throw IllegalArgumentException("图库状态变动，请刷新")
            }
            val availList = mutableListOf<Int>()
            val ids = mutableListOf<Int>()
            for (i in 0 until 24) {
                if ((capacity and (1 shl i)) != 0) availList.add(i + 1)
                if ((mask and (1 shl i)) != 0) ids.add(i + 1)
            }
            available = availList
            occupied = if (ids.isEmpty()) "-" else ids.joinToString(",")
        }
        return BadgeStatus(
            battery = numberField(line, "bat"),
            charging = numberField(line, "chg") == 1,
            slot = numberField(line, "slot"),
            occupied = occupied,
            available = available,
            brightness = numberField(line, "br"),
            muted = numberField(line, "mute"),
            carousel = numberField(line, "car"),
            thumbnail = numberField(line, "thumb") == 1,
            metadata = numberField(line, "meta") == 1,
            version = if (version == 2) 2 else 1,
            kind = numberField(line, "kind"),
            len = numberField(line, "len"),
            cap = numberField(line, "cap"),
            jpg = numberField(line, "jpg") == 1,
            mini = numberField(line, "mini"),
            qr = numberField(line, "qr") == 1,
            auth = numberField(line, "auth"),
            thumbBurst = numberField(line, "tb") == 1
        )
    }

    fun nameToHex(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > 72 || CTRL_CHARS.containsMatchIn(value)) {
            throw IllegalArgumentException("名称不能为空或超过 72 个 UTF-8 字节")
        }
        return bytes.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }
    }

    fun parseInfo(line: String, slot: Int): PictureMeta {
        val m = INFO_REGEX.matchEntire(line)
            ?: throw IllegalArgumentException("设备图片信息不完整，请重新读取")
        if (m.groupValues[1].toInt() != slot) {
            throw IllegalArgumentException("设备图片信息不完整，请重新读取")
        }
        val crc = m.groupValues[2]
        val hex = m.groupValues[3]
        var name = ""
        if (hex != "-") {
            val bytes = ByteArray(hex.length / 2) { idx ->
                hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
            name = String(bytes, Charsets.UTF_8)
            if (nameToHex(name) != hex.lowercase(Locale.ROOT)) {
                throw IllegalArgumentException("图片名称编码错误")
            }
        }
        return PictureMeta(slot = slot, crc = crc, name = name)
    }

    fun expectedAck(cmd: String): String = when {
        CMD_SELECT_REGEX.matches(cmd) -> "OK select ${cmd.substring(1)}"
        CMD_DELETE_REGEX.matches(cmd) -> "OK clear ${cmd.substring(1)}"
        CMD_CAROUSEL_REGEX.matches(cmd) && cmd.substring(1).toInt() <= 3600 -> "OK carousel ${cmd.substring(1)}"
        CMD_BRIGHTNESS_REGEX.matches(cmd) -> "OK brightness ${cmd.substring(1)}"
        CMD_MUTE_REGEX.matches(cmd) -> "OK mute ${cmd.substring(1)}"
        cmd == "E" -> "OK exit"
        else -> throw IllegalArgumentException("不支持的设备指令")
    }

    fun parseOrder(response: String): List<Int> {
        if (response != ACK_ORDER_GET && !response.startsWith("$ACK_ORDER_GET ")) {
            throw IllegalArgumentException("顺序格式不匹配")
        }
        val raw = response.substring(ACK_ORDER_GET.length).trim()
        if (!ORDER_REGEX.matches(raw)) throw IllegalArgumentException("顺序格式不匹配")
        return raw.chunked(2) { it.toString().toInt() }
    }

    fun buildOrderCommand(slots: List<Int>): String {
        require(slots.size <= 24 && slots.all { it in 1..24 } && slots.distinct().size == slots.size) {
            "顺序格式不匹配"
        }
        return "O=" + slots.joinToString("") { "%02d".format(Locale.ROOT, it) }
    }

    fun parseWifiScanLine(line: String, oldToken: String, currentToken: String): ScanApResult {
        val parts = line.split(' ')
        if (parts.size < 4 || parts[0] != "OK" || parts[1] != "ap") {
            throw IllegalArgumentException("scan")
        }
        val token = parts[2]
        if (token.isEmpty() || token == "busy" || token == oldToken || (currentToken.isNotEmpty() && currentToken != token)) {
            throw IllegalArgumentException("scan")
        }
        val count = parts[3].toIntOrNull() ?: throw IllegalArgumentException("count")
        if (count !in 0..16) throw IllegalArgumentException("count")
        if (count == 0) return ScanApResult(token, 0, null)
        if (parts.size < 7) throw IllegalArgumentException("scan")
        if (parts[6] == "-") return ScanApResult(token, count, null)
        val decoded = try {
            String(Base64.getDecoder().decode(parts[6]), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("scan")
        }
        if (decoded.isEmpty() || decoded.contains('\uFFFD') || CTRL_CHARS.containsMatchIn(decoded)) {
            return ScanApResult(token, count, null)
        }
        val signal = parts[4].toIntOrNull() ?: 0
        val secure = parts[5] == "1"
        return ScanApResult(token, count, NearbyNetwork(name = decoded, signal = signal, secure = secure))
    }

    fun parseWifiStatusLine(line: String): String {
        val fields = line.split(' ')
        if (fields.size < 5 || fields[0] != "OK" || fields[1] != "wifi") {
            throw IllegalArgumentException("读取网络状态失败")
        }
        val stateName = WIFI_STATE_NAMES.getOrElse(fields[2].toIntOrNull() ?: -1) { "未知" }
        val network = if (fields[4] == "-") {
            ""
        } else {
            val decoded = try {
                String(Base64.getDecoder().decode(fields[4]), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("读取网络状态失败")
            }
            if (decoded.contains('\uFFFD') || CTRL_CHARS.containsMatchIn(decoded)) "" else decoded
        }
        return "$stateName · $network"
    }

    fun buildWifiJoinCommand(ssid: String, passphrase: String): String {
        if (CTRL_CHARS.containsMatchIn(ssid) || CTRL_CHARS.containsMatchIn(passphrase)) {
            throw IllegalArgumentException("网络名或密码包含非法控制字符")
        }
        val netBytes = ssid.toByteArray(Charsets.UTF_8)
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        return try {
            if (netBytes.isEmpty() || netBytes.size > 32 || passBytes.size < 8 || passBytes.size > 63) {
                throw IllegalArgumentException("网络名限 1–32 字节，密码限 8–63 字节")
            }
            val enc = Base64.getEncoder()
            "W=${enc.encodeToString(netBytes)},${enc.encodeToString(passBytes)}"
        } finally {
            // Wipe transient UTF-8 buffer; JVM String inputs from Compose UI remain immutable until GC.
            passBytes.fill(0)
        }
    }

    fun slotStateLabel(status: BadgeStatus?, slot: Int): String {
        val occupied = status?.occupied.orEmpty()
        if (occupied.isEmpty()) return "状态未知"
        if (status?.slot == slot) return "展示中"
        return if (occupied.split(',').contains(slot.toString())) "有图" else "空闲"
    }

    fun deviceOrderedItems(status: BadgeStatus?, order: List<Int>): List<Int> {
        val used = (status?.available ?: emptyList()).filter { n ->
            val t = slotStateLabel(status, n)
            t == "展示中" || t == "有图"
        }
        return order.distinct().filter { it in used } + used.filter { it !in order }
    }

    fun planBatchSlots(status: BadgeStatus, workIds: List<Int>): List<BatchSlotAssignment> {
        require(status.occupied.isNotEmpty()) { "槽位状态不完整，请重新连接" }
        require(workIds.size <= status.available.size) { "当前最多可选 ${status.available.size} 张" }
        val free = status.available.filter { slotStateLabel(status, it) == "空闲" }
        val used = status.available.filter { slotStateLabel(status, it) == "有图" }
        val current = status.available.filter { slotStateLabel(status, it) == "展示中" }
        val orderedSlots = free + used + current
        return workIds.mapIndexed { idx, workId ->
            val target = orderedSlots[idx]
            BatchSlotAssignment(workId = workId, slot = target, isFree = slotStateLabel(status, target) == "空闲")
        }
    }

    fun verifySelectedSlot(afterSlot: Int, expectedSlot: Int) {
        if (afterSlot != expectedSlot) throw IllegalStateException("当前槽位未确认")
    }

    fun buildThumbBurstCommand(slot: Int, offset: Int, count: Int = THUMB_BURST_WINDOW): String {
        require(slot in 1..24 && offset >= 0 && count in 1..32) { "无效的批量读图参数" }
        return "T$slot,$offset,$count"
    }

    fun parseThumbnailHeader(packet: ByteArray, expectedSlot: Int, expectedOffset: Int, previousTotal: Int): Int {
        val length = packet.size - 6
        if (packet.size <= 6 || (packet[0].toInt() and 0xFF) != 0x54) {
            throw IllegalArgumentException("图片分包异常，请重新读取")
        }
        val pktSlot = packet[1].toInt() and 0xFF
        val pktOffset = (packet[2].toInt() and 0xFF) or ((packet[3].toInt() and 0xFF) shl 8)
        val total = (packet[4].toInt() and 0xFF) or ((packet[5].toInt() and 0xFF) shl 8)
        if (length !in 1..244 || pktSlot != expectedSlot || pktOffset != expectedOffset ||
            total !in 64..65516 || expectedOffset + length > total ||
            (expectedOffset > 0 && total != previousTotal)
        ) {
            throw IllegalArgumentException("图片分包异常，请重新读取")
        }
        return total
    }
}
