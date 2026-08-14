# A6100 Watch Remote

[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%20Watch-blue.svg)](https://www.android.com/)
[![Language](https://img.shields.io/badge/language-Kotlin-7F52FF.svg)](https://kotlinlang.org/)
[![Camera](https://img.shields.io/badge/camera-Sony%20A6100-black.svg)](https://electronics.sony.com/imaging/interchangeable-lens-cameras/aps-c/p/ilce6100)
[![Gitee](https://gitee.com/jasonchenauto/sony-camera-watch-remote/badge.svg)](https://gitee.com/jasonchenauto/sony-camera-watch-remote)
[![GitHub](https://img.shields.io/badge/mirror-GitHub-181717.svg)](https://github.com/magic-green/sony-camera-watch-remote)

> 索尼 ILCE-6100（A6100）智能手表 WiFi 遥控 App —— 在方形 Android 智能手表上取景、变焦、拍照。

![手表端 UI](docs/screenshot.png)

## 项目简介

这是一个运行在 **方形 Android 智能手表**（CD_Watch_A，408×502 / 200dpi / Android 9）上的遥控应用，通过索尼 **Camera Remote API**（REST）连接索尼 A6100，把手表变成一台带实时取景的无线快门 / 变焦控制器。

最大特点：**在手表上用「屏幕滑动 / 指纹上下滑动 / 侧边物理键 / W·T 按钮」四种方式变焦**，且物理键与指纹读取走 `/dev/input` 直读，**不需要 App 自身提权**（借助 APatch 开机脚本放通 SELinux 即可）。

---

## 功能特性

- 📷 **实时取景**：解析索尼 Liveview 私有帧格式（16 字节公共头 + 120 字节保留 + JPEG 负载），全屏 `fitCenter` 显示，框内点击即快门。
- 🔍 **四种变焦**
  - 屏幕上下滑动（触摸事件）
  - **指纹上下滑动**（读 `madev` 原始 ABS 事件，D-pad 式离散脉冲）
  - 侧边物理键（短按快门，长按/方向视配置）
  - 底部 **W / T** 带圈 +/− 按钮
- 🕒 **状态栏两行**
  - 第一行：估算焦距 `≈NNmm` + 当前时间 `HH:mm`（每秒刷新）
  - 第二行：曝光模式（A/S/P/M…）+ 闪光灯图标 + `F光圈 S快门 ISO`
- ⚡ **快门 / 连接**：底部快门（红描边）与连接按钮。
- ⚙️ **设置页**：长按/点击右上角齿轮进入，可改相机 IP、物理键绑定、曝光参数轮询等。
- 📡 **手表定位**：连接相机时读取手表 GPS（Toast + 状态栏提示），用于记录拍摄位置。
- 🔌 **开机自启**：`BootReceiver` 监听 `BOOT_COMPLETED`，前台服务 `CameraService` 常驻保活物理键监控。

---

## 硬件与运行环境

| 项目 | 值 |
|---|---|
| 相机 | Sony ILCE-6100（A6100），WiFi 遥控开启后 SSID 形如 `DIRECT-0qE1:ILCE-6100` |
| 相机 REST 端点 | `http://192.168.122.1:10000/sony/camera` |
| 手表 | CD_Watch_A，408×502 方形屏，density 200，Android 9（API 28），arm64 |
| 输入设备 | 触摸屏 `hyn_ts`(event7) / 侧键 `gpio-keys`(event6, keycode 67) / 指纹 `madev`(event1, ABS_X=0 / ABS_Y=1) |
| minSdk / targetSdk / compileSdk | 26 / 29 / 34 |
| Kotlin / Gradle / AGP | 1.9.20 / 8.2 / 8.2.0 |
| **JDK** | **必须 17**（AGP 8.2 硬性要求；系统默认 JDK 11 会构建失败） |

> ⚠️ 本工程只有 `gradlew.bat`（Windows）。在 Windows 上用 `.\gradlew.bat` 构建；JAVA_HOME 必须指向 Windows 格式路径（如 `C:\Program Files\Microsoft\jdk-17.0.6.10-hotspot`），不要用 MSYS `/c/...` 形式。

---

## 架构与目录结构

```
a6100-watch-remote/
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/jsaiworld/camerawifi/
│       │   ├── MainActivity.kt          # UI、取景、状态栏、变焦按钮、GPS
│       │   ├── SetupActivity.kt         # 设置页
│       │   ├── BootReceiver.kt          # BOOT_COMPLETED 自启
│       │   ├── api/SonyRestApi.kt       # 索尼 Camera Remote API 封装
│       │   ├── model/DeviceProfile.kt   # 设备/物理键绑定配置
│       │   ├── service/CameraService.kt # 前台服务，物理键监控宿主
│       │   └── utils/
│       │       ├── AppConfig.kt         # SharedPreferences 配置（含版本守卫）
│       │       ├── KeyEventManager.kt   # 直读 /dev/input，解析 input_event
│       │       ├── RawInputHelper.kt    # 捕获输入设备事件
│       │       ├── RootHelper.kt        # root 辅助（开机脚本安装）
│       │       └── WifiDirectManager.kt  # WiFi-Direct 连接相机
│       └── res/                         # 布局/图标/毛玻璃按钮 drawable
├── scripts/
│   ├── 99-camerainput.sh    # 开机脚本：chmod 666 + SELinux 放通输入设备
│   ├── set_input_perms.sh   # 手动设置输入设备权限
│   ├── patch_sepolicy.sh    # 手动补 SELinux 规则
│   └── make_icons.py        # 生成各密度 launcher 图标（中心放大 1.2×）
├── docs/screenshot.png      # 文档用截图
├── build.gradle / settings.gradle / gradle.properties / gradlew.bat
└── gradle/wrapper/
```

---

## 工作原理

### 1. 索尼 Camera Remote API（REST）
所有相机控制走 HTTP JSON-RPC：`actZoom`（含 `actZoomPulse` 400ms 脉冲）、`actTakePicture`、`startLiveview`/`stopLiveview`、`getEvent`（取变焦位置/曝光参数）、`getFNumber/getShutterSpeed/getIsoSpeedRate/getExposureMode/getFlashMode` 等。网络层在 `SonyRestApi.kt`。

### 2. 物理键 / 指纹直读 `/dev/input`（无需 App 提权）
手表是 APatch root，但 **App 自身 `su` 被 APatch 拦截**，故 App 不能在运行时提权。解决方案是读取原始输入事件节点：

- `KeyEventManager` 对 `/dev/input/eventX` 用 `cat` + 24 字节 `struct input_event` 解析（`type@16, code@18, value@20`，**小端** `__s32`）。
- 指纹 `madev` 发出的是**离散 D-pad 脉冲**（`0→1→0`），旧逻辑用 `absThreshold=8` + delta 检测永远触发不了；修正为 `absThreshold=0` 的**上升沿触发**。
- 前提：`/dev/input` 设备节点权限 666 + SELinux 放通 —— 由开机脚本 `scripts/99-camerainput.sh` 完成（详见下文「已知坑」）。

### 3. 变焦档位同步
`CameraService` 物理键/指纹变焦成功后广播 `ZOOM_STEP`；`MainActivity` 用 `BroadcastReceiver` 接收并 `runOnUiThread` 更新档位与状态栏（后台服务 → UI 的跨进程/跨组件同步）。

---

## 快速开始（构建与安装）

### 前置条件
- Windows + **JDK 17**（Microsoft hotspot 或等价）
- Android SDK（已设 `local.properties` 的 `sdk.dir`，或 `ANDROID_HOME`）
- 手表开启 **USB 调试 / 网络调试**，与电脑同一网段（用数据线 `adb` 或 `adb connect <watch-ip>:5555`）

### 构建
```bat
set JAVA_HOME=C:\Program Files\Microsoft\jdk-17.0.6.10-hotspot
.\gradlew.bat assembleDebug --no-daemon
```
> 偶发 `graph.bin 拒绝访问` / `AccessDenied`（Windows 增量 desugar 缓存锁）——**重试一次即可**，无需 clean。

### 安装到手表
```bat
adb -s <watch-serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <watch-serial> shell am start -n com.jsaiworld.camerawifi/.MainActivity
```

---

## 使用说明

1. **连相机**：手表 WiFi 连到相机热点（`DIRECT-...:ILCE-6100`），App 自动连 `192.168.122.1:10000`。状态栏显示 `CONNECTED`。
2. **取景**：实时画面铺满屏幕，框内点击 = 快门。
3. **变焦（任选其一）**：
   - 屏幕**上下滑动**；
   - **指纹上下滑动**（madev）——最顺手；
   - **侧边物理键**（gpio-keys，keycode 67）；
   - 底部 **W（−）/ T（+）** 带圈按钮。
4. **状态栏**：
   - 第一行：`≈NNmm · HH:mm`（焦距为套机 16–50mm 估算 + 时间）；
   - 第二行：`模式(黄) [闪光灯图标] F光圈 S快门 ISO`。
5. **设置**：点右上角**实心齿轮**进入，可改相机 IP、物理键绑定。
6. **手表定位**：连相机时 App 读 GPS 并 Toast 提示 `GPS lat,lon`（仅记录，见下「已知坑」）。

---

## 已知限制与坑

- **焦距是估算值**：索尼 REST API **没有 `getFocalLength`**。当前用 `getEvent` 的 `zoomInformation` 位置，按 A6100 套机 **16–50mm** 线性估算成 `≈NNmm`；非套机或想要精确值，请改 `MainActivity.kt` 里的 `LENS_WIDE_MM / LENS_TELE_MM / ZOOM_MAX_POS`。
- **GPS 写不进相机照片**：手表 GPS 能读到，但索尼 REST API **没有 `setGeotag`**，无法给相机 EXIF 打地理标签。要真正地理标签需后期 PC 写入或用索尼 Camera Remote SDK（C SDK，非本 REST 接口）。
- **adb over WiFi 在切到相机 AP 时断开**：手表连相机热点后与原网络隔离，`adb` 会掉；物理键/指纹验证请在连原 WiFi 时做，或重连。
- **指纹 madev 是离散脉冲**：必须用 `absThreshold=0` 上升沿触发；用 delta 阈值会完全不触发（曾导致「快门成功、其他都不行」）。
- **`input_event.value` 小端**：arm64 上 value 必须 `buf[20]|buf[21]<<8|buf[22]<<16|buf[23]<<24`；写成大端会把按下解析成 `0x01000000`，物理键「完全不触发」。
- **SELinux 是真正的拦路虎**：文件权限 666 不够，`untrusted_app` 连 `/dev/input` 目录都 `search` 不了（avc denied）。必须 `magiskpolicy --live` 加：
  ```
  allow untrusted_app input_device dir { search open read getattr }
  allow untrusted_app input_device chr_file { open read getattr }
  ```
  该规则已写入 `scripts/99-camerainput.sh` 开机自动重放（live 补丁重启即失，必须靠开机脚本）。
- **JDK 必须 17**；工程仅 `gradlew.bat`，在 Windows 构建。

---

## English

**A6100 Watch Remote** turns a square Android smartwatch (CD_Watch_A, 408×502, API 28) into a wireless live-view shutter & zoom controller for the **Sony ILCE-6100 (A6100)** over the Sony Camera Remote API (REST).

Highlights:
- **Live view** — parses Sony's private liveview frame format (16-byte header + 120-byte reserved + JPEG); tap the frame to shoot.
- **Four zoom methods** — screen swipe · **fingerprint swipe** (reads raw `madev` ABS events as D-pad pulses) · side hardware key · W/T circled +/− buttons.
- **Two-line status bar** — line 1: estimated focal length `≈NNmm` + clock; line 2: exposure mode (A/S/P/M) + flash icon + `F S ISO`.
- **No app root needed** — physical-key & fingerprint input are read straight from `/dev/input`; an APatch boot script (`scripts/99-camerainput.sh`) relaxes SELinux so the unprivileged app can open the nodes.
- **Watch GPS** — read and shown on connect (record only; Sony REST API has no `setGeotag`, so it cannot be written into photo EXIF).

See the Chinese sections above for build/setup details.

---

## 许可

MIT License. © 2026 简思空间 (jsaiworld).

本工程为个人智能体项目（JS-companion）的配套工具，按「现状」提供，不保证适配所有索尼机型或手表固件。
