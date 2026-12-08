package io.github.gcbond.openhc.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CivicWiredIdentityTest {
    private val paired = "02:11:22:33:44:55"
    private val manual = "02:22:33:44:55:66"
    private val generated = "02:33:44:55:66:77"
    private val system = "02:44:55:66:77:88"

    @Test fun pairedAddressIsStableAcrossSystemChanges() {
        val result = BluetoothAddressPolicy.chooseForWired(paired, manual, generated, { error("not needed") }) { error("not needed") }
        assertEquals(paired, result.address)
        assertEquals(BluetoothSource.PAIRED, result.source)
    }
    @Test fun generatedAddressSurvivesMissingBluetooth() {
        assertEquals(generated, BluetoothAddressPolicy.chooseForWired(null, null, generated, { null }) { error("not needed") }.address)
    }
    @Test fun manualThenSystemThenGenerator() {
        assertEquals(manual, BluetoothAddressPolicy.chooseForWired(null, manual, null, { system }) { generated }.address)
        assertEquals(system, BluetoothAddressPolicy.chooseForWired(null, null, null, { system }) { generated }.address)
        assertEquals(generated, BluetoothAddressPolicy.chooseForWired(null, null, null, { null }) { generated }.address)
    }
    @Test fun randomAddressIsLocalUnicast() {
        val value = BluetoothAddressPolicy.localUnicastAddress(ByteArray(6) { 0xff.toByte() })
        val first = value.take(2).toInt(16)
        assertTrue(first and 2 != 0)
        assertFalse(first and 1 != 0)
    }
    @Test fun wirelessDoesNotFallBackToWiredGeneratedAddress() {
        assertEquals(BluetoothSource.UNAVAILABLE, BluetoothAddressPolicy.chooseForWireless(null, null).source)
    }
}
