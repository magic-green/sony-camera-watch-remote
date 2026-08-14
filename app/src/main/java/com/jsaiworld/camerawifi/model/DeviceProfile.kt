package com.jsaiworld.camerawifi.model

import org.json.JSONArray
import org.json.JSONObject

// Linux input event 类型
const val EV_KEY = 1
const val EV_REL = 2
const val EV_ABS = 3

/**
 * 一个物理输入绑定：把某个输入设备上的某个事件映射到某个功能。
 *
 * @param function    功能名："shutter"（快门）或 "zoom"（变焦）
 * @param deviceNode  设备节点绝对路径，如 "/dev/input/event6"
 * @param deviceName  设备可读名（仅用于显示），如 "gpio-keys"
 * @param eventType   事件类型：EV_KEY=1 / EV_REL=2 / EV_ABS=3
 * @param eventCode   事件码：KEY_F9=67、ABS_Y=1、REL_WHEEL=8 等
 * @param absThreshold ABS/REL 触发阈值（增量绝对值），默认 8
 * @param fixedDirection 当 eventType==EV_KEY 用作变焦时，每次按下的固定方向："in" / "out"
 * @param invertZoom  ABS/REL 滑动时是否反转方向（delta>0 视为 out 还是 in）
 */
data class InputBind(
    val function: String,
    val deviceNode: String,
    val deviceName: String,
    val eventType: Int,
    val eventCode: Int,
    val absThreshold: Int = 8,
    val fixedDirection: String = "out",
    val invertZoom: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("function", function)
        put("deviceNode", deviceNode)
        put("deviceName", deviceName)
        put("eventType", eventType)
        put("eventCode", eventCode)
        put("absThreshold", absThreshold)
        put("fixedDirection", fixedDirection)
        put("invertZoom", invertZoom)
    }

    companion object {
        fun fromJson(o: JSONObject): InputBind = InputBind(
            function = o.optString("function", "shutter"),
            deviceNode = o.optString("deviceNode", ""),
            deviceName = o.optString("deviceName", ""),
            eventType = o.optInt("eventType", EV_KEY),
            eventCode = o.optInt("eventCode", 0),
            absThreshold = o.optInt("absThreshold", 8),
            fixedDirection = o.optString("fixedDirection", "out"),
            invertZoom = o.optBoolean("invertZoom", false)
        )
    }
}

/**
 * 一套完整设备配对：相机连接参数 + 物理按键映射。
 * 用户可以存多套（自己一块表 + 给别人配的表/相机），App 启动时读取“激活”那套。
 */
data class DeviceProfile(
    val id: String,
    val name: String,
    val cameraSsid: String,
    val cameraPwd: String,
    val cameraIp: String = "192.168.122.1",
    val cameraPort: Int = 10000,
    val ssidMatch: String = "ILCE",
    val shutterBind: InputBind?,
    val zoomBind: InputBind?,
    val zoomBinds: List<InputBind> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("cameraSsid", cameraSsid)
        put("cameraPwd", cameraPwd)
        put("cameraIp", cameraIp)
        put("cameraPort", cameraPort)
        put("ssidMatch", ssidMatch)
        put("shutterBind", shutterBind?.toJson())
        put("zoomBind", zoomBind?.toJson())
        val zb = JSONArray()
        zoomBinds.forEach { zb.put(it.toJson()) }
        put("zoomBinds", zb)
    }

    /** 合并所有非空绑定，供 KeyEventManager 启动监控用 */
    fun allBinds(): List<InputBind> {
        val list = mutableListOf<InputBind>()
        shutterBind?.let { list.add(it) }
        zoomBind?.let { list.add(it) }
        list.addAll(zoomBinds)
        return list
    }

    companion object {
        /** 当前这块手表的默认配置（保持老体验不变） */
        fun defaultA6100(): DeviceProfile = DeviceProfile(
            id = "default_a6100",
            name = "Sony A6100 (this watch)",
            cameraSsid = "DIRECT-0qE1:ILCE-6100",
            cameraPwd = "3KG3t7di",
            cameraIp = "192.168.122.1",
            cameraPort = 10000,
            ssidMatch = "ILCE",
            shutterBind = InputBind(
                function = "shutter",
                deviceNode = "/dev/input/event6",
                deviceName = "gpio-keys",
                eventType = EV_KEY,
                eventCode = 67 // KEY_F9
            ),
            zoomBind = null,
            // madev 是四向方向键（D-pad 式离散脉冲：0->1->0，value 仅 0/1）。
            // ABS_Y 上升沿 -> 放大(in)，ABS_X 上升沿 -> 缩小(out)。
            // absThreshold=0 表示离散边沿触发模式（见 KeyEventManager）。
            zoomBinds = listOf(
                InputBind(
                    function = "zoom",
                    deviceNode = "/dev/input/event1",
                    deviceName = "madev",
                    eventType = EV_ABS,
                    eventCode = 1, // ABS_Y -> 放大
                    absThreshold = 0,
                    fixedDirection = "in"
                ),
                InputBind(
                    function = "zoom",
                    deviceNode = "/dev/input/event1",
                    deviceName = "madev",
                    eventType = EV_ABS,
                    eventCode = 0, // ABS_X -> 缩小
                    absThreshold = 0,
                    fixedDirection = "out"
                )
            )
        )

        fun fromJson(o: JSONObject): DeviceProfile {
            val shutter = if (o.has("shutterBind") && !o.isNull("shutterBind"))
                InputBind.fromJson(o.getJSONObject("shutterBind")) else null
            val zoom = if (o.has("zoomBind") && !o.isNull("zoomBind"))
                InputBind.fromJson(o.getJSONObject("zoomBind")) else null
            val zoomList = if (o.has("zoomBinds") && !o.isNull("zoomBinds")) {
                val arr = o.getJSONArray("zoomBinds")
                (0 until arr.length()).map { InputBind.fromJson(arr.getJSONObject(it)) }
            } else listOfNotNull(zoom)
            return DeviceProfile(
                id = o.optString("id", "p_${System.currentTimeMillis()}"),
                name = o.optString("name", "Profile"),
                cameraSsid = o.optString("cameraSsid", ""),
                cameraPwd = o.optString("cameraPwd", ""),
                cameraIp = o.optString("cameraIp", "192.168.122.1"),
                cameraPort = o.optInt("cameraPort", 10000),
                ssidMatch = o.optString("ssidMatch", "ILCE"),
                shutterBind = shutter,
                zoomBind = zoom,
                zoomBinds = zoomList
            )
        }
    }
}
