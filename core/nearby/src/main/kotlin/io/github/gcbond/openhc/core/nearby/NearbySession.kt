package io.github.gcbond.openhc.core.nearby

import io.github.gcbond.openhc.core.common.ByteReader
import io.github.gcbond.openhc.core.common.ByteWriter
import io.github.gcbond.openhc.core.common.MalformedMessageException
import io.github.gcbond.openhc.core.common.identity.DeviceId
import io.github.gcbond.openhc.core.common.identity.HostIdentity
import io.github.gcbond.openhc.core.common.identity.NearbyKeyMaterial
import java.security.SecureRandom

/**
 * nearby 层的入口：车机一端（服务端）在一条控制通道上的协议状态机，以及 carInfo、deviceId。
 *
 * 不做任何 I/O：收到的字节用 [feed] 喂进来，要发出去的帧和解析出的事件都在返回值里，
 * 按列表顺序处理；时间由调用方传入（单调时钟毫秒）。不是线程安全的，同一会话的调用要串行。
 *
 * 一次有线连接的用法：
 * 1. USB：用 [carInfo] 生成 91 字节，按 `CAR_INFO_*` 常量发一次厂商控制传输（主机到设备）。
 * 2. 手机连上 carInfo 里的 IP:端口后，为这条 TCP 新建一个会话，调 [start]，把返回的帧发出去。
 * 3. 每读到数据就调 [feed]；[nextTickAtMillis] 不为 null 时，到点调 [onTick]（握手超时）。
 * 4. 握手完成后手机会发 [NearbyEvent.SocketRequested]：
 *    - 业务 [BUSINESS_AUTH]：开一个 TCP 监听，用 [acceptSocket] 把端口回给手机。手机连上这个端口后，
 *      上面跑的是配对认证（交给 core:auth），**认证消息不经过 nearby 控制通道**。
 *    - 业务 [BUSINESS_DMSDP]：认证完成之后再 [acceptSocket]，在那之前先把事件留着；
 *      手机连上后的数据交给 core:dmsdp。
 *    - 不认识的业务用 [rejectSocket] 拒绝。
 *
 * @param bluetoothAddress 车机蓝牙地址 `AA:BB:CC:DD:EE:FF`；取不到传 null。
 *   取不到或是 `02:00:00:00:00:00` 时 deviceId 按退化规则算，见 [deviceId]。
 *   [carInfo]、[deviceId] 和这里必须传同一个地址，三处的 deviceId 才同源。
 * @param random 生成 connectId 和每帧加密种子；测试里可以传固定序列的实现。只会调用它的 `nextBytes`。
 */
