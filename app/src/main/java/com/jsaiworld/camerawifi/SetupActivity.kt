package com.jsaiworld.camerawifi

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.*
import com.jsaiworld.camerawifi.model.DeviceProfile
import com.jsaiworld.camerawifi.model.InputBind
import com.jsaiworld.camerawifi.utils.AppConfig
import com.jsaiworld.camerawifi.utils.RawInputHelper
import com.jsaiworld.camerawifi.utils.RootHelper

class SetupActivity : Activity() {
    private val TAG = "SetupActivity"
    private lateinit var spProfile: Spinner
    private lateinit var etName: EditText
    private lateinit var etSsid: EditText
    private lateinit var etPwd: EditText
    private lateinit var etIp: EditText
    private lateinit var etPort: EditText
    private lateinit var etMatch: EditText
    private lateinit var tvShutter: TextView
    private lateinit var tvZoom: TextView
    private lateinit var tvDevices: TextView
    private lateinit var tvRoot: TextView

    private var profiles = mutableListOf<DeviceProfile>()
    private var draft: DeviceProfile = DeviceProfile.defaultA6100()
    private var draftShutter: InputBind? = DeviceProfile.defaultA6100().shutterBind
    private var draftZoom: InputBind? = DeviceProfile.defaultA6100().zoomBind

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        spProfile = findViewById(R.id.spProfile)
        etName = findViewById(R.id.etName)
        etSsid = findViewById(R.id.etSsid)
        etPwd = findViewById(R.id.etPwd)
        etIp = findViewById(R.id.etIp)
        etPort = findViewById(R.id.etPort)
        etMatch = findViewById(R.id.etMatch)
        tvShutter = findViewById(R.id.tvShutter)
        tvZoom = findViewById(R.id.tvZoom)
        tvDevices = findViewById(R.id.tvDevices)
        tvRoot = findViewById(R.id.tvRoot)

        profiles = AppConfig.getAllProfiles(this).toMutableList()
        loadProfileIntoDraft(AppConfig.getActiveProfile(this))

        refreshSpinner()
        wireButtons()
        refreshDeviceList()
    }

    private fun loadProfileIntoDraft(p: DeviceProfile) {
        draft = p
        draftShutter = p.shutterBind
        draftZoom = p.zoomBind
        etName.setText(p.name)
        etSsid.setText(p.cameraSsid)
        etPwd.setText(p.cameraPwd)
        etIp.setText(p.cameraIp)
        etPort.setText(p.cameraPort.toString())
        etMatch.setText(p.ssidMatch)
        updateBindText()
    }

    private fun refreshSpinner() {
        val names = profiles.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spProfile.adapter = adapter
        spProfile.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                if (pos in profiles.indices) loadProfileIntoDraft(profiles[pos])
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }
    }

    private fun wireButtons() {
        findViewById<Button>(R.id.btnNew).setOnClickListener {
            val np = DeviceProfile(
                id = "p_${System.currentTimeMillis()}",
                name = "新设备 ${profiles.size + 1}",
                cameraSsid = "", cameraPwd = "",
                cameraIp = "192.168.122.1", cameraPort = 10000, ssidMatch = "ILCE",
                shutterBind = null, zoomBind = null
            )
            profiles.add(np)
            loadProfileIntoDraft(np)
            refreshSpinner()
            spProfile.setSelection(profiles.size - 1)
            Toast.makeText(this, "已新建，请填写后保存", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnDelete).setOnClickListener {
            val idx = spProfile.selectedItemPosition
            if (idx in profiles.indices) {
                val p = profiles[idx]
                if (p.id == "default_a6100") {
                    Toast.makeText(this, "默认配置不可删", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                profiles.removeAt(idx)
                AppConfig.deleteProfile(this, p.id)
                if (profiles.isEmpty()) profiles.add(DeviceProfile.defaultA6100())
                refreshSpinner()
                loadProfileIntoDraft(profiles.first())
                Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnRecShutter).setOnClickListener { recordBind("shutter") }
        findViewById<Button>(R.id.btnRecZoom).setOnClickListener { recordBind("zoom") }

        findViewById<Button>(R.id.btnRoot).setOnClickListener {
            Thread {
                try {
                    val has = RootHelper.hasRoot()
                    if (!has) {
                        runOnUiThread { tvRoot.text = "未检测到 root，无法刷模块（需 APatch/Magisk）" }
                        return@Thread
                    }
                    runOnUiThread { tvRoot.text = "正在刷入模块…" }
                    val res = RootHelper.installModule()
                    runOnUiThread {
                        tvRoot.text = "类型=${res.rootType} 成功=${res.success}\n${res.log.take(400)}"
                    }
                } catch (e: Exception) {
                    runOnUiThread { tvRoot.text = "异常: ${e.message}" }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener { saveAndActivate() }
    }

    private fun recordBind(function: String) {
        Toast.makeText(this, "请在 8 秒内操作你的${if (function == "shutter") "快门/侧键" else "变焦滚轮/指纹"}…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = RawInputHelper.captureFirstEvent(8000)
            runOnUiThread {
                if (result == null) {
                    Toast.makeText(this, "未捕获到事件，检查 root/SELinux 模块是否已刷", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val devName = RawInputHelper.listDevices()
                    .firstOrNull { it.node == result.node }?.name ?: ""
                val bind = InputBind(
                    function = function,
                    deviceNode = result.node,
                    deviceName = devName,
                    eventType = result.eventType,
                    eventCode = result.eventCode,
                    absThreshold = 8,
                    fixedDirection = "out",
                    invertZoom = false
                )
                if (function == "shutter") draftShutter = bind else draftZoom = bind
                updateBindText()
                Toast.makeText(this, "${function} 已录制: ${devName} type=${result.eventType} code=${result.eventCode}", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun updateBindText() {
        tvShutter.text = "快门：${draftShutter?.let { "${it.deviceName} type=${it.eventType} code=${it.eventCode}" } ?: "未设置"}"
        tvZoom.text = "变焦：${draftZoom?.let { "${it.deviceName} type=${it.eventType} code=${it.eventCode}" } ?: "未设置"}"
    }

    private fun refreshDeviceList() {
        val list = RawInputHelper.listDevices()
        val sb = StringBuilder("输入设备列表：\n")
        list.forEach { sb.append("  ${it.node}  (${it.name})\n") }
        if (list.isEmpty()) sb.append("  （无，需先刷 root 模块放通权限）")
        tvDevices.text = sb.toString()
    }

    private fun saveAndActivate() {
        val name = etName.text.toString().ifBlank { "未命名设备" }
        val ssid = etSsid.text.toString().trim()
        val pwd = etPwd.text.toString()
        val ip = etIp.text.toString().ifBlank { "192.168.122.1" }
        val port = etPort.text.toString().toIntOrNull() ?: 10000
        val match = etMatch.text.toString().ifBlank { "ILCE" }

        val updated = draft.copy(
            name = name, cameraSsid = ssid, cameraPwd = pwd,
            cameraIp = ip, cameraPort = port, ssidMatch = match,
            shutterBind = draftShutter, zoomBind = draftZoom
        )

        val idx = profiles.indexOfFirst { it.id == updated.id }
        if (idx >= 0) profiles[idx] = updated else profiles.add(updated)

        AppConfig.saveAllProfiles(this, profiles)
        AppConfig.setActiveProfile(this, updated.id)
        Toast.makeText(this, "已保存并激活：$name", Toast.LENGTH_SHORT).show()
        refreshSpinner()
        finish()
    }
}
