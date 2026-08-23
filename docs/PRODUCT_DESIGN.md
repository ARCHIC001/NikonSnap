# Nikonsnap 产品设计文档（产品形态设计）

> 产品名（暂定）：**Nikonsnap** —— 尼康 Z 系列 Wi-Fi 图传助手
> 目标设备：尼康 Z8（EXPEED 7；向下兼容 Z9/Zf/Z6III 及老机型的标记传输模式）
> 目标平台：Android 13+（minSdk 33，targetSdk 36）
> 核心体验：**打开相机热点 → 手机一键连接 → 畅快浏览与下载**，全程无需数据线、无需 SnapBridge。

---

## 1. 产品定位

### 1.1 一句话定位

面向尼康 Z 系列用户的**纯局域网照片传输工具**：连接相机热点即可浏览相机内全部照片（EXPEED 7 机型）并高速下载到手机，替代 SnapBridge 繁琐的配对与选择式传输流程。

### 1.2 用户故事

- 作为 Z8 用户，我在户外拍摄间隙打开相机热点，希望**打开 App 点一下就连上**，像逛相册一样浏览刚拍的照片。
- 我希望能**批量勾选**照片一次下载，看得到进度、速度、剩余时间，中断后能继续。
- 我拍了 45MB 的 NEF+JPEG 双格式，希望传输速度尽量贴近 WiFi 上限（实测参考：D5300 上 8.9MB/s；Z8 5GHz 802.11ac 预期更高）。
- 我换了手机/相机重启后，希望 App **记住上次相机**，一键重连。
- 我希望不用学"配对"概念：相机显示密码 → 我输一次 → 以后免密（系统记住）。

### 1.3 竞品对标

| 方案 | 优点 | 缺点 | 我们的差异化 |
|---|---|---|---|
| SnapBridge | 官方、BLE 常连、自动上传 | 不能浏览全部照片、必须配对、WiFi 流程绕、老机型性能差 | 直连即览、批量下载、无配对 |
| aero-shutter | 协议实现完整、开源 | 桌面 TUI / Capacitor 套壳，体验粗糙 | 原生 Android 体验（Compose） |
| CameraFi / qDD | 功能全 | 闭源、收费、机型适配黑盒 | 专注尼康 Z、开源可审计 |

---

## 2. 功能清单

### MVP（v0.1，本阶段交付）
1. **权限与 WiFi 连接**：Android 13+ 权限引导（NEARBY_WIFI_DEVICES）；`WifiNetworkSpecifier` 连接相机热点（SSID 前缀 `NIKON_` 过滤 + 系统对话框输密码；支持开放网络）；记住上次相机。
2. **相机发现**：网关 IP → 192.168.1.1 → 历史地址 → （可选）子网扫描；自动完成 PTP/IP 握手 + GetDeviceInfo（显示型号/电量）。
3. **照片浏览**：GetStorageIDs → GetObjectHandles（全格式）→ 网格展示（GetThumb 缩略图，失败回退）；按存储卡分组；JPEG/NEF/MOV 徽标；拍摄时间/尺寸信息。
4. **下载**：单张/多选批量；GetObject 流式写盘；下载队列（Room 持久化）；实时进度/速度/ETA；断线自动恢复（重连后从未完成处续传，GetPartialObject 断点续传）。
5. **图库集成**：下载后写入 MediaStore（照片/视频），可在系统相册查看。
6. **连接状态机**：断开检测（事件通道读失败/事务超时）、指数退避自动重连、手动断开；"仅另一客户端已连接"明确提示。

### P1（v0.2）
7. **事件驱动刷新**：ObjectAdded(0x4002) 事件 → 新照片自动出现在列表（拍摄即见）；轮询兜底。
8. **大图预览**：GetLargeThumb(0x90C4) 全屏预览，失败回退缩略图；点原图流式预览。
9. **传输队列兼容**：GetTransferList(0x9408) 显示相机上"选择照片以上传"的标记队列（兼容 Z6II 等老机型）。
10. **STA 模式**：相机与手机连同一路由器时，自动发现（网关非相机，走候选+扫描）并传输，手机保持联网。

