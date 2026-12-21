package org.autojs.feature.hid

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android glue for [UsbHidTransport]: find the AOA accessory the Ubuntu
 * host enumerated as ([UsbHidTransport.ACCESSORY_MANUFACTURER] /
 * [UsbHidTransport.ACCESSORY_MODEL]), ask the user for permission if
 * needed, and open its bulk stream.
 *
 * Deliberately NOT done here:
 * - Switching the phone into accessory mode. Only the USB host can do
 *   that (ACCESSORY_START), and it can drop ADB, so it must never happen
 *   unattended; the host operator runs `cli.py serve-usb` with the phone
 *   in hand. If no accessory is present this fails readably with
 *   HID_USB_NOT_FOUND instead of trying to force anything.
 * - Auto-launch on attach (USB_ACCESSORY_ATTACHED intent-filter +
 *   accessory_filter.xml). Scripts connect explicitly via
 *   hidEvent.init({transport:"usb"}); attach auto-launch is a packaging
 *   decision for later (it needs a manifest entry in the app module).
 */
class UsbAccessoryChannelOpener(
    context: Context,
    private val manufacturer: String = UsbHidTransport.ACCESSORY_MANUFACTURER,
    private val model: String = UsbHidTransport.ACCESSORY_MODEL,
) : HidByteChannelOpener {

    private val appContext: Context = context.applicationContext

    override fun open(timeoutMs: Long): HidByteChannel {
        val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: throw HidChannelException(
                "HID_USB_UNSUPPORTED",
                "UsbManager is not available on this device",
            )
        val accessories = usbManager.accessoryList
        if (accessories.isNullOrEmpty()) {
            throw HidChannelException(
                "HID_USB_NOT_FOUND",
                "no USB accessory attached; connect the phone to the Ubuntu " +
                    "host and start hid-host serve-usb there first (the host " +
                    "switches the phone into AOA accessory mode)",
            )
        }
        val accessory = accessories.firstOrNull {
            it.manufacturer == manufacturer && it.model == model
        } ?: throw HidChannelException(
            "HID_USB_NOT_FOUND",
            "attached USB accessory is not the HID host " +
                "(expected manufacturer=$manufacturer model=$model, found " +
                accessories.joinToString { "${it.manufacturer}/${it.model}" } + ")",
        )
        if (!usbManager.hasPermission(accessory)) {
            requestPermission(usbManager, accessory, timeoutMs)
        }
        val descriptor = usbManager.openAccessory(accessory)
            ?: throw HidChannelException(
                "HID_USB_OPEN_FAILED",
                "UsbManager.openAccessory returned null for " +
                    "${accessory.manufacturer}/${accessory.model}",
            )
        return AccessoryChannel(descriptor)
    }

    /**
     * Block the calling (script) thread until the system permission dialog
     * is answered or [timeoutMs] passes. The receiver is registered only
     * for this request and always unregistered again.
     */
    private fun requestPermission(
        usbManager: UsbManager,
        accessory: UsbAccessory,
        timeoutMs: Long,
    ) {
        val action = appContext.packageName + ".USB_ACCESSORY_PERMISSION"
        val latch = CountDownLatch(1)
        var granted = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != action) return
                granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                latch.countDown()
            }
        }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
        try {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                0,
                Intent(action).setPackage(appContext.packageName),
                flags,
            )
            usbManager.requestPermission(accessory, pendingIntent)
            val answered = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!answered) {
                throw HidChannelException(
                    "HID_USB_PERMISSION_TIMEOUT",
                    "USB accessory permission dialog was not answered within ${timeoutMs}ms",
                )
            }
            if (!granted) {
                throw HidChannelException(
                    "HID_USB_PERMISSION_DENIED",
                    "user denied USB accessory permission for " +
                        "${accessory.manufacturer}/${accessory.model}",
                )
            }
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    private class AccessoryChannel(
        private val descriptor: ParcelFileDescriptor,
    ) : HidByteChannel {
        override val input: InputStream = FileInputStream(descriptor.fileDescriptor)
        override val output: OutputStream = FileOutputStream(descriptor.fileDescriptor)

        override fun close() {
            // Closing the descriptor ends both streams; close streams first
            // so a blocked reader wakes up with an error instead of hanging.
            runCatching { input.close() }
            runCatching { output.close() }
            runCatching { descriptor.close() }
        }
    }
}
