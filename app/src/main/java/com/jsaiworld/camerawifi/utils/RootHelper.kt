package com.jsaiworld.camerawifi.utils

import android.util.Log
import java.io.File

/**
 * Root / SELinux 助手：让 App 直接读 /dev/input 不受 SELinux 拦截。
 *
 * 三件事：
 *  1. 检测 root 与 root 类型（APatch / Magisk）。
 *  2. 一键刷入一个开机模块，开机自动重放 sepolicy 放通 + input 设备 666，
 *     这样换设备 / 重启都不用手动 adb。
 *  3. 立即 live 应用 sepolicy（当前会话马上生效）。
 *
 * 模块对 APatch / Magisk 都兼容：
 *  - APatch 会自动读取模块的 sepolicy.rule 并应用（最干净）。
 *  - service.sh 里再跑一次 magiskpolicy --live 作兜底（同时覆盖 Magisk 场景）。
 *  - post-fs-data.sh / service.sh 都做 chmod 666，确保设备节点可读。
 */
object RootHelper {
    private const val TAG = "RootHelper"
    const val MODULE_ID = "a6100_input_perm"
    const val MODULE_DIR = "/data/adb/modules/$MODULE_ID"

    data class InstallResult(
        val success: Boolean,
        val log: String,
        val rootType: String
    )

    /** 是否有 root（su 能拿到 uid 0） */
    fun hasRoot(): Boolean {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id -u"))
            val out = p.inputStream.bufferedReader().readText().trim()
            p.waitFor()
            out == "0"
        } catch (e: Exception) {
            Log.w(TAG, "hasRoot exception: ${e.message}")
            false
        }
    }

    /** 判定 root 类型：apatch / magisk / unknown */
    fun rootType(): String {
        if (File("/data/adb/ap/version").exists() || File("/data/adb/ap/bin/magiskpolicy").exists()) return "apatch"
        if (File("/data/adb/magisk/magiskpolicy").exists() || File("/data/adb/modules").exists()) return "magisk"
        return "unknown"
    }

    /** 找到可用的 magiskpolicy 二进制 */
    fun magiskpolicyPath(): String {
        val candidates = listOf(
            "/data/adb/ap/bin/magiskpolicy",
            "/data/adb/magisk/magiskpolicy",
            "magiskpolicy"
        )
        for (c in candidates) {
            if (c == "magiskpolicy") return c
            if (File(c).exists()) return c
        }
        return "magiskpolicy"
    }

    /** 立即 live 应用 sepolicy 放通（当前会话生效） */
    fun applyLive(): Boolean {
        val mp = magiskpolicyPath()
        val cmd = "$mp --live \"allow untrusted_app input_device dir { search open read getattr }\" " +
                "\"allow untrusted_app input_device chr_file { open read getattr }\""
        val (ok, log) = runSu(cmd)
        Log.i(TAG, "applyLive ok=$ok log=$log")
        // 顺便把当前 input 设备权限拉到 666
        runSu("for d in /dev/input/event*; do chmod 666 \$d 2>/dev/null; done")
        return ok
    }

    /** 一键刷入开机模块（持久化） */
    fun installModule(): InstallResult {
        val type = rootType()
        val sb = StringBuilder()
        sb.append("rootType=$type\n")

        // 1) 在可读写目录生成模块文件
        val work = File("/data/local/tmp/$MODULE_ID")
        work.mkdirs()
        val moduleProp = work.resolve("module.prop")
        val sepolicyRule = work.resolve("sepolicy.rule")
        val postFs = work.resolve("post-fs-data.sh")
        val serviceSh = work.resolve("service.sh")

        moduleProp.writeText(
            "id=$MODULE_ID\n" +
            "name=A6100 Input Permission\n" +
            "version=1.0\n" +
            "versionCode=1\n" +
            "author=A6100Remote\n" +
            "description=Grant untrusted_app read access to /dev/input for camera remote physical keys\n"
        )
        // APatch 自动应用的 sepolicy 规则
        sepolicyRule.writeText(
            "allow untrusted_app input_device dir { search open read getattr }\n" +
            "allow untrusted_app input_device chr_file { open read getattr }\n"
        )
        // 早期把 input 设备设为 666
        postFs.writeText(
            "#!/system/bin/sh\n" +
            "for d in /dev/input/event*; do chmod 666 \"\$d\" 2>/dev/null; done\n"
        )
        // 兜底：再次 sepolicy + chmod（覆盖 Magisk 场景，APatch 下也无害）
        val mp = magiskpolicyPath()
        serviceSh.writeText(
            "#!/system/bin/sh\n" +
            "$mp --live \"allow untrusted_app input_device dir { search open read getattr }\" " +
            "\"allow untrusted_app input_device chr_file { open read getattr }\" 2>/dev/null\n" +
            "for d in /dev/input/event*; do chmod 666 \"\$d\" 2>/dev/null; done\n"
        )

        // 2) su 复制到模块目录
        val cmds = listOf(
            "mkdir -p $MODULE_DIR",
            "cp ${moduleProp.absolutePath} $MODULE_DIR/module.prop",
            "cp ${sepolicyRule.absolutePath} $MODULE_DIR/sepolicy.rule",
            "cp ${postFs.absolutePath} $MODULE_DIR/post-fs-data.sh",
            "cp ${serviceSh.absolutePath} $MODULE_DIR/service.sh",
            "chmod 755 $MODULE_DIR/post-fs-data.sh $MODULE_DIR/service.sh",
            "chmod 644 $MODULE_DIR/module.prop $MODULE_DIR/sepolicy.rule"
        )
        var allOk = true
        for (c in cmds) {
            val (ok, log) = runSu(c)
            sb.append("[${if (ok) "OK" else "FAIL"}] $c\n")
            if (!ok) { sb.append("   -> $log\n"); allOk = false }
        }

        // 3) 立即 live 应用，马上生效
        val live = applyLive()
        sb.append("applyLive=$live\n")

        return InstallResult(allOk && live, sb.toString(), type)
    }

    /** 是否已安装模块 */
    fun moduleInstalled(): Boolean = File("$MODULE_DIR/module.prop").exists()

    /** 以 root 执行单条命令，返回 (成功, 输出) */
    private fun runSu(cmd: String): Pair<Boolean, String> {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            val code = p.waitFor()
            Pair(code == 0, (out + err).trim())
        } catch (e: Exception) {
            Log.w(TAG, "runSu failed: $cmd -> ${e.message}")
            Pair(false, e.message ?: "exception")
        }
    }
}
