package com.fullskat.phone.xiaomi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The phone restarted, or FullSkat was updated (which ends its service): FullSkat Lite is served again without the app
 * being opened. Android allows a "connected device" service to start here, but not the microphone.
 */
class LiteStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) LiteBridgeService.start(context)
    }
}
