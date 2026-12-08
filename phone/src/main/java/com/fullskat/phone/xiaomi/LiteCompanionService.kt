package com.fullskat.phone.xiaomi

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * The system tells FullSkat when the associated Xiaomi watch comes into Bluetooth range (companion device presence,
 * Android 12+), and lets it start [LiteBridgeService] then, even with the app closed.
 */
@RequiresApi(Build.VERSION_CODES.S)
class LiteCompanionService : CompanionDeviceService() {
    // Both callbacks are deprecated on newer Android in favour of presence events, which still deliver these.
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onDeviceAppeared(address: String) = LiteBridgeService.start(this)

    @Suppress("OVERRIDE_DEPRECATION")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) = LiteBridgeService.start(this)
}
