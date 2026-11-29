package com.priyanshudeveloper.aod.phoenixengine.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.priyanshudeveloper.aod.AodActivity
import com.priyanshudeveloper.aod.MainActivity
import com.priyanshudeveloper.aod.R
import com.priyanshudeveloper.aod.phoenixengine.core.AodManager
import com.priyanshudeveloper.aod.phoenixengine.core.BatteryUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AodForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "aod_service_channel"
        private const val NOTIFICATION_ID = 1001
        var instance: AodForegroundService? = null
    }

    private var isReceiverRegistered = false
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var updateJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    AodManager.batteryInfo.value = BatteryUtils.getBatteryInfo(context, intent)
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    Toast.makeText(context, "Charger disconnected. AOD service stopped.", Toast.LENGTH_SHORT).show()
                    stopAppAndService()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    val powerManager = context.getSystemService(POWER_SERVICE) as? PowerManager
                    if (AodManager.shouldSuppressAodLaunch()) {
                        Log.d("AodForegroundService", "AOD launch suppressed: User recently pressed power button / dismissed AOD.")
                    } else if (powerManager?.isInteractive == true) {
                        Log.d("AodForegroundService", "AOD launch suppressed: Device screen is interactive.")
                    } else if (BatteryUtils.isPluggedIn(context)) {
                        launchAodActivity()
                    }
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    val powerManager = context.getSystemService(POWER_SERVICE) as? PowerManager
                    if (!AodManager.shouldSuppressAodLaunch() && powerManager?.isInteractive == false) {
                        launchAodActivity()
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            ContextCompat.registerReceiver(this, batteryReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            isReceiverRegistered = true
        } catch (e: Exception) {
            Log.e("AodForegroundService", "Error registering battery receiver", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BatteryUtils.isPluggedIn(this)) {
            Toast.makeText(this, "Please Connect Your Charger for AOD services", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (AodManager.serviceStartTimeMs == 0L) {
            AodManager.serviceStartTimeMs = System.currentTimeMillis()
            AodManager.initialServiceBatteryPercentage = BatteryUtils.getBatteryInfo(this).percentage
        }
        AodManager.isServiceRunning.value = true
        startBatteryUpdateTimer()

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        AodManager.isScreenSaverCycleActive = false
        AodManager.isFirstAodLaunch = true
        updateJob?.cancel()
        serviceScope.cancel()
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(batteryReceiver)
            } catch (e: Exception) {
                Log.e("AodForegroundService", "Error unregistering battery receiver", e)
            }
            isReceiverRegistered = false
        }
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Log.e("AodForegroundService", "Error releasing WakeLock on service destroy", e)
        }
        wakeLock = null

        AodManager.isServiceRunning.value = false
        AodManager.serviceStartTimeMs = 0L
        AodManager.initialServiceBatteryPercentage = -1
        AodManager.finishAodActivity()
    }

    private fun stopAppAndService() {
        AodManager.isServiceRunning.value = false
        AodManager.serviceStartTimeMs = 0L
        AodManager.initialServiceBatteryPercentage = -1
        AodManager.finishAodActivity()
        stopSelf()
    }

    private fun startBatteryUpdateTimer() {
        updateJob?.cancel()
        updateJob = serviceScope.launch {
            while (isActive) {
                AodManager.batteryInfo.value = BatteryUtils.getBatteryInfo(this@AodForegroundService)
                delay(1000L)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Always-On Display Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows Always-On Display battery info while charging"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Always-On Display Active")
            .setContentText("AOD service is monitoring charging status")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun launchAodActivity() {
        try {
            if (!BatteryUtils.isPluggedIn(this)) {
                Log.d("AodForegroundService", "Charger disconnected. Skipping AOD activity launch.")
                return
            }

            if (AodManager.shouldSuppressAodLaunch()) {
                Log.d("AodForegroundService", "AOD launch suppressed: User recently pressed power button / dismissed AOD.")
                return
            }

            val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
            if (powerManager?.isInteractive == true) {
                Log.d("AodForegroundService", "AOD launch suppressed: Device screen is interactive.")
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                Log.w("AodForegroundService", "Overlay permission not granted. Cannot launch AOD window.")
                return
            }
            if (wakeLock == null) {
                @Suppress("DEPRECATION")
                wakeLock = powerManager?.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "AOD:WakeLock"
                )
            }
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
                wakeLock?.acquire(3000L)
            } catch (e: Exception) {
                Log.e("AodForegroundService", "Failed to acquire WakeLock", e)
            }

            val aodIntent = Intent(this, AodActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(aodIntent)
        } catch (e: Exception) {
            Log.e("AodForegroundService", "Failed to launch AodActivity from background service", e)
        }
    }
}
