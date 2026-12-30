package org.autojs.autojs.runtime.api.modules.feature

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager

/**
 * Host-initiated App-channel connect: when the hid-host switches the
 * phone into AOA accessory mode (or the cable is replugged while in
 * accessory mode), Android delivers USB_ACCESSORY_ATTACHED matching
 * res/xml/accessory_filter.xml (manufacturer "hid-host", model
 * "aoa-hid"). If auto-connect is enabled in HID settings (default
 * on), the App channel opens immediately: the system permission
 * dialog appears the first time (user taps allow), and after
 * "default for this accessory" was ticked it connects silently.
 * Shares the one HID session slot with script hidEvent.init().
 */
class HidAccessoryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return
        HidConnectionManager.onAccessoryAttached(context.applicationContext)
    }
}