### P2（远期）
11. 遥控拍摄（InitiateCapture）、实时取景（LiveView 流，尼康私有命令）、RAW 嵌入式预览解码、EXIF 相册化整理、FTP/云盘中转、桌面端。

---

## 3. 系统架构

```
┌────────────────────────────────────────────────────────────────┐
│                        App (UI, Compose)                        │
│  连接页 │ 相册网格 │ 下载管理 │ 设置                            │
├────────────────────────────────────────────────────────────────┤
│                     ViewModel / UseCase 层                      │
│  ConnectionViewModel │ GalleryViewModel │ TransferViewModel     │
├────────────────────────────────────────────────────────────────┤
│                        Domain 服务层                             │
│  CameraRepository（会话生命周期、缓存、事件分发）                │
│  TransferEngine（队列、断点续传、重试、MediaStore 写入）        │
├───────────────────────────────┬────────────────────────────────┤
│   :ptpip（纯 Kotlin 库）      │   :app Android 层               │
│  Packet 编解码                │  WifiConnector                 │
│  PtpIpClient（握手/事务/事件）│  (WifiNetworkSpecifier+Network) │
│  Dataset 解析 (DeviceInfo/    │  CameraDiscovery（网关/扫描）   │
│   Storage/ObjectInfo)         │  MockCameraServer（测试用）    │
│  常量/错误码                  │                                │
├───────────────────────────────┴────────────────────────────────┤
│  存储：Room(传输记录) · DataStore(设置) · MediaStore(成片)     │
└────────────────────────────────────────────────────────────────┘
```

**模块化决策**：
- `:ptpip` 为**纯 Kotlin/JVM 库**（无 Android 依赖）→ 可 JVM 单测、可复用、可被 MockCameraServer 反向测试。
- `:app` 承担一切 Android 相关（WiFi、MediaStore、UI）。
- 层间通信：单向依赖；CameraRepository 以 StateFlow 暴露会话状态。

---

## 4. 模块详细设计

### 4.1 :ptpip —— PTP/IP 协议栈（纯 Kotlin）

```
ptpip/
  Packet.kt            # 包类型常量 + 小端编解码（length/type 头）
  PtpIpClient.kt       # 双连接管理、握手、事务串行化、事件线程、保活、断开回调
  Transaction.kt       # transact(op, params, dataOut, dataIn流) + 会话重开重试
  Constants.kt         # 操作码/响应码/事件码/对象格式/设备属性
  Datasets.kt          # DeviceInfo/StorageInfo/ObjectInfo/句柄数组 解析
  Event.kt             # Event 模型与回调
```

关键设计：
- **事务串行**：`Mutex`；命令连接上绝不允许并发事务。
- **数据阶段流式**：`GetObject` 的数据包直接写入 `OutputStream`（文件），内存上限 = 单个 TCP 包。
- **健壮读包循环**：事务期间遇到 `StartData`（记长度）→ `Data/EndData`（写流）→ `Response`（结束）；`ProbeRequest` 立即回 `ProbeResponse`；未知包忽略。
- **保活**：空闲 8s 未活动 → `GetStorageIDs` 轻量事务；同时在读循环响应相机 Ping。
- **超时**：连接 10s；事务 I/O 30s；大文件下载期间每收到数据重置读超时（用"读超时=30s 无数据"语义，而非总时长）。
- **断开语义**：事件通道读失败或事务 I/O 失败 → `onDisconnected(cause)` 恰好一次。
- **会话恢复**：`SessionNotOpen` → 自动 OpenSession(1) 重试一次。

### 4.2 WiFi 连接模块（app）

