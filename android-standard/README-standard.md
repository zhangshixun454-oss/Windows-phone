## V2.1.7 播放流畅度修复（2026-11-30）

### 动态壁纸与时间天气背景
- 切换到时间天气、动态壁纸或文件共享页面时，暂停每秒一次的 PC 硬件监控轮询；返回硬件监控页后立即刷新并恢复 1 秒轮询。
- 离开硬件监控页后，忽略尚未完成的旧监控请求结果，避免隐藏的监控卡片、趋势图在视频播放时继续刷新。
- 时间天气页每秒只更新实际变化的时钟文本；日期、天气和详情文本仅在内容变化时更新，避免重复触发布局与绘制。
- 不重新编码视频、不降低帧率、不改变用户选择的视频文件。

### 版本
- PC Monitor 标准版 / Z Flip5 外屏版：versionCode 15，versionName 2.1.7。
- 独立 LAN Share：保持 V1.0.2。
- 本次 GitHub Actions 构建用于验证源码和 APK 产物；最终仍建议在 Z Flip5 上对壁纸页与时间天气页进行实机播放验证。

---

## V2.1.6 局域网共享页面改版（2026-11-30）

### Windows PC 端
- PC Monitor 窗口改为顶部两个标签页：「局域网硬件监控」与「文件共享」。
- 文件共享页采用左侧设备栏、右侧目录浏览器的布局。
- 自动发现局域网内当前已开启共享的 Windows PC 和 Android 手机，并定时刷新设备列表。
- 首次连接时输入一次 6 位访问码；配对令牌保存在本机，切换标签页、切换其他设备或重新打开文件共享页时不再重复输入。
- 点击「断开连接」会撤销对端对应令牌并清除本机保存的配对；对端停止共享或主动断开后，旧令牌失效，需要重新配对。
- 保留 Windows 窗口最小化功能；最小化不会停止硬件采集、设备发现或文件共享服务。

### Android 端
- 原有「硬件监控 → 时间天气 → 动态壁纸 → 文件共享」滑动切换方式保持不变，不增加顶部页面标签。
- 仅重做文件共享页面：上方保留本机共享目录、存储剩余空间、访问码和开启/停止共享控制；下方改为左侧局域网设备列表、右侧远程目录浏览。
- 删除原「共享目录文件」本机文件列表区域。
- 设备列表同时发现已开启共享的 Windows PC 和 Android 手机；首次配对后保存令牌，返回其他页面再切回来无需重新输入。
- 「断开」按钮会通知对端撤销当前连接令牌；手机停止本机共享也会清空本机共享服务上的所有连接令牌。

### 互通协议
- Windows：TCP 8765 / UDP 8766，配对 POST /pair。
- Android：TCP 8767 / UDP 8766，配对 POST /share/pair。
- 统一使用 UDP PCMONITOR_DISCOVER_V1 查询；设备分别回应 PCMONITOR_V1 或 PCMONITOR_ANDROID_SHARE_V1，并通过 shareReady 标识是否正在提供共享。
- 增加 POST /share/disconnect，由共享服务端撤销对应会话令牌。
- 文件浏览和下载仍为只读，不提供上传、修改或删除。

### 版本
- PC Monitor 标准版 / Z Flip5 外屏版：versionCode 14，versionName 2.1.6。
- 独立 LAN Share：versionCode 3，versionName 1.0.2。
- Windows 10/11：V1.1.3；Windows 7 SP1 兼容构建：V1.0.2。
- GitHub Actions 编译通过不等同于真实设备端到端测试；仍需用两部 Android 手机和 Windows PC 实测设备发现、断开重配和大文件传输。

---
## V2.1.5 修复（2026-11-30）

本版本以用户提供的 V2.1.4 完整源码为基线，保留原监控布局、CPU/GPU/RAM 项目、时间天气和动态壁纸页面，并修复以下问题：

