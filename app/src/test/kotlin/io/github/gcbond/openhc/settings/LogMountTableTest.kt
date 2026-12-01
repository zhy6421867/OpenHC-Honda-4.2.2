package io.github.gcbond.openhc.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class LogMountTableTest {
    @Test
    fun legacyMountsFindUsbDiskWithoutReportingUsbBusOrInternalAliases() {
        val lines = sequenceOf(
            "/dev/block/vold/8:1 /mnt/usb_storage/USB_DISK0 vfat rw 0 0",
            "/dev/block/vold/8:2 /mnt/external exfat rw 0 0",
            "/dev/block/vold/179:1 /storage/sdcard1 vfat rw 0 0",
            "/dev/fuse /mnt/sdcard fuse rw 0 0",
            "/dev/fuse /storage/emulated/0 fuse rw 0 0",
            "none /proc/bus/usb usbfs rw 0 0",
        )
        assertEquals(listOf(
            LogMountTable.Mount("/mnt/usb_storage/USB_DISK0", LogMountTable.Kind.USB),
            LogMountTable.Mount("/mnt/external", LogMountTable.Kind.USB),
            LogMountTable.Mount("/storage/sdcard1", LogMountTable.Kind.SD),
        ), LogMountTable.parse(lines, false))
    }

    @Test
    fun mountInfoDecodesEscapedPathsAndRejectsMalformedRecords() {
        val lines = sequenceOf(
            """42 17 8:1 / /media/USB\040Stick rw shared:1 - vfat /dev/block/sda1 rw""",
            "43 17 0:9 / /storage/FE23-ABCD rw - fuse /dev/fuse rw",
            "43 17 8:1 / /storage/usb1 rw -",
        )
        assertEquals(listOf(
            LogMountTable.Mount("/media/USB Stick", LogMountTable.Kind.USB),
            LogMountTable.Mount("/storage/FE23-ABCD", LogMountTable.Kind.REMOVABLE),
        ), LogMountTable.parse(lines, true))
    }
}
