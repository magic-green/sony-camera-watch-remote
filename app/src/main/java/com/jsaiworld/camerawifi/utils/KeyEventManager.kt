package com.jsaiworld.camerawifi.utils

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.jsaiworld.camerawifi.model.InputBind
import com.jsaiworld.camerawifi.model.EV_KEY
import com.jsaiworld.camerawifi.model.EV_REL
import com.jsaiworld.camerawifi.model.EV_ABS
import java.io.DataInputStream
import java.io.EOFException

/**
 * 物理按键监控（APatch/Magisk root 下 /dev/input/eventX 已设为 666，App 直接 cat 读，无需 su）。
 *
 * 现在完全由激活 profile 的 InputBind 列表驱动：
 *  - 按设备节点分组，每个节点一个监控线程。
 *  - 支持三类绑定：
 *      - 快门（function="shutter"，EV_KEY 按下 -> 触发，带防抖）
 *      - 变焦方向键（function="zoom"，EV_KEY 按下 -> 触发 fixedDirection）
 *      - 变焦滑动/滚轮（function="zoom"，EV_ABS/EV_REL 增量超阈值 -> in/out）
 *
 * 输入事件结构体在 arm64 上为 24 字节：
 *   struct input_event { timeval(16) + __u16 type(2) + __u16 code(2) + __s32 value(4) }
 * type 偏移 16、code 偏移 18、value 偏移 20，value 为小端 __s32（必须用读满 24 字节的循环）。
 */
class KeyEventManager(private val context: Context) {

    companion object {
        private const val TAG = "KeyEventMgr"
        private const val INPUT_EVENT_SIZE = 24
        private const val SHUTTER_DEBOUNCE_MS = 700
        private const val ZOOM_DEBOUNCE_MS = 200
    }

    private val threads = LinkedHashMap<String, Thread>()
    private var started = false
    private var onShutterAction: ((action: String) -> Unit)? = null
    private var onZoomAction: ((direction: String) -> Unit)? = null
    private var lastShutterTs = 0L
    private var lastZoomTs = 0L

    fun setShutterCallback(callback: (String) -> Unit) { onShutterAction = callback }
    fun setZoomCallback(callback: (String) -> Unit) { onZoomAction = callback }

    private fun flip(d: String) = if (d == "in") "out" else "in"

    @Synchronized
    fun startMonitoring(binds: List<InputBind>) {
        if (started) stopMonitoring()
        started = true
        val byDevice = binds.groupBy { it.deviceNode }
        for ((node, devBinds) in byDevice) {
            val t = Thread { monitorDevice(node, devBinds) }.apply {
                isDaemon = true
                name = "KeyMon-$node"
                start()
            }
            threads[node] = t
        }
        Log.d(TAG, "Key monitoring started for devices=${byDevice.keys} (${binds.size} binds)")
    }

    @Synchronized
    fun stopMonitoring() {
        started = false
        threads.values.forEach { it.interrupt() }
        threads.clear()
        Log.d(TAG, "Key monitoring stopped")
    }

    private fun monitorDevice(devicePath: String, binds: List<InputBind>) {
        val absState = LinkedHashMap<Int, Int>() // eventCode -> 上次采样值（ABS/REL 用）
        while (!Thread.currentThread().isInterrupted) {
            try {
                val process = Runtime.getRuntime().exec(arrayOf("cat", devicePath))
                val input = DataInputStream(process.inputStream)
                val buf = ByteArray(INPUT_EVENT_SIZE)

                while (!Thread.currentThread().isInterrupted) {
                    readFully(input, buf)

                    val type = (buf[16].toInt() and 0xFF) or ((buf[17].toInt() and 0xFF) shl 8)
                    val code = (buf[18].toInt() and 0xFF) or ((buf[19].toInt() and 0xFF) shl 8)
                    // value 为 __s32 小端（低字节在前），与 type/code 一致
                    val value = (buf[20].toLong() and 0xFF) or
                                ((buf[21].toLong() and 0xFF) shl 8) or
                                ((buf[22].toLong() and 0xFF) shl 16) or
                                ((buf[23].toLong() and 0xFF) shl 24)

                    for (bind in binds) {
                        if (bind.eventType != type || bind.eventCode != code) continue
                        when (bind.function) {
                            "shutter" -> {
                                if (type == EV_KEY && value == 1L) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastShutterTs > SHUTTER_DEBOUNCE_MS) {
                                        lastShutterTs = now
                                        Log.d(TAG, "Shutter bind (${bind.deviceName}) -> shutter")
                                        onShutterAction?.invoke("press")
                                    }
                                }
                            }
                            "zoom" -> {
                                when (type) {
                                    EV_KEY -> {
                                        if (value == 1L) {
                                            val now = System.currentTimeMillis()
                                            if (now - lastZoomTs > ZOOM_DEBOUNCE_MS) {
                                                lastZoomTs = now
                                                Log.d(TAG, "Zoom bind key (${bind.deviceName}) -> ${bind.fixedDirection}")
                                                onZoomAction?.invoke(bind.fixedDirection)
                                            }
                                        }
                                    }
                                    EV_ABS, EV_REL -> {
                                        val v = value.toInt()
                                        if (bind.absThreshold <= 0) {
                                            // 离散方向键(D-pad)模式：上升沿(prev=0, v!=0)触发一次脉冲
                                            val prev = absState[code] ?: 0
                                            if (prev == 0 && v != 0) {
                                                val now = System.currentTimeMillis()
                                                if (now - lastZoomTs > ZOOM_DEBOUNCE_MS) {
                                                    lastZoomTs = now
                                                    Log.d(TAG, "Zoom bind dpad (${bind.deviceName}) code=$code -> ${bind.fixedDirection}")
                                                    onZoomAction?.invoke(bind.fixedDirection)
                                                }
                                            }
                                            absState[code] = v
                                        } else {
                                            // 连续滑动/滚轮模式：增量超阈值触发
                                            val prev = absState[code] ?: 0
                                            if (prev != 0) {
                                                val delta = v - prev
                                                if (kotlin.math.abs(delta) > bind.absThreshold) {
                                                    val natural = if (delta > 0) "out" else "in"
                                                    val dir = if (bind.invertZoom) flip(natural) else natural
                                                    Log.d(TAG, "Zoom bind abs/rel (${bind.deviceName}) delta=$delta -> $dir")
                                                    onZoomAction?.invoke(dir)
                                                    absState[code] = v
                                                }
                                            } else {
                                                absState[code] = v // 首次采样仅记录基准
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                process.destroy()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (e: EOFException) {
                Log.d(TAG, "Device $devicePath EOF, retry in 500ms")
                try { Thread.sleep(500) } catch (_: InterruptedException) { break }
            } catch (e: Exception) {
                Log.e(TAG, "Monitor error on $devicePath: ${e.message} -> retry in 2s")
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }
    }

    /** 读满 buf.size 字节；管道可能分多次交付，必须循环直到填满或 EOF。 */
    private fun readFully(input: DataInputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) throw EOFException("input EOF")
            off += n
        }
    }
}
