package org.autojs.feature.cloud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot start for cloud control: after BOOT_COMPLETED (or the HTC /
 * Xiaomi QUICKBOOT variant), connect when the effective settings say
 * bootStart and the user has not manually disconnected.
 *
 * Android limits: an app that has never been launched since install
 * (or was force-stopped) does not receive BOOT_COMPLETED; the
 * settings page says so. Starting a foreground service from a boot
 * receiver is allowed (BOOT_COMPLETED is an FGS-start exemption);
 * CloudRuntime falls back to an in-process connection if the OEM
 * still denies it.
 */
class CloudBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            -> CloudRuntime.maybeBootStart(context.applicationContext)
        }
    }
}