### CPU / RAM 温度
- CPU 温度固定匹配 HWiNFO「CPU 封装 / CPU Package」Temperature 传感器，不使用核心温度代替。
- RAM 温度固定匹配每根 DDR5 DIMM 的「SPD Hub Temperature / SPD HUB 温度」传感器。
- Windows HWiNFO 采集适配器（现代版和 Windows 7 兼容版）会将 CPU Package 及 SPD Hub 温度正确分类为 CPU / RAM，避免它们落入「其他」分组。
- Android 详细模式的「选择监控项目」中会将上述传感器放入 CPU → 温度、内存 → 温度分类。
- 已有安装用户升级后，会将新识别的 CPU Package / SPD Hub 温度项目自动加入详细模式一次；之后用户可以自行取消。
- 温度单位统一显示为摄氏度符号 `°C`。

### Android ↔ Android 文件互传
- 增加「浏览手机共享」入口，发现同一局域网内已主动开启共享的 Android 设备。
- 自动使用 Android TCP 8767、UDP 8766、`/share/pair`、`/share/list?doc=` 和 `/share/download?doc=` 协议。
- 保留 Android ↔ Windows 互传，不改变 Windows TCP 8765 协议。
- 发现失败时允许手动输入对方手机 IP。
- 共享仍然只读；手机端仍需选择目录、确认共享时长（5 分钟、10 分钟或不限时）后才能被其他设备访问。

### 传输状态与 Windows 窗口
- Android 下载页和 Windows 浏览手机共享窗口显示已传输大小、总大小、进度和实时速度。
- Windows 主窗口提供标准最小化按钮和「最小化到任务栏」操作；最小化不会停止传感器采集或局域网共享服务。

### 版本
- PC Monitor 标准版 / Z Flip5 外屏版：`versionCode=13`，`versionName=2.1.5`。
- 独立 LAN Share：`versionCode=2`，`versionName=1.0.1`。
- 构建成功仅证明源码通过编译；手机互传仍需在实际 Wi-Fi 网络中完成双机验证。

---
# PC Monitor Android V2.1.5（基于 V2.1.4 源码）

本版本必须与 **PC Monitor Windows HWiNFO V1.2.1** 配套使用。修复 HWiNFO 端 CPU / DIMM 温度读数丢失，并将 GPU 显存用量改为 HWiNFO 的 GPU D3D 专用显存。

## 本次修复

