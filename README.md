<div align="center">
  <img src="docs/banner.svg" alt="慧眼 WiseEye — 把闲置 Android 手机变成标准 IP 摄像头" width="100%">

  <h1>慧眼 WiseEye</h1>

  <p><b>把闲置的 Android 手机，变成一台标准的 ONVIF / RTSP 网络摄像头。</b><br/>
  零额外硬件投入，装上 App 就能被 EasyNVR、VLC、NVR 录像机直接发现和拉流。</p>

  <p>
    <a href="https://github.com/ispace-top/WiseEye/releases/latest"><img src="https://img.shields.io/github/v/release/ispace-top/WiseEye?display_name=tag&style=flat-square&label=release" alt="Latest Release"></a>
    <a href="https://github.com/ispace-top/WiseEye/releases/tag/dev"><img src="https://img.shields.io/badge/dev-build-orange?style=flat-square&logo=android&logoColor=white" alt="Dev Build"></a>
    <a href="https://github.com/ispace-top/WiseEye/actions/workflows/build-and-release.yml"><img src="https://img.shields.io/github/actions/workflow/status/ispace-top/WiseEye/build-and-release.yml?branch=main&style=flat-square&label=CI" alt="CI"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="License: MIT"></a>
    <a href="https://github.com/ispace-top/WiseEye/stargazers"><img src="https://img.shields.io/github/stars/ispace-top/WiseEye?style=flat-square&color=e8b44c" alt="Stars"></a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Android-5.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 5.0+">
    <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.0">
    <img src="https://img.shields.io/badge/H.264%20%2B%20AAC-hardware-4C8DFF?style=flat-square" alt="Hardware codec">
    <img src="https://img.shields.io/badge/ONVIF-Profile%20S-9CC4FF?style=flat-square" alt="ONVIF Profile S">
  </p>
</div>

---

## 🎬 演示

<p align="center">
  <img src="docs/media/demo.gif" alt="WiseEye 演示：旧手机开始推流并生成 RTSP 地址" width="820">
</p>

<p align="center">
  <a href="https://github.com/ispace-top/WiseEye/blob/main/docs/media/demo.mp4">查看完整演示视频（约 42 秒，MP4）</a> · 录制于 Android 16 模拟器（虚拟摄像头）
</p>

演示内容：开始推流 → 实时预览与 RTSP 地址 → 视频参数 / RTMP / 开机自启设置 → 三步上手。

---

## 📸 界面预览

<p align="center">
  <img src="docs/screenshots/main.png" alt="WiseEye 推流主界面" width="820">
  <br/><sub>横屏输出主界面：半透明白色悬浮控制条（始终显示，尽量少遮挡摄像头画面）</sub>
</p>

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/settings-video.png" width="420" alt="横屏设置页"><br/><sub>横屏设置：两列分组卡片，充分利用横向空间</sub></td>
    <td align="center"><img src="docs/screenshots/settings-service.png" width="420" alt="竖屏设置页"><br/><sub>竖屏设置：单列分组表单，自动适配屏幕方向</sub></td>
  </tr>
</table>

---

## 💡 为什么是 WiseEye？

| 方案 | 成本 | 协议支持 | 数据是否出内网 |
| :--- | :---: | :--- | :---: |
| 购买成品 IP 摄像头 | 💰 100+ 元 | ONVIF / RTSP | 视品牌而定 |
| 旧手机 + 厂商云 App | 免费 | 私有协议 / 云平台 | ❌ 需要上传云端 |
| **慧眼 WiseEye** | **0 元** | **标准 RTSP / ONVIF** | ✅ 完全局域网内 |

家里吃灰的旧手机，摄像头、麦克风、Wi-Fi、电池全都有——缺的只是一个把画面"标准化"成监控协议的服务端。WiseEye 就是那个服务端：**自研 RTSP / ONVIF / RTMP 协议栈，不依赖任何云服务**。

## ✨ 功能特性

