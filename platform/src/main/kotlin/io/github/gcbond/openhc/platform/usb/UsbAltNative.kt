package io.github.gcbond.openhc.platform.usb

internal object UsbAltNative {
    private val loadFailure: String? = try {
        System.loadLibrary("openhc_usbalt")
        null
    } catch (e: LinkageError) {
        e.javaClass.simpleName
    } catch (e: SecurityException) {
        e.javaClass.simpleName
    }

    /** Null means JNI is unavailable; zero means success; a negative value is -errno. */
    fun setInterface(fd: Int, number: Int, alternate: Int, log: (String) -> Unit): Int? {
        loadFailure?.let {
            log("USBALT JNI unavailable: $it")
            return null
        }
        return try {
            setInterfaceNative(fd, number, alternate)
        } catch (e: LinkageError) {
            log("USBALT JNI unavailable: ${e.javaClass.simpleName}")
            null
        }
    }

    private external fun setInterfaceNative(fd: Int, number: Int, alternate: Int): Int
}