### 1. CPU 温度
- 数据源：HWiNFO64 → CPU [#0] → DTS → **CPU 封装（CPU Package）**。
- Windows 端优先依据 HWiNFO Shared Memory 的 `ReadingType = Temp` 判定温度，不再只依赖 Unit 字段是否恰好为 °C。
- 当 `NameUser` / `LabelUser` 为空时，分别回退到 `NameOrig` / `LabelOrig`，不再因为 User 字段为空而丢弃读数。
- Android 简洁模式绑定 CPU 封装温度；详细模式的「CPU → 温度」也会收到这条传感器。

### 2. RAM 双内存条温度
- 数据源：每根 DDR5 DIMM 的 **SPD Hub 温度**。
- 按 DIMM 槽位编号分别绑定 RAM1、RAM2，不将两根温度混在一起。
- 详细模式的「内存 → 温度」分类也保留两根内存条的 SPD Hub 温度读数。
- 推荐监控项目现在会优先纳入 RAM1 / RAM2 温度。若升级后仍沿用旧的已选项目，请在齿轮菜单中点「恢复推荐项目」。

### 3. GPU 显存使用量
- 正确数据源：HWiNFO → **GPU D3D 专用显存**（英文名称 GPU D3D Dedicated Memory）。
- 不再匹配「显存使用」这一总量读数，也不把 GPU D3D 共享显存当作专用显存。
- 简洁模式统一按十进制 GB 显示一位小数。例如 4,827 MB → **4.8 GB**。
- 详细模式同样将 MB 换算为 GB 显示。

## 其余简洁模式传感器绑定

| 分组 | 显示项 | HWiNFO 对应读数 |
|---|---|---|
| CPU | CPU 温度 | DTS → CPU 封装（CPU Package） |
| CPU | CPU 占用率 | CPU 总使用率 |
| CPU | CPU 功耗 | CPU 封装功率 |
| GPU | GPU 占用率 | GPU 使用率 |
| GPU | GPU 功耗 | Total Board Power / Board Power |
| GPU | GPU 显存使用量 | GPU D3D 专用显存 |
| RAM | RAM 占用率 | 物理内存使用率 |
| RAM | RAM1 温度 | DDR5 DIMM [#1] → SPD Hub 温度 |
| RAM | RAM2 温度 | DDR5 DIMM [#3] → SPD Hub 温度 |
| RAM | 虚拟内存使用率 | 虚拟内存使用率 |

## 新增诊断信息

齿轮 → **简洁模式传感器绑定诊断**：

- 列出每个简洁模式项目实际匹配到的传感器、硬件、类型、单位和当前值。
- 额外列出 Windows 端传入的 CPU / DIMM 温度读数，最多显示 20 项。
- 额外列出 GPU D3D 显存候选读数。
- 若 Windows 端仍未传入 CPU / DIMM 温度，诊断页会明确显示「未收到」，从而区分 Windows 采集问题与 Android 匹配问题。

## 配套 Windows 端要求

安装并运行 **PC Monitor Windows HWiNFO V1.2.1**，同时保持 HWiNFO64 Sensors 窗口开启并启用 Shared Memory Support。Windows 端状态栏应显示温度传感器总数及前几项温度传感器名称。若温度数为 0，先不要继续调整 Android 绑定，应检查 HWiNFO Shared Memory 数据源。

## 构建

- Android `versionCode=13`，`versionName=2.1.5`。
- JDK 17、Gradle 8.11.1、Android SDK API 36。
- GitHub Actions 同时构建普通版和 Samsung Galaxy Z Flip5 外屏版。
- Artifact：`PCMonitor-Android-V2.1.5`。
- 普通版包名：`com.pcmonitor.app`。
- Z Flip5 外屏版包名：`com.pcmonitor.app.cover`。

CI 成功只证明源码检查和 APK 编译成功。最终仍需在用户电脑的 HWiNFO Shared Memory 和 Z Flip5 上确认传感器实际读数。


## V2.1.4 CPU 封装温度与简洁模式字体调整（2026-11-30）

### CPU 温度绑定
- 简洁模式 CPU 温度现在绑定 HWiNFO64 → `CPU [#0] → DTS → CPU 封装`，不再绑定「核心温度」。
- 对应截图中的 CPU 封装当前值为 32 °C；核心温度 30 °C 不作为此项目的数据源。
- 同时识别中文名称「CPU 封装」和英文名称「CPU Package」，且要求传感器类型为 Temperature。
- 已有安装用户首次升级后，如果发现该 CPU 封装温度读数，会自动将它加入详细模式已选监控项目一次；不会在用户之后主动取消时反复添加。

### 温度单位
- 所有 Temperature 类型读数统一格式化为 `°C`，将 `℃`、`C` 等输入统一规范，避免 Android 字体将全角摄氏符号显示为异常字符。

### 简洁模式十个项目字体
- 十个项目标题字体放大一倍：外屏版基准字号 8 → 16 sp，普通版 10 → 20 sp。
- 读数数值字体放大 1.5 倍：外屏版 16 → 24 sp，普通版 20 → 30 sp。
- 标题允许最多两行；数值保持单行，并通过自动字号缩放适应较窄卡片。
- 同时调整标题区域高度、关闭额外字体内边距，并设置垂直居中，避免标题与数值相互覆盖。
- 顶部 CPU / GPU / RAM 分类名称及硬件型号字体保持原样。

### 版本
- Android `versionCode=12`，`versionName=2.1.4`。
- 普通版与 Samsung Galaxy Z Flip5 外屏版均由 GitHub Actions 编译。
- CI 成功仅证明两个 APK 编译成功；仍需在设备上确认实际字号、摄氏符号和 CPU 封装读数。


## LAN Share integration

- The existing standard build keeps its original user-facing pages.
- The Z Flip5 `cover` flavor adds a fourth page, **局域网文件共享**, while retaining hardware monitoring, time/weather, and wallpaper pages.
- The integrated page and the standalone `android-lan-share/` APK use the shared `lan-share-core` implementation.
- Phone sharing requires folder selection, explicit confirmation, and a 5-minute / 10-minute / unlimited timeout. The foreground service exposes the selected folder read-only on TCP 8767 and answers UDP 8766 discovery while sharing is active.
- The integrated page can also discover a Windows PC Monitor and browse/download from its selected shared folder.
