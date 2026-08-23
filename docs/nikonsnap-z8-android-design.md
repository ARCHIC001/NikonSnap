# NikSnap — 尼康 Z8 × Android 无线图传 App 产品形态与架构设计

> 版本：v1.0（调研稿）｜日期：2026-08-23
> 目标机型：Nikon Z8（EXPEED 7）｜目标系统：Android 13+（API 33+）
> 核心目标：**手机连接 Z8 相机热点（AP 模式）后，即可浏览相机照片并畅快下载原图**

---

## 0. 一句话结论（TL;DR）

- 尼康从未公开手机端传输协议，但**不需要逆向 SnapBridge**：Z8 的无线传图底层是**标准 PTP/IP 协议（TCP 15740）**，与电脑端一致。libgphoto2 已在 Z8（固件 V3.00）上实测跑通「发现 → 会话 → 浏览 → 取文件」全流程（[libgphoto2 issue #1135](https://github.com/gphoto/libgphoto2/issues/1135)）。
- 产品方案四要素：**`WifiNetworkSpecifier` 连相机热点 → mDNS（UDP 5353）发现相机（网段扫描兜底）→ PTP/IP 握手（15740）→ `GetObject` 下载原图**。
- 主要不确定项只有两个：Z8 AP 模式下的相机 IP/DHCP 行为（官方未公开，用扫描兜底）；Android 12+ 对「无互联网热点」的系统级断连（需用户开关 + 断线重连）。
- 建议先做 1 周 POC（PC 上 libgphoto2 实测 Z8 AP 模式）再进入 Android 开发，把不确定性清零。

---

## 1. 调研结论（事实基础）

### 1.1 官方机制：SnapBridge = BLE + WiFi 双通道

SnapBridge 是尼康官方 App，其连接模型是**双通道分工**：

| 通道 | 用途 | 证据 |
|---|---|---|
| 蓝牙 BLE（配对后常连接） | 配对（相机屏幕显示认证码）；自动上传 **仅 2MP/8MP 小图**；蓝牙遥控拍摄/回放（无实时取景）；位置注入；时钟同步；"Upload While Off" 关机续传 | [Z8 参考手册 Wireless Connections](https://onlinemanual.nikonimglib.com/z8/en/wireless_connections_86.html)、[SnapBridge 帮助 下载尺寸](https://nikonimglib.com/snbr/onlinehelp/en/download_size_50.html) |
| WiFi（按需建立） | 下载**原图/大文件**；带实时取景的遥控拍摄；App 需要大图时会提示切换 WiFi | [SnapBridge 帮助 The Wi-Fi Prompt](https://nikonimglib.com/snbr/onlinehelp/en/) |

**手动连相机热点的官方流程**（Z8 手册原文流程）：

1. 手机 App 选择 [Wi-Fi AP Mode Connection]
2. 相机：网络菜单 → [Connect to smart device] → [Wi-Fi connection (AP mode)] → [Establish Wi-Fi connection]
3. **相机屏幕显示 SSID 和密码**，手机在系统 Wi-Fi 设置中加入该网络（iOS 会跳转系统设置）
4. 返回 App 完成连接。AP 模式下手机无法上网。

### 1.2 Z8 无线硬件规格（官方手册 Specifications）

- WiFi：**802.11 a/b/g/n/ac**，**2.4 GHz + 5 GHz 双频**；加密支持 Open / WPA2-PSK / **WPA3-SAE** / WPA2-PSK/WPA3-SAE
- 蓝牙：**BT 5.0**（经典蓝牙 + BLE）
- 网络菜单独立项：Connect to Smart Device / Connect to Computer / Connect to FTP Server / Router Frequency Band / MAC Address 等

### 1.3 底层协议真相：PTP/IP（15740）+ mDNS（5353）

尼康官方唯一的协议披露在 Z8 手册「Computers: Connecting via Wireless LAN → Firewall Settings」一节：

> **TCP port 15740 and UDP port 5353 are used for connections to computers**

- **TCP 15740** = PTP/IP 标准端口（IANA 注册，ISO 15740 附录定义）
- **UDP 5353** = mDNS/Bonjour 服务发现（`_ptp._tcp` 服务类型）
- 结论：**尼康 WiFi 传图 = 标准 PTP/IP，手机端大概率复用同一套**（SnapBridge 手机端协议官方未公开，此为强推断，POC 验证）
- 尼康**无任何公开 SDK**（developer.nikon.com 无开发者门户；Camera Control Pro / NX Tether / Wireless Transmitter Utility 均闭源）

### 1.4 实测证据（开源社区已验证）

| 证据 | 内容 | 来源 |
|---|---|---|
| **Z8 无线 PTP/IP 完整跑通** | libgphoto2 用户以 `ptpip:192.168.147.75` 连接 Z8（固件 V3.00），OpenSession / GetDeviceInfo / GetObjectHandles 全部成功，识别为 "Nikon Corporation / Z 8" | [issue #1135](https://github.com/gphoto/libgphoto2/issues/1135) |
| EXPEED 7 全系正常 | Z8 / Z9 / Z6III 无线模式下标准 PTP 浏览命令无 AccessDenied | [issue #976](https://github.com/gphoto/libgphoto2/issues/976) |
| EXPEED 6 老机型有坑 | Z6/Z6II/Z7/Z50 在 AP 与 STA 模式下 GetObjectInfo/GetThumb 返回 AccessDenied (0x200F)，需尼康私有 opcode（0x9361/0x9431/0x9530）绕过 | 同上 |
| 官方支持矩阵 | Z50/Z6/Z7 远程控制 "Yes, All, Viewfinder" | [gphoto.org/doc/remote](http://gphoto.org/doc/remote/) |

### 1.5 开源生态地图（可复用资产）

| 项目 | 语言 | 用途 | 对我们的价值 |
|---|---|---|---|
| [libgphoto2](https://github.com/gphoto/libgphoto2)（camlibs/ptp2/ptpip.c） | C | PTP/IP 客户端完整实现 | **协议参考蓝本**（握手、包格式、流程） |
| [mmattes/ptpip](https://github.com/mmattes/ptpip) | Python | 轻量 PTP/IP 客户端（56★） | POC 脚本参考 |
| [Fimagena/libptp](https://github.com/Fimagena/libptp) | Java | PTP/IP 客户端库（25★） | Android 移植候选 |
| [hurui200320/nsg](https://github.com/hurui200320/nsg) | Kotlin / ESP32 | SnapBridge BLE 逆向（已实测 Z8/Z9），AGPL-3.0 | 若未来做 BLE 配对/遥控可参考；**非 MVP 必需** |
| [gkoh/furble](https://github.com/gkoh/furble) | iOS/ESP32 | 多品牌 BLE 快门遥控逆向 | BLE 参考 |
| sboisson/wireshark-ptpip | Lua | Wireshark PTP/IP 解析器 | 抓包调试 |

> 负向结论：GitHub 上**不存在**尼康相机 HTTP API 或 UPnP/SSDP 传图的公开文档化项目；尼康 WiFi 发现走 mDNS `_ptp._tcp`，不是 UPnP。

---

## 2. 产品定义

### 2.1 目标与用户场景

**一句话**：摄影师在户外/现场，手机连上 Z8 热点，即可快速浏览相机里的照片并把原图（JPEG/HEIF/NEF）传到手机。

**核心用户旅程**：

```
打开 App ──▶ 引导连相机热点（显示 SSID/密码/或一键 specifier）
   ──▶ 自动发现相机 ──▶ 照片墙（缩略图，按日期/存储卡分组）
   ──▶ 选择照片（单选/多选/全选）──▶ 下载原图
   ──▶ 进度通知 ──▶ 存入系统相册（MediaStore）✅
```

### 2.2 功能范围

| 优先级 | 功能 | 说明 |
|---|---|---|
| P0（MVP） | 热点连接引导 + 自动发现 | specifier 一键连接，无需手输密码 |
| P0 | 照片墙浏览 | GetObjectHandles + GetThumb 缩略图，虚拟化列表 |
| P0 | 原图下载 | GetObject，JPEG/HEIF/NEF 原始字节落盘 |
| P1 | 批量队列 + 后台传输 | WorkManager 前台服务，锁屏继续 |
| P1 | 视频下载 | 同 GetObject，显示时长/体积 |
| P1 | 断点续传 | GetPartialObject（若相机支持） |
| P2 | RAW 预览 | NEF 缩略图 + 简单解码（依赖第三方库） |
| P2 | 相册分组/筛选 | 按日期、存储卡、格式过滤 |
| P2 | 多机型适配 | Z6III/Z9/Zf 等 EXPEED 7 机型 |

**明确不做（非目标）**：实时取景遥控拍摄（需要大量私有 opcode，独立大工程）、BLE 配对链路、相机内照片删除（避免误删风险）、FTP/电脑模式。

### 2.3 体验基调

- **"畅快" = 首图 < 3s，单张 45MP JPEG < 5s**（见 3.5 性能测算）
- 连接过程零手动输入：系统 specifier 选择器确认一次即可
- 断连自动提示 + 一键重连

---

## 3. 技术设计

### 3.1 总体架构（分层）

```
┌─────────────────────────────────────────────────────────┐
│  UI 层（Jetpack Compose）                                │
│  连接引导页 · 照片墙 · 下载管理 · 设置                    │
├─────────────────────────────────────────────────────────┤
│  业务层（ViewModel / UseCase / 状态机）                  │
│  ConnectionStateMachine · PhotoRepository · 传输队列     │
├─────────────────────────────────────────────────────────┤
│  协议层                                                   │
│  core:ptpip   PTP/IP 传输层（socket · 握手 · 包编解码）   │
│  core:ptp     PTP 命令层（OpenSession · GetObject · …）  │
│  core:nikon   机型适配（私有 opcode 预留 · 属性映射）     │
├─────────────────────────────────────────────────────────┤
│  系统集成层                                               │
│  WiFi 连接（WifiNetworkSpecifier） · 网络绑定             │
│  权限（NEARBY_WIFI_DEVICES） · MediaStore 写入            │
└─────────────────────────────────────────────────────────┘
```

**线程模型**：单 PTP/IP 连接上事务严格串行（协议约束），协议栈跑在专用单线程 `CoroutineDispatcher` 上；下载数据经 64KB 缓冲直写 `FileChannel`，不经 UI 线程；事件通道（Event 连接）单独线程轮询。

### 3.2 连接状态机

```
Idle ──▶ Discovering(启动 WiFi 连接) ──▶ Connecting(发现相机, TCP 15740)
   ──▶ Handshaking(Init Command/Event) ──▶ Session(OpenSession) ──▶ Ready
   │                                              │
   └── Error(超时/拒绝) ◀── Lost(断连) ◀───────────┘
```

各状态细节：

1. **Discovering**：`WifiNetworkSpecifier`（SSID 匹配相机的网络，密码可空由用户输，或相机固定默认）→ 系统选择器 → `onAvailable` 回调
2. **Connecting**：对候选相机地址尝试 TCP 15740
3. **Handshaking**：PTP/IP 握手（见 3.4），收到 InitCommandAck 后建立 Event 通道
4. **Session**：`OpenSession(0x1002)`，成功后进入 Ready
5. **Ready**：可执行浏览/下载；事件通道收到断连/退出事件则回到 Idle 并提示

### 3.3 相机发现策略（关键设计）

Z8 AP 模式下的相机 IP 官方未公开（老机型证据为 192.168.1.1，Z8 实测案例为 infrastructure 模式的 192.168.147.x）。因此采用**三层发现**：

1. **mDNS 查询 `_ptp._tcp.local`**（UDP 5353 组播）——电脑端官方口径，优先尝试
2. **网段扫描兜底**：解析本机 IP（如 192.168.1.x/24），对 1~254 快速 TCP connect 探测 15740（超时 150ms，并行 32 路，<2s 完成）
3. **用户手动输入 IP**（高级设置，藏起来）

扫描命中后用 PTP/IP 握手响应中的**相机名（UCS-2LE "Z 8"）**确认身份，避免误连。

### 3.4 PTP/IP 协议栈（core:ptpip）—— 协议细节

**传输层事实**（以 libgphoto2 源码为蓝本，均验证）：

- 端口：**TCP 15740**；实际是**两个 TCP socket**：`cmdfd`（命令 + 数据复用）+ `evtfd`（事件）
- 字节序：**little-endian**（含包头；仅 TCP/IP 头本身是网络序）
- 包格式：8 字节头 `[length u32][type u32]` + 载荷

**握手序列**（固定顺序）：

```
① cmdfd:15740  → Init_Command_Request (type=1)
                 = 16B 客户端 GUID + 主机名(UCS-2LE) + 版本(0x0001,0x0000)
   cmdfd       ← Init_Command_Ack (type=2)
                 = 4B eventpipeid(session id) + 16B 相机 GUID + 相机名(UCS-2LE)
                 （若收到 type=5 Init_Fail → AccessDenied）
② evtfd:15740  → Init_Event_Request (type=3, 携带 eventpipeid)
   evtfd       ← Init_Event_Ack (type=4, 无载荷)
```

**消息类型表**：

| type | 名称 | 说明 |
|---|---|---|
| 1 | Init_Command_Request | 握手① |
| 2 | Init_Command_Ack | 握手①响应 |
| 3 | Init_Event_Request | 握手② |
| 4 | Init_Event_Ack | 握手②响应 |
| 5 | Init_Fail | 拒绝（AccessDenied） |
| 6 | Cmd_Request | dataphase 标志(1=收/2=发) + 2B 操作码 + 4B transaction id + 参数 |
| 7 | Cmd_Response | 2B 响应码 + transaction id + 参数 |
| 8 | Event | 相机事件 |
| 9 | Start_Data_Packet | 数据阶段开始，声明总长 |
| 10 | Data_Packet | 数据块 |
| 11 | Cancel_Transaction | 取消 |
| 12 | End_Data_Packet | **末块也携带数据** |
| 13 | Ping / Pong | 保活 |

**下载事务**（关键路径，标准命令即可，无需厂商扩展）：

```
Cmd_Request(GetObject 0x1009, objHandle)
  → Start_Data_Packet(总长)
  → Data_Packet(64KB 块) × N
  → End_Data_Packet(余量)
  → Cmd_Response(0x2001 OK)
```

**常用 PTP 命令集**：

| 操作码 | 命令 | 用途 |
|---|---|---|
| 0x1001 | GetDeviceInfo | 相机能力、厂商扩展 |
| 0x1002 | OpenSession / 0x1003 CloseSession | 会话管理 |
| 0x1004 | GetStorageIDs | 存储卡枚举 |
| 0x1006 | GetNumObjects / 0x1007 GetObjectHandles | 照片枚举（可筛 format 0x3801 JPEG / 0x3808 NEF / 0x380D HEIF） |
| 0x1008 | GetObjectInfo | 文件元数据（大小/日期/格式） |
| 0x1009 | GetObject | **下载原文件** |
| 0x100A | GetThumb | 缩略图（浏览墙） |
| 0x100B | GetPartialObject | 断点续传 |

### 3.5 下载管线与性能（"畅快"的保障）

**理论吞吐**：Z8 5GHz 802.11ac 实测典型 TCP 吞吐 150–300 Mbps（1×1 天线 PHY 50–70%）。

| 文件 | 大小 | 纯传输 | 现实端到端 |
|---|---|---|---|
| 45MP JPEG（精细） | ~20MB | 0.5–1s | **2–5s** |
| 45MP NEF（无损） | ~50MB | 1.5–2.5s | **5–15s** |
| 4K 视频 | 数百 MB | — | 分钟级（受限于相机固件） |

**瓶颈排序**：相机固件分块 + SD 卡读取 > 单 TCP 流串行事务 > Android socket 缓冲 > 弱信号重传。

**优化手段**（按收益排序）：
1. **缩略图先行**：浏览墙只走 GetThumb（几 KB），详情页/下载才走 GetObject
2. **大 socket 缓冲**：`SO_RCVBUF` 调大（512KB+），下载线程专用
3. **零拷贝落盘**：Data_Packet 直接写 `FileChannel`，避免 byte[] 中转
4. **元数据流水线**：下载大文件期间，用同一连接的「间隙」预取下一批 ObjectInfo（PTP 事务本身串行，但可把 N 个 GetObjectInfo 提前排好，隐藏 RTT）
5. **后台保活**：前台服务 + 唤醒锁，锁屏继续传

### 3.6 Android 13+ 系统集成要点

| 主题 | 要点 |
|---|---|
| 连接热点 | **`WifiNetworkSpecifier`**（API 29+）：`setSsid()` + `setWpa2Passphrase()`，经系统选择器确认；注册 `NetworkCallback`，`onAvailable` 后**不要等 `NET_CAPABILITY_VALIDATED`**（无互联网网络不会 validated），直接试连 15740 |
| 权限（Android 13+） | `NEARBY_WIFI_DEVICES`（API 33 起替代定位权限用于 WiFi 连接/扫描，`usesPermissionFlags="neverForLocation"`）+ `CHANGE_WIFI_STATE` + `INTERNET` |
| ⚠️ 无互联网断连 | Android 12+ "Adaptive Connectivity"：手机有蜂窝数据时，系统可能在数秒~数分钟内**丢弃无互联网的相机热点**（[home-assistant/android #3961](https://github.com/home-assistant/android/issues/3961)，13/14 均存在）。对策：① 引导页明确提示用户关闭「智能网络切换/自动切换网络」；② App 内监听断连自动重连（specifier 重连）；③ 下载中绑定 `bindProcessToNetwork` 防止流量漂移 |
| WPA3 | Z8 支持 WPA3-SAE；Android 13+ specifier 支持 WPA3，但为兼容起见引导用户设 WPA2-PSK 亦可 |
| 相册写入 | `MediaStore`（`RELATIVE_PATH` + `IS_PENDING` 两步提交），无需存储权限 |
| 后台限制 | 传输用**前台服务**（`foregroundServiceType="dataSync"`）+ WorkManager；Android 14+ 前台服务类型声明要合规 |
| targetSdk | 33+（满足 Android 13 行为约束）；同时兼容 API 29–32 的旧权限路径（连接热点仍需定位权限） |

---

## 4. 模块划分与开发路线

### 4.1 Android 工程模块（Gradle 多模块）

```
app/                  UI（Compose）+ DI（Hilt）+ 导航
core/model/           领域模型（CameraFile、TransferJob、ConnectionState）
core/network/         WiFi 连接（WifiNetworkSpecifier 封装、断线重连、网络绑定）
core/ptpip/           PTP/IP 传输层（socket 管理、握手、8B 头包编解码、事务收发）
core/ptp/             命令层（OpenSession/GetObjectHandles/GetObjectInfo/GetObject/GetThumb
                      响应解析、对象缓存）
core/nikon/           机型适配（相机名识别、EXPEED 7/6 差异、私有 opcode 预留接口）
core/discovery/       mDNS(_ptp._tcp) + 网段扫描 + 手动 IP
core/transfer/        下载队列（串行单连接调度、断点续传、进度事件流）
core/media/           MediaStore 写入、缩略图解码、EXIF 读取
core/imaging/         NEF/HEIF 预览解码（P2，CameraX 解码 HEIF + 三方库解 NEF）
core/common/          工具（协程扩展、加密随机 GUID 生成）
```

### 4.2 协议实现策略（自研 vs 移植）

**推荐：自研 core:ptpip + core:ptp**（Kotlin，约 1500–2500 行），理由：

- 协议简单且已完全文档化（3.4 节全部细节 + libgphoto2 源码可对照）
- Java 候选库 Fimagena/libptp 维护一般、无 Android 生态适配，改造成本 ≈ 自研
- 自研可完全掌控线程模型与内存策略，为「畅快」优化留空间
- 注意：libgphoto2 为 **LGPL-2.1**，若移植其代码需合规处理；**自研参考协议流程不构成衍生作品**，无版权风险（但建议走查一遍流程逻辑，勿直接复制源码）

### 4.3 开发路线图

| 阶段 | 周期 | 交付 | 验收标准 |
|---|---|---|---|
| **Phase 0 · POC** | 1 周 | PC 上用 libgphoto2 / mmattes(ptpip) 连 Z8 AP 模式实测 | 确认①AP 模式相机 IP 分配；②mDNS 是否响应；③PTP/IP 全流程无 AccessDenied；④实测吞吐；⑤WPA2/WPA3 均可行 |
| **Phase 1 · MVP** | 3–4 周 | Android App：连热点 → 发现 → 缩略图墙 → 单张/多选下载原图 → MediaStore | 首图 <3s；45MP JPEG 单张 <5s；连续传 50 张不崩、不丢 |
| **Phase 2 · 完整版** | 2–3 周 | 批量队列 + 前台服务后台传 + 断点续传 + 视频 + 分组筛选 | 锁屏/切后台持续传输；断网重连后续传 |
| **Phase 3 · 打磨** | 持续 | RAW 预览、多机型（Z6III/Z9/Zf）、WPA3 引导、深色模式、i18n | 商店发布级体验 |

**Phase 0 是决策关口**：若 POC 发现 AP 模式下 PTP/IP 不通（低概率，EXPEED 7 全系正常），转向备选方案（见 5.3）。

---

## 5. 风险与验证

### 5.1 风险登记表

| # | 风险 | 概率 | 影响 | 缓解 |
|---|---|---|---|---|
| R1 | Z8 **AP 模式**下相机 IP/DHCP 行为未知（公开证据仅 infrastructure 模式） | 中 | 高 | mDNS + 网段扫描 + 手动 IP 三层发现；Phase 0 实测 |
| R2 | AP 模式下 PTP/IP 被尼康锁定（AccessDenied） | 低 | 高 | EXPEED 7 实测全正常（issue #1135/#976）；兜底用私有 opcode 方案（0x9361 等，同 issue #976 讨论） |
| R3 | Android 无互联网热点被系统丢弃 | 中 | 中 | 用户引导关「智能网络切换」；断线自动重连；下载绑定网络 |
| R4 | SnapBridge 手机端协议 ≠ 电脑端 PTP/IP（我们的 App 直接实现 PTP/IP，不依赖 SnapBridge 协议） | 低 | 低 | 我们走的是**相机侧**标准协议，不模仿 SnapBridge 客户端行为；Phase 0 直接验证相机侧即可 |
| R5 | 尼康固件更新改变协议行为 | 低 | 中 | 抓包基线（wireshark-ptpip）留存；机型适配层隔离 |
| R6 | WPA3-SAE 在部分国产 ROM 的 specifier 流程异常 | 低 | 低 | 相机可降级 WPA2；P2 阶段做兼容测试 |
| R7 | LGPL 传染（若参考 libgphoto2 源码） | — | 法律 | 自研协议栈，不复制源码；如需借鉴先咨询法务 |

### 5.2 Phase 0 验证清单（POC 脚本）

1. `gphoto2 --port=ptpip:<相机IP> --summary` 全流程 OK
2. 抓包（tcpdump/wireshark-ptpip）确认：发现机制（mDNS 是否有响应）、握手、GetObject 分块
3. 记录：AP 模式相机 IP、手机 DHCP 网段、mDNS 是否可用、WPA2/WPA3 下行为
4. 测速：`time gphoto2 --get-file=<N>` 测 20MB JPEG / 50MB NEF 端到端耗时

### 5.3 备选方案（仅当 PTP/IP 方案在 Z8 AP 模式受阻）

- **方案 B · STA 模式反转**：手机开热点（Android 10+ 需系统 UI 或 OEM 权限），相机连手机热点；相机 IP 由手机 DHCP 分配（可知），走同一套 PTP/IP 栈。体验略差（多一步相机操作），但 IP 发现问题消失。
- **方案 C · 抓包逆向**：Android 上 tcpdump（需 root 或 VPNService 抓包）抓 SnapBridge AP 会话，若发现私有 HTTP API 则实现之。成本高，仅作最后手段。

---

## 6. 参考资料

**官方**
- Z8 参考手册：Wireless Connections / Connect to Smart Device / Specifications（https://onlinemanual.nikonimglib.com/z8/en/）
- SnapBridge 在线帮助（https://nikonimglib.com/snbr/onlinehelp/en/）
- snapbridge.nikon.com

**协议**
- gphoto.org PTP/IP 文档：http://www.gphoto.org/doc/ptpip.php
- libgphoto2 源码：camlibs/ptp2/ptpip.c、ptpip-private.h（https://github.com/gphoto/libgphoto2）
- gphoto.org 支持矩阵：http://gphoto.org/doc/remote/

**实测/社区**
- libgphoto2 issue #1135（Z8 无线 PTP/IP 实测）：https://github.com/gphoto/libgphoto2/issues/1135
- libgphoto2 issue #976（EXPEED 6 AccessDenied / EXPEED 7 正常）：https://github.com/gphoto/libgphoto2/issues/976
- nsg（SnapBridge BLE 逆向，Z8 验证）：https://github.com/hurui200320/nsg
- furble（BLE 遥控逆向）：https://github.com/gkoh/furble

**Android**
- WifiNetworkSpecifier 官方文档（developer.android.com，API 29+）
- Android 12+ 无互联网热点断连讨论：https://github.com/home-assistant/android/issues/3961