| 能力 | 说明 |
| :--- | :--- |
| 🎥 视频采集 | CameraX 采集 + MediaCodec H.264 硬编码，Surface 零拷贝直通编码器 |
| 🎨 界面 | iOS HIG 风格：系统分组背景、圆角卡片、胶囊按钮；主界面 / 设置 / 关于页各有横竖屏布局，并适配挖孔与系统栏安全区；地址用两行 4 字母的圆角方块徽标区分（蓝 RT/SP、紫 RT/MP）；切换摄像头、旋转屏幕、开始/停止均为图标圆形按钮；全新「眼睛 + 监控支架」App 图标（眼神望向由左上到右下） |
| 🎙️ 音频采集 | AudioRecord 采集 + MediaCodec AAC-LC 硬编码（16 kHz 单声道） |
| 📡 RTSP 服务端 | 自研实现：RTP over TCP（interleaved）、RFC 6184 H.264、RFC 3640 AAC、SDP 双轨描述、Digest 鉴权 |
| 🔍 ONVIF | WS-Discovery 自动发现 + Device / Media / PTZ 服务 + WS-Security（UsernameToken）鉴权 |
| 🎮 云台变焦 | 支持前端/后端多摄切换，PTZ 连续/绝对/相对变焦（Strategy + Factory 设计模式） |
| 📹 推流方式 | 可在设置中选择「仅 RTSP」「仅 RTMP」「RTSP + RTMP」；主页动态显示当前模式对应的地址，双路时两行同时显示。RTMP 为自研轻量客户端（握手 / AMF0 / FLV），支持 `rtmp://` 与 `rtmps://`（Telegram 直播）、带 query/token 的推流地址、MediaMTX 单段路径 |
| 🔋 7×24 值守 | 前台服务 + CPU / Wi-Fi / 组播三把锁 + 看门狗自动重启 + 开机自启（更新后也自动恢复）+ 熄屏推流；支持 Android 5.0+ 一键熄屏（设备管理员授权） |
| 🔌 USB 外置摄像头 | 摄像头切换轮询 后置 → 前置 → 系统 Camera2 暴露的 USB 外置摄像头（LENS_FACING_EXTERNAL）；只有 USB 摄像头的开发板会自动选中。存在超过 2 个朝向时点摄像头图标弹出「选择摄像头」列表，仅前后摄时直接切换。需开发板固件通过 Camera2 HAL 暴露 UVC 摄像头 |
| 📱 免 Root | 普通 App 即可运行，无需 Root、无需 Xposed |

## 📥 下载安装

