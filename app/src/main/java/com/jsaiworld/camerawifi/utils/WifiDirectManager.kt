package com.jsaiworld.camerawifi.utils

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.util.Log
import com.jsaiworld.camerawifi.model.DeviceProfile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.net.HttpURLConnection
import java.net.URL

/**
 * 相机 WiFi 连接管理。所有端点（SSID/密码/IP/端口/匹配串）来自激活的 DeviceProfile，
 * 不再写死，从而支持不同相机 / 不同设备配对。
 */
class WifiDirectManager(private val context: Context, private var profile: DeviceProfile) {

    companion object {
        private const val TAG = "WifiDirectMgr"
    }

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState

    enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    // 防止 Android 在相机 WiFi 上掉线：周期性 HTTP 心跳
    private var keepAliveJob: kotlinx.coroutines.Job? = null

    /** 切换激活 profile（如 Setup 里改了配置后重新连接） */
    fun setProfile(p: DeviceProfile) { profile = p }

    fun getCameraIp(): String = profile.cameraIp
    fun getCameraPort(): Int = profile.cameraPort
    fun isConnected(): Boolean = _connectionState.value == ConnectionState.CONNECTED

    @SuppressLint("MissingPermission")
    fun startMonitoring() { checkConnection() }

    @SuppressLint("MissingPermission")
    fun checkConnection() {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ssid = wm.connectionInfo?.ssid?.replace("\"", "") ?: ""
        Log.d(TAG, "WiFi SSID: $ssid (match=${profile.ssidMatch})")

        val wasConnected = _connectionState.value == ConnectionState.CONNECTED
        _connectionState.value = if (ssid.contains(profile.ssidMatch, ignoreCase = true))
            ConnectionState.CONNECTED else ConnectionState.DISCONNECTED

        if (_connectionState.value == ConnectionState.CONNECTED && !wasConnected) {
            startKeepAlive()
        } else if (_connectionState.value == ConnectionState.DISCONNECTED) {
            stopKeepAlive()
        }
    }

    private fun startKeepAlive() {
        stopKeepAlive()
        keepAliveJob = CoroutineScope(Dispatchers.IO).launch {
            Log.d(TAG, "Keep-alive started")
            while (true) {
                try {
                    val url = URL("http://${profile.cameraIp}:${profile.cameraPort}/sony/camera")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.doOutput = true
                    conn.connectTimeout = 2000
                    conn.readTimeout = 2000
                    conn.outputStream.write("""{"method":"getVersions","params":[],"id":1}""".toByteArray())
                    val code = conn.responseCode
                    conn.disconnect()
                    Log.d(TAG, "Keep-alive ping: $code")
                } catch (e: Exception) {
                    Log.d(TAG, "Keep-alive failed: ${e.message}")
                }
                delay(5000)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    @SuppressLint("MissingPermission")
    fun connectToCamera(): Boolean {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ssid = wm.connectionInfo?.ssid?.replace("\"", "") ?: ""

        if (ssid.contains(profile.ssidMatch, ignoreCase = true)) {
            _connectionState.value = ConnectionState.CONNECTED
            startKeepAlive()
            return true
        }

        _connectionState.value = ConnectionState.CONNECTING

        @Suppress("DEPRECATION")
        val configs = wm.configuredNetworks
        for (c in configs) {
            if (c.SSID?.contains(profile.ssidMatch, ignoreCase = true) == true) {
                wm.disconnect()
                wm.enableNetwork(c.networkId, true)
                wm.reconnect()
                Log.d(TAG, "Enabled existing network ${c.networkId}")
                return true
            }
        }

        // Add new network
        val config = android.net.wifi.WifiConfiguration().apply {
            SSID = "\"${profile.cameraSsid}\""
            preSharedKey = "\"${profile.cameraPwd}\""
            allowedProtocols.set(android.net.wifi.WifiConfiguration.Protocol.RSN)
            allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.WPA_PSK)
            allowedPairwiseCiphers.set(android.net.wifi.WifiConfiguration.PairwiseCipher.CCMP)
            allowedGroupCiphers.set(android.net.wifi.WifiConfiguration.GroupCipher.CCMP)
        }

        @Suppress("DEPRECATION")
        val netId = wm.addNetwork(config)
        if (netId != -1) {
            wm.disconnect()
            wm.enableNetwork(netId, true)
            wm.reconnect()
            Log.d(TAG, "Added and enabled network $netId")
            return true
        }

        _connectionState.value = ConnectionState.ERROR
        return false
    }

    fun destroy() { stopKeepAlive() }

    /** 切回非相机网络（如 Mike54188），避免相机关闭后手表没网。 */
    @SuppressLint("MissingPermission")
    fun restorePreviousNetwork() {
        try {
            @Suppress("DEPRECATION")
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val configs = wm.configuredNetworks
            for (c in configs) {
                if (c.SSID?.contains(profile.ssidMatch, ignoreCase = true) != true) {
                    wm.enableNetwork(c.networkId, true)
                    wm.reconnect()
                    Log.d(TAG, "Restored previous network ${c.SSID}")
                    return
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "restorePreviousNetwork failed: ${e.message}")
        }
    }
}
