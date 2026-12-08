package io.github.gcbond.openhc.platform.usb

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsbRawDescriptorsTest {
    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()
    private fun iface(number: Int, alternate: Int, count: Int, cls: Int) =
        bytes(9, 4, number, alternate, count, cls, if (cls == 2) 13 else 0, 0, 0)
    private fun endpoint(address: Int, type: Int, size: Int) = bytes(7, 5, address, type, size and 255, size shr 8, 0)
    private fun configuration(vararg descriptors: ByteArray): ByteArray {
        val payload = descriptors.fold(byteArrayOf()) { all, part -> all + part }
        val length = 9 + payload.size
        return bytes(9, 2, length and 255, length shr 8, 2, 1, 0, 128, 50) + payload
    }

    private val controlEndpoint = UsbEndpointDescription(0, 0x83, 3, 16)
    private val endpoints = listOf(UsbEndpointDescription(0, 0x81, 2, 512), UsbEndpointDescription(1, 0x02, 2, 512))
    private val device = UsbDeviceDescription(0x12d1, 0x5000, 0, listOf(
        UsbInterfaceDescription(0, 3, 0, 2, 13, 0, listOf(controlEndpoint)),
        UsbInterfaceDescription(1, 7, 0, 10, 0, 0, emptyList()),
        UsbInterfaceDescription(2, 7, 0, 10, 0, 0, endpoints),
    ))
    private fun descriptors(activeAlternate: Int = 1) = configuration(
        iface(3, 0, 1, 2), endpoint(0x83, 3, 16),
        iface(7, 0, 0, 10), bytes(4, 0x24, 0, 0),
        iface(7, activeAlternate, 2, 10), endpoint(0x81, 2, 512), endpoint(0x02, 2, 512),
    )

    @Test fun resolvesAlternateAndInterfaceNumberInsteadOfListIndex() {
        val resolved = UsbRawDescriptors.resolve(device, descriptors(activeAlternate = 3))
        assertEquals(listOf(0, 0, 3), resolved.interfaces.map { it.alternateSetting })
        val selection = NcmInterfaces.select(resolved)!!
        assertEquals(7, selection.dataActive.id)
        assertEquals(3, selection.dataActive.alternateSetting)
        assertEquals(0, selection.dataIdle!!.alternateSetting)
        assertEquals(2, selection.dataActive.index)
    }

    @Test fun matchesByEndpointIdentityNotDescriptorOrdering() {
        val reordered = device.copy(interfaces = listOf(device.interfaces[2], device.interfaces[0], device.interfaces[1]))
        assertEquals(listOf(1, 0, 0), UsbRawDescriptors.resolve(reordered, descriptors()).interfaces.map { it.alternateSetting })
    }

    @Test fun onlyAcceptsPacketFilterCapabilityFromNcmControlFunctionalDescriptor() {
        fun resolve(controlDescriptor: ByteArray): UsbDeviceDescription = UsbRawDescriptors.resolve(device, configuration(
            iface(3, 0, 1, 2), controlDescriptor, endpoint(0x83, 3, 16),
            iface(7, 0, 0, 10), bytes(6, 0x24, 0x1a, 0, 1, 1),
            iface(7, 1, 2, 10), endpoint(0x81, 2, 512), endpoint(0x02, 2, 512),
        ))
        val supported = resolve(bytes(6, 0x24, 0x1a, 0, 1, 0x03))
        assertTrue(supported.interfaces.first().ncmPacketFilter)
        assertFalse(supported.interfaces[1].ncmPacketFilter)
        assertFalse(resolve(bytes(6, 0x24, 0x1a, 0, 1, 0x02)).interfaces.first().ncmPacketFilter)
        assertFalse(resolve(bytes(5, 0x24, 0x1a, 0, 1)).interfaces.first().ncmPacketFilter)
        assertFalse(resolve(bytes(6, 0x24, 0x1b, 0, 1, 1)).interfaces.first().ncmPacketFilter)
    }

    @Test fun doesNotMergeDifferentUsbConfigurations() {
        assertEquals(1, UsbRawDescriptors.resolve(device, descriptors() + descriptors(3)).interfaces.last().alternateSetting)
    }

    @Test fun rejectsTruncatedAndZeroLengthDescriptors() {
        for (raw in listOf(byteArrayOf(), bytes(0, 4), bytes(9), bytes(9, 4, 7), descriptors().dropLast(1).toByteArray())) {
            assertFailsWith<IOException> { UsbRawDescriptors.resolve(device, raw) }
        }
    }

    @Test fun rejectsMissingAndAmbiguousAlternateSettings() {
        val missing = device.copy(interfaces = device.interfaces.map { if (it.id == 7) it.copy(id = 8) else it })
        assertFailsWith<IOException> { UsbRawDescriptors.resolve(missing, descriptors()) }
        val ambiguous = configuration(
            iface(3, 0, 1, 2), endpoint(0x83, 3, 16), iface(7, 0, 0, 10),
            iface(7, 1, 2, 10), endpoint(0x81, 2, 512), endpoint(0x02, 2, 512),
            iface(7, 2, 2, 10), endpoint(0x81, 2, 512), endpoint(0x02, 2, 512),
        )
        assertFailsWith<IOException> { UsbRawDescriptors.resolve(device, ambiguous) }
    }

    @Test fun rejectsIncompleteEndpointSets() {
        val incomplete = configuration(iface(7, 1, 2, 10), endpoint(0x81, 2, 512))
        assertFailsWith<IOException> { UsbRawDescriptors.resolve(device, incomplete) }
    }

    @Test fun acceptsGenuineActiveAlternateZero() {
        val activeOnly = device.copy(interfaces = listOf(device.interfaces[2]))
        val raw = configuration(iface(7, 0, 2, 10), endpoint(0x81, 2, 512), endpoint(0x02, 2, 512))
        assertEquals(0, UsbRawDescriptors.resolve(activeOnly, raw).interfaces.single().alternateSetting)
    }
}
