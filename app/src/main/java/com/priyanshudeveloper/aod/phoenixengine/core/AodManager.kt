package com.priyanshudeveloper.aod.phoenixengine.core

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.priyanshudeveloper.aod.phoenixengine.model.BatteryInfo
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.ref.WeakReference

object AodManager {
    val isServiceRunning = MutableStateFlow(value = false)
    val batteryInfo = MutableStateFlow(BatteryInfo())
    var serviceStartTimeMs: Long = 0L
    var initialServiceBatteryPercentage: Int = -1
    var isFirstAodLaunch: Boolean = true
    var isScreenSaverCycleActive: Boolean = false
    private var aodActivityRef: WeakReference<Activity>? = null

    var lastUserDismissTimeMs: Long = 0L

    fun onUserDismissedAod() {
        lastUserDismissTimeMs = System.currentTimeMillis()
    }

    fun shouldSuppressAodLaunch(): Boolean {
        val now = System.currentTimeMillis()
        return (now - lastUserDismissTimeMs) < 3000L
    }

    fun setAodActivity(activity: Activity?) {
        aodActivityRef = activity?.let { WeakReference(it) }
    }

    fun finishAodActivity() {
        val activity = aodActivityRef?.get()
        aodActivityRef = null
        activity?.let { act ->
            Handler(Looper.getMainLooper()).post {
                try {
                    if (!act.isFinishing && !act.isDestroyed) {
                        act.finish()
                    }
                } catch (e: Exception) {
                    Log.e("AodManager", "Error finishing AodActivity safely", e)
                }
            }
        }
    }
}
