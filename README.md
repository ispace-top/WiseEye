<div align="center">
  <img src="docs/banner.svg" alt="慧眼 WiseEye — 把闲置 Android 手机变成标准 IP 摄像头" width="100%">

  <p><img src="docs/app-icon.png" width="84" alt="慧眼 App 图标"></p>

  <h1>慧眼 WiseEye</h1>

  <p><b>把闲置的 Android 手机，变成一台标准的 ONVIF / RTSP 网络摄像头。</b><br/>
  零额外硬件投入，装上 App 就能被 EasyNVR、VLC、NVR 录像机直接发现和拉流。</p>

  <p>
    <a href="https://github.com/ispace-top/WiseEye/releases/latest"><img src="https://img.shields.io/github/v/release/ispace-top/WiseEye?display_name=tag&style=flat-square&label=release" alt="Latest Release"></a>
    <a href="https://github.com/ispace-top/WiseEye/releases/tag/dev"><img src="https://img.shields.io/badge/dev-build-orange?style=flat-square&logo=android&logoColor=white" alt="Dev Build"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="License: MIT"></a>
    <a href="https://github.com/ispace-top/WiseEye/stargazers"><img src="https://img.shields.io/github/stars/ispace-top/WiseEye?style=flat-square&color=e8b44c" alt="Stars"></a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Android-5.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 5.0+">
    <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.0">
    <img src="https://img.shields.io/badge/H.264%20%2B%20AAC-hardware-4C8DFF?style=flat-square" alt="Hardware codec">
    <img src="https://img.shields.io/badge/ONVIF-Profile%20S-9CC4FF?style=flat-square" alt="ONVIF Profile S">
  </p>
  <p>
    <a href="https://linux.do" alt="LINUX DO">
      <img src="https://img.shields.io/badge/LINUX-DO-FFB003?style=flat-square" alt="LINUX DO 社区">
    </a>
  </p>
</div>

---

## 🎬 演示

<p align="center">
  <img src="docs/media/demo.gif" alt="WiseEye 演示：旧手机开始推流并生成 RTSP 地址" width="820">
</p>

<p align="center">
  <a href="https://github.com/ispace-top/WiseEye/blob/main/docs/media/demo.mp4">查看完整演示视频（约 42 秒，MP4）</a> · 录制于 Android 16 模拟器（虚拟摄像头；演示为旧版界面，当前界面见下方预览）
</p>

演示内容：开始推流 → 实时预览与 RTSP 地址 → 视频参数 / RTMP / 开机自启设置 → 三步上手。

---

## 📸 界面预览

<p align="center">
  <img src="docs/screenshots/main.png" alt="WiseEye 新主界面（停止状态）" width="420">
  <br/><sub>新主界面（停止状态）：左上角信息卡显示状态 / 推流格式 / 分辨率，并直接显示第一条推流地址（中间省略）与圈内叹号，点击叹号、地址行或整个信息卡可查看详细地址；右上角时间块显示录像状态（录制中为闪烁的红色 REC，未录像时显示带斜线的存储图标）与时间，并内置熄屏推流按钮与设置齿轮；底部为切换镜头、开始/停止推流、旋转屏幕三个按钮</sub>
</p>

