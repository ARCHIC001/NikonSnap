# NikonSnap

**面向尼康 Z 系列无反相机的 Android 高速无线图传与暗房审片客户端**

[![Platform](https://img.shields.io/badge/Android-13%2B%20(API%2033%E2%80%9336)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Version](https://img.shields.io/badge/Release-v1.0.0-E6BE4E)](https://github.com/ARCHIC001/NikonSnap/releases/tag/v1.0.0)
[![Protocol](https://img.shields.io/badge/Protocol-PTP%2FIP%20TCP%2015740-4A90E2)](#技术架构与模块)
[![UI](https://img.shields.io/badge/UI-Jetpack%20Compose%20%2B%20AGSL%20Shaders-7F52FF)](#视觉设计与动效细节)

NikonSnap 专为追求纯净暗房体验与高效率工作流的尼康摄影师打造。无需任何商业绑定或云端中转，手机直连相机 Wi-Fi 即可高速浏览卡槽文件、以硬件级 HDR 审阅 10-bit HLG `.HIF` 照片、按需下载 **JPG 原分辨率 / 12 MP / 5 MP / RAW / MOV / N-RAW / RED RAW (`.R3D`)**，并自动分类归档至手机系统相册。

---

## 界面预览

### 1. 光学连接与 FX / DX 画幅识别 · 设置拨盘

| FX 全画幅直连 (`NIKON Z 8`) | DX 半画幅直连 (`NIKON Z 50II`) | 设置与机械保活拨盘 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/connect-fx-z8.png" alt="Nikon Z 8 FX 全画幅光学光圈连接界面" width="260" /> | <img src="docs/screenshots/connect-dx-z50ii.png" alt="Nikon Z 50II DX 半画幅光学光圈连接界面" width="260" /> | <img src="docs/screenshots/settings-dial.png" alt="设置页与机械滚轮保活刻度盘" width="260" /> |

- **机械光圈与传感器动效**：连接时，9 叶片钛合金光圈从 `f/11` 顺滑展开至 `f/1.2` 全开状态，AGSL 着色器随机身型号自动呈现 **FX 全画幅 (`1.0×`)** 或 **DX 半画幅 (`0.66×`)** 3:2 CMOS 传感器并伴随无缝 `2π` 周期光学干涉流光。
- **精致暗房排版**：正文与机身型号采用高可读 **Open Sans**，品牌铭文、序列号、`SLOT` 卡槽徽标、EXIF 参数条与拨盘刻度点缀 **LG1056** 相机刻字字体。

### 2. 双卡相册 · 暗房大图 HDR 审阅 · 智能下载规格 · 高速传输

| 存储卡槽浏览 | 照片墙与格式角标 (`HIF HDR` / `N-RAW`) |
| :---: | :---: |
| <img src="docs/screenshots/gallery-cards.png" alt="CFexpress 与 SDXC 双存储卡槽卡片" width="260" /> | <img src="docs/screenshots/gallery-grid.png" alt="相册网格与 JPG NEF HIF HDR MOV N-RAW 角标" width="260" /> |

| 暗房大图审阅 (`HIF HDR` · 42dp 等高胶囊) | 智能下载规格弹窗 (`原分辨率 / 12MP / 5MP / RAW`) | 高速传输队列与实时测速 HUD |
| :---: | :---: | :---: |
| <img src="docs/screenshots/preview-loupe.png" alt="暗房全屏大图预览与 HDR 徽标及底栏滚轮" width="260" /> | <img src="docs/screenshots/download-options.png" alt="自动配对 RAW+JPG 并提供原分辨率 12MP 5MP 选项" width="260" /> | <img src="docs/screenshots/transfer-queue.png" alt="实时传输速度 HUD 与队列管理" width="260" /> |

---

## 核心特性

1. **多格式专业影像全链路支持**
   - **JPG**：支持 **原分辨率**、**12 MP**、**5 MP** 三档导出，缩放过程采用 `inSampleSize` 采样过滤并完整保留原始 EXIF（机背型号、镜头参数、快门/光圈/ISO、拍摄时间、GPS 与方向标识）。
   - **RAW 静态照片**：完整支持尼康 `.NEF` / `.NRW` / `.DNG` 无损原片，单张浏览时自动配对同文件夹中的 `RAW + JPG` / `RAW + HIF`。
   - **HIF (10-bit HLG HDR) 与原生 HDR 显示**：支持尼康 `.HIF` / `.HEIF` 文件识别、筛选、`HIF HDR` 徽标提示；开启预览时自动将 Activity 窗口切换至 `ActivityInfo.COLOR_MODE_HDR` 并由 `ImageDecoder` 解码色彩空间以释放屏幕 HDR 高光动态范围。
   - **电影与常规视频**：支持 `.MOV` / `.MP4`，以及尼康旗舰无反专用的 **N-RAW (`.NEV`)** 与 **RED RAW / REDCODE RAW (`.R3D`，适用 NIKON ZR)** 电影原始视频。
2. **智能 MediaStore 系统归档**
   - 开启「按机型与拍摄年月归档」或默认平坦模式，自动遵循 Android 13–16 Scoped Storage 规范：
     - 静态照片（JPG / HIF / NEF）→ `Pictures/Nikonsnap[/机型/YYYYMM]`
     - 常规视频（MOV / MP4）→ `Movies/Nikonsnap[/机型/YYYYMM]`
     - 原始编码电影视频（`.NEV` N-RAW / `.R3D` RED RAW）→ 优先写入 `Movies/Nikonsnap`，若系统媒体库限制 RAW 视频 MIME 则无损保后缀降级写入 `Download/Nikonsnap`，绝不丢片或篡改扩展名。
3. **断点续传与链路高可靠**
   - 基于 PTP/IP `GetPartialObject (0x101B)` 4 MiB 分块流式写入 `.part` 暂存文件；意外断线自动保存偏移量并在重连后无缝续传，不支持分块的旧固件自动降级 `GetObject`。
   - 5 阶指数退避自动重连（`1s → 2s → 4s → 8s → 15s`）并重新拉取 `DeviceInfo` 与存储卡状态；显式点击「断开连接」后锁止后台误重连，支持在「手动连接」弹窗直接切换其他机身 IP。
   - **已规避已知固件坑位**：禁用会导致 Nikon Z 8 触发 TCP RST 掉线的电量轮询属性，保活采用轻量 `GetStorageIDs`。
4. **相机质感交互与震动反馈**
   - 支持全屏大图下的底部胶片预览条 + 模拟指令拨盘滚轮快速切图（逐格刻度震动 `dialDetent`）、双指捏合/双击放大，以及「空闲保活探测」机械刻度盘。

---

## 支持机型兼容矩阵

NikonSnap 通过 `NikonCameraCatalog` 自动识别以下尼康 Z 卡口无反机身并匹配传感器画幅比例（也兼容自动后缀规范化及后续固件）：

| 传感器画幅 | 已适配代表机型 |
| --- | --- |
| **FX 全画幅** (`1.0×` 传感器框) | `NIKON Z 9` / `Z 9II` · `NIKON Z 8` · `NIKON Z 7` / `Z 7II` · `NIKON Z 6` / `Z 6II` / `Z 6III` · `NIKON Z 5` / `Z 5II` · `NIKON Z f` · `NIKON ZR` *(含 RED RAW `.R3D`)* |
| **DX 半画幅** (`0.66×` 传感器框) | `NIKON Z 50` · `NIKON Z 50II` · `NIKON Z fc` · `NIKON Z 30` |

> 提示：同样兼容采用尼康标准 PTP/IP 协议的 F 卡口无线机身；传输速度受手机与相机之间 Wi-Fi 频段（建议在相机热点设置中开启 **5 GHz**）影响。

---

## 操作与使用指南

### 第一步：下载与安装

1. 前往本仓库 [Releases 页面](https://github.com/ARCHIC001/NikonSnap/releases) 下载最新安装包 `NikonSnap-v1.0.0.apk`。
2. 在 Android 13 或更高版本手机上打开 APK（首次安装需授权「安装未知应用」）。
3. 首次启动请授予 **「附近 Wi-Fi 设备」**、**「位置信息」**（部分国产 ROM 读取当前 Wi-Fi SSID 需要此权限）与 **「通知」** 权限，以便在后台稳态保活并保持大图高速续传。

### 第二步：连接相机（支持两种无线方式）

#### 方式一：相机 Wi-Fi 热点直连（AP 模式 · 户外最常用）
1. 在相机上打开：`MENU` → **网络菜单** → **连接到智能设备** → **Wi-Fi 连接** → **建立与智能设备的 Wi-Fi 连接**。
2. 手机进入系统 **Wi-Fi 设置**，连接到相机屏幕显示的 SSID（如 `NIKON_Z8_xxxx`）并输入密码。
3. 手机弹出「当前 WLAN 不可上网，是否切换网络」时，**务必选择「保持连接」**。
4. 切回 NikonSnap：应用会自动探测相机热点网关并完成握手机链；也可直接轻触首页中央的 **光学镜头核心** 或 **「连接相机」** 立即触发。

> 排障建议：请退出尼康官方 SnapBridge 等同类占线 App，同一时刻相机 PTP/IP 仅允许一个控制端接入。若长时间未传图导致相机自动关闭热点，重新在机身选择「建立 Wi-Fi 连接」即可。

#### 方式二：接入同一路由器（STA 局域网模式）
1. 将相机通过网络菜单接入与手机相同的路由器 / 便携热点，并在「设置」中开启 **「同网段自动发现」**。
2. 点击首页右上角 **手动连接图标（`<••>`）**：
   - 点击 **「在当前 Wi-Fi 自动搜索相机」** 自动扫描同网段 `15740` 端口；
   - 或直接填写相机屏幕上显示的局域网 IP（支持 `IP` 或 `IP:Port` 格式，例如 `192.168.31.88` 或 `10.0.2.2:15740`），点击 **「立即直连」**。已连接状态下也可直接输入新地址无缝切换相机。

### 第三步：浏览、筛选与 HDR 大图审阅

1. 连接成功后，点击首页 **「进入相机相册」** 或底部 **「相册」** 选项卡。
2. 顶部支持切换 **「存储卡」**（独立显示 `SLOT 1` / `SLOT 2` 容量刻度条与目录树，如 `CFexpress Type B` / `SDXC UHS-II`）和 **「机内标记」**（读取相机上标记「传至智能设备」的照片列表）。
3. 进入文件夹（如 `DCIM → 100Z8_01`）后：
   - 点击右上角 **筛选按钮**，可按「全部 / 照片 / 视频」、精确文件后缀（`JPG` / `HIF` / `NEF` / `MOV` / `N-RAW` / `R3D`）以及时间/文件名排序。
   - 轻触任意缩略图进入 **暗房全屏大图预览**：
     - 上下隐藏/呼出悬浮 HUD，支持双指缩放与双击 2.5× 对焦检查；
     - 底部可滑动缩略图胶片条或拨动 **精密刻度滚轮** 快速切图；
     - 查看 `.HIF` 照片时，右上状态栏展示金色 `HDR` 徽标，屏幕自动切入硬件 HDR 高动态模式。

### 第四步：选择下载规格与批量传图

1. **单张下载**：在大图预览底部点击 **「下载选项」**，弹出规格选择面板：
   - 若相机中同时存有同名 `RAW + JPG`（或 `RAW + HIF`）双格式，面板会自动识别并在同一菜单中同时提供：
     - **JPG · 原分辨率**（完整像素与体积）
     - **JPG · 12 MP**（自动等比例缩边至约 1200 万像素 + 完整 EXIF，适合高清修图与分享）
     - **JPG · 5 MP**（自动等比例缩边至约 500 万像素 + 完整 EXIF，极速轻量发布朋友圈/小红书）
     - **HIF · 原分辨率 (10-bit HDR)** / **RAW 原始文件 (NEF)** / **视频原片 (MOV / MP4 / N-RAW / R3D)**
   - 点按任意选项即刻开始传输。
2. **多选批量下载**：
   - 在相册网格长按任意照片，或点击右上角 **多选图标** 勾选多张照片/视频。
   - 点击底部悬浮栏 **「下载 (N)」**，可选择范围（全部已选 / 仅 JPG·HIF / 仅 RAW）以及统一 JPG 输出分辨率（原图 / 12 MP / 5 MP），HIF、RAW 与各类视频自动保持原始无损格式。
3. **传输管理**：进入 **「传输」** 页可实时查看 **MB/s 传输速率 HUD、剩余容量、ETA 预计耗时**，并支持单任务暂停、继续、失败重试、取消以及查看/清空历史记录。

### 第五步：个性化偏好（「设置」页）

- **空闲保活探测拨盘**：横向拨动或点按机械刻度选择 `10s / 20s / 45s / 90s / 关闭`，平衡防休眠与省电。
- **断线自动重连**：热点信号波动断链后自动重连并恢复未完成下载。
- **同网段自动发现**：是否在 STA 路由器环境下启用局域网自动扫描。
- **按机型与拍摄年月归档**：开启后文件自动整理至 `<媒体目录>/Nikonsnap/<相机型号>/<YYYYMM>`。
- **清理缩略图缓存 / 清除已记住相机**：一键释放空间或清除上次 SSID / IP 绑定。

---

## 开发者构建与模拟测试指南

### 环境要求
- **JDK 21**（推荐 Homebrew OpenJDK 21）
- **Android SDK**（`compileSdk = 36`, `minSdk = 33`, `targetSdk = 36`）

### 编译与测试命令

```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"

# 运行 ptpip 协议层与 app 业务逻辑全量单元测试，并打包 Debug / Release APK
./gradlew :ptpip:test :app:testDebugUnitTest :mockcamera:classes :app:assembleDebug :app:assembleRelease
```

### 使用内置模拟相机 (`:mockcamera`) 联调各种机身

无需实体相机即可在 Android 模拟器上完整体验所有 Nikon Z 机型与格式（`10.0.2.2` 即宿主机回环地址）：

```bash
# 默认启动 NIKON Z 8 (含 JPG, NEF, HIF HDR, MOV, N-RAW .NEV 与 RED RAW .R3D)
./gradlew :mockcamera:runDemo

# 或指定端口与机身预设 (支持: z8, z9, z6iii, zf, zr, z5ii, z50ii, zfc, z30)
./gradlew :mockcamera:runDemo --args="--model=zr --port=15740"
./gradlew :mockcamera:runDemo --args="--model=z50ii --port=15741"
```

### 技术架构与模块

```text
nikonsnap/
├── ptpip/        # 纯 Kotlin PTP/IP 客户端协议栈（TCP 15740 双通道命令+事件流、WMU GUID、分块流传输、事件保活）
├── app/          # Jetpack Compose Android 客户端（AGSL 光学/光圈着色器、Room v3 断点续传队列、ImageDecoder HDR、EXIF JpegResizer）
└── mockcamera/   # 纯 JVM 模拟相机服务端与多机型（Z 8 / Z 9 / Z 6III / Z f / ZR / Z 50II / Z fc / Z 30）样本生成器
```
