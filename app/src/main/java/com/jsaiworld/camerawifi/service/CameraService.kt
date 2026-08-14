package com.jsaiworld.camerawifi.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jsaiworld.camerawifi.MainActivity
import com.jsaiworld.camerawifi.R
import com.jsaiworld.camerawifi.api.SonyRestApi
import com.jsaiworld.camerawifi.model.DeviceProfile
import com.jsaiworld.camerawifi.utils.AppConfig
import com.jsaiworld.camerawifi.utils.KeyEventManager
import com.jsaiworld.camerawifi.utils.WifiDirectManager
import kotlinx.coroutines.*

class CameraService : Service() {

    companion object {
        private const val TAG = "CameraSvc"
        private const val CHANNEL_ID = "camera_wifi_channel"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_RELOAD = "ACTION_RELOAD"
    }

    private lateinit var wifiManager: WifiDirectManager
    private lateinit var keyManager: KeyEventManager
    private lateinit var activeProfile: DeviceProfile
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        activeProfile = AppConfig.getActiveProfile(this)
        wifiManager = WifiDirectManager(this, activeProfile)
        keyManager = KeyEventManager(this)
        SonyRestApi.setEndpoint(activeProfile.cameraIp, activeProfile.cameraPort)
        createNotificationChannel()
        Log.d(TAG, "Camera service created (profile=${activeProfile.name}, ip=${activeProfile.cameraIp}:${activeProfile.cameraPort})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RELOAD -> {
                Log.d(TAG, "ACTION_RELOAD received, re-applying active profile")
                applyActiveProfile()
                return START_STICKY
            }
        }
        startForeground(NOTIFICATION_ID, createNotification("Connecting..."))
        wifiManager.startMonitoring()
        setupKeyCallbacks()
        keyManager.startMonitoring(activeProfile.allBinds())
        observeWifiState()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 重新套用激活 profile：端点 + 物理键映射（用于 Setup 改配置后）。 */
    @Synchronized
    private fun applyActiveProfile() {
        activeProfile = AppConfig.getActiveProfile(this)
        wifiManager.setProfile(activeProfile)
        SonyRestApi.setEndpoint(activeProfile.cameraIp, activeProfile.cameraPort)
        // 重启按键监控以套用新的 binds
        keyManager.startMonitoring(activeProfile.allBinds())
        Log.d(TAG, "Applied profile=${activeProfile.name}, binds=${activeProfile.allBinds().size}")
    }

    private var lastConnectAttempt = 0L
    private var pendingFallback = false
    private var fallbackAt = 0L
    private fun observeWifiState() {
        serviceScope.launch {
            var lastText = ""
            while (isActive) {
                wifiManager.checkConnection()
                val state = wifiManager.connectionState.value
                val text = when (state) {
                    WifiDirectManager.ConnectionState.CONNECTED -> "Connected to camera"
                    WifiDirectManager.ConnectionState.CONNECTING -> "Connecting..."
                    WifiDirectManager.ConnectionState.DISCONNECTED -> "Disconnected"
                    WifiDirectManager.ConnectionState.ERROR -> "Connection error"
                }
                if (text != lastText) {
                    updateNotification(text)
                    lastText = text
                    Log.d(TAG, "WiFi state: $text")
                }
                // Auto (re)connect to the camera whenever we're not connected.
                if (state != WifiDirectManager.ConnectionState.CONNECTED) {
                    val now = System.currentTimeMillis()
                    if (now - lastConnectAttempt > 20000) {
                        lastConnectAttempt = now
                        pendingFallback = true
                        fallbackAt = now
                        serviceScope.launch(Dispatchers.IO) {
                            try {
                                withTimeout(8000) { wifiManager.connectToCamera() }
                                Log.d(TAG, "Auto-connect attempt done")
                            } catch (e: Exception) {
                                Log.w(TAG, "Auto-connect error: ${e.message}")
                            }
                        }
                    }
                    if (pendingFallback && now - fallbackAt > 12000) {
                        pendingFallback = false
                        wifiManager.restorePreviousNetwork()
                        Log.d(TAG, "Camera not available, restored fallback WiFi")
                    }
                } else {
                    pendingFallback = false
                }
                delay(3000)
            }
        }
    }

    private var lastShutterTs = 0L
    private fun setupKeyCallbacks() {
        keyManager.setShutterCallback { action ->
            serviceScope.launch(Dispatchers.IO) {
                if (!wifiManager.isConnected()) {
                    Log.w(TAG, "Not connected, ignoring shutter")
                    return@launch
                }
                if (action == "press") {
                    val now = System.currentTimeMillis()
                    if (now - lastShutterTs > 700) {
                        lastShutterTs = now
                        val r = SonyRestApi.actTakePicture()
                        Log.d(TAG, "Shutter: $r")
                    }
                }
            }
        }

        keyManager.setZoomCallback { direction ->
            serviceScope.launch(Dispatchers.IO) {
                if (!wifiManager.isConnected()) return@launch
                val r = SonyRestApi.actZoomPulse(direction)
                Log.d(TAG, "Zoom $direction: $r")
                if (!r.contains("error") && !r.contains("CONNECTION REFUSED")) {
                    sendBroadcast(Intent("com.jsaiworld.camerawifi.ZOOM_STEP").putExtra("direction", direction))
                }
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CameraWifi::WakeLock")
        wakeLock?.acquire()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Camera Remote WiFi", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Camera WiFi Remote")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_camera)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        keyManager.stopMonitoring()
        wifiManager.destroy()
        serviceScope.cancel()
        releaseWakeLock()
        Log.d(TAG, "Camera service destroyed")
    }
}