<p align="center">
  <img src="docs/screenshots/splash.png" alt="WiseEye Splash 启动页" width="260">
  <br/><sub>Splash 闪屏：品牌启动页约 1 秒后进入主页；首次启动还会弹出不可取消的隐私政策同意弹窗</sub>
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
| 🎨 界面 | iOS HIG 风格：系统分组背景、圆角卡片；首页全屏预览，左上角信息卡显示推流状态、格式、分辨率与第一条推流地址（中间省略；点击叹号、地址行或整卡弹出连接信息），右上角时间块显示录像状态（录制中为闪烁的红色 REC，未录像时显示带斜线的存储图标）与实时日期时间，并内置熄屏推流按钮与设置齿轮；底部保留「切换镜头 / 开始推流或停止推流 / 旋转屏幕」三个按钮（主按钮居中、切换镜头与旋转屏幕分居两侧）；设置与关于页均有横竖屏布局并适配挖孔与安全区；「眼睛 + 监控支架」App 图标 |
| 🚀 启动与隐私 | 启动时显示品牌 Splash 闪屏；首次启动须先同意隐私政策（不可取消），未同意前不申请相机/麦克风权限、不开始推流；「关于」页提供隐私政策、第三方 SDK 清单与开源代码说明入口（MIT 许可证、GitHub 源码与第三方组件说明） |
| 🎙️ 音频采集 | AudioRecord 采集 + MediaCodec AAC-LC 硬编码（16 kHz 单声道） |
| 📡 RTSP 服务端 | 自研实现：RTP over TCP（interleaved）、RFC 6184 H.264、RFC 3640 AAC、SDP 双轨描述、Digest 鉴权 |
| 🧩 RTSP 双码流 | 主码流地址保持不变（默认 `8554/live`），新增低清子码流（端口 +1，默认 `8555/live_sub`）。子码流默认开启，自动按主画面比例生成 640 宽以内、最高 15 fps、512 kbps 的第二路编码，适合网页 / NVR 多画面预览；设置页可单独关闭。 |
| 🔍 ONVIF | WS-Discovery 自动发现 + Device / Media / PTZ 服务 + WS-Security（UsernameToken）鉴权；子码流开启时 `GetProfiles` 同时提供 `MainProfile` 与 `SubProfile`，`GetStreamUri` 按 Profile 返回对应地址 |
| 💾 本地循环录像 | 默认关闭。开启后随推流把主码流保存为约 60 秒一段的 MP4，按关键帧分段，无需二次编码；同时受「最多保留天数」和「存储空间上限」约束，超限自动删除最旧录像。录像位于应用专属目录，卸载应用会清空；当前不提供相册导出与回放 |
| 🎮 云台变焦 | 支持前端/后端多摄切换，PTZ 连续/绝对/相对变焦（Strategy + Factory 设计模式） |
| 📹 推流方式 | 可在设置中选择「仅 RTSP」「仅 RTMP」「RTSP + RTMP」；主页左上角信息卡显示当前推流格式，点击信息卡在弹窗中查看并复制主码流、子码流与 RTMP 地址。RTMP 为自研轻量客户端（握手 / AMF0 / FLV），支持 `rtmp://` 与 `rtmps://`、带 query/token 的推流地址、MediaMTX 单段路径 |
| 🔋 7×24 值守 | 前台服务 + CPU / Wi-Fi / 组播三把锁 + 看门狗自动重启 + 开机自启（更新后也自动恢复）+ 熄屏推流；首页右上角时间块或设置页「系统」中可一键熄屏（设备管理员授权） |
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
adb install -r WiseEye-v1.2.7.apk
```

> 💡 当前 CI 用仓库 Secrets 中同一把固定的发布密钥给 dev 与 release 签名，可直接覆盖升级。旧的 v1.0.0 / dev APK 是临时 debug 证书签名的，从这个旧包升到新包需要**卸载一次**（会丢设置）。详见[签名配置](#cicd-自动发布)。

## 🚀 快速开始

1. 在手机上安装并打开 **慧眼 WiseEye**。启动时先显示 Splash 闪屏；首次启动会弹出不可取消的隐私政策同意弹窗。同意后授予相机、麦克风权限（Android 13+ 还需通知权限以显示前台服务通知）；
2. 点击底部 **「开始推流」**，左上角信息卡会变为「推流中」；点击信息卡打开「连接信息」弹窗即可查看 RTSP 主码流地址，例如：

   ```
   rtsp://admin:admin123@192.168.1.23:8554/live
   ```

3. 在同一局域网的电脑 / NVR / EasyNVR 中添加该 RTSP 地址即可观看；
4. 子码流默认开启，连接信息弹窗中会显示子码流地址，例如 `rtsp://admin:admin123@192.168.1.23:8555/live_sub`；NVR 可用主码流录像，网页 / 多画面预览可用子码流。
5. 支持 ONVIF 的录像机 / 平台可以直接「自动发现」这台设备，无需手动填地址；子码流开启时可在设备 Profile 中选择 `MainProfile` 或 `SubProfile`。

> ⚠️ **默认账号 `admin` / 密码 `admin123`，请在设置页及时修改**（RTSP 与 ONVIF 共用）。

## ⚙️ 配置项

在主页底部点击「设置」进入设置页：

| 配置 | 默认值 | 说明 |
| :--- | :---: | :--- |
| 分辨率 | 1280×720 | 640×480 / 1280×720 / 1920×1080 |
| 帧率 | 25 fps | 15 / 20 / 25 / 30 |
| 视频码率 | 2 Mbps | H.264 硬编码码率，按网络状况调整 |
| 推流方式 | 仅 RTSP | 仅 RTSP / 仅 RTMP / RTSP + RTMP；旧版已填 RTMP 地址的用户自动视为双路 |
| RTSP 端口 | 8554 | 修改后需重新开播 |
| RTSP 子码流 | 开启 | 第二路低清视频，仅 RTSP / 双路模式生效；使用「RTSP 端口 + 1」，避开 ONVIF 的 8000 端口；修改后需重新开播 |
| 账号 / 密码 | admin / admin123 | RTSP Digest 与 ONVIF WS-Security 共用 |
| RTMP 推流地址 | 空 | 选择 RTMP 或双路时必填；支持 rtmp://、rtmps://、带 query/token 的 URL 与 MediaMTX 单段路径 |
| 本地循环录像 | 关闭 | 随推流录制主码流；文件保存在应用专属目录，约 60 秒一段；修改后需重新开播 |
| 录像最多保留天数 | 7 天 | 1 / 3 / 7 / 14 / 30 天；超过天数或空间上限任一条件即删除最旧录像 |
| 录像存储空间上限 | 4 GB | 1 / 2 / 4 / 8 / 16 / 32 GB；容量上限是硬限制（按已完成分段计算） |
| 推流时保持屏幕常亮 | 开启 | 推流期间保持屏幕不自动熄灭；熄屏可在首页右上角点熄屏按钮，或设置页「系统」中使用「推流时一键熄屏」（首次需授予设备管理员权限），熄屏后前台服务继续推流 |
| 推流时一键熄屏 | — | 首页右上角时间块内的熄屏按钮，或设置页「系统」；推流中点击后立即熄屏，前台服务继续运行（首次需授予设备管理员权限） |
| 开机自启 | 关闭 | 开机后自动开始推流，应用更新后也会恢复（Android 14+ 改为发通知，点击后恢复推流） |
| 输出方向 | 横屏 | 主页右侧「旋转屏幕」按钮或设置页「视频」中均可切换横屏 / 竖屏；主页按钮立即生效并重启正在运行的推流，设置页保存后自动切换 |

