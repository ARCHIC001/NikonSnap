# Nikonsnap 开发文档指南（实战版）

> 尼康 Z 系列 Wi-Fi 图传 Android App 的完整开发记录：功能实现逻辑、架构设计、以及开发过程中遇到的每一个故障与解决办法。
> 目标机型：尼康 Z8（EXPEED 7）；平台：Android 13+（minSdk 33 / targetSdk 36）。

---

## 1. 项目概览

| 项 | 值 |
|---|---|
| 工程目录 | `/Users/archicyan/Documents/creation/nikonsnap` |
| 模块 | `:ptpip`（纯 Kotlin 协议栈）、`:mockcamera`（相机模拟器）、`:app`（Android 应用） |
| 技术栈 | Kotlin 2.1、Compose Material3、Room、DataStore、Coroutines、AGP 8.9.1 |
| 核心协议 | PTP/IP（ISO 15740 over TCP，端口 15740） |
| 产品形态 | 手机连接相机热点 → 自动/手动建立会话 → 分层浏览相册 → 批量下载 |

**核心能力清单（已实现）**：
1. PTP/IP 协议栈（握手/事务/事件/保活/断线检测）
2. 相机连接与会话管理（自动连接、断线自愈、残留会话重试）
3. WiFi 检测（SSID 识别、卡热点判定、网关兜底）
4. 相册分层浏览（卡槽 → DCIM → 编号文件夹 → 照片）
5. 筛选排序（照片/视频 → 格式按钮；时间升降序 + 日期分组）
6. 传输引擎（队列、实时进度、断点续传、MediaStore 入库）
7. 后台保活（前台服务、静默重连）
8. 交互细节（侧滑返回层级、下载自动跳传输页、历史面板）

---

## 2. 系统架构

```
┌──────────────────────────────────────────────────────────────┐
│ :app — Compose UI                                            │
│  连接页（状态卡+引导）│ 相册页（分层/筛选/排序）│ 传输页（进度/历史）│
├──────────────────────────────────────────────────────────────┤
│ MainViewModel（uiState 组合流、连接编排、权限回调）            │
│ CameraSession（会话状态机、浏览导航、卡槽/文件夹加载、缩略图）  │
│ TransferEngine（下载队列、分块续传、MediaStore）               │
├──────────────────────────────┬───────────────────────────────┤
│ :ptpip 纯 JVM 协议栈          │ Android 层                    │
│ PtpIpClient（双连接/事务/事件）│ WifiConnector（网络检测/重连） │
│ Wire.kt（小端编解码）          │ CameraDiscovery（候选 IP）     │
│ Datasets/Constants/Errors     │ ConnectionService（前台服务） │
├──────────────────────────────┴───────────────────────────────┤
│ 存储：Room(transfer_jobs) · DataStore(设置) · MediaStore(成片)│
└──────────────────────────────────────────────────────────────┘
```

**分层原则**：
- `:ptpip` 纯 JVM（不依赖 Android），可单测、可被 `:mockcamera` 反向测试
- 层间单向依赖；`CameraSession` 以 StateFlow 暴露状态
- `PtpIpClient.transact` 强制 `Dispatchers.IO`（教训：见故障 #5）

---

## 3. 功能实现详解

### 3.1 PTP/IP 协议栈（:ptpip）

**关键事实**（交叉验证自 libgphoto2 / aero-shutter / 实测抓包）：
- 全部字段**小端**（含包头）
- 双 TCP 连接：命令/数据 + 事件，同端口 15740
- 包结构：`length(4) + type(4) + payload`

**握手流程**（`PtpIpClient.connect`）：
```
TCP connect → InitCommandRequest(GUID16 + 主机名UTF16LE + 版本0x00010000)
→ InitCommandAck(connectionNumber)
→ 第二条 TCP → InitEventRequest(connectionNumber) → InitEventAck
→ OpenSession(1)（SessionAlreadyOpen 视为成功）
```
- **GUID 固定为 WMU 值** `00112233445566778899aabbccddeeff`（相机识别为回访主机）
- **dial 超时 10s**（对齐尼康 WMU；相机唤醒慢）

