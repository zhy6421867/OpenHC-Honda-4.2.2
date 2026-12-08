package io.github.gcbond.openhc.platform.usb

import java.io.IOException

/** Resolve pre-API-21 alternate settings from descriptors, not interface list indexes. */
internal object UsbRawDescriptors {
    private data class RawInterface(
        val number: Int,
        val alternate: Int,
        val endpointCount: Int,
        val cls: Int,
        val subclass: Int,
        val protocol: Int,
        val endpoints: MutableList<UsbEndpointDescription> = ArrayList(),
        var ncmPacketFilter: Boolean = false,
    )

    fun resolve(device: UsbDeviceDescription, raw: ByteArray): UsbDeviceDescription {
        val interfaces = parse(raw)
        return device.copy(interfaces = device.interfaces.map { iface ->
            val matches = interfaces.filter { candidate ->
                candidate.number == iface.id && candidate.cls == iface.interfaceClass &&
                    candidate.subclass == iface.interfaceSubclass && candidate.protocol == iface.interfaceProtocol &&
                    candidate.endpoints.size == iface.endpoints.size &&
                    candidate.endpoints.all { endpoint ->
                        iface.endpoints.any {
                            it.address == endpoint.address && it.type == endpoint.type && it.maxPacketSize == endpoint.maxPacketSize
                        }
                    }
            }.distinctBy { it.alternate }
            if (matches.size != 1) {
                throw IOException("USBALT cannot resolve interface ${iface.id}, index ${iface.index}: candidates=${matches.map { it.alternate }}")
            }
            val match = matches.single()
            iface.copy(alternateSetting = match.alternate, ncmPacketFilter = match.ncmPacketFilter)
        })
    }

    private fun parse(raw: ByteArray): List<RawInterface> {
        val interfaces = ArrayList<RawInterface>()
        var current: RawInterface? = null
        var offset = 0
        var configurationCount = 0
        var configurationEnd: Int? = null
        fun u8(index: Int) = raw[index].toInt() and 0xff
        fun finishInterface() {
            current?.let {
                if (it.endpointCount != it.endpoints.size) throw IOException("USBALT incomplete endpoint descriptors")
            }
        }
        while (offset < raw.size) {
            if (configurationEnd == offset) break
            if (offset + 2 > raw.size) throw IOException("USBALT truncated descriptor header")
            val length = u8(offset)
            val type = u8(offset + 1)
            if (length < 2 || length > raw.size - offset) throw IOException("USBALT invalid descriptor length at $offset")
            if (configurationEnd?.let { offset + length > it } == true) throw IOException("USBALT descriptor crosses configuration")
            when (type) {
                2 -> {
                    if (length < 9) throw IOException("USBALT short configuration descriptor")
                    if (++configurationCount > 1) break
                    val total = u8(offset + 2) or (u8(offset + 3) shl 8)
                    if (total < length || total > raw.size - offset) throw IOException("USBALT truncated configuration")
                    configurationEnd = offset + total
                }
                4 -> {
                    if (length < 9) throw IOException("USBALT short interface descriptor")
                    finishInterface()
                    val next = RawInterface(u8(offset + 2), u8(offset + 3), u8(offset + 4), u8(offset + 5), u8(offset + 6), u8(offset + 7))
                    current = next
                    interfaces += next
                }
                5 -> {
                    if (length < 7) throw IOException("USBALT short endpoint descriptor")
                    val iface = current ?: throw IOException("USBALT endpoint without interface")
                    iface.endpoints += UsbEndpointDescription(
                        iface.endpoints.size, u8(offset + 2), u8(offset + 3) and 3,
                        u8(offset + 4) or (u8(offset + 5) shl 8),
                    )
                }
                0x24 -> { // Class-specific interface descriptor, NCM Functional Descriptor (6 bytes).
                    current?.let { iface ->
                        if (iface.cls == 2 && iface.subclass == 13 && length >= 6 &&
                            u8(offset + 2) == CdcNcm.FUNCTIONAL_DESCRIPTOR_SUBTYPE
                        ) {
                            iface.ncmPacketFilter = u8(offset + 5) and CdcNcm.CAP_ETHERNET_PACKET_FILTER != 0
                        }
                    }
                }
            }
            offset += length
        }
        finishInterface()
        if (interfaces.isEmpty()) throw IOException("USBALT raw descriptors contain no interfaces")
        return interfaces
    }
}