- 权限：`NEARBY_WIFI_DEVICES`(neverForLocation) + `CHANGE_WIFI_STATE`（用于开关 WiFi，可选）；API 33 以下（不适用，minSdk 33）。
- `WifiNetworkSpecifier.Builder()`：
  - SSID 匹配：上次成功相机的精确 SSID；无历史时用前缀模式 `NIKON_`（`setSsidPattern`）匹配，用户仍可在系统对话框选择其他网络。
  - 网络要求：`Transport.WIFI` + 移除 `NET_CAPABILITY_INTERNET`（相机热点无外网必须能连）+ 移除 `NET_CAPABILITY_VALIDATED`。
- `ConnectivityManager.requestNetwork` → 系统对话框 → `NetworkCallback.onAvailable(network)` → **`network.bindSocket(socket)`** 绑定相机 socket 到该网络；`onUnavailable`（用户取消/失败）→ 引导重试。
- 断开/恢复：App 前台时自动恢复上次会话（配置开关）。
- 状态暴露：`WifiConnectionState`（Idle/Requesting/Connecting/Connected/Disconnected/Error）。

### 4.3 相机发现（app）

按序并发探测（全部 1.5s 超时）：
1. 当前 WiFi 网关（AP 模式=相机）
2. `192.168.1.1`（尼康 AP 自分配）
3. 上次成功地址（DataStore）
4. （可选，设置里开启）/24 端口扫描：64 并发 × 400ms

对响应者做完整握手 + GetDeviceInfo → 判定型号（`NIKON Z 8` 等）与序列号 → 取第一个尼康相机。

### 4.4 会话层 CameraRepository

- 状态机：`Disconnected → Connecting(握手) → SessionOpen → Ready → (断线) → Reconnecting(退避) → ...`
- 能力探测（GetDeviceInfo + 特性）：`supportsLargeThumb`、`supportsTransferList`、`supportsPartialObject`（Z8 预期全支持；不支持时降级）。
- 对象模型：
  ```
  CameraObject(handle: Long, storageId: Long, format: Format, filename: String,
               size: Long, width/height: Int, captureDate: Instant?, thumbState)
  ```
- 列表刷新：GetObjectHandles(0xFFFFFFFF, 0, 0) 全存储全格式 → 差异对比 → 增量更新 UI；事件通道 ObjectAdded/ObjectRemoved 即时触发刷新。
- 缩略图缓存：内存 LRU + 磁盘缓存（app 内部目录），按 handle 失效。

### 4.5 传输引擎 TransferEngine

- 队列模型（Room）：
  ```
  TransferJob(id, handle, storageId, filename, format, totalBytes, transferredBytes,
              status: Queued/Downloading/Paused/Done/Failed, createdAt, finishedAt)
  ```
- 单文件下载：`GetPartialObject(handle, offset, chunk=4MiB)` 循环 → 校验文件大小 → 原子改名；中断后记录 `transferredBytes`，重连后从该 offset 续传（GetPartialObject 支持则用，否则 GetObject 重来）。
- 并发：**串行下载 1 个文件**（相机单客户端特性；多线程无收益），文件内顺序。
- 重连协同：会话断开 → 队列全部暂停 → 重连成功 → 自动恢复未完成任务。
- 完成：写入 MediaStore（`RELATIVE_PATH=Pictures/Nikonsnap`），更新系统图库。
- 进度事件：StateFlow<TransferProgress>(filename, bytes, speed, eta)。

### 4.6 UI（Compose Material 3）

| 页面 | 内容 |
|---|---|
| 连接页 | 品牌区 + 状态卡（未连接/连接中/已连接 相机型号·电量）+ 「连接相机」主按钮 + 引导步骤（相机上开启热点 + 输密码）+ 「Trouble connecting?」展开（手动 IP、子网扫描开关） |
| 相册页 | 存储卡 Tab / 全部；网格（3 列）缩略图 + 格式角标 + 已下载标记；长按多选 → 底部操作栏（下载/全选）；下拉刷新；新照片自动插入（事件） |
| 下载页 | 队列列表：文件名、进度条、速度/ETA、暂停/取消；完成通知 |
| 设置页 | 存储位置、自动重连开关、保活间隔、子网扫描开关、关于 |

