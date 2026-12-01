package io.github.gcbond.openhc.platform.usb

/** Kept Android-free so fallback/error policy can be regression-tested on the JVM. */
internal object UsbAltSwitch {
    fun switch(
        number: Int,
        alternate: Int,
        kernelSwitch: () -> Int?,
        controlSwitch: () -> Boolean,
        log: (String) -> Unit,
    ): Boolean {
        val result = kernelSwitch()
        if (result != null) {
            log("USBALT ioctl USBDEVFS_SETINTERFACE interface=$number alternate=$alternate result=$result errno=${if (result < 0) -result else 0}")
            return result == 0
        }
        log("USBALT fallback SET_INTERFACE: 内核端点表可能未更新；interface=$number alternate=$alternate")
        return controlSwitch().also { log("USBALT fallback success=$it") }
    }
}