**事务**（`transact`）：
- Mutex 串行化（命令连接绝无并发）
- 数据阶段流式：`StartData(总长8B) → Data×N → EndData → Response`
- 读循环容忍任意包序；收到 `ProbeRequest(0x0D)` 回 `ProbeResponse(0x0E)`
- `SessionNotOpen` 透明重开 + 重试一次
- 读超时 30s（无数据即超时，`socket.soTimeout`）

**事件通道**（关键教训 #6）：
- 独立线程阻塞读；**soTimeout 必须为 0**（事件连接本就空闲）
- 事件（ObjectAdded 0x4002 等）→ 触发当前文件夹刷新

**保活**：空闲 20s 发 `GetStorageIDs`（低成本往返，兼探活）

### 3.2 相机连接与会话管理（CameraSession）

**状态机**：`Disconnected → Connecting → Connected ↔ Reconnecting(退避) → Disconnected`

- **自动连接**：WiFi 检测到相机 SSID → 自动握手（后台尝试，失败静默）
- **断线检测**：事件通道 EOF/RST 或事务 I/O 失败 → `onDisconnected`（恰好一次）→ 自动重连（1s/2s/4s 退避，**3 次后放弃**，避免空转骚扰相机）
- **残留会话重试**：连接失败（RST）→ **30s 后静默自动重试**（相机固件清理残留会话需要时间）
- 连接成功 → 启动前台服务 + 后台加载卡槽信息 + 当前目录

### 3.3 WiFi 检测与连接（WifiConnector）

**检测**（`observeWifi` + `currentWifiInfo`）：
- `ConnectivityManager.allNetworks` 遍历找 WiFi 网络（**不能用 activeNetwork**，见故障 #9）
- SSID 读取：`WifiInfo.getSSID()` 归一化（`<unknown ssid>` → null，见故障 #7）
- 相机判定：SSID 以 `NIKON_` 开头 或 == 上次相机 SSID

**连接方式**：用户自行在系统设置连接相机热点（曾用 WifiNetworkSpecifier 弹窗，小米 ROM 抛 SecurityException，见故障 #3），App 检测到后自动/手动建会话。

**静默重连**：检测到"已连接时离开相机热点"→ `enableNetwork` 切回系统已保存的相机网络。

**socket 绑定**：`Network.bindSocket` 必须在 `connect()` **之前**（见故障 #4）；失败则重建未绑定 socket（bind 只是优化）。

### 3.4 相册分层浏览

- 根目录：`GetObjectHandles(ALL, ALL, 0xFFFFFFFF)` → 得到 DCIM 等文件夹
- 卡槽章节：`GetStorageIDs` + `GetStorageInfo`（描述/卷标/容量）→ 根目录按卡槽分组显示（卡槽 1 · CFexpress Card · 容量）
- 进文件夹：`GetObjectHandles(storageId, ALL, parentHandle)` → 子文件夹 + 照片
- **分批增量加载**（每批 15 个对象，网格渐进填充）
- **代际校验**（`browseGeneration`）：导航时递增；加载批次边界检查，位置变了立即丢弃剩余（见故障 #12、#13）
- 导航：enterFolder / goUp / goToRoot（侧滑返回映射 goUp）

### 3.5 筛选与排序

- 第一层：全部 / 照片 / 视频（按 format 代码归类）
- 第二层：格式按钮**动态生成**（当前文件夹实际存在的格式，如 JPG/NEF/MOV）
- 排序：时间降序 / 时间升序 / 文件名；时间排序时**按日期分组**（yyyy-MM-dd 分隔头，PTP 时间戳 `2026:08:01` 冒号转横线）
- 默认排序：时间升序（与读取顺序一致）

### 3.6 传输引擎（TransferEngine）

- 队列：Room `transfer_jobs`（排队/下载中/暂停/完成/失败）
- 单 worker 串行下载（相机单客户端特性）
- **分块续传**：`GetPartialObject(handle, offset, 1MB)`；`RandomAccessFile.setLength+seek` 精确定位恢复点
- 断线 → 任务暂停 → 重连后自动恢复（从未完成偏移继续）
- 完成 → 改名 → 写入 MediaStore（Pictures/Nikonsnap）
- 交互：点"下载所选"→ 自动切传输页；完成的任务移入历史（右下角圆形历史按钮 + 底部面板）
- 配色：进行中黄色 / 完成绿色 / 失败红色 / 暂停灰色