| 渠道 | 下载 | 说明 |
| :--- | :--- | :--- |
| **稳定版** | [Latest Release](https://github.com/ispace-top/WiseEye/releases/latest) | 由 Release 自动打包上传 |
| **开发版** | [Dev Build](https://github.com/ispace-top/WiseEye/releases/tag/dev) | `main` 分支每次更新自动构建，包含最新代码 |

- 直接下载 APK 安装（首次安装需在系统中允许「安装未知来源应用」）；
- 或使用 ADB 安装：

```bash
adb install -r WiseEye-v1.2.5.apk
```

> 💡 当前 CI 用仓库 Secrets 中同一把固定的发布密钥给 dev 与 release 签名，可直接覆盖升级。旧的 v1.0.0 / dev APK 是临时 debug 证书签名的，从这个旧包升到新包需要**卸载一次**（会丢设置）。详见[签名配置](#cicd-自动发布)。

## 🚀 快速开始

1. 在手机上安装并打开 **慧眼 WiseEye**，授予相机、麦克风权限（Android 13+ 还需通知权限以显示前台服务通知）；
2. 点击 **「开始推流」**，界面会显示 RTSP 地址，例如：

   ```
   rtsp://admin:admin123@192.168.1.23:8554/live
   ```

3. 在同一局域网的电脑 / NVR / EasyNVR 中添加该 RTSP 地址即可观看；
4. 支持 ONVIF 的录像机 / 平台可以直接「自动发现」这台设备，无需手动填地址。

> ⚠️ **默认账号 `admin` / 密码 `admin123`，请在设置页及时修改**（RTSP 与 ONVIF 共用）。

## ⚙️ 配置项

在 App 内点击右上角 ⚙️ 进入设置页：

| 配置 | 默认值 | 说明 |
| :--- | :---: | :--- |
| 分辨率 | 1280×720 | 640×480 / 1280×720 / 1920×1080 |
| 帧率 | 25 fps | 15 / 20 / 25 / 30 |
| 视频码率 | 2 Mbps | H.264 硬编码码率，按网络状况调整 |
| 推流方式 | 仅 RTSP | 仅 RTSP / 仅 RTMP / RTSP + RTMP；旧版已填 RTMP 地址的用户自动视为双路 |
| RTSP 端口 | 8554 | 修改后需重新开播 |
| 账号 / 密码 | admin / admin123 | RTSP Digest 与 ONVIF WS-Security 共用 |
| RTMP 推流地址 | 空 | 选择 RTMP 或双路时必填；支持 rtmp://、rtmps://、带 query/token 的 URL 与 MediaMTX 单段路径 |
| 推流时保持屏幕常亮 | 开启 | 推流期间保持屏幕不自动熄灭；也可在推流时点主页顶部电源按钮一键熄屏（首次需授予设备管理员权限），熄屏后前台服务继续推流 |
| 开机自启 | 关闭 | 开机后自动开始推流，应用更新后也会恢复（Android 14+ 改为发通知，点击后恢复推流） |
| 输出方向 | 横屏 | 可切换竖屏；按提示把手机转成对应方向，横屏为双列设置、竖屏为单列布局，并自动适配安全区 |

## 🌐 端口与协议

| 服务 | 端口 / 协议 | 说明 |
| :--- | :--- | :--- |
| RTSP | `8554/TCP` | 视频 + 音频双轨，RTP over TCP，Digest 鉴权 |
| ONVIF HTTP | `8000/TCP` | SOAP over HTTP，WS-Security 鉴权 |
| WS-Discovery | `3702/UDP` | 组播自动发现（`NetworkVideoTransmitter`） |
| RTMP | 出站连接 | 可选，推往任意 RTMP 服务器；支持 RTMPS（TLS，默认 443 端口） |

ONVIF 设备服务地址（手动添加设备时使用）：

```
http://<手机IP>:8000/onvif/device_service
```

## 📺 接入指南

### VLC / ffplay

打开网络串流，或直接命令行拉流（推荐显式使用 TCP）：

```bash
ffplay -rtsp_transport tcp "rtsp://admin:admin123@192.168.1.23:8554/live"
```

### EasyNVR

1. **ONVIF 自动发现**：EasyNVR → 设备管理 → 添加设备 → ONVIF → 自动搜索（手机与 EasyNVR 需在同一网段，且允许 UDP 3702 组播）；
2. **RTSP 手动添加**：选择 RTSP，填写 `rtsp://admin:admin123@手机IP:8554/live`。

### 其他 NVR / ONVIF 客户端

- 手动添加 ONVIF 设备：填 IP、端口 `8000`、上面的账号密码；若客户端支持「ONVIF 发现」可直接扫描；
- 部分客户端默认使用 UDP 拉流，若黑屏请改为 **RTP over TCP**；
- 同一路编码支持多个客户端同时拉流，但共用同一个分辨率 / 帧率 / 码率配置。

## 🧠 技术架构

```mermaid
flowchart LR
    subgraph Phone["闲置手机 · WiseEye"]
        direction TB
        CAM["CameraX 采集"] --> VENC["MediaCodec<br/>H.264 硬编码"]
        MIC["AudioRecord 采集"] --> AENC["MediaCodec<br/>AAC 硬编码"]
        VENC --> MUX["StreamSinkMultiplexer"]
        AENC --> MUX
        MUX --> RTSP["RTSP 服务端 :8554<br/>RTP / RTCP / SDP"]
        MUX -.-> RTMP["RTMP 客户端<br/>（可选）"]
        MUX --> PREV["本地预览"]
    end

    subgraph Control["控制面"]
        WSD["WS-Discovery :3702"] --> ONVIF["ONVIF 服务 :8000<br/>Device / Media / PTZ"]
        ONVIF --> PTZ["多摄切换 / 变焦"]
    end

    RTSP -->|"RTSP over TCP"| CLIENT["EasyNVR / VLC / NVR / 监控平台"]
    RTMP -.->|"RTMP"| RSERVER["RTMP 服务器"]
    CLIENT -.->|"ONVIF 发现 & 云台控制"| ONVIF
```

协议栈全部手写，不依赖第三方流媒体库：

- **RTSP**：RFC 2326 会话管理，RTP over TCP interleaved，H.264（RFC 6184）与 AAC（RFC 3640）打包，SDP 双轨描述，Digest 鉴权；
- **ONVIF**：SOAP 1.2 + WS-Discovery（Probe / ProbeMatch），Device / Media / PTZ 服务，WS-Security UsernameToken（PasswordDigest / PasswordText）；
- **RTMP**：简单握手 + AMF0 命令 + FLV 封装（含 AVC / AAC 序列头）。

### 长时值守设计

```mermaid
flowchart LR
    S["StreamService<br/>前台服务"] --> L["三锁<br/>CPU / Wi-Fi / 组播"]
    S --> W["看门狗<br/>每 10s 检查视频帧心跳"]
    W -->|"15s 无帧"| R["自动重启推流"]
    B["BootReceiver<br/>开机自启"] --> S
    S --> N["常驻通知<br/>显示连接数 / 一键停止"]
```

## 📁 目录结构

```
WiseEye/
├── .github/workflows/
│   └── build-and-release.yml   # CI：dev / release APK 自动构建与发布
├── app/src/main/java/top/ispace/wiseeye/
│   ├── stream/                 # 采集 / 编码 / 前台服务 / 多路复用 / 变焦
│   ├── rtsp/                   # RTSP 服务端（会话、RTP 打包、SDP、Digest）
│   ├── onvif/                  # ONVIF 服务 + WS-Discovery
│   ├── rtmp/                   # RTMP 推流客户端
│   ├── keepalive/              # 三锁管理 / 看门狗 / 开机自启
│   ├── data/                   # SharedPreferences 配置存储
│   └── util/                   # H.264 工具 / 网络工具 / UI 工具
├── app/src/main/res/           # 布局、图标、主题
├── docs/banner.svg             # README 头图
├── build.gradle.kts            # 根构建脚本（AGP 8.7 / Kotlin 2.0）
└── gradle/                     # Gradle Wrapper 8.13
```

## 🔋 7×24 值守建议

- **保持充电**：长期运行时请插电，避免电池耗尽；
- **关闭电池优化**：设置 → 应用 → 慧眼 → 电池 → 「不受限制」（部分厂商 ROM 还需允许「自启动」「后台运行」）；
- **固定 IP**：在路由器上为手机做 DHCP 静态绑定，避免 RTSP 地址变化；
- **注意散热**：避免阳光直射与密闭空间，可适当降低分辨率 / 码率；
- 已支持**熄屏推流**：屏幕关闭后仍会持续编码推送，预览会自动释放以降低负载；推流时点主页顶部电源按钮可一键熄屏（首次需授予设备管理员权限，仅用 `force-lock` 策略）。默认开启「推流时保持屏幕常亮」，若个别 ROM 仍会在锁屏后停流，请保持该开关开启并将电池设为「不受限制」。
- **Android 5.0+**：最低支持 API 21；Android 5.0/5.1 使用 MediaCodec 轮询模式（无异步回调 API）实现同一套编码链路。
- **Android 14+ 开机自启**：Android 14 起系统禁止 App 在后台（`BOOT_COMPLETED`、进程被回收后的 `START_STICKY` 重启）创建 camera / microphone 类型的前台服务。App 会改发一条「WiseEye 推流待恢复」通知（需允许通知权限）；**点击通知打开 App 后会恢复推流**。Android 5.0–13 仍会开机直接开始；另兼容部分厂商的 `QUICKBOOT_POWERON` 广播。

## 🛠️ 开发与构建

环境要求：**JDK 17** 与 **Android SDK 34**（compileSdk 34 / minSdk 21）。

```bash
# 克隆仓库
git clone https://github.com/ispace-top/WiseEye.git
cd WiseEye

# 指定本机 Android SDK 路径
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # Windows: sdk.dir=C\:\\Android\\sdk

# 构建
./gradlew :app:assembleDebug      # 调试包
./gradlew :app:assembleRelease    # 正式包
```

产物位于 `app/build/outputs/apk/{debug,release}/`。

### CI/CD 自动发布

工作流：[`.github/workflows/build-and-release.yml`](.github/workflows/build-and-release.yml)

| 触发事件 | 任务 | 产物 |
| :--- | :--- | :--- |
| push 到 `main`（或手动触发） | Dev build | 更新预发布 [`dev`](https://github.com/ispace-top/WiseEye/releases/tag/dev) 的 `WiseEye-dev.apk`，并上传 Actions artifact |
| 发布 Release（published） | Release build | 正式版 APK 作为附件上传到该 Release |

**版本号规则**：开发版为 `<最新 Release 版本>-dev.<run_number>`；正式版版本名取 tag（去掉 `v` 前缀），`versionCode` 取工作流运行序号，保证单调递增。

**签名配置（release 必须）**：在仓库 `Settings → Secrets and variables → Actions` 添加以下 Secrets。正式版 job 在缺少 `KEYSTORE_BASE64` 时会直接失败（不再回退 debug 签名）；dev job 也会用同一把钥匙签名，这样两个渠道以及连续构建之间都能覆盖升级。

```bash
# 1. 生成签名密钥（妥善保管，丢失将无法覆盖升级）
keytool -genkeypair -v -keystore wiseeye-release.jks -alias wiseeye \
  -keyalg RSA -keysize 4096 -validity 36500

# 2. 导出 Base64（macOS）
base64 -i wiseeye-release.jks | pbcopy
# Linux: base64 -w0 wiseeye-release.jks
```

| Secret | 内容 |
| :--- | :--- |
| `KEYSTORE_BASE64` | keystore 文件的 Base64 内容 |
| `KEYSTORE_PASSWORD` | keystore 密码 |
| `KEY_ALIAS` | key 别名（如 `wiseeye`） |
| `KEY_PASSWORD` | key 密码 |

**发布新版本**：

```bash
git tag v0.2.0
git push origin v0.2.0
gh release create v0.2.0 --generate-notes
```

也可以在 GitHub 网页端创建 Release 并点击 Publish，工作流会自动构建并上传 APK。

> ⚠️ 签名密钥丢失后，已安装的用户无法再覆盖升级（只能卸载重装）。请同时备份 keystore 和密码。

## ❓ 常见问题

<details>
<summary><b>拉流黑屏 / 连接超时？</b></summary>

1. 确认手机与客户端在同一局域网，且没有开启 AP 隔离 / 访客网络隔离；
2. 检查 RTSP 地址、端口、账号密码是否正确；
3. 客户端若默认 UDP，请改为 **RTP over TCP**。
</details>

<details>
<summary><b>息屏或切后台后会中断吗？</b></summary>

不会。推流运行在前台服务中，并持有 CPU、Wi-Fi、组播三把锁；若 15 秒检测不到视频帧，看门狗会自动重启推流。但部分厂商 ROM 会强制清理后台，请按上文关闭电池优化、允许自启动。
</details>

<details>
<summary><b>ONVIF 自动发现搜不到设备？</b></summary>

确认手机与 NVR 在同一网段、路由器允许 UDP 3702 组播；也可以直接手动添加 RTSP 地址，不影响录像。
</details>

<details>
<summary><b>NVR 提示「快照获取失败」？</b></summary>

部分 NVR 会请求 ONVIF 快照（Snapshot）用于预览图，当前版本尚未实现快照接口，但**不影响 RTSP 拉流与录像**。
</details>

<details>
<summary><b>能同时被多个客户端拉流吗？</b></summary>

可以，RTSP 服务端会把同一路编码分发给多个客户端（共用同一分辨率 / 帧率 / 码率）。
</details>

<details>
<summary><b>没有声音 / 音频不同步？</b></summary>

音频为 AAC-LC 16 kHz 单声道 64 kbps；部分 NVR 只处理视频轨，可在客户端中忽略音频轨。
</details>

## 🤝 贡献与反馈

- 遇到问题或有功能建议，欢迎提 [Issue](https://github.com/ispace-top/WiseEye/issues)；
- 提交代码前请确保 `./gradlew :app:assembleDebug` 可以通过；
- 如果这个项目帮你盘活了一台旧手机，欢迎点个 **⭐ Star** 支持一下！

## 📄 License

本项目基于 [MIT License](LICENSE) 开源。

---

<div align="center">
  <sub>Made with ❤️ by <a href="https://github.com/ispace-top">爱思培斯 ispace-top</a> · <a href="https://ispace.top">ispace.top</a></sub>
</div>