**关键 UX 原则**：全流程"所见即所得"，连接/下载状态可视化（状态机 UI 映射），错误给出可操作提示（如"相机正被其他 App 占用，请关闭 SnapBridge"）。

---

## 5. 数据模型与存储

- **DataStore**：lastCameraSsid、lastCameraIp、autoReconnect、keepAliveMs、subnetScanEnabled。
- **Room**：TransferJob 表（断点续传与历史）。
- **文件**：`Pictures/Nikonsnap/<相机型号>/<YYYYMM>/`（MediaStore 相对路径），下载中为 `.part` 后缀。
- 不存照片元数据副本（相机是权威源），仅缓存缩略图。

---

## 6. 非功能需求

- **性能**：目标吞吐 ≥ 8MB/s（5GHz 802.11ac 实测校准）；缩略图首屏 < 2s；内存恒定（流式）。
- **功耗**：连接空闲时降低保活频率（可配 9s~120s）；后台不做无意义轮询。
- **安全**：仅局域网 PTP/IP；不申请定位；WiFi 密码仅由系统对话框处理（App 不落盘密码）；开放网络提醒。
- **稳定性**：所有网络操作可取消（协程）；断线自愈；崩溃后队列可恢复。
- **兼容**：minSdk 33；目标机型 Z8（EXPEED 7），兼容 Z9/Zf/Z6III；老机型降级为"传输队列"模式（P1）。

---

## 7. 测试策略

1. **协议单测（JVM）**：Packet 编解码 golden 测试；握手时序（Mock 服务器脚本）。
2. **MockCameraServer（JVM/Android）**：完整 PTP/IP responder 模拟（可注入：慢速、断线、错误码、AccessDenied 锁、事件推送）——无相机即可跑通端到端。
3. **仪器测试**：WiFi 连接流（模拟系统对话框为手动步骤）、下载→MediaStore。
4. **真机验收清单**（Z8 + Android 13+ 手机）：连热点、浏览 200 张、批量下载 NEF/JPEG、断网恢复、占用冲突提示、5GHz 吞吐测量。

---

## 8. 里程碑

| 里程碑 | 内容 | 验收 |
|---|---|---|
| M0（本周） | 工程骨架 + :ptpip 协议栈 + MockCameraServer + 单测 | assembleDebug 通过；协议联调测试绿 |
| M1 | WiFi 连接 + 发现 + 会话 + 浏览网格 | 真机（或模拟）连上 Z8 看到照片列表 |
| M2 | 下载引擎 + MediaStore + 队列 UI | 真机批量下载成功、断点续传可用 |
| M3 | 事件刷新 + 大图预览 + 兼容层 + 打磨 | 全流程体验达标，发布内测 APK |

---

## 9. 风险与对策

| 风险 | 对策 |
|---|---|
| Z8 实际固件对标准 PTP 有限制（AccessDenied 变体） | 会话层保留 0x9408/0x9010/0x9431 兼容路径；真机验证优先级最高 |
| 5GHz AP 信号/吞吐不及预期 | 2.4GHz 兜底；UI 显示当前频段；传输参数可调 |
| 系统 WiFi 对话框体验割裂 | 记住 SSID 减少重复；提示文案引导；后续评估 addNetwork 直连方案（各厂商 ROM 差异，做兼容开关） |
| 相机单客户端限制 | 检测 Init_Fail 给明确提示"请先退出 SnapBridge/CameraFi" |
| 子网扫描被 ROM 限制 | 默认关闭；主路径是网关探测，不依赖扫描 |
| MediaStore 写入失败（存储权限/空间） | 独立错误状态 + 重试；检查存储空间 |

---

## 10. 开发环境

- JDK 21（brew openjdk@21）、AGP 8.9+、Kotlin 2.1+、Gradle 8.11+、Compose BOM
- 本机 Android SDK：platforms 33/34/36，build-tools 34/36.1
- 目录：`/Users/archicyan/Documents/creation/nikonsnap`