### 3.7 后台保活

- **前台服务** `ConnectionService`（`connectedDevice` 类型，无时长限制；通知常驻"正在保持与相机的连接"）
- 连接成功启动、断开/退出停止
- 权限：`POST_NOTIFICATIONS`（运行时）、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`（Manifest）
- 离开相机热点 → 静默切回已保存网络（best-effort）

### 3.8 UI 交互细节

- **侧滑返回**：相册文件夹内 → 返回上级（`BackHandler(enabled = folderPath.isNotEmpty())`）；根目录/连接页/传输页 → 放行退出
- **Edge-to-edge**：Scaffold 内容统一 `padding(scaffold insets)`（见故障 #16）
- 相机栏状态以"当前 WiFi 是否相机热点"为基准（等待手动连接/未连接/已连接）

---

## 4. 故障排查实录（按发生顺序）

> 每一条都是真机/日志实证的教训，修复均已验证。

### #1 启动闪退：ClassCastException
- **现象**：安装后打开即崩。
- **日志**：`android.app.Application cannot be cast to dev.nikonsnap.NikonsnapApp`
- **根因**：Manifest 的 `<application>` 漏写 `android:name=".NikonsnapApp"`，MainActivity 强转自定义 Application 失败。
- **修复**：补 `android:name=".NikonsnapApp"`。

### #2 启动闪退：NPE（AtomicBoolean null）
- **日志**：`TransferEngine.workerLoop` 中 `running.compareAndSet` NPE。
- **根因**：Kotlin 属性初始化顺序——`workerJob = scope.launch { workerLoop() }` 声明在 `running` 字段**之前**；`Dispatchers.Main.immediate` 让协程在构造期间同步执行，此时 `running` 未初始化。
- **修复**：所有被构造期协程引用的字段移到 `workerJob` 之前声明。**通用教训：Main.immediate 的 launch 在构造期会同步执行，字段顺序要小心。**

### #3 点击连接闪退：SecurityException（小米 ROM）
- **日志**：`was not granted android.permission.CHANGE_NETWORK_STATE, WRITE_SETTINGS`，发生在 `ConnectivityManager.requestNetwork`（WifiNetworkSpecifier 弹窗流程）。
- **根因**：`requestNetwork` 需要 CHANGE_NETWORK_STATE（Manifest 未声明），且小米 ROM 直接抛异常而非回调。
- **修复**：**彻底移除 WifiNetworkSpecifier 流程**，改为"用户自行在系统设置连热点 + App 检测自动连接"。此方案也符合用户对交互的预期。

### #4 连接即断：bindSocket 顺序错误
- **现象**：App 发起连接后 **1.3 秒**相机热点断开（系统日志实证：`[777 WIFI] disconnected` 紧随 App 连接）。
- **根因**：`Network.bindSocket(socket)` 在 `socket.connect()` **之后**调用——Android 要求 bind 必须在 connect 前；对已连接 socket 执行 bind 破坏底层连接，相机固件判定客户端异常 → 终止热点。
- **修复**：bind 移到 connect 之前；bind 失败则重建干净 socket 不绑定（bind 只是路由优化）。

### #5 握手成功 20ms 后崩溃：NetworkOnMainThreadException
- **日志**：`ptpip handshake ok, connectionName=…` 后紧跟 `NetworkOnMainThreadException`（socketWrite）。
- **根因**：`connect()` 内部切了 IO 线程，但 `transact()` 没切——`getDeviceInfo` 在主线程写 socket。异常被捕获后我们**主动 close**，相机看到"刚握手就断开"→ 终止热点（这就是用户一直看到"相机 AP 退出"的完整因果链）。
- **修复**：`transact()` 与 `close()` 整体包 `withContext(Dispatchers.IO)`。**教训：一切 socket 操作必须显式切 IO 线程。**

### #6 连接 10 秒后自断：event 线程超时误判
- **日志**：连接保持中，`link lost: Read timed out`（event 线程）。
- **根因**：事件连接**本就空闲**（相机只在有事件时发数据），但 event socket 继承了握手时的 10s soTimeout → 空闲 10 秒被判死 → 主动断开 → 重连 → 相机残留会话 → RST 循环（"一直重连 + connection reset"）。
- **修复**：event 线程 `soTimeout = 0`（无限阻塞），只在真正 EOF/RST 时判死。

### #7 SSID 读不到：MIUI 返回字符串 "<unknown ssid>"
- **现象**：UI 永远显示"未连接 Wi-Fi"，但系统明明连着相机热点。
- **根因**：小米 ROM 在无定位权限时 `WifiInfo.getSSID()` 返回**字符串** `"<unknown ssid>"`（非 null），代码只判空被骗过；且 NEARBY_WIFI_DEVICES(neverForLocation) 不被 MIUI 认可。
- **修复**：① Manifest 去掉 neverForLocation + **申请 ACCESS_FINE_LOCATION 运行时权限**（SnapBridge 同款做法）→ SSID 可读；② 把 `"<unknown ssid>"` 归一化为 null 做兜底。

### #8 连上热点但检测不到：requestNetwork 过滤器排除了相机网络
- **根因**：`observeWifi` 的 NetworkRequest 里 `removeCapability(INTERNET)`（旧流程遗留）——相机热点被系统标记为"有 INTERNET"（未验证），过滤器不匹配 → 回调永不触发。
- **修复**：NetworkRequest 只保留 `TRANSPORT_WIFI`，不加 INTERNET 约束。

### #9 WiFi 栏不显示：只读默认网络
- **现象**：系统连在相机热点，App 显示"未连接"。
- **根因**：`connectivityManager.activeNetwork` 返回**默认网络**——相机热点无互联网，系统把蜂窝设为默认，相机热点成为次级 WiFi → 读不到。
- **修复**：`allNetworks` 遍历找 WiFi 网络（不依赖默认网络）；onLost 时重新快照而非硬编码 null。

### #10 手机自动回切家用 WiFi（系统行为）
- **现象**：连上热点几秒~几分钟后被系统切回有网 WiFi，连接中断。
- **根因**：Android/MIUI 偏好"有互联网"网络（连 SnapBridge 官方用户同样中招——社区实证）。App 无法阻止。
- **对策**：① 前台服务保进程；② 检测到离开热点 → 静默 `enableNetwork` 切回已保存相机网络；③ UI 明确提示系统弹窗需选"保持连接"；④ 建议用户关闭 MIUI"智能连接/WLAN 助理"。

### #11 相册为空：GetObjectHandles 只返回 DCIM 文件夹
- **日志**：`getObjectInfo: format=0x3001 file=DCIM`（2 个句柄全是文件夹）。
- **根因**：照片在 DCIM 内的编号文件夹里，根查询只返回目录（Association）。
- **修复**：分层浏览——递归/按目录查询。同时发现**尼康字符串长度包含结尾 NUL**（`DCIM\0`）→ `ptpString` 解析后 trim NUL。

### #12 加载大文件夹极慢：全量遍历
- **现象**：几百张照片的文件夹，连接页一直转圈、遍历 89 秒无进展。
- **根因**：连接流程同步做全量递归遍历（逐目录 + 逐对象 GetObjectInfo 串行）。
- **修复**：① 连接与遍历解耦（连接成功立即显示已连接，遍历后台）；② **分批增量加载**（每批 15 个，网格渐进填充）。

### #13 反向导航破坏分层：加载结果污染新位置
- **现象**：加载大文件夹时返回根目录 → 根目录显示"卡 1 全部照片"，分层被摧毁。
- **根因**：① 加载互斥（refreshing）挡住新位置加载；② 旧加载完成后**无条件写入** `_objects`，此时浏览位置已变。
- **修复**：**代际校验**（browseGeneration）——导航即递增；加载批次边界检查，代际不符立即丢弃；新加载等待在途批次结束后开始（最长等一个批次）。

### #14 误导性弹窗：后台自动连接失败弹"连接失败"
- **现象**：打开 App 自动连接失败弹"15740 无服务"提示，但随后手动连接成功——用户看到"连上了还报失败"。
- **根因**：自动尝试（App 启动/连上热点时）失败也设置错误消息并弹 snackbar；成功连接不会收回已弹出的提示。
- **修复**：`autoConnect(fromUser)`——**后台自动尝试失败静默**（仅日志）；只有用户手动点击失败才弹提示。

### #15 相机残留会话拒绝新连接（RST）
- **现象**：异常断连后，相机端热点正常但所有新握手被 RST；重新「建立 Wi-Fi 连接」立即恢复。
- **根因**：尼康固件在客户端异常断开后保留会话槽一段时间（无协议命令可强制清理）。
- **对策**：① 正常断开发 CloseSession；② 失败后 **30s 自动静默重试**（等固件清理）；③ 错误提示引导用户重新「建立 Wi-Fi 连接」；④ 减少异常断连（前台服务）。

### #16 内容与状态栏重叠（edge-to-edge）
- **现象**：相册标题/刷新按钮顶进状态栏。
- **根因**：enableEdgeToEdge 下 Scaffold 计算的安全区 padding 未应用到内容。
- **修复**：内容统一包 `Box(Modifier.padding(scaffoldPadding))`。

### #17 传输无反馈：点了没反应
- **现象**：点"下载所选"无任何界面变化。
- **修复**：点击后**自动切换到传输页**；完成的任务收纳到历史（右下角圆形按钮 + 底部面板），主界面只显示进行中任务；配色区分状态。

---

## 5. 构建与测试

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
./gradlew :ptpip:test          # 协议层 + MockCamera 端到端（24 个用例）
./gradlew :app:assembleDebug   # 产物 app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug    # 安装到已连接设备
```

