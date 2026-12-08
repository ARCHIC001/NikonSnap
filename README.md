<div align="center">

# NikonSnap

**专为尼康相机打造的轻量化极速无线传图、HDR 增强与 N-Log 视频调色助手**

[![Android](https://img.shields.io/badge/Android-13%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/ARCHIC001/NikonSnap/releases)
[![Release](https://img.shields.io/badge/Version-v1.1.0-E6B800?style=flat-square)](https://github.com/ARCHIC001/NikonSnap/releases)
[![Nikon Z](https://img.shields.io/badge/Nikon-Z%20Series%20Ready-FFE600?style=flat-square)](https://github.com/ARCHIC001/NikonSnap)
[![Features](https://img.shields.io/badge/Features-Ultra%20HDR%20%C2%B7%2010--bit%20HIF%20%C2%B7%203D%20LUT-555555?style=flat-square)](https://github.com/ARCHIC001/NikonSnap)
[![Privacy](https://img.shields.io/badge/Privacy-100%25%20Local-444444?style=flat-square)](https://github.com/ARCHIC001/NikonSnap)

脱离笨重耗电的官方套件。极速直连相机热点、原画质传输照片与视频、自动升级安卓原生 Ultra HDR、一键解决尼康 HIF 偏灰问题，并支持 N-Log 灰片视频实时套用 3D LUT 直出分享。

</div>

---

## 界面一览

### 连接首页 · 机身画幅自动识别 · 系统设置

| FX 全画幅相机已连接 (`NIKON Z 8`) | DX 半画幅相机已连接 (`NIKON Z 50II`) | 系统设置与机械刻度保活拨盘 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/connect-fx-z8.png" alt="FX 全画幅连接界面" width="260" /> | <img src="docs/screenshots/connect-dx-z50ii.png" alt="DX 半画幅连接界面" width="260" /> | <img src="docs/screenshots/settings-dial.png" alt="设置与机械保活拨盘" width="260" /> |

### 双存储卡相册 · 照片预览 · 独立规格下载

| 双卡槽与目录独立浏览 | 多格式相册网格与角标筛选 | 照片 / HIF HDR 大图审片 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/gallery-cards.png" alt="双存储卡相册" width="260" /> | <img src="docs/screenshots/gallery-grid.png" alt="相册网格视图" width="260" /> | <img src="docs/screenshots/preview-loupe.png" alt="HIF HDR 大图审片" width="260" /> |

### 照片与 HIF 规格选择 · HDR 与 LUT 全局管理

| 照片下载规格（JPG / RAW 组合） | 10-bit HIF 智能导出选项 | AI HDR 引擎、HIF 格式与 LUT 设置 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/photo-download-sheet.png" alt="照片下载规格菜单" width="260" /> | <img src="docs/screenshots/hif-download-sheet.png" alt="HIF 导出选项菜单" width="260" /> | <img src="docs/screenshots/settings-hdr-lut.png" alt="HDR 与 LUT 设置" width="260" /> |

### N-Log 视频独立预览 · 3D LUT 调色直出 · 高速传输队列

| 视频独立预览 · 实时 LUT 与长按对比 | 1080p 原帧率直出与自定义 `.cube` | 实时高速传输队列与速率监测 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/video-preview-lut.png" alt="视频实时 LUT 预览" width="260" /> | <img src="docs/screenshots/video-download-sheet.png" alt="视频下载规格菜单" width="260" /> | <img src="docs/screenshots/transfer-queue.png" alt="实时传输队列" width="260" /> |

---

## 核心功能亮点

- **全速无线直连与稳定保活**：针对尼康直连热点容易休眠断链的问题，内置可拨动调节的空闲保活心跳（`10s / 20s / 45s / 90s`），配合断线自动重连与同局域网自动发现，长传大容量照片或视频依然稳如有线。
- **AI Ultra HDR 增强（默认开启）**：下载普通相机 JPG 时自动为画面注入高光增强效果并封装为安卓原生 Ultra HDR 照片，在支持 HDR 显示的手机相册中立刻呈现通透的高光层次；下载交互依然一键直达，也可随时在「设置 → HDR 与画质增强」中切换增强模式或按需关闭。
- **尼康 10-bit `.HIF` 原生 HDR 完美适配**：尼康部分微单拍摄的 10-bit HLG `.HIF` 在多数安卓手机上无法正常解码或显示偏灰发暗。NikonSnap 不但能在审片时准确还原色彩与亮度，还提供 **Ultra HDR JPG（推荐）**、**标准 JPG**、**`.heic`** 与 **`.HIF 原档`** 四种下载格式，让相机里的 HDR 照片真正在手机相册亮起来。
- **照片与视频两套独立预览与下载逻辑**：写真静帧与动态视频彻底分离——看照片时按静止像素档位（原图·HDR / 12 MP / 5 MP）或加选 `NEF` RAW 原片下载；点开视频则直接进入视频专属调色预览与轻量化转码菜单，操作直觉互不干扰。
- **N-Log 视频 1080p 原帧率还原 & 3D LUT 实时预览**：
  - 外拍拍摄的 Log 灰片视频无需拖进电脑剪辑软件，在手机浏览时即可直接切换预览效果，**长按视频画面可随时对比 Log 原片与套色后差异**。
  - **内置 5 款尼康与 RED 官方 N-Log 还原 LUT**：`N-Log`（官方标准 Rec.709 还原）、`FilmBias`、`Offset`、`Bleach`、`Achromic`。
  - **支持导入第三方 3D LUT**：点击 `+ 导入 .cube` 即可添加任意标准 **`33×33×33` 或 `65×65×65` `.cube`** LUT 文件，预览与导出通用。
  - **严格保留拍摄原帧率**：输出适合微信、小红书、抖音快速分享的 **`1080p MP4`（`1920×1080`）**，24/25/30/50/60/120 fps 原帧率丝毫不丢，并可选「保留原色无 LUT」或「原片直出」。
- **双卡槽独立浏览与专业归档**：完整识别 CFexpress Type B、XQD 与双 SD 卡槽，同步读取机内评星标记，支持 `JPG`、`HIF`、`NEF`、`MOV`、`MP4` 及 `N-RAW (.NEV)`，并支持按**相机型号与拍摄年月**自动分类保存至手机系统相册。
- **离线纯净、零追踪**：无需登录账号，无需后台常驻全家桶服务，零联网上传，所有照片增强与视频调色均在手机本地完成。

---

## 支持机型一览

| 系列 / 类型 | 支持机型 | 自动识别画幅标识 |
| --- | --- | --- |
| **尼康 Z 系列全画幅** | Z 9 / Z 8 / Z 7II / Z 7 / Z 6III / Z 6II / Z 6 / Z 5II / Z 5 / Z f / ZR | **FX 全画幅** |
| **尼康 Z 系列半画幅** | Z 50II / Z 50 / Z fc / Z 30 | **DX 半画幅** |
| **兼容无线传输的单反** | D780 / D850 / D7500 / D500 等支持内置 Wi-Fi 无线连接机型 | **FX / DX 自动判定** |

---

## 操作使用手册

### 一、下载与安装
1. 前往 GitHub [Releases 页面](https://github.com/ARCHIC001/NikonSnap/releases) 下载最新安装包 **`NikonSnap-v1.1.0.apk`**（支持 **Android 13 及以上**系统的手机与平板）。
2. 在手机上允许安装未知来源应用后完成安装，首次打开请按提示授予相册存储或后台传输通知权限。

### 二、连接相机
1. 打开尼康相机菜单，进入 **设定菜单 → 连接至智能设备 → Wi-Fi 连接** 并开启相机热点（部分新机型需先关闭蓝牙唤醒或直接使用 **无线高速直连 / 接入点模式**）。
2. 在手机系统 Wi-Fi 设置中连接相机发出的热点名称并输入屏幕提示的密码。
3. **关键提示**：连接后系统弹出「此 WLAN 无互联网连接，是否切换网络」时，**务必选择「保持连接」**，否则系统会自动切回蜂窝网络导致传图中断。
4. 回到 **NikonSnap**，首页将在几秒内自动识别相机型号并进入就绪状态。如果手机与相机连接了同一路由器或手机个人热点，也可开启右上角的「局域网发现」进行自动搜寻。
5. 如相机连接中途意外断开，开启 **「设置 → 断线自动重连」** 即可在网络恢复后自动重连并续传队列任务。

### 三、浏览相册、照片预览与 Ultra HDR / HIF 下载
1. 点击首页的 **「进入相机相册」**，可自由切换相机内的 **双存储卡槽**（如 `SLOT 1 CFexpress Type B` / `SLOT 2 SDXC UHS-II`）或 **机内标记**筛选视图。
2. 点击照片卡片进入全屏审片模式，界面右上角可快速切换预览格或查看拍摄参数：
   - **普通 JPG 照片**：默认开启 **AI Ultra HDR 增强**，点击下载选择 `原图 · HDR`、`12 MP · HDR` 或 `5 MP · HDR`，在手机相册中即可享受高光立体感；若当前是 RAW+JPG 拍摄，可同时勾选随附的 `NEF` 源文件打包下载。如需改用极速模式或关闭 HDR 增强，可在 **「设置 → HDR 与画质增强」** 中调整。
   - **10-bit `.HIF` HDR 照片**：在网格上带有专属 `HIF HDR` 标识，大屏预览与下载会自动把尼康 HLG HDR 影调转换为现代手机标准显示效果；点击下载时可根据需求选用 **Ultra HDR JPG（推荐，最适合手机原生 HDR 相册查看与分享）**、**标准 JPG**、**`.heic`** 或保留 **`10-bit .HIF` 原档**，也可在设置里预设默认导出格式。

### 四、N-Log 视频预览与 3D LUT 调色下载
1. 在相册中点击任意视频文件（支持 `.MOV` / `.MP4` / `N-RAW` 标识）即可打开专属的 **视频预览面板**：
   - 画面下方提供实时 LUT 切换条，点击 **原片无 LUT / N-Log / FilmBias / Offset / Bleach / Achromic** 或已导入的自定义 LUT 即可实时预览还原色彩。
   - **长按视频画面任意位置**，即可临时关闭调色效果，直观对比 Log 灰片与还原后的色彩反差。
2. 点击底部主按钮可一键直接下载 **1080p + 当前所选 LUT** 的成品视频，或点击 **「更多规格」** 展开详细选项：
   - **1080p · 还原 LUT**：以 `1920×1080` 分辨率与**拍摄原始帧率**进行高品质转码并永久烘焙所选 3D LUT，导出为所有手机及社交软件均可直接播放的标准 MP4。
   - **1080p · 保持原色（无 LUT）**：保留相机原本的 Log 色彩与原帧率输出轻量级 `1080p MP4`，方便后续使用剪辑 App 自主调色。
   - **保留原视频文件**：原封不动保存相机内的原始高清/高码率 `.MOV` / `.MP4` / `.NEV` 源文件。
3. **导入第三方自定义 `.cube` LUT**：点击视频规格弹窗内或 **「设置 → 视频 LUT 与调色」** 右上角的 **`+ 导入 .cube`**，从手机文件中选取您的 **`33×33×33`** 或 **`65×65×65`** 标准 `.cube` 文件即可立刻在预览与转码中使用。

### 五、传输管理与本地相册归档
- 在下方切换至 **「传输」** 页面，可实时查看传输速度（MB/s）、已完成比例、剩余容量与预计耗时，并随时暂停、恢复或移除单条任务。
- 开启 **「设置 → 按机型与拍摄年月归档」** 后，下载的媒体将自动整理至系统相册目录 `Pictures / Nikonsnap/<相机型号>/<YYYY-MM>/` 与 `Movies / Nikonsnap/<相机型号>/<YYYY-MM>/`，避免杂乱堆叠。

### 六、常见问题排查
- **为什么提示相机已断开或找不到相机？**
  请检查手机在连上相机热点后是否因「无互联网」被系统自动切回移动数据或家庭 Wi-Fi；建议同时打开系统的飞行模式（保留 WLAN 开启）或在连接弹窗点选「保持连接」。
- **为什么下载的 HIF 照片以前用别的软件传完发灰，用 NikonSnap 却正常了？**
  尼康机内 HLG 格式的 `.HIF` 采用早期的标准色彩封装，绝大多数手机相册和社交 App 无法直接激发 HDR 显示。NikonSnap 会将真实 10-bit HLG 亮度重新映射并编码为标准安卓 **Ultra HDR JPG**（或您选择的标准 JPG / HEIC），因此画质与高光表现能够完整保留。
- **为什么部分第三方 `.cube` 文件无法导入或提示尺寸不支持？**
  NikonSnap 专注于精准摄影还原，目前支持摄影与影视行业最通用的 **`33×33×33`（33 点）** 与 **`65×65×65`（65 点）** 标准 RGB 三维 LUT `.cube` 文本格式，请确保未导入非标准的 1D LUT 或压缩包文件。
- **长传超多张 RAW 或大容量视频需要注意什么？**
  请进入手机 **设置 → 应用信息 → 电池**，将 NikonSnap 的电池策略设为 **「无限制 / 允许后台活动」**，并可在 App 设置中把「空闲保活探测」拨至 `20s` 或 `10s`，可获得最稳定的后台断点续传体验。
