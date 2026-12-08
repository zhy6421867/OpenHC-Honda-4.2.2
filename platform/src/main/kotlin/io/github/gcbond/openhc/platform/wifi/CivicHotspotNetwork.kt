package io.github.gcbond.openhc.platform.wifi

/** 附件热点和 OpenHC 内置 Root 热点约定的车机侧网卡与地址。这里只读网络状态。 */
object CivicHotspotNetwork {
    const val INTERFACE = "wlan0"
    const val IP = "192.168.42.1"

    fun hasAddress(): Boolean = IP in InterfaceAddresses.ipv4Snapshot()[INTERFACE].orEmpty()

    fun bssid(): String? = if (hasAddress()) MacText.of(InterfaceAddresses.hardwareAddress(INTERFACE)) else null
}
