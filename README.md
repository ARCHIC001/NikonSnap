# Nikonsnap · 尼康 Z 系列 Wi-Fi 图传助手

连接尼康 Z8（及 Z9 / Zf / Z6III 等 EXPEED 7 机型）的相机热点，即可在 Android 手机上**浏览相机内全部照片并高速下载**——无需数据线、无需 SnapBridge 配对。

基于相机原生的 **PTP/IP 协议**（ISO 15740 over TCP，端口 15740）实现，与 libgphoto2 / aero-shutter 等开源实现同构。

## 功能

- 一键连接：系统 Wi-Fi 对话框（SSID 前缀 `NIKON_` 过滤）→ 自动发现相机（网关 → 192.168.1.1 → 历史地址 → 可选子网扫描）→ PTP/IP 握手
- 照片浏览：三列网格缩略图（GetThumb / 尼康私有 GetLargeThumb 0x90C4）、格式徽标、已下载标记
- 批量下载：多选队列、实时进度、4 MiB 分块 + GetPartialObject 断点续传、断线自动重连续传
- 事件驱动：相机 ObjectAdded(0x4002) 事件实时刷新新照片
- 图库集成：完成后写入 MediaStore（`Pictures/Nikonsnap`）
- 兼容性：EXPEED 7 全量浏览；同时实现 0x9408 传输队列读取，兼容老机型"选择照片以上传"模式

## 架构

```
:app           Android 应用（Compose UI / WiFi 连接 / 会话 / 传输引擎 / MediaStore）
:ptpip         纯 Kotlin PTP/IP 协议栈（包编解码 / 双连接 / 事务 / 事件 / 保活）
:mockcamera    可编程 PTP/IP responder 模拟器（无相机联调 + 故障注入）
```

关键设计（详见 `docs/PRODUCT_DESIGN.md`）：

- 事务串行化（Mutex），命令连接绝无并发事务
- 数据阶段流式写盘，内存恒定
- 固定 WMU GUID（`00112233445566778899aabbccddeeff`），相机识别为回访主机
- 断开即时检测（事件通道读失败）+ 指数退避自动重连（1s→30s）
- 空闲保活（GetStorageIDs 轻量往返）与 Ping/Pong 响应
- 会话级恢复：`SessionNotOpen` 自动重开 + 重试

## 构建

要求：JDK 17+、Android SDK（compileSdk 36）。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # 或本机 JDK 路径
./gradlew :ptpip:test        # 协议层测试（含 MockCamera 端到端联调）
./gradlew :app:assembleDebug # 生成 APK
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

## 真机使用（Z8）

1. 相机：`MENU → 网络菜单 → 连接至智能设备 → Wi-Fi 连接（AP mode）→ 建立 Wi-Fi 连接`，屏幕显示 SSID 与密码
2. 手机：打开 Nikonsnap → 「连接相机」→ 在系统对话框选择相机 SSID 并输入密码
3. 连接成功自动进入相册，长按多选 → 下载

> 注意：连接相机热点期间手机无法访问互联网（相机 AP 无外网），属正常现象。
> 同一时刻仅允许一个 PTP/IP 客户端：请先退出 SnapBridge / CameraFi。

## 文档

- `docs/research/RESEARCH.md` — 协议与生态调研（PTP/IP 细节、尼康访问限制、Android 13 连接方案）
- `docs/PRODUCT_DESIGN.md` — 产品形态设计（功能清单、架构、模块、里程碑、风险）

## 参考实现

- [libgphoto2](https://github.com/gphoto/libgphoto2)（ptpip.c / ptp-pack.c / ptp.h）
- [libpict](https://github.com/petabyt/libpict)（C 版 PTP/IP 后端）
- [aero-shutter](https://github.com/subhashraveendran/aero-shutter)（Go + 移动端，MIT）
- [AirNeF](https://testcams.com/airnef/)（尼康 WiFi 桌面传输）
- 尼康 Z8 在线参考手册（无线章节）