class NearbySession(
    host: HostIdentity,
    keys: NearbyKeyMaterial,
    bluetoothAddress: String?,
    private val random: SecureRandom,
) {
    private val identity = NearbyIdentity(host, bluetoothAddress)
    private val cipher = NearbyFrameCipher(keys)
    private val decoder = NearbyFrameDecoder()

    /** 握手里报给对端的本机 deviceId 文本（tag 4）和蓝牙地址文本（tag 7 / 8）。 */
    private val ownDeviceIdText = identity.deviceIdHex.toByteArray(Charsets.US_ASCII)
    private val ownAddressText = identity.bluetoothAddressText.toByteArray(Charsets.US_ASCII)

    private var started = false
    private var closed = false
    private var handshakeComplete = false
    private var deadline: Long? = null

    /** 本端发出的帧是否加密，由对端的加密开关（tag 5 / 6）决定。 */
    private var encrypted = false
    private var seen = 0
    private var peerVersion: Long? = null
    private var peerSummary: ByteArray? = null
    private var peerDeviceId: ByteArray? = null
    private var peerBluetooth: String? = null
    private var sentBluetoothRequest = false

    /** 本机 deviceId 的 64 位大写十六进制文本，与 [Companion.deviceId] 相同。 */
    val deviceId: String get() = identity.deviceIdHex

    /** 下次希望 [onTick] 被调用的时间（单调时钟毫秒）；没有待到期的定时时为 null。 */
    val nextTickAtMillis: Long? get() = deadline

    /** 收到、发出的字节数和帧数（诊断用；车机读不到 logcat，超时时要把这些写进诊断文件）。 */
    private var receivedBytes = 0L
    private var receivedFrames = 0L
    private var sentFrames = 0L

    /** 握手收发统计与缺少的握手要素，用于诊断。 */
    val handshakeProgress: String
        get() {
            val missing = buildList {
                if (seen and SEEN_VERSION == 0) add("版本")
                if (seen and SEEN_SUMMARY == 0) add("摘要")
                if (seen and SEEN_ENCRYPTION == 0) add("加密")
            }
            return buildString {
                append("收到 ").append(receivedBytes).append(" 字节 / ").append(receivedFrames).append(" 帧")
                append("，发出 ").append(sentFrames).append(" 帧")
                append("，握手").append(if (missing.isEmpty()) "三项都齐了" else "还缺 ${missing.joinToString("、")}")
                if (decoder.buffered > 0) append("，另有 ").append(decoder.buffered).append(" 字节还没拼成帧")
            }
        }

    /**
     * 控制连接建立后立刻调用：发明文的 connectId（tag 15），并开始握手计时。
     * 车机等手机先发版本、摘要和加密请求。
     */
    fun start(nowMillis: Long): List<NearbyAction> {
        check(!started) { "start 只能调用一次" }
        started = true
        deadline = nowMillis + HANDSHAKE_TIMEOUT_MILLIS
        val out = ArrayList<NearbyAction>(1)
        val payload = encodeTlv(ChannelManagement.TAG_CONNECT_ID, ChannelManagement.connectIdValue(nextConnectId()))
        send(ChannelManagement.OUTER_TYPE, payload, out)
        return out
    }

    /** 喂入从控制通道读到的字节（可以是半帧，也可以是好几帧）。 */
    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): List<NearbyAction> {
        check(started) { "先调用 start" }
        if (closed) return emptyList()
        receivedBytes += length
        decoder.feed(data, offset, length)
        val out = ArrayList<NearbyAction>()
        while (true) {
            val pending = decoder.buffered
            val frame = try {
                decoder.next()
            } catch (e: MalformedMessageException) {
                out.add(NearbyEvent.InputDiscarded(e.message ?: "拆帧失败", pending))
                null
            } ?: break
            receivedFrames++
            handleFrame(frame, out)
        }
        return out
    }

    /** 到 [nextTickAtMillis] 时调用；握手超时会返回 [NearbyEvent.HandshakeTimedOut]。 */
    fun onTick(nowMillis: Long): List<NearbyAction> {
        val due = deadline ?: return emptyList()
        if (nowMillis < due) return emptyList()
        deadline = null
        closed = true
        decoder.clear()
        return listOf(NearbyEvent.HandshakeTimedOut(handshakeProgress))
    }

    /**
     * 接受建 socket 请求：调用方已经在 [port] 上开好 TCP 监听。
     * 应答走请求所在的那一层，按当前加密状态发出。
     */
    fun acceptSocket(request: NearbyEvent.SocketRequested, port: Int): List<NearbyAction> {
        check(!closed) { "控制通道已作废" }
        require(port in 1..65535) { "端口必须在 1～65535 之间，实际 $port" }
        return respond(request.outerType, SocketMessages.STATUS_ACCEPTED, port, request.channel,
            request.businessId, request.rawTag, SocketMessages.PROTOCOL_TCP)
    }

    /** 拒绝建 socket 请求：回状态 1、端口 0、协议 0。 */
    fun rejectSocket(request: NearbyEvent.SocketRequested): List<NearbyAction> {
        check(!closed) { "控制通道已作废" }
        return respond(request.outerType, SocketMessages.STATUS_REJECTED, 0, request.channel,
            request.businessId, request.rawTag, 0)
    }

    private fun handleFrame(frame: NearbyFrame, out: MutableList<NearbyAction>) {
        var payload: ByteArray? = null
        try {
            payload = cipher.open(frame)
            when (frame.outerType) {
                ChannelManagement.OUTER_TYPE -> handleChannelManagement(payload, out)
                SocketMessages.OUTER_TYPE_MESSAGE, SocketMessages.OUTER_TYPE_RESOURCE ->
                    handleSocketLayer(frame.outerType, payload, out)
                else -> handleUnknownLayer(frame.outerType, payload, out)
            }
        } catch (e: MalformedMessageException) {
            // 写明是哪一层，方便看诊断日志时对上是哪条消息；把解密后的字节也带上（前 48 字节），
            // 解析失败多半是格式对不上或解密结果不对，没有原始字节没法判断。
            out.add(
                NearbyEvent.InputDiscarded(
                    "外层类型 ${frame.outerType}：${e.message ?: "载荷不合法"}｜明文 ${payload?.let { hexPrefix(it, 48) } ?: "（解密失败）"}",
                    frame.payloadView().size,
                ),
            )
        }
    }

    /** 诊断用：把字节转成 `AA BB CC` 形式，最多 [max] 个字节。 */
    private fun hexPrefix(bytes: ByteArray, max: Int): String {
        val n = minOf(bytes.size, max)
        val sb = StringBuilder(n * 3)
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            val b = bytes[i].toInt() and 0xFF
            sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
        }
        if (bytes.size > n) sb.append(" …（共 ${bytes.size} 字节）")
        return sb.toString()
    }

    /**
     * 车机作为服务端的处理：逐条处理请求，应答按请求顺序拼成一帧发回。
     * 加密开关一收到就生效，所以同一帧里的应答已经按新状态发。
     * 有线时，加密开启、对端已知（收到过摘要）但还不知道对端蓝牙地址时，先单独发一帧 tag 7
     * 报本机蓝牙地址（手机会回 tag 8），再发应答；这一帧只发一次。
     */
    private fun handleChannelManagement(payload: ByteArray, out: MutableList<NearbyAction>) {
        val items = ChannelManagement.decode(payload)
        val replies = ByteWriter()
        for (item in items) {
            when (item) {
                is ChannelManagement.Item.Version -> {
                    peerVersion = item.version
                    seen = seen or SEEN_VERSION
                    if (item.request) replies.tlv(ChannelManagement.TAG_VERSION_RESPONSE, LOCAL_VERSION_VALUE)
                }
                is ChannelManagement.Item.Summary -> {
                    seen = seen or SEEN_SUMMARY
                    if (item.request) {
                        peerSummary = item.raw
                        replies.tlv(ChannelManagement.TAG_SUMMARY_RESPONSE, ownDeviceIdText)
                    } else {
                        peerDeviceId = item.raw
                    }
                }
                is ChannelManagement.Item.Encryption -> {
                    encrypted = item.enabled
                    seen = seen or SEEN_ENCRYPTION
                    val value = byteArrayOf(if (item.enabled) 1 else 0)
                    if (item.request) replies.tlv(ChannelManagement.TAG_ENCRYPTION_RESPONSE, value)
                }
                is ChannelManagement.Item.BluetoothAddress -> {
                    val text = item.text
                    peerBluetooth = text
                    out.add(NearbyEvent.PeerBluetoothAddress(text))
                    if (item.request) replies.tlv(ChannelManagement.TAG_BLUETOOTH_RESPONSE, ownAddressText)
                }
                is ChannelManagement.Item.ConnectId -> Unit
                is ChannelManagement.Item.Unknown ->
                    out.add(NearbyEvent.Unhandled(ChannelManagement.OUTER_TYPE, item.tlv.tag, item.tlv.valueView()))
            }
        }
        val peerKnown = peerSummary != null || peerDeviceId != null
        if (encrypted && peerKnown && peerBluetooth == null && !sentBluetoothRequest) {
            sentBluetoothRequest = true
            send(ChannelManagement.OUTER_TYPE, encodeTlv(ChannelManagement.TAG_BLUETOOTH_REQUEST, ownAddressText), out)
        }
        if (replies.size > 0) send(ChannelManagement.OUTER_TYPE, replies.toByteArray(), out)
        if (!handshakeComplete && seen == SEEN_ALL) {
            handshakeComplete = true
            deadline = null
            val summary = peerSummary?.let { ChannelManagement.textOf(it) }
            out.add(NearbyEvent.HandshakeCompleted(peerVersion, summary, encrypted))
        }
    }

    /** 资源层和消息层的一条，先整帧解完再动作。 */
    private sealed class LayerItem {
        class Socket(val request: SocketMessages.Request) : LayerItem()
        class Other(val tlv: Tlv) : LayerItem()
    }

    /**
     * 资源层和消息层：先把整帧解完再动作，避免解到一半出错时已经回了一部分应答。
     * 握手没完成、或对端不支持 TCP 时拒绝建 socket 请求；其他命令原样交出。
     */
    private fun handleSocketLayer(outerType: Int, payload: ByteArray, out: MutableList<NearbyAction>) {
        val items = Tlv.parseAll(payload).map(::parseLayerItem)
        for (item in items) {
            when (item) {
                is LayerItem.Socket -> onSocketRequest(outerType, item.request, out)
                is LayerItem.Other -> out.add(NearbyEvent.Unhandled(outerType, item.tlv.tag, item.tlv.valueView()))
            }
        }
    }

    private fun parseLayerItem(t: Tlv): LayerItem {
        if (t.tag != SocketMessages.CMD_CREATE_REQUEST) return LayerItem.Other(t)
        return try {
            LayerItem.Socket(SocketMessages.parseRequest(t.valueView()))
        } catch (e: MalformedMessageException) {
            throw MalformedMessageException("命令 ${t.tag}（${t.length} 字节）：${e.message}", e)
        }
    }

    private fun onSocketRequest(outerType: Int, req: SocketMessages.Request, out: MutableList<NearbyAction>) {
        val refusal = when {
            !handshakeComplete -> "控制通道握手还没完成"
            req.protocol and SocketMessages.PROTOCOL_TCP == 0 -> "对端请求的协议里没有 TCP"
            else -> null
        }
        if (refusal == null) {
            out.add(NearbyEvent.SocketRequested(outerType, req.channel, req.businessId, req.tag, req.protocol, req.uuid))
        } else {
            out.addAll(respond(outerType, SocketMessages.STATUS_REJECTED, 0, req.channel, req.businessId, req.tag, 0))
            val tagText = String(req.tag, Charsets.UTF_8)
            out.add(NearbyEvent.SocketRequestRejected(req.channel, req.businessId, tagText, refusal))
        }
    }

    /** 外层类型 1（用途未知）和其他不认识的外层类型：格式未知，按 TLV 试拆，拆不开就整个交出去。 */
    private fun handleUnknownLayer(outerType: Int, payload: ByteArray, out: MutableList<NearbyAction>) {
        val items = try {
            Tlv.parseAll(payload)
        } catch (e: MalformedMessageException) {
            null
        }
        if (items == null || items.isEmpty()) {
            out.add(NearbyEvent.Unhandled(outerType, null, payload))
        } else {
            for (t in items) out.add(NearbyEvent.Unhandled(outerType, t.tag, t.valueView()))
        }
    }

    private fun respond(
        outerType: Int, status: Int, port: Int, channel: Int, businessId: Int, tag: ByteArray, protocol: Int,
    ): List<NearbyAction> {
        val out = ArrayList<NearbyAction>(1)
        send(outerType, SocketMessages.responsePayload(status, port, channel, businessId, tag, protocol), out)
        return out
    }

    private fun send(outerType: Int, payload: ByteArray, out: MutableList<NearbyAction>) {
        val frame = if (encrypted) {
            cipher.seal(outerType, payload, nextSeed())
        } else {
            NearbyFrame.plain(outerType, payload)
        }
        sentFrames++
        out.add(NearbyAction.Send(frame.encode()))
    }

    private fun nextSeed(): ByteArray = ByteArray(NearbyFrame.SEED_LENGTH).also { random.nextBytes(it) }

    /** connectId 取 100000～999999：取 4 个随机字节当无符号数，对 900000 取余（这点偏差无所谓）。 */
    private fun nextConnectId(): Int {
        val raw = ByteArray(4).also { random.nextBytes(it) }
        val span = (ChannelManagement.CONNECT_ID_MAX - ChannelManagement.CONNECT_ID_MIN + 1).toLong()
        return (ChannelManagement.CONNECT_ID_MIN + ByteReader(raw).u32Be() % span).toInt()
    }

    override fun toString(): String =
        "NearbySession(USB, 握手完成=$handshakeComplete, 加密=$encrypted, 已作废=$closed)"

    companion object {
        /** carInfo 控制传输的 bmRequestType：主机到设备、厂商请求、目标为设备。 */
        const val CAR_INFO_REQUEST_TYPE = 0x40

        /** carInfo 控制传输的 bRequest。 */
        const val CAR_INFO_REQUEST = 0x34

        /** carInfo 控制传输的 wValue。 */
        const val CAR_INFO_VALUE = 0

        /** carInfo 控制传输的 wIndex。 */
        const val CAR_INFO_INDEX = 0xA0

        /** carInfo 的长度（控制传输的 wLength）。 */
        const val CAR_INFO_LENGTH = 91

        /** 有线连接时控制通道的通道号。 */
        const val CHANNEL_USB = 6

        /** 配对认证的业务号与标签：手机请求车机为它新开一条 TCP，认证消息走那条 TCP。 */
        const val BUSINESS_AUTH = 19
        const val TAG_AUTH = "hicarAuth"

        /** 设备会话（core:dmsdp）的业务号与标签，在认证完成后请求。 */
        const val BUSINESS_DMSDP = 20
        const val TAG_DMSDP = "DMSDP"

        /** 连接建立后多久内握手必须完成（手机那边同样约 5 秒没回应就断开）。 */
        const val HANDSHAKE_TIMEOUT_MILLIS = 5_000L

        /**
         * 本机 deviceId：SHA-256(UTF-8(大写十六进制(车型编号 3 字节 + 子编号 1 字节 + 蓝牙地址 6 字节)))
         * 的 64 位大写十六进制。蓝牙地址取不到（null）或是 `02:00:00:00:00:00` 时，哈希改用 6 个 0 字节。
         * 认证层的本机标识、设备会话里的本机标识都用这个值。算法在 core:common 的 [DeviceId]，这里转调。
         */
        fun deviceId(host: HostIdentity, bluetoothAddress: String?): String = DeviceId.hex(host, bluetoothAddress)

        /**
         * 生成 91 字节 carInfo。
         *
         * @param hostIp 车机在 USB 网卡上的 IP，必须是正好 14 个字符的规范 IPv4，
         *   例如 `192.168.66.100`～`192.168.66.253`；手机切成网卡后来连这个地址。
         * @param port 车机监听控制连接的 TCP 端口（1～65535）。
         * @throws IllegalArgumentException 参数不合法时，错误信息写明原因。
         */
        fun carInfo(host: HostIdentity, bluetoothAddress: String?, hostIp: String, port: Int): ByteArray =
            CarInfo.create(NearbyIdentity(host, bluetoothAddress), hostIp, port).encode()

        private const val SEEN_VERSION = 1
        private const val SEEN_SUMMARY = 2
        private const val SEEN_ENCRYPTION = 4
        private const val SEEN_ALL = SEEN_VERSION or SEEN_SUMMARY or SEEN_ENCRYPTION

        private val LOCAL_VERSION_VALUE = byteArrayOf(ChannelManagement.LOCAL_VERSION.toByte())
        private val HEX = "0123456789ABCDEF".toCharArray()
    }
}
