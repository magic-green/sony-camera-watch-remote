package com.jsaiworld.camerawifi.api

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

object SonyRestApi {
    private const val TAG = "SonyApi"
    // 端点来自激活的 DeviceProfile，可运行时更新（不再写死）
    private var cameraIp = "192.168.122.1"
    private var cameraPort = 10000
    private const val CONNECT_TIMEOUT = 3000
    private const val READ_TIMEOUT = 5000

    fun setEndpoint(ip: String, port: Int) {
        cameraIp = ip
        cameraPort = port
        Log.d(TAG, "Endpoint set to http://$cameraIp:$cameraPort")
    }

    fun testConnection(): String {
        return try {
            val resp = SonyRestApi.sendCommand("getVersions")
            "API OK: $resp"
        } catch (e: Exception) {
            "API ERROR: ${e.message}"
        }
    }

    fun actHalfPressShutter(): String = sendCommand("actHalfPressShutter")
    fun cancelHalfPressShutter(): String = sendCommand("cancelHalfPressShutter")
    fun actTakePicture(): String = sendCommand("actTakePicture")

    // 变焦：Sony Camera Remote API 的 actZoom 参数为 [direction, movement]
    // direction = "in" | "out"；movement = "start" | "stop" | "1shot" | "2shot" ...
    // 注意："1" 不是合法 movement，相机会返回 error → 变焦失效。必须用 start/stop。
    fun actZoomStart(direction: String): String =
        sendCommand("actZoom", JSONArray().apply { put(direction); put("start") })

    fun actZoomStop(direction: String): String =
        sendCommand("actZoom", JSONArray().apply { put(direction); put("stop") })

    // 单次短促变焦（按下开始 → 持续 durationMs → 停止），用于屏幕按钮点按 / 指纹滑动
    fun actZoomPulse(direction: String, durationMs: Long = 400): String {
        val start = actZoomStart(direction)
        try { Thread.sleep(durationMs) } catch (_: InterruptedException) {}
        val stop = actZoomStop(direction)
        return "$start | $stop"
    }

    // 兼容旧调用：默认按 start 发起连续变焦（需配合 actZoomStop 停止）
    fun actZoom(direction: String, speed: String = "start"): String =
        sendCommand("actZoom", JSONArray().apply { put(direction); put(speed) })

    @Deprecated("Sony API 无 stopZoom 方法，停止变焦请用 actZoomStop")
    fun actStopZoom(direction: String): String = actZoomStop(direction)

    fun getEvent(): String = sendCommand("getEvent", JSONArray().apply { put(false) })
    fun getVersions(): String = sendCommand("getVersions")
    fun getAvailableApiList(): String = sendCommand("getAvailableApiList")

    // 曝光参数（状态显示用，可能某些模式返回 error）
    fun getFNumber(): String = sendCommand("getFNumber")
    fun getShutterSpeed(): String = sendCommand("getShutterSpeed")
    fun getIsoSpeedRate(): String = sendCommand("getIsoSpeedRate")
    fun getExposureMode(): String = sendCommand("getExposureMode")
    fun getFlashMode(): String = sendCommand("getFlashMode")

    // 取相机真实变焦位置：解析 getEvent 返回的 zoomInformation.current
    // （通常为整数位置，某些机型为含 zoomPosition 的对象；找不到返回 "--"）
    fun getZoomPosition(): String {
        return try {
            val resp = getEvent()
            val jsonStr = resp.substringAfter("200: ").trim()
            if (!jsonStr.startsWith("{")) return "--"
            val json = JSONObject(jsonStr)
            val result = json.optJSONArray("result") ?: return "--"
            if (result.length() == 0) return "--"
            val arr = result.getJSONArray(0)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("type") == "zoomInformation") {
                    val c = o.opt("current")
                    val pos = when (c) {
                        is Number -> c.toInt()
                        is JSONObject -> c.optInt("zoomPosition", -1)
                        else -> -1
                    }
                    return if (pos >= 0) pos.toString() else "--"
                }
            }
            "--"
        } catch (e: Exception) {
            "--"
        }
    }
    
    fun startLiveview(): String = sendCommand("startLiveview")
    fun stopLiveview(): String = sendCommand("stopLiveview")
    
    fun startLiveviewWithSize(width: Int = 640, height: Int = 480): String {
        return sendCommand("startLiveviewWithSize", JSONArray().apply {
            put(JSONObject().apply {
                put("type", "liveview")
                put("size", "${width}x${height}")
            })
        })
    }

    private fun sendCommand(method: String, params: JSONArray = JSONArray()): String {
        return try {
            sendToUrl("http://$cameraIp:$cameraPort/sony/camera", method, params) ?: "$method -> CONNECTION REFUSED"
        } catch (e: Exception) {
            "$method -> ERROR: ${e.message}"
        }
    }
    
    private fun sendToUrl(urlStr: String, method: String, params: JSONArray): String? {
        return try {
            val url = URL(urlStr)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.connectTimeout = CONNECT_TIMEOUT
            conn.readTimeout = READ_TIMEOUT

            val body = JSONObject().apply {
                put("method", method)
                put("params", params)
                put("id", (System.currentTimeMillis() % 10000).toInt())
                put("version", "1.0")
            }

            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

            val code = conn.responseCode
            val resp = if (code == 200) {
                BufferedReader(InputStreamReader(conn.inputStream)).readText()
            } else "HTTP $code"
            conn.disconnect()

            Log.d(TAG, "$method: $code")
            "$method -> $code: $resp"
        } catch (e: ConnectException) {
            Log.e(TAG, "$method: connection refused", e)
            "$method -> CONNECTION REFUSED"
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "$method: timeout", e)
            "$method -> TIMEOUT"
        } catch (e: Exception) {
            Log.e(TAG, "$method failed", e)
            "$method -> ERROR: ${e.message}"
        }
    }
}