> ⚠️ 设置页「高级功能」右侧的叹号图标可查看长时间运行的耗电、发热、电池老化与 Flash 寿命提醒。双码流与本地循环录像会增加 CPU/GPU 占用、发热和闪存写入量，请按需开启、保持手机通风并使用可靠电源。以 2 Mbps 估算，录像约 0.9 GB/小时（不含音频）；请按实际码率设置空间上限。

### 本地录像说明

- 录像与推流共用同一路主编码器输出，不需要额外编码；文件约 60 秒一段，切换分段时等待下一个关键帧。
- 文件位于应用专属目录 `Android/data/top.ispace.wiseeye/files/Movies/WiseEyeRecordings`（`getExternalFilesDir` 不可用时退回应用内部目录），无需存储权限；卸载应用会一并删除。
- 每次分段完成时检查保留策略：先删除超过保留天数的文件，再在总大小超过上限时从最旧文件开始删除。磁盘剩余空间低于约 128 MB 时会暂停开新分段，待空间充足后自动恢复。
- 手机被强制杀掉或突然断电时，正在写入的最后一段可能来不及完成 finalize；关键录像建议接入 NVR 或及时备份。
- 当前版本只提供本地写入与自动清理，暂不提供应用内回放、相册导出或删除单条录像的界面，后续可按需增加。

## 🌐 端口与协议

| 服务 | 端口 / 协议 | 说明 |
| :--- | :--- | :--- |
| RTSP 主码流 | `8554/TCP` | 视频 + 音频双轨，RTP over TCP，Digest 鉴权；路径 `/live` |
| RTSP 子码流 | `端口 + 1 / TCP`（默认 `8555`） | 低清 H.264 + 共享 AAC 音频；路径 `/live_sub`；仅子码流开启且使用 RTSP 模式时监听 |
| ONVIF HTTP | `8000/TCP` | SOAP over HTTP，WS-Security 鉴权；`GetProfiles` 提供 `MainProfile` / `SubProfile` |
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

## 🔋 7×24 值守建议

- **保持充电**：长期运行时请插电，避免电池耗尽；
- **关闭电池优化**：设置 → 应用 → 慧眼 → 电池 → 「不受限制」（部分厂商 ROM 还需允许「自启动」「后台运行」）；
- **固定 IP**：在路由器上为手机做 DHCP 静态绑定，避免 RTSP 地址变化；
- **注意散热**：避免阳光直射与密闭空间，可适当降低分辨率 / 码率；
- 已支持**熄屏推流**：屏幕关闭后仍会持续编码推送，预览会自动释放以降低负载；可在首页右上角时间块点熄屏按钮，或在设置页「系统」中点「推流时一键熄屏」（首次需授予设备管理员权限，仅用 `force-lock` 策略）。默认开启「推流时保持屏幕常亮」，若个别 ROM 仍会在锁屏后停流，请保持该开关开启并将电池设为「不受限制」。
- **Android 5.0+**：最低支持 API 21；Android 5.0/5.1 使用 MediaCodec 轮询模式（无异步回调 API）实现同一套编码链路。
- **Android 14+ 开机自启**：Android 14 起系统禁止 App 在后台（`BOOT_COMPLETED`、进程被回收后的 `START_STICKY` 重启）创建 camera / microphone 类型的前台服务。App 会改发一条「WiseEye 推流待恢复」通知（需允许通知权限）；**点击通知打开 App 后会恢复推流**。Android 5.0–13 仍会开机直接开始；另兼容部分厂商的 `QUICKBOOT_POWERON` 广播。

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
- 欢迎提交 Pull Request，请先说明复现步骤或使用场景；
- 如果这个项目帮你盘活了一台旧手机，欢迎点个 **⭐ Star** 支持一下！

## 📄 License

本项目基于 [MIT License](LICENSE) 开源。

---

<div align="center">
  <sub>Made with ❤️ by <a href="https://github.com/ispace-top">爱思培斯 ispace-top</a> · <a href="https://ispace.top">ispace.top</a></sub>
</div>