**MockCameraServer**（:mockcamera）：完整 PTP/IP responder 模拟器，支持故障注入（单客户端拒绝、AccessDenied、断连、事件推送、慢速分块）——无相机即可跑协议联调。注意其 accept 模型：单线程槽位配对（模拟真实相机单客户端）。

**真机调试流程**（重要经验）：
- `adb install -r` 会杀进程 → 连接必断 → **装完先停，等用户重连后再读日志**，安装后立即读日志只有"破坏记录"没有价值
- 每次改一个点，减少安装次数；装完清空 logcat（`logcat -c`）+ force-stop，等用户操作产生干净日志
- 诊断常用：`dumpsys connectivity | grep SSID`（系统真实网络）、`logcat -d --pid=<pid>`（App 全量）

---

## 6. 真机验证要点与已知限制

**已验证**（小米 14 Pro / Android 16 + 尼康 Z8）：
- 连接链路全通：SSID 识别 → 自动连接 → 握手 → 设备信息（model=Z 8）
- 相册目录结构可读（DCIM 文件夹、卡槽信息、格式/日期字段）
- 59 秒后台测试通过：进程存活、WiFi 未回切、无断连日志

**待真机完整验证**：
- 大文件夹分批加载的完整流程
- 下载 → 进度 → MediaStore 入库全链路
- 断点续传（中断后恢复）
- 长时间后台（数分钟级）稳定性

**已知限制**（固件/系统行为，非 bug）：
- 相机残留会话拒绝新握手（需等待或重新「建立 Wi-Fi 连接」）——故障 #15
- 系统偏好有网 WiFi 自动回切（MIUI 智能连接可关闭）——故障 #10
- MIUI 不提供 SSID 需定位权限（已适配）——故障 #7
- 单客户端限制：同时只允许一个 PTP/IP 客户端（SnapBridge 需退出）

---

## 7. 路线图（未实现）

- P1：GetLargeThumb 大图预览、GetTransferList（0x9408 老机型标记队列兼容）、STA 模式
- P2：遥控拍摄、实时取景、RAW 嵌入式预览、EXIF 相册整理、桌面端

---

*文档随代码演进，故障实录按发生顺序编号，新增故障继续追加。*
