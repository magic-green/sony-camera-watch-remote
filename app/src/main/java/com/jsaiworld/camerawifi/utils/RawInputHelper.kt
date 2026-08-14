package com.jsaiworld.camerawifi.utils

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import kotlin.concurrent.thread

/**
 * 原始输入设备枚举与事件捕获工具（配对录制用）。
 *
 * 直接读 /dev/input/eventX（需要 666 权限 + SELinux 放通，由 root 模块提供）。
 * 与 KeyEventManager 共用同一套 24 字节结构体解析（含小端 value）。
 */
object RawInputHelper {

    data class InputDevice(val node: String, val name: String)

    /** 列出 /dev/input 下所有 event 设备及其可读名 */
    fun listDevices(): List<InputDevice> {
        val out = mutableListOf<InputDevice>()
        try {
            val dir = File("/dev/input")
            dir.list()?.filter { it.startsWith("event") }?.forEach { ev ->
                val node = "/dev/input/$ev"
                out.add(InputDevice(node, readName(node)))
            }
        } catch (_: Exception) {}
        return out
    }

    private fun readName(node: String): String {
        return try {
            val evName = node.substringAfterLast("/")
            // /sys/class/input/eventN/device/name 指向设备名
            File("/sys/class/input/$evName/device/name").readText().trim()
        } catch (_: Exception) { "" }
    }

    /**
     * 同时监听所有输入设备，捕获“第一个有意义的事件”：
     *  - EV_KEY 且 value==1（按键按下）
     *  - EV_ABS / EV_REL 且 value!=0（轴/滚轮移动）
     * 超时返回 null。
     */
    fun captureFirstEvent(timeoutMs: Long = 8000): CaptureResult? {
        val devices = listDevices().map { it.node }
        if (devices.isEmpty()) return null

        val result = java.util.concurrent.atomic.AtomicReference<CaptureResult?>()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val deadline = System.currentTimeMillis() + timeoutMs
        val threads = mutableListOf<Thread>()

        for (node in devices) {
            val t = thread(name = "capture-$node") {
                try {
                    val process = Runtime.getRuntime().exec(arrayOf("cat", node))
                    val input = DataInputStream(process.inputStream)
                    val buf = ByteArray(24)
                    while (!stop.get() && System.currentTimeMillis() < deadline) {
                        if (!readFully(input, buf)) break
                        val type = (buf[16].toInt() and 0xFF) or ((buf[17].toInt() and 0xFF) shl 8)
                        val code = (buf[18].toInt() and 0xFF) or ((buf[19].toInt() and 0xFF) shl 8)
                        val value = (buf[20].toLong() and 0xFF) or
                                ((buf[21].toLong() and 0xFF) shl 8) or
                                ((buf[22].toLong() and 0xFF) shl 16) or
                                ((buf[23].toLong() and 0xFF) shl 24)
                        if (type == 1 && value.toInt() == 1) {
                            result.set(CaptureResult(node, 1, code, value.toInt()))
                            break
                        } else if ((type == 2 || type == 3) && value.toInt() != 0) {
                            result.set(CaptureResult(node, type, code, value.toInt()))
                            break
                        }
                    }
                    process.destroy()
                } catch (_: Exception) {}
            }
            threads.add(t)
        }

        while (System.currentTimeMillis() < deadline && result.get() == null) {
            try { Thread.sleep(50) } catch (_: InterruptedException) { break }
        }
        stop.set(true)
        threads.forEach { it.interrupt() }
        return result.get()
    }

    data class CaptureResult(
        val node: String,
        val eventType: Int,
        val eventCode: Int,
        val value: Int
    )

    private fun readFully(input: DataInputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }
}
