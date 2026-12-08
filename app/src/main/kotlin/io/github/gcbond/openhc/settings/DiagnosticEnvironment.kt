package io.github.gcbond.openhc.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import io.github.gcbond.openhc.platform.usb.UsbDescriber
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 只观察车机系统通知；即使本次有线会话已销毁，同一进程仍可记录 USB 重新出现。 */
internal object DiagnosticEnvironment {
    private const val TAG = "OpenHC-Env"
    private val usbGeneration = MutableStateFlow(0L)
    val usbChanges = usbGeneration.asStateFlow()

    fun register(context: Context) {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        when (intent.action) {
                            UsbManager.ACTION_USB_DEVICE_ATTACHED -> usbEvent("attached", intent)
                            UsbManager.ACTION_USB_DEVICE_DETACHED -> usbEvent("detached", intent)
                            Intent.ACTION_SCREEN_ON -> DiagnosticLog.log(TAG, "car_screen=on")
                            Intent.ACTION_SCREEN_OFF -> DiagnosticLog.log(TAG, "car_screen=off")
                            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                                DiagnosticLog.refreshWallTimeZone()
                                val now = System.currentTimeMillis()
                                DiagnosticLog.log(TAG, "car_clock_changed epoch_ms=$now offset_ms=${java.util.TimeZone.getDefault().getOffset(now)}")
                            }
                        }
                    }
                },
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        } catch (e: RuntimeException) {
            DiagnosticLog.log(TAG, "系统事件观察不可用：${e.javaClass.simpleName}")
        }
    }

    private fun usbEvent(event: String, intent: Intent) {
        // Notify the home UI even if diagnostic logging is disabled. Consumers re-enumerate USB.
        usbGeneration.value += 1
        val detail = try {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (device == null) "missing_device" else
                "node=${device.deviceName} mode=${UsbDescriber.phoneMode(device)} vid=${device.vendorId} pid=${device.productId}"
        } catch (e: RuntimeException) {
            "unavailable=${e.javaClass.simpleName}"
        }
        DiagnosticLog.log(TAG, "usb_broadcast=$event $detail")
    }
}
