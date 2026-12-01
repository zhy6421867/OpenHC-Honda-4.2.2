#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

JNIEXPORT jint JNICALL
Java_io_github_gcbond_openhc_platform_usb_UsbAltNative_setInterfaceNative(
        JNIEnv *env, jobject instance, jint fd, jint interface_number, jint alternate_setting) {
    (void) env;
    (void) instance;
    if (fd < 0 || interface_number < 0 || interface_number > 255 ||
            alternate_setting < 0 || alternate_setting > 255) {
        return -EINVAL;
    }
    struct usbdevfs_setinterface setting = {
        .interface = (unsigned int) interface_number,
        .altsetting = (unsigned int) alternate_setting,
    };
    int result;
    do {
        result = ioctl(fd, USBDEVFS_SETINTERFACE, &setting);
    } while (result < 0 && errno == EINTR);
    // The descriptor belongs to UsbDeviceConnection; never close or retain it here.
    return result < 0 ? -errno : 0;
}
