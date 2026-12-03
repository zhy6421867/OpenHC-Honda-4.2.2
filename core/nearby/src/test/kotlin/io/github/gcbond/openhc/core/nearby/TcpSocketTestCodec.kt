package io.github.gcbond.openhc.core.nearby

import io.github.gcbond.openhc.core.common.ByteReader
import io.github.gcbond.openhc.core.common.ByteWriter

internal data class TcpSocketResponse(
    val status: Int, val port: Int, val channel: Int, val businessId: Int,
    val tag: ByteArray, val protocol: Int,
)

internal fun SocketMessages.parseResponse(value: ByteArray): TcpSocketResponse {
    val r = ByteReader(value)
    val response = TcpSocketResponse(r.ea(), r.ea(), r.ea(), r.ea(), r.bytes(r.ea()), r.ea())
    check(r.remaining == 0) { "TCP 应答末尾有额外的字节" }
    return response
}

internal fun SocketMessages.encodeRequest(request: SocketMessages.Request): ByteArray {
    val w = ByteWriter().ea(request.channel).ea(request.businessId)
        .ea(request.tag.size).bytes(request.tag).ea(request.protocol)
    request.uuid?.let { w.ea(it.size).bytes(it) }
    return w.toByteArray()
}
