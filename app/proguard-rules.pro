# usbalt.c exports this JNI entry by class and method name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.gcbond.openhc.platform.usb.UsbAltNative {
    private native int setInterfaceNative(int, int, int);
}
