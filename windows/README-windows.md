# PC Monitor Windows V1.1.3 — HWiNFO + LAN Share

基于原 Windows 端源码。保留 HTTP /pair、/metrics、UDP 发现、端口及原令牌规则。手机不必重新编译；重启 EXE 后需新配对码，更换采集源后需重新选择监控项。

## 编译
1. 在原 Windows GitHub 仓库的实际源码目录替换 Program.cs、PCMonitor.csproj，新增同目录 HwinfoSource.cs。不要留下第二套 PCMonitor.csproj。
2. 用 workflow-windows.txt 的完整内容替换 `.github/workflows/build-windows.yml`。新依赖要求 .NET 10 SDK，不能继续用旧的 8.0 SDK。也可以新建私人仓库，上传解压后的所有文件，手动创建工作流。
3. Actions 最新记录成功后，在 Artifacts 下载 PCMonitor-Windows-HWiNFO，解压全部文件并运行 PCMonitor.exe。
4. 本地编译需 .NET 10 SDK，可用 build-windows.cmd（保留 windows 目录）。

## 使用
1. 从 https://www.hwinfo.com/download/ 单独安装 HWiNFO64。启动 Sensors-only（仅传感器），Settings 中启用 Shared Memory Support，保持传感器窗口运行。刷新周期建议 1000–2000 ms。
2. 退出旧 PCMonitor.exe，管理员运行新版。选择 HWiNFO64（默认），检查传感器计数。手机用新配对码连接。
3. 齿轮 → 恢复推荐项目，或选择监控项目，重新选择 CPU Package Power、GPU Hot Spot Temperature 等项目。ID 和名称与原版不同。
4. CPU Package Power 与 IA Cores Power、VID 与实际 Vcore、ASIC Power 与整卡功耗不是同一传感器。请比较 HWiNFO 的 Current 列。真实 0 值不自动删除；无数据不补零。
5. 如果共享内存不可用，显示错误并自动重试，不偷偷回退到旧采集源；可手动选 LibreHardwareMonitor，建议先退出 HWiNFO 以避免双重硬件轮询。
6. 免费版共享内存有 12 小时运行时限，到期需按 HWiNFO 提示手动重新开启，或使用合法 Pro 授权。本程序不绕过限制，不捆绑 HWiNFO。仅个人非商业使用；如发布或商用请确认 HWiNFO 授权条件。

## 限制
依赖公开的 Hwinfo.SharedMemory.Net 4.0.0 NuGet 二进制包（MIT），不是 HWiNFO 官方 SDK；不包含共享内存内部格式实现。参考 https://www.nuget.org/packages/Hwinfo.SharedMemory.Net/4.0.0 和 https://www.hwinfo.com/licenses/ 。未在 Windows 实际编译或测试。支持常用单位，其他单位暂不转发。ID 由设备编号、名称、单位和重复序号构成；重命名、重复项目排序改变可能需要重新选择。旧 APK 无法显示新增数据源字段。HTTP 仍未加密，仅用于可信局域网。


## V1.1.1 中文名称修复
- 只修改 HwinfoSource.cs 的名称解码和部分温度单位纠正；完整包另更新项目版本号。
- 保留 V1.1 传感器 ID 的原始哈希输入、配对、HTTP、采集数值与工作流。
- 已有 V1.1 仓库仅需替换 windows/HwinfoSource.cs（按实际目录）；无需修改 APK。
- 修复针对可逆的 GBK/UTF-8 被按 Latin1/Windows-1252 解码的中文乱码；无法无损恢复的文字保持原样。
- 未在 Windows 上编译或实机验证。若还有乱码，可临时切换 HWiNFO 英文界面并重启采集端。


## LAN Share (V1.1.3)

- PC Monitor starts its HTTP service on TCP 8765 and UDP discovery on 8766 at launch.
- The PC window has two top tabs: **局域网硬件监控** and **文件共享**. The hardware tab retains pairing code and HWiNFO source controls.
- In **文件共享**, choose the local folder at the top. The left pane continuously discovers active Windows and Android share devices; the right pane browses the selected device.
- The first connection requires the six-digit access code. The resulting token is stored in the current Windows user profile and reused when switching devices or tabs.
- **断开连接** revokes the token on the remote peer and removes the saved local token. If the peer stops sharing or actively disconnects, the previous token becomes invalid and a new pairing is required.
- The standard Windows minimize button remains available; minimizing the window does not stop the HTTP/UDP services or sensor polling.
- Windows sharing is read-only. Upload, rename, modify, and delete operations are not exposed. The selected root and any reparse-point/junction path are guarded.

## Windows 7 SP1 compatibility build

`PCMonitor.Win7.csproj` targets `net6.0-windows7.0` and uses `Hwinfo.SharedMemory.Net` 2.1.0 (the older Windows 7-compatible package line). This build uses HWiNFO Shared Memory as its sensor source and includes the same LAN Share endpoints. .NET 6 is out of support; Windows 7 itself is out of support. Treat this as a compatibility build only, not a security-maintained platform.
