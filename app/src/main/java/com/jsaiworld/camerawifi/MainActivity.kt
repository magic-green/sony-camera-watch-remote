package com.jsaiworld.camerawifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.jsaiworld.camerawifi.api.SonyRestApi
import com.jsaiworld.camerawifi.model.DeviceProfile
import com.jsaiworld.camerawifi.service.CameraService
import com.jsaiworld.camerawifi.utils.AppConfig
import com.jsaiworld.camerawifi.utils.WifiDirectManager
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    // 物理按键：侧键(黄键, event6) 与指纹(event1) 由 KeyEventManager 直接读
    // /dev/input（已设 666 + SELinux 放通）处理，见 CameraService 中的监控线程。
    // 这里仅把音量键作为变焦的备选输入（不与指纹冲突）。
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        Log.d(TAG, "dispatchKeyEvent action=${event.action} keyCode=$kc")
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (kc) {
                KeyEvent.KEYCODE_VOLUME_UP -> {           // 24 放大
                    zoomStep("in")
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {         // 25 缩小
                    zoomStep("out")
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // 表冠/触摸滚轮（SOURCE_ROTARY_ENCODER）变焦：很多 Wear/智能表的“滚轮”走这条路，
    // 而不是 View 的 OnTouchListener。delta>0 放大(out)，delta<0 缩小(in)。
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_ROTARY_ENCODER != 0) {
            val delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta != 0f) {
                val dir = if (delta > 0f) "out" else "in"
                Log.d(TAG, "Rotary scroll=$delta -> zoom $dir")
                zoomStep(dir)
            }
            return true
        }
        Log.d(TAG, "onGenericMotionEvent action=${event.action} x=${event.x} y=${event.y} source=${event.source}")
        return super.onGenericMotionEvent(event)
    }

    private lateinit var rootLayout: ConstraintLayout
    private lateinit var tvFocalTime: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvMode: TextView
    private lateinit var ivFlash: ImageView
    private lateinit var tvConnect: TextView
    private lateinit var ivLiveview: ImageView
    private lateinit var btnShutter: Button
    private lateinit var btnZoomIn: ImageButton
    private lateinit var btnZoomOut: ImageButton
    private lateinit var btnConnect: Button
    private lateinit var btnSetup: ImageButton

    // 焦距/变焦显示（实际取自相机的 zoom position，非本地计数器）
    private var zoomPos = -1
    private val timeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    // A6100 套机 16-50mm 电动变焦：假设 zoomPosition 0..100 映射 16..50mm。
    // 若你的镜头/相机刻度不同（如 zoomPosition 上限不是 100），告诉我即可修正这两个常量。
    private val LENS_WIDE_MM = 16
    private val LENS_TELE_MM = 50
    private val ZOOM_MAX_POS = 100
    private var lastGps = ""
    private val zoomReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val dir = intent?.getStringExtra("direction") ?: return
            runOnUiThread { onZoomStepSuccess(dir) }
        }
    }

    // 取景框触摸：上滑=放大，下滑=缩小，轻点=快门
    private var touchStartY = 0f
    private var touchLastY = 0f
    private var touchMoved = false
    private val ZOOM_STEP_PX = 10f      // 每 10px 触发一次变焦脉冲
    private val TAP_SLOP_PX = 12f

    // 变焦命令串行执行器：防止多个脉冲/连续命令重叠导致相机无响应
    private val zoomExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private lateinit var wifiMgr: WifiDirectManager
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private var cameraConnected = false
    private var shutterBusy = false
    private var liveviewRunning = false
    private var liveviewUrl: String? = null
    private var lastLiveviewSetTs = 0L   // liveview 刷新节流时间戳

    private var fNumber = "--"
    private var shutterSpeed = "--"
    private var isoValue = "--"
    private var exposureMode = "--"
    private var flashOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        checkPermissions()
        AppConfig.init(this)
        registerReceiver(zoomReceiver, IntentFilter("com.jsaiworld.camerawifi.ZOOM_STEP"))
        val activeProfile = AppConfig.getActiveProfile(this)
        wifiMgr = WifiDirectManager(this, activeProfile)
        SonyRestApi.setEndpoint(activeProfile.cameraIp, activeProfile.cameraPort)
        wifiMgr.startMonitoring()
        initUI()
        startWifiPolling()
        startExposurePolling()
        startCameraService()
    }

    private fun startCameraService() {
        try {
            val intent = Intent(this, CameraService::class.java).apply {
                action = CameraService.ACTION_START
            }
            startForegroundService(intent)
            Log.d(TAG, "Requested CameraService start")
        } catch (e: Exception) {
            Log.e(TAG, "start CameraService failed: ${e.message}")
        }
    }

    private fun initUI() {
        rootLayout = findViewById(R.id.rootLayout)
        tvFocalTime = findViewById(R.id.tvFocalTime)
        tvStatus = findViewById(R.id.tvStatus)
        tvMode = findViewById(R.id.tvMode)
        ivFlash = findViewById(R.id.ivFlash)
        tvConnect = findViewById(R.id.tvConnect)
        ivLiveview = findViewById(R.id.ivLiveview)
        btnShutter = findViewById(R.id.btnShutter)
        btnZoomIn = findViewById(R.id.btnZoomIn)
        btnZoomOut = findViewById(R.id.btnZoomOut)
        btnConnect = findViewById(R.id.btnConnect)
        btnSetup = findViewById(R.id.btnSetup)

        // 取景框：轻点=快门，上下滑动=变焦（见 setupViewfinderTouch）
        setupViewfinderTouch()
        startClock()

        btnShutter.setOnClickListener { takePicture() }
        btnZoomIn.setOnClickListener { zoomStep("in") }
        btnZoomOut.setOnClickListener { zoomStep("out") }
        btnConnect.setOnClickListener { connectToCamera() }
        btnSetup.setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        updateUI()
    }

    /**
     * 取景框触摸手势（直接挂在本 ImageView 上，确保收到完整的 DOWN/MOVE/UP）：
     *  - 垂直滑动：上滑=放大(in)，下滑=缩小(out)。每滑动 ZOOM_STEP_PX 像素就发一次
     *    短脉冲变焦（与屏幕按钮相同），连续滑动可持续 zoom，避免 start/stop 模式
     *    在某些相机上无响应或回弹的问题。
     *  - 未移动且抬手：视为轻点 -> 快门。
     */
    private fun setupViewfinderTouch() {
        ivLiveview.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartY = e.y
                    touchLastY = e.y
                    touchMoved = false
                    // 阻止父布局（ConstraintLayout）把滑动当滚动/手势拦截掉
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    Log.d(TAG, "Touch DOWN y=${e.y}")
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.y - touchLastY
                    if (kotlin.math.abs(dy) >= ZOOM_STEP_PX) {
                        val dir = if (dy < 0) "in" else "out"
                        Log.d(TAG, "Touch MOVE dy=$dy -> zoom $dir")
                        zoomStep(dir)
                        touchLastY = e.y
                    }
                    // 任意明显位移都标记为已移动，避免小幅滑动被误判为轻点触发快门
                    if (kotlin.math.abs(e.y - touchStartY) > 6f) touchMoved = true
                    true
                }
                MotionEvent.ACTION_UP -> {
                    Log.d(TAG, "Touch UP moved=$touchMoved dy=${(e.y - touchStartY).toInt()}")
                    if (!touchMoved && kotlin.math.abs(e.y - touchStartY) < TAP_SLOP_PX) {
                        takePicture()
                    }
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun startWifiPolling() {
        scope.launch {
            while (isActive) {
                wifiMgr.checkConnection()
                val wasConnected = cameraConnected
                cameraConnected = wifiMgr.isConnected()
                if (cameraConnected != wasConnected) {
                    updateUI()
                if (cameraConnected && !wasConnected) {
                    Log.d(TAG, "Camera connected!")
                    showStatus("Camera connected!", 0xFF00E676.toInt())
                    fetchWatchLocation()
                } else if (!cameraConnected && wasConnected) {
                        // 断联：立即停止取景流，清空最后一帧，避免卡在画面
                        liveviewRunning = false
                        runOnUiThread { ivLiveview.setImageDrawable(null) }
                        showStatus("Disconnected", 0xFFFF5252.toInt())
                    }
                }
                if (cameraConnected) startLiveview()
                delay(1000)
            }
        }
    }

    // 轮询曝光参数并在状态条显示（含模式 A/S/M 与闪光状态）
    private fun startExposurePolling() {
        scope.launch {
            while (isActive) {
                if (cameraConnected) {
                    withContext(Dispatchers.IO) {
                        fNumber = parseSimpleResult(SonyRestApi.getFNumber())
                        shutterSpeed = parseSimpleResult(SonyRestApi.getShutterSpeed())
                        isoValue = parseSimpleResult(SonyRestApi.getIsoSpeedRate())
                        exposureMode = mapExposureMode(parseSimpleResult(SonyRestApi.getExposureMode()))
                        flashOn = !parseSimpleResult(SonyRestApi.getFlashMode()).lowercase().contains("off")
                        zoomPos = SonyRestApi.getZoomPosition().toIntOrNull() ?: -1
                    }
                    updateStatusLine()
                    delay(3000)
                } else {
                    fNumber = "--"
                    shutterSpeed = "--"
                    isoValue = "--"
                    exposureMode = "--"
                    flashOn = false
                    zoomPos = -1
                    updateStatusLine()
                    delay(3000)
                }
            }
        }
    }

    private fun mapExposureMode(raw: String): String {
        val r = raw.lowercase()
        return when {
            r.contains("aperture") -> "A"
            r.contains("shutter") -> "S"
            r.contains("manual") -> "M"
            r.contains("program") -> "P"
            r.contains("intelligent") -> "AUTO"
            r.contains("superior") -> "iAUTO"
            r.contains("movie") -> "MOV"
            r.contains("auto") -> "AUTO"
            r == "--" || r == "" -> "--"
            else -> raw.uppercase().take(4)
        }
    }

    private fun parseSimpleResult(response: String): String {
        return try {
            // 格式："getFNumber -> 200: {\"result\":[\"5.6\"],\"id\":...}"
            val jsonStr = response.substringAfter("200: ").trim()
            if (!jsonStr.startsWith("{")) return "--"
            val json = org.json.JSONObject(jsonStr)
            val arr = json.optJSONArray("result")
            if (arr != null && arr.length() > 0) arr.getString(0) else "--"
        } catch (e: Exception) {
            "--"
        }
    }

    private fun updateUI() {
        runOnUiThread {
            val green = 0xFF00E676.toInt()
            val red = 0xFFFF5252.toInt()
            if (cameraConnected) {
                tvStatus.setTextColor(green)
                btnShutter.isEnabled = !shutterBusy
                btnZoomIn.isEnabled = true
                btnZoomOut.isEnabled = true
            } else {
                tvStatus.setTextColor(red)
                btnShutter.isEnabled = false
                btnZoomIn.isEnabled = false
                btnZoomOut.isEnabled = false
            }
            updateStatusLine()
        }
    }

    private fun updateStatusLine() {
        runOnUiThread {
            updateFocalTime()
            if (!cameraConnected) {
                tvStatus.text = "F-- S-- ISO--"
                tvStatus.setTextColor(0xFF888888.toInt())
                tvMode.text = "--"
                ivFlash.setImageResource(R.drawable.ic_flash_off)
                tvConnect.text = "NOT CONNECTED"
                return@runOnUiThread
            }
            val green = 0xFF00E676.toInt()
            tvStatus.text = "F$fNumber S$shutterSpeed ISO$isoValue"
            tvStatus.setTextColor(green)
            tvMode.text = exposureMode
            tvMode.setTextColor(0xFFFFEB3B.toInt())
            ivFlash.setImageResource(if (flashOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
            tvConnect.text = if (lastGps.isNotEmpty()) "CONNECTED · GPS" else "CONNECTED"
        }
    }

    private fun showStatus(msg: String, color: Int) {
        runOnUiThread {
            tvStatus.text = "$msg   F$fNumber S$shutterSpeed ISO$isoValue"
            tvStatus.setTextColor(color)
            handler.postDelayed({ updateUI() }, 3000)
        }
    }

    // 时间 + 焦距（变焦档位）
    private fun startClock() {
        updateFocalTime()
        handler.postDelayed({ startClock() }, 1000L)
    }

    private fun updateFocalTime() {
        val timeStr = timeFormatter.format(System.currentTimeMillis())
        tvFocalTime.text = "${focalDisplay()}  ·  $timeStr"
    }

    // 第一行焦距：优先用相机真实 zoom position 估算焦距（≈mm）；拿不到则 ZOOM --
    private fun focalDisplay(): String {
        if (!cameraConnected || zoomPos < 0) return "ZOOM --"
        val f = LENS_WIDE_MM + (LENS_TELE_MM - LENS_WIDE_MM) * zoomPos / ZOOM_MAX_POS
        return "≈${f}mm"
    }

    // 从相机取真实变焦位置（getEvent -> zoomInformation.current）
    private fun refreshZoomPosition() {
        scope.launch(Dispatchers.IO) {
            val p = SonyRestApi.getZoomPosition().toIntOrNull() ?: -1
            zoomPos = p
            Log.d(TAG, "zoom position = $p")
            runOnUiThread { updateFocalTime() }
        }
    }

    private fun startLiveview() {
        if (liveviewRunning) return
        scope.launch(Dispatchers.IO) {
            try {
                val result = SonyRestApi.startLiveview()
                Log.d(TAG, "startLiveview: $result")
                showStatus("Starting liveview...", 0xFF2196F3.toInt())

                val jsonStr = result.substringAfter("200: ").trim()
                if (!jsonStr.startsWith("{")) {
                    showStatus("Liveview failed (no URL)", 0xFFFF5252.toInt())
                    return@launch
                }

                val json = org.json.JSONObject(jsonStr)
                val arr = json.getJSONArray("result")
                val url = arr.getString(0)

                Log.d(TAG, "Liveview URL: $url")
                liveviewUrl = url
                liveviewRunning = true
                showStatus("Liveview streaming", 0xFF2196F3.toInt())
                fetchLiveviewFrames(url)
            } catch (e: Exception) {
                Log.e(TAG, "Liveview error", e)
                showStatus("Liveview error: ${e.message}", 0xFFFF9100.toInt())
            }
        }
    }

    @SuppressLint("WrongConstant")
    private fun fetchLiveviewFrames(url: String) {
        scope.launch(Dispatchers.IO) {
            var retries = 0
            while (liveviewRunning && cameraConnected && retries < 5) {
                var conn: HttpURLConnection? = null
                try {
                    conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 15000
                    val input = DataInputStream(conn.inputStream)
                    val jpegBuf = ByteArray(400 * 1024)
                    retries = 0
                    Log.d(TAG, "Liveview stream connected")

                    while (liveviewRunning && cameraConnected) {
                        val header = ByteArray(16)
                        readFully(input, header)
                        val startByte = header[0].toInt() and 0xFF
                        val payloadType = header[1].toInt() and 0xFF
                        val magic = ((header[8].toInt() and 0xFF) shl 24) or
                                ((header[9].toInt() and 0xFF) shl 16) or
                                ((header[10].toInt() and 0xFF) shl 8) or
                                (header[11].toInt() and 0xFF)
                        val payloadSize = ((header[12].toInt() and 0xFF) shl 16) or
                                ((header[13].toInt() and 0xFF) shl 8) or
                                (header[14].toInt() and 0xFF)
                        val paddingSize = header[15].toInt() and 0xFF
                        if (startByte != 0xFF || magic != 0x24356879) {
                            Log.w(TAG, "Liveview bad frame header (start=$startByte magic=$magic), resync skip")
                            continue
                        }
                        if (payloadType != 0x01) {
                            skipFully(input, 120 + payloadSize + paddingSize)
                            continue
                        }
                        skipFully(input, 120)
                        if (payloadSize <= 0 || payloadSize > jpegBuf.size) {
                            skipFully(input, paddingSize)
                            continue
                        }
                        readFully(input, jpegBuf, payloadSize)
                        skipFully(input, paddingSize)
                        if (jpegBuf[0] == 0xFF.toByte() && jpegBuf[1] == 0xD8.toByte()) {
                            val bitmap = BitmapFactory.decodeByteArray(jpegBuf, 0, payloadSize)
                            if (bitmap != null) {
                                val now = System.currentTimeMillis()
                                // 限到 ~12fps：避免主线程被取景帧占满，从而把触摸 MOVE 事件挤压/丢弃
                                if (now - lastLiveviewSetTs >= 80) {
                                    lastLiveviewSetTs = now
                                    withContext(Dispatchers.Main) {
                                        ivLiveview.setImageBitmap(bitmap)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    retries++
                    Log.e(TAG, "Frame error ($retries): ${e.message}")
                    if (liveviewRunning && cameraConnected) delay(2000)
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            }
            if (retries >= 5) {
                Log.e(TAG, "Liveview gave up after 5 retries")
                liveviewRunning = false
                withContext(Dispatchers.Main) { showStatus("Liveview stopped - tap LIVE", 0xFFFF9100.toInt()) }
            }
        }
    }

    private fun readFully(input: DataInputStream, buf: ByteArray, len: Int = buf.size) {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n <= 0) throw java.io.EOFException("liveview EOF")
            off += n
        }
    }

    private fun skipFully(input: DataInputStream, n: Int) {
        var remaining = n
        val skipBuf = ByteArray(4096)
        while (remaining > 0) {
            val toRead = minOf(remaining, skipBuf.size)
            val got = input.read(skipBuf, 0, toRead)
            if (got <= 0) throw java.io.EOFException("liveview skip EOF")
            remaining -= got
        }
    }

    private fun takePicture() {
        if (!cameraConnected || shutterBusy) return
        shutterBusy = true
        btnShutter.isEnabled = false
        showStatus("Taking photo...", 0xFFFFEB3B.toInt())
        scope.launch(Dispatchers.IO) {
            try {
                SonyRestApi.actHalfPressShutter()
                delay(600)
                SonyRestApi.actTakePicture()
                showStatus("Photo taken!", 0xFF00E676.toInt())
            } catch (e: Exception) {
                showStatus("Error: ${e.message}", 0xFFFF5252.toInt())
            }
            shutterBusy = false
            withContext(Dispatchers.Main) { updateUI() }
        }
    }

    // 屏幕按钮单次短脉冲变焦
    private fun zoomStep(direction: String) {
        if (!cameraConnected) return
        showStatus("Zoom $direction...", 0xFF2196F3.toInt())
        zoomExecutor.execute {
            val r = SonyRestApi.actZoomPulse(direction)
            Log.d(TAG, r)
            runOnUiThread {
                if (r.contains("error")) {
                    showStatus("Zoom: ${r.substringAfter("error\":")}", 0xFFFF9100.toInt())
                } else {
                    onZoomStepSuccess(direction)
                    showStatus("Zoom OK", 0xFF00E676.toInt())
                }
            }
        }
    }

    // 物理键/指纹变焦成功后：以相机真实 zoom position 刷新第一行（替代本地计数器）
    private fun onZoomStepSuccess(direction: String) {
        refreshZoomPosition()
    }

    private fun connectToCamera() {
        scope.launch(Dispatchers.IO) {
            val ok = wifiMgr.connectToCamera()
            wifiMgr.checkConnection()
            Log.d(TAG, "Manual connect attempt -> $ok")
            withContext(Dispatchers.Main) {
                showStatus(
                    if (ok) "Connecting to camera..." else "Camera not in range / off",
                    if (ok) 0xFF2196F3.toInt() else 0xFFFF9100.toInt()
                )
            }
        }
    }

    private fun checkPermissions() {
        val perms = arrayOf(
            Manifest.permission.ACCESS_WIFI_STATE,
            Manifest.permission.CHANGE_WIFI_STATE,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1001)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(zoomReceiver)
        liveviewRunning = false
        scope.cancel()
        zoomExecutor.shutdown()
        wifiMgr.destroy()
    }

    // 读取手表自身定位（GPS/网络），用于确认“能否拿到手表定位”。
    // 注意：Sony Camera Remote REST API 没有 setGeotag，无法把定位回写给相机做地理标记。
    private fun fetchWatchLocation() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "fetchWatchLocation: 未授予定位权限")
                return
            }
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var loc: Location? = null
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(p)) {
                    val l = lm.getLastKnownLocation(p)
                    if (l != null && (loc == null || l.time > loc.time)) loc = l
                }
            }
            if (loc != null) {
                lastGps = String.format(Locale.US, "%.4f,%.4f", loc.latitude, loc.longitude)
                Log.d(TAG, "Watch GPS: $lastGps")
                runOnUiThread {
                    Toast.makeText(this, "GPS $lastGps", Toast.LENGTH_SHORT).show()
                    updateStatusLine()
                }
            } else {
                lastGps = ""
                Log.d(TAG, "Watch GPS: 无最近定位（手表可能无 GPS 或未定位过）")
            }
        } catch (e: Exception) {
            Log.e(TAG, "fetchWatchLocation failed: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        // 从 Setup 返回后，重新套用激活 profile（端点 + 物理键映射）
        applyActiveProfile()
    }

    /** 读取当前激活 profile，套用到 WiFi 管理器、Sony API 端点，并通知前台服务重载按键映射 */
    private fun applyActiveProfile() {
        val p = AppConfig.getActiveProfile(this)
        wifiMgr.setProfile(p)
        SonyRestApi.setEndpoint(p.cameraIp, p.cameraPort)
        try {
            val i = Intent(this, CameraService::class.java).apply {
                action = CameraService.ACTION_RELOAD
            }
            startService(i)
        } catch (e: Exception) {
            Log.w(TAG, "applyActiveProfile notify service failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "CameraWifi"
    }
}
