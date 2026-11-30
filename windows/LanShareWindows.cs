using System.Diagnostics;
using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PCMonitor;

sealed partial class MainForm
{
    readonly object shareRootLock = new();
    string shareRoot = "";
    volatile bool shareWritable;
    string downloadRoot = "";
    CancellationTokenSource? activeDownloadCts;
    string clipboardOperation = "", clipboardPath = "", clipboardParent = "", clipboardName = "";
    readonly List<RemoteShareItem> remoteItemCache = new();
    readonly Stack<string> remoteBackHistory = new();
    readonly Stack<string> remoteForwardHistory = new();
    static readonly HttpClient ShareHttp = new() { Timeout = TimeSpan.FromMinutes(10) };
    readonly TreeView shareDeviceTree = new() { Dock = DockStyle.Fill, HideSelection = false, BorderStyle = BorderStyle.None, ShowLines = true, ShowPlusMinus = true };
    readonly ListView remoteFiles = new() { Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, GridLines = true, HideSelection = false, MultiSelect = false };
    readonly Label remoteTitle = new() { AutoSize = false, Text = "选择左侧设备以浏览共享文件", ForeColor = Color.FromArgb(35, 55, 80) };
    readonly Label remoteTransferStatus = new() { AutoSize = true, Text = "", ForeColor = Color.FromArgb(45, 65, 90) };
    readonly ProgressBar remoteTransferProgress = new() { Visible = false, Minimum = 0, Maximum = 1000 };
    readonly Button remoteBackButton = new() { Text = "↑ 上一级", Enabled = false, AutoSize = true };
    readonly Button remoteDisconnectButton = new() { Text = "断开连接", Enabled = false, AutoSize = true };
    readonly Button remoteForwardButton = new() { Text = "→", Enabled = false, AutoSize = true };
    readonly Button remoteUpButton = new() { Text = "↑", Enabled = false, AutoSize = true };
    readonly Button remoteRefreshButton = new() { Text = "↻", AutoSize = true };
    readonly Button remoteSettingsButton = new() { Text = "⚙", AutoSize = true };
    readonly Button cancelDownloadButton = new() { Text = "中止", Visible = false, AutoSize = true };
    readonly TextBox remoteSearchBox = new() { Width = 220, Visible = false, PlaceholderText = "搜索当前设备中的文件" };
    readonly Dictionary<string, string> savedRemoteTokens = new(StringComparer.OrdinalIgnoreCase);
    readonly System.Windows.Forms.Timer deviceRefreshTimer = new() { Interval = 4000 };
    readonly List<RemoteShareItem> remoteItemCache = new();
    readonly List<Button> remoteWriteButtons = new();
    Button? remoteDownloadButton;
    bool remoteWritable;
    readonly Stack<string> remoteBackStack = new();
    readonly Stack<string> remoteForwardStack = new();
    readonly Stack<string> remoteAndroidParents = new();
    bool refreshingDevices, updatingDeviceList;
    ShareDevice? selectedRemoteDevice;
    RemoteShareItem? clipboardItem;
    string clipboardOperation = "", clipboardParent = "", remoteToken = "", remotePath = "";
    CancellationTokenSource? activeDownloadCts;


    void LoadShareRoot()
    {
        try
        {
            string file = ShareRootSettingsPath();
            if (File.Exists(file)) shareRoot = File.ReadAllText(file, Encoding.UTF8).Trim();
        }
        catch { shareRoot = ""; }
        LoadShareSettings();
        UpdateShareStatus();
    }

    static string ShareRootSettingsPath()
    {
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, "lan-share-root.txt");
    }

    static string ShareWritableSettingsPath()
    {
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, "share-writable.txt");
    }

    static string DownloadFolderSettingsPath()
    {
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, "download-folder.txt");
    }

    void LoadShareSettings()
    {
        try { shareWritable = File.Exists(ShareWritableSettingsPath()) && File.ReadAllText(ShareWritableSettingsPath()).Trim() == "1"; }
        catch { shareWritable = false; }
        try { downloadRoot = File.Exists(DownloadFolderSettingsPath()) ? File.ReadAllText(DownloadFolderSettingsPath()).Trim() : ""; }
        catch { downloadRoot = ""; }
        if (string.IsNullOrWhiteSpace(downloadRoot) || !Directory.Exists(downloadRoot))
        {
            downloadRoot = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
            try { Directory.CreateDirectory(downloadRoot); } catch { }
        }
    }

    void SetShareWritable(bool value)
    {
        shareWritable = value;
        try { File.WriteAllText(ShareWritableSettingsPath(), value ? "1" : "0", Encoding.UTF8); } catch { }
        UpdateShareStatus();
    }

    void ChooseDownloadFolder()
    {
        using var dialog = new FolderBrowserDialog { Description = "选择本机下载文件夹", ShowNewFolderButton = true };
        if (Directory.Exists(downloadRoot)) dialog.SelectedPath = downloadRoot;
        if (dialog.ShowDialog(this) != DialogResult.OK) return;
        downloadRoot = Path.GetFullPath(dialog.SelectedPath);
        Directory.CreateDirectory(downloadRoot);
        File.WriteAllText(DownloadFolderSettingsPath(), downloadRoot, Encoding.UTF8);
        SetRemoteStatus("默认下载文件夹：" + downloadRoot);
    }

    void ShowShareSettingsDialog()
    {
        using var dialog = new Form { Text = "PC Monitor 设置", Width = 420, Height = 330, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var panel = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, Padding = new Padding(14), AutoScroll = true };
        Button Add(string text, Action action)
        {
            var button = new Button { Text = text, Width = 360, Height = 38, TextAlign = ContentAlignment.MiddleLeft, Margin = new Padding(2, 3, 2, 3) };
            button.Click += (_, _) => { action(); };
            panel.Controls.Add(button); return button;
        }
        Add("选择本机共享文件夹", ChooseShareFolder);
        Add("设置默认下载文件夹", ChooseDownloadFolder);
        Add("共享权限：" + (shareWritable ? "允许更改" : "只读（默认）"), () =>
        {
            var result = MessageBox.Show(dialog, shareWritable
                ? "当前允许已配对设备修改共享文件。是否切换为只读？"
                : "默认只读。是否允许已配对设备上传、新建、重命名、移动和删除共享文件？",
                "共享权限", MessageBoxButtons.YesNo, MessageBoxIcon.Question);
            if (result == DialogResult.Yes) { SetShareWritable(!shareWritable); dialog.Close(); }
        });
        Add("防火墙设置", Firewall);
        Add("手动连接设备", ManualConnectDevice);
        dialog.Controls.Add(panel);
        dialog.ShowDialog(this);
    }

    void ManualConnectDevice()
    {
        using var prompt = new Form { Text = "手动连接局域网设备", Width = 360, Height = 210, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var type = new ComboBox { Dock = DockStyle.Top, DropDownStyle = ComboBoxStyle.DropDownList };
        type.Items.AddRange(new object[] { "Android 手机", "Windows 电脑" }); type.SelectedIndex = 0;
        var ip = new TextBox { Dock = DockStyle.Top, PlaceholderText = "设备 IPv4 地址" };
        var connect = new Button { Text = "继续配对", Dock = DockStyle.Bottom, Height = 34, DialogResult = DialogResult.OK };
        prompt.Controls.Add(ip); prompt.Controls.Add(type); prompt.Controls.Add(connect); prompt.AcceptButton = connect;
        if (prompt.ShowDialog(this) != DialogResult.OK) return;
        string address = ip.Text.Trim();
        if (!IPAddress.TryParse(address, out var parsed) || parsed.AddressFamily != AddressFamily.InterNetwork)
        { MessageBox.Show(this, "请输入有效的 IPv4 地址。"); return; }
        bool android = type.SelectedIndex == 0;
        _ = SelectRemoteDeviceAsync(new ShareDevice(android ? "Android" : "Windows PC", address, android ? 8767 : 8765, android));
    }

    void ChooseShareFolder()
    {
        using var dialog = new FolderBrowserDialog
        {
            Description = "选择允许局域网设备浏览、下载或按共享权限修改的文件夹。此目录以外的文件不会被共享。",
            ShowNewFolderButton = true
        };
        string current = GetShareRoot();
        if (Directory.Exists(current)) dialog.SelectedPath = current;
        if (dialog.ShowDialog(this) != DialogResult.OK) return;
        string selected = Path.GetFullPath(dialog.SelectedPath);
        if (!Directory.Exists(selected) || IsReparsePoint(selected))
        {
            MessageBox.Show(this, "不能共享不存在的目录或目录联接点。", "PC Monitor", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            return;
        }
        lock (shareRootLock) shareRoot = selected;
        File.WriteAllText(ShareRootSettingsPath(), selected, Encoding.UTF8);
        UpdateShareStatus();
    }

    string GetShareRoot()
    {
        lock (shareRootLock) return shareRoot;
    }

    void UpdateShareStatus()
    {
        string root = GetShareRoot();
        string label = Directory.Exists(root) ? $"Windows 共享目录：{root}（{(shareWritable ? "允许更改" : "只读")}）" : "Windows 共享目录：尚未选择；服务已启动，选择目录后即可访问";
        if (!IsDisposed && IsHandleCreated)
        {
            try { BeginInvoke((Action)(() => shareStatus.Text = label)); }
            catch { }
        }
        else shareStatus.Text = label;
    }

    async Task HandleShareRequest(HttpListenerContext context, string path)
    {
        try
        {
            if (!IsLocalClient(context.Request.RemoteEndPoint?.Address))
            {
                await ShareReply(context, 403, new { error = "local_network_only" });
                return;
            }
            string? authorization = context.Request.Headers["Authorization"];
            if (authorization == null || !authorization.StartsWith("Bearer ", StringComparison.Ordinal) || !tokens.ContainsKey(authorization[7..].Trim()))
            {
                await ShareReply(context, 401, new { error = "unauthorized" });
                return;
            }
            if (path == "/share/disconnect" && context.Request.HttpMethod == "POST")
            {
                tokens.TryRemove(authorization[7..].Trim(), out _);
                await ShareReply(context, 200, new { disconnected = true });
                return;
            }

            string root = GetShareRoot();
            if (!Directory.Exists(root) || IsReparsePoint(root))
            {
                if (path == "/share/info" && context.Request.HttpMethod == "GET")
                    await ShareReply(context, 200, new { ready = false, error = "share_folder_not_selected" });
                else
                    await ShareReply(context, 503, new { ready = false, error = "share_folder_not_selected" });
                return;
            }

            if (path == "/share/info" && context.Request.HttpMethod == "GET")
            {
                long available = 0;
                try { available = new DriveInfo(Path.GetPathRoot(root)!).AvailableFreeSpace; } catch { }
                await ShareReply(context, 200, new
                {
                    service = "PCMONITOR_SHARE_V1",
                    name = Environment.MachineName,
                    rootName = Path.GetFileName(root.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)),
                    ready = true,
                    availableBytes = available,
                    writable = shareWritable
                });
                return;
            }

            if (path == "/share/list" && context.Request.HttpMethod == "GET")
            {
                string relative = GetQueryValue(context.Request.Url?.Query, "path") ?? "";
                string directory = ResolveSharePath(root, relative);
                if (!Directory.Exists(directory))
                {
                    await ShareReply(context, 404, new { error = "directory_not_found" });
                    return;
                }
                var items = new List<object>();
                foreach (string entry in Directory.EnumerateFileSystemEntries(directory)
                             .OrderByDescending(x => Directory.Exists(x)).ThenBy(x => Path.GetFileName(x), StringComparer.OrdinalIgnoreCase).Take(500))
                {
                    try
                    {
                        if (IsReparsePoint(entry)) continue;
                        bool isDirectory = Directory.Exists(entry);
                        string childRelative = Path.GetRelativePath(root, entry).Replace(Path.DirectorySeparatorChar, '/');
                        long size = isDirectory ? 0 : new FileInfo(entry).Length;
                        long modified = new DateTimeOffset(File.GetLastWriteTimeUtc(entry), TimeSpan.Zero).ToUnixTimeMilliseconds();
                        items.Add(new { name = Path.GetFileName(entry), path = childRelative, isDirectory, size, lastModified = modified });
                    }
                    catch { }
                }
                await ShareReply(context, 200, new { items, path = relative, root = relative.Length == 0 });
                return;
            }

            if (path == "/share/download" && context.Request.HttpMethod == "GET")
            {
                string relative = GetQueryValue(context.Request.Url?.Query, "path") ?? "";
                string file = ResolveSharePath(root, relative);
                if (!File.Exists(file) || IsReparsePoint(file))
                {
                    await ShareReply(context, 404, new { error = "file_not_found" });
                    return;
                }
                var info = new FileInfo(file);
                context.Response.StatusCode = 200;
                context.Response.ContentType = "application/octet-stream";
                context.Response.ContentLength64 = info.Length;
                context.Response.Headers["Cache-Control"] = "no-store";
                context.Response.Headers["Content-Disposition"] = "attachment; filename*=UTF-8''" + Uri.EscapeDataString(info.Name);
                await using var input = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 64 * 1024, useAsync: true);
                await input.CopyToAsync(context.Response.OutputStream, 64 * 1024);
                return;
            }

            if (path == "/share/ops" && context.Request.HttpMethod == "POST")
            {
                if (!shareWritable) { await ShareReply(context, 403, new { error = "read_only" }); return; }
                using var body = await JsonDocument.ParseAsync(context.Request.InputStream);
                await ApplyShareOperationAsync(root, body.RootElement, context);
                return;
            }

            if (path == "/share/upload" && context.Request.HttpMethod == "POST")
            {
                if (!shareWritable) { await ShareReply(context, 403, new { error = "read_only" }); return; }
                string parentRelative = GetQueryValue(context.Request.Url?.Query, "path") ?? "";
                string name = GetQueryValue(context.Request.Url?.Query, "name") ?? "";
                if (!IsSafeLeafName(name) || context.Request.ContentLength64 < 0)
                { await ShareReply(context, 400, new { error = "invalid_upload" }); return; }
                string parent = ResolveSharePath(root, parentRelative);
                if (!Directory.Exists(parent)) { await ShareReply(context, 404, new { error = "destination_not_found" }); return; }
                string destination = ResolveSharePath(root, Path.Combine(parentRelative, name).Replace(Path.DirectorySeparatorChar, '/'));
                if (File.Exists(destination) || Directory.Exists(destination))
                { await ShareReply(context, 409, new { error = "already_exists" }); return; }
                string temporary = destination + ".pcmonitor-upload-" + Guid.NewGuid().ToString("N") + ".part";
                try
                {
                    await using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 64 * 1024, useAsync: true))
                        await context.Request.InputStream.CopyToAsync(output, 64 * 1024);
                    File.Move(temporary, destination);
                    await ShareReply(context, 201, new { ok = true, name, size = new FileInfo(destination).Length });
                }
                catch
                {
                    try { if (File.Exists(temporary)) File.Delete(temporary); } catch { }
                    throw;
                }
                return;
            }

            await ShareReply(context, 404, new { error = "not_found" });
        }
        catch (UnauthorizedAccessException)
        {
            await ShareReply(context, 403, new { error = "access_denied" });
        }
        catch (Exception e)
        {
            await ShareReply(context, 500, new { error = "share_error", message = e.Message });
        }
    }

    static string ResolveSharePath(string root, string relative)
    {
        if (Path.IsPathRooted(relative)) throw new UnauthorizedAccessException("absolute_path_denied");
        string normalized = relative.Replace('/', Path.DirectorySeparatorChar).Replace('\\', Path.DirectorySeparatorChar);
        string fullRoot = Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string candidate = Path.GetFullPath(Path.Combine(fullRoot, normalized));
        string prefix = fullRoot + Path.DirectorySeparatorChar;
        if (!candidate.Equals(fullRoot, StringComparison.OrdinalIgnoreCase) && !candidate.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            throw new UnauthorizedAccessException("path_traversal_denied");
        string current = fullRoot;
        if (IsReparsePoint(current)) throw new UnauthorizedAccessException("reparse_point_denied");
        string tail = Path.GetRelativePath(fullRoot, candidate);
        if (tail != ".")
        {
            foreach (string segment in tail.Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar))
            {
                current = Path.Combine(current, segment);
                if (File.Exists(current) || Directory.Exists(current))
                    if (IsReparsePoint(current)) throw new UnauthorizedAccessException("reparse_point_denied");
            }
        }
        return candidate;
    }

    static bool IsReparsePoint(string path)
    {
        try { return (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0; }
        catch { return false; }
    }

    static bool IsSafeLeafName(string name)
    {
        if (string.IsNullOrWhiteSpace(name) || name is "." or ".." || name.Length > 240) return false;
        return name.IndexOfAny(Path.GetInvalidFileNameChars()) < 0 && !name.Contains('/') && !name.Contains((char) 92);
    }

    async Task ApplyShareOperationAsync(string root, JsonElement body, HttpListenerContext context)
    {
        string op = body.TryGetProperty("op", out var opValue) ? opValue.GetString() ?? "" : "";
        string relative = body.TryGetProperty("path", out var pathValue) ? pathValue.GetString() ?? "" : "";
        string destinationRelative = body.TryGetProperty("destination", out var destinationValue) ? destinationValue.GetString() ?? "" : "";
        string name = body.TryGetProperty("name", out var nameValue) ? nameValue.GetString() ?? "" : "";
        string source = ResolveSharePath(root, relative);
        if (!File.Exists(source) && !Directory.Exists(source) && op != "mkdir")
        { await ShareReply(context, 404, new { error = "source_not_found" }); return; }
        if (op == "mkdir")
        {
            if (!IsSafeLeafName(name)) { await ShareReply(context, 400, new { error = "invalid_name" }); return; }
            string parent = ResolveSharePath(root, relative);
            if (!Directory.Exists(parent)) { await ShareReply(context, 404, new { error = "destination_not_found" }); return; }
            Directory.CreateDirectory(ResolveSharePath(root, Path.Combine(relative, name).Replace(Path.DirectorySeparatorChar, '/')));
        }
        else if (op == "delete")
        {
            if (string.Equals(source, Path.GetFullPath(root), StringComparison.OrdinalIgnoreCase)) throw new UnauthorizedAccessException("cannot_delete_shared_root");
            DeleteShareEntry(source);
        }
        else if (op == "rename")
        {
            if (!IsSafeLeafName(name) || string.Equals(source, Path.GetFullPath(root), StringComparison.OrdinalIgnoreCase))
            { await ShareReply(context, 400, new { error = "invalid_name" }); return; }
            string target = ResolveSharePath(root, Path.Combine(Path.GetDirectoryName(relative.Replace('/', Path.DirectorySeparatorChar)) ?? "", name).Replace(Path.DirectorySeparatorChar, '/'));
            if (File.Exists(target) || Directory.Exists(target)) { await ShareReply(context, 409, new { error = "already_exists" }); return; }
            if (Directory.Exists(source)) Directory.Move(source, target); else File.Move(source, target);
        }
        else if (op is "copy" or "move")
        {
            string destinationParent = ResolveSharePath(root, destinationRelative);
            if (!Directory.Exists(destinationParent)) { await ShareReply(context, 404, new { error = "destination_not_found" }); return; }
            if (string.Equals(source, destinationParent, StringComparison.OrdinalIgnoreCase) ||
                destinationParent.StartsWith(source.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
                throw new UnauthorizedAccessException("invalid_destination");
            string target = ResolveSharePath(root, Path.Combine(destinationRelative, Path.GetFileName(source)).Replace(Path.DirectorySeparatorChar, '/'));
            if (File.Exists(target) || Directory.Exists(target)) { await ShareReply(context, 409, new { error = "already_exists" }); return; }
            if (op == "move")
            {
                if (Directory.Exists(source)) Directory.Move(source, target); else File.Move(source, target);
            }
            else CopyShareEntry(source, target);
        }
        else { await ShareReply(context, 400, new { error = "unsupported_operation" }); return; }
        await ShareReply(context, 200, new { ok = true });
    }

    static void DeleteShareEntry(string path)
    {
        if (IsReparsePoint(path)) throw new UnauthorizedAccessException("reparse_point_denied");
        if (Directory.Exists(path))
        {
            foreach (string child in Directory.EnumerateFileSystemEntries(path)) DeleteShareEntry(child);
            Directory.Delete(path, false);
        }
        else if (File.Exists(path)) File.Delete(path);
    }

    static void CopyShareEntry(string source, string destination)
    {
        if (IsReparsePoint(source)) throw new UnauthorizedAccessException("reparse_point_denied");
        if (Directory.Exists(source))
        {
            Directory.CreateDirectory(destination);
            foreach (string child in Directory.EnumerateFileSystemEntries(source))
                CopyShareEntry(child, Path.Combine(destination, Path.GetFileName(child)));
        }
        else
        {
            Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
            File.Copy(source, destination, false);
        }
    }

    static bool IsLocalClient(IPAddress? address)
    {
        if (address == null) return false;
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        if (IPAddress.IsLoopback(address) || address.IsIPv6LinkLocal || address.IsIPv6SiteLocal) return true;
        if (address.AddressFamily != AddressFamily.InterNetwork) return false;
        byte[] b = address.GetAddressBytes();
        return b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254);
    }

    static string? GetQueryValue(string? query, string key)
    {
        if (string.IsNullOrEmpty(query)) return null;
        foreach (string pair in query.TrimStart('?').Split('&'))
        {
            int index = pair.IndexOf('=');
            string name = index < 0 ? pair : pair[..index];
            if (Uri.UnescapeDataString(name.Replace('+', ' ')).Equals(key, StringComparison.OrdinalIgnoreCase))
                return Uri.UnescapeDataString((index < 0 ? "" : pair[(index + 1)..]).Replace('+', ' '));
        }
        return null;
    }

    static async Task ShareReply(HttpListenerContext context, int status, object payload)
    {
        byte[] bytes = JsonSerializer.SerializeToUtf8Bytes(payload);
        context.Response.StatusCode = status;
        context.Response.ContentType = "application/json; charset=utf-8";
        context.Response.Headers["Cache-Control"] = "no-store";
        context.Response.ContentLength64 = bytes.Length;
        await context.Response.OutputStream.WriteAsync(bytes);
    }

    void BuildShareTab(TabPage tab)
    {
        tab.BackColor = Color.FromArgb(246, 248, 252);
        var root = new Panel { Dock = DockStyle.Fill, BackColor = Color.FromArgb(246, 248, 252), Padding = new Padding(8) };
        var top = new Panel { Dock = DockStyle.Top, Height = 70, BackColor = Color.FromArgb(239, 244, 251) };
        shareStatus.AutoSize = true;
        shareStatus.ForeColor = Color.FromArgb(38, 55, 75);
        shareStatus.Font = new Font("Microsoft YaHei UI", 9, FontStyle.Regular);
        shareStatus.Location = new Point(10, 7);
        top.Controls.Add(shareStatus);
        remoteTransferStatus.Location = new Point(10, 38);
        remoteTransferStatus.Font = new Font("Segoe UI", 9, FontStyle.Bold);
        top.Controls.Add(remoteTransferStatus);
        cancelDownloadButton.Location = new Point(390, 32);
        cancelDownloadButton.Click += (_, _) => AbortRemoteDownload();
        top.Controls.Add(cancelDownloadButton);
        var settings = remoteSettingsButton;
        settings.Location = new Point(0, 31); settings.Size = new Size(38, 30);
        var minimize = new Button { Text = "最小化", Size = new Size(72, 30), Anchor = AnchorStyles.Top | AnchorStyles.Right };
        top.Controls.Add(settings); top.Controls.Add(minimize);
        minimize.Click += (_, _) => WindowState = FormWindowState.Minimized;
        settings.Click += (_, _) => ShowShareSettingsDialog();
        top.Resize += (_, _) => { minimize.Left = top.ClientSize.Width - minimize.Width - 10; settings.Left = minimize.Left - settings.Width - 6; };
        settings.Left = Math.Max(400, top.ClientSize.Width - 126);

        var split = new SplitContainer
        {
            Dock = DockStyle.Fill, SplitterDistance = 245, FixedPanel = FixedPanel.Panel1,
            BackColor = Color.FromArgb(246, 248, 252), BorderStyle = BorderStyle.FixedSingle
        };
        var left = new Panel { Dock = DockStyle.Fill, BackColor = Color.White, Padding = new Padding(7) };
        var leftHeader = new Panel { Dock = DockStyle.Top, Height = 34 };
        var leftTitle = new Label { Text = "局域网设备", AutoSize = true, Font = new Font("Microsoft YaHei UI", 10, FontStyle.Bold), ForeColor = Color.FromArgb(34, 52, 74), Location = new Point(2, 7) };
        var refresh = new Button { Text = "↻", Size = new Size(34, 27), Anchor = AnchorStyles.Top | AnchorStyles.Right };
        refresh.Location = new Point(leftHeader.Width - refresh.Width, 3);
        refresh.Click += async (_, _) => await RefreshShareDevicesAsync();
        leftHeader.Controls.Add(leftTitle); leftHeader.Controls.Add(refresh);
        leftHeader.Resize += (_, _) => refresh.Left = leftHeader.ClientSize.Width - refresh.Width;
        shareDeviceTree.BackColor = Color.White;
        shareDeviceTree.ForeColor = Color.FromArgb(35, 50, 68);
        shareDeviceTree.Font = new Font("Microsoft YaHei UI", 9);
        shareDeviceTree.AfterSelect += async (_, e) =>
        {
            if (updatingDeviceList || e.Node?.Tag is not ShareDevice device) return;
            await SelectRemoteDeviceAsync(device);
        };
        left.Controls.Add(shareDeviceTree); left.Controls.Add(leftHeader);
        split.Panel1.Controls.Add(left);

        var right = new Panel { Dock = DockStyle.Fill, BackColor = Color.White, Padding = new Padding(8) };
        var navigation = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 38, FlowDirection = FlowDirection.LeftToRight, WrapContents = false, BackColor = Color.FromArgb(247, 249, 252), Padding = new Padding(0, 2, 0, 2) };
        remoteBackButton.Text = "←"; remoteBackButton.Size = new Size(36, 30); remoteBackButton.Click += async (_, _) => await NavigateBackAsync();
        remoteForwardButton.Click += async (_, _) => await NavigateForwardAsync();
        remoteUpButton.Click += async (_, _) => await NavigateUpAsync();
        remoteRefreshButton.Click += async (_, _) => { await RefreshShareDevicesAsync(); await LoadRemoteDirectoryAsync(); };
        navigation.Controls.Add(remoteBackButton); navigation.Controls.Add(remoteForwardButton); navigation.Controls.Add(remoteUpButton); navigation.Controls.Add(remoteRefreshButton);
        remoteTitle.Font = new Font("Microsoft YaHei UI", 9, FontStyle.Bold);
        remoteTitle.TextAlign = ContentAlignment.MiddleLeft;
        remoteTitle.Width = 240; remoteTitle.Height = 30;
        navigation.Controls.Add(remoteTitle);
        remoteSearchBox.Font = new Font("Microsoft YaHei UI", 9);
        remoteSearchBox.Margin = new Padding(4, 2, 2, 2);
        remoteSearchBox.TextChanged += (_, _) => RenderRemoteItems();
        navigation.Controls.Add(remoteSearchBox);
        remoteDisconnectButton.Text = "断开连接";
        remoteDisconnectButton.Click += async (_, _) => await DisconnectRemoteAsync();
        navigation.Controls.Add(remoteDisconnectButton);
        right.Controls.Add(navigation);

        var commands = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 42, FlowDirection = FlowDirection.LeftToRight, WrapContents = false, AutoScroll = true, BackColor = Color.FromArgb(249, 251, 254), Padding = new Padding(0, 3, 0, 3) };
        AddCommand(commands, "＋ 新建", async () => await CreateRemoteFolderAsync());
        AddCommand(commands, "✂ 剪切", () => SetRemoteClipboard("move"));
        AddCommand(commands, "▢ 复制", () => SetRemoteClipboard("copy"));
        AddCommand(commands, "▣ 粘贴", async () => await PasteRemoteItemAsync());
        AddCommand(commands, "✎ 重命名", async () => await RenameRemoteItemAsync());
        AddCommand(commands, "⌫ 删除", async () => await DeleteRemoteItemAsync());
        AddCommand(commands, "↑ 导入", async () => await ChooseAndUploadFilesAsync());
        AddCommand(commands, "↓ 下载", async () => await DownloadSelectedRemoteFileAsync());
        AddCommand(commands, "⌕ 搜索", () => { remoteSearchBox.Visible = !remoteSearchBox.Visible; if (remoteSearchBox.Visible) remoteSearchBox.Focus(); else remoteSearchBox.Clear(); });
        right.Controls.Add(commands);

        remoteFiles.BackColor = Color.White;
        remoteFiles.ForeColor = Color.FromArgb(35, 48, 65);
        remoteFiles.BorderStyle = BorderStyle.None;
        remoteFiles.Font = new Font("Microsoft YaHei UI", 9);
        remoteFiles.Columns.Clear();
        remoteFiles.Columns.Add("名称", 360);
        remoteFiles.Columns.Add("修改日期", 150);
        remoteFiles.Columns.Add("类型", 130);
        remoteFiles.Columns.Add("大小", 100);
        remoteFiles.DoubleClick += async (_, _) => await OpenSelectedRemoteItemAsync();
        remoteFiles.SelectedIndexChanged += (_, _) => UpdateRemoteCommandState();
        remoteFiles.AllowDrop = true;
        remoteFiles.DragEnter += (_, e) => { if (e.Data?.GetDataPresent(DataFormats.FileDrop) == true && selectedRemoteDevice != null && IsRemoteWritable) e.Effect = DragDropEffects.Copy; };
        remoteFiles.DragDrop += async (_, e) =>
        {
            if (e.Data?.GetData(DataFormats.FileDrop) is string[] files)
                foreach (string file in files) await UploadLocalFileAsync(file);
        };
        right.Controls.Add(remoteFiles);
        split.Panel2.Controls.Add(right);
        root.Controls.Add(split); root.Controls.Add(top);
        tab.Controls.Add(root);
        deviceRefreshTimer.Tick += async (_, _) => await RefreshShareDevicesAsync();
        remoteFiles.Items.Add(new ListViewItem("先从左侧选择一台设备"));
        UpdateRemoteCommandState();
    }

    void AddCommand(FlowLayoutPanel panel, string caption, Func<Task> action)
    {
        var button = new Button { Text = caption, AutoSize = true, Height = 32, Margin = new Padding(2, 0, 2, 0), Font = new Font("Microsoft YaHei UI", 9) };
        button.Click += async (_, _) => await action();
        panel.Controls.Add(button);
        if (caption.Contains("下载")) remoteDownloadButton = button;
        else if (!caption.Contains("搜索")) remoteWriteButtons.Add(button);
    }

    void AddCommand(FlowLayoutPanel panel, string caption, Action action)
    {
        var button = new Button { Text = caption, AutoSize = true, Height = 32, Margin = new Padding(2, 0, 2, 0), Font = new Font("Microsoft YaHei UI", 9) };
        button.Click += (_, _) => action();
        panel.Controls.Add(button);
        if (caption.Contains("下载")) remoteDownloadButton = button;
        else if (!caption.Contains("搜索")) remoteWriteButtons.Add(button);
    }

    void StartShareDeviceDiscovery()
    {
        LoadSavedRemoteTokens();
        deviceRefreshTimer.Start();
        _ = RefreshShareDevicesAsync();
    }

    void StopShareDeviceDiscovery()
    {
        deviceRefreshTimer.Stop();
        deviceRefreshTimer.Dispose();
    }

    string RemoteConnectionsPath()
    {
        string directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(directory);
        return Path.Combine(directory, "remote-connections.json");
    }

    void LoadSavedRemoteTokens()
    {
        try
        {
            string file = RemoteConnectionsPath();
            if (!File.Exists(file)) return;
            var values = JsonSerializer.Deserialize<Dictionary<string, string>>(File.ReadAllText(file, Encoding.UTF8));
            if (values != null)
                foreach (var pair in values) savedRemoteTokens[pair.Key] = pair.Value;
        }
        catch { }
    }

    void SaveSavedRemoteTokens()
    {
        try { File.WriteAllText(RemoteConnectionsPath(), JsonSerializer.Serialize(savedRemoteTokens), Encoding.UTF8); }
        catch (Exception e) { SetRemoteStatus("无法保存配对信息：" + e.Message); }
    }

    async Task RefreshShareDevicesAsync()
    {
        if (refreshingDevices || IsDisposed || !IsHandleCreated) return;
        refreshingDevices = true;
        try
        {
            var devices = await Task.Run(DiscoverShareDevices);
            if (IsDisposed) return;
            string? selectedKey = selectedRemoteDevice?.Key;
            updatingDeviceList = true;
            shareDeviceTree.BeginUpdate();
            shareDeviceTree.Nodes.Clear();
            TreeNode? selectedNode = null;
            foreach (var device in devices)
            {
                bool paired = savedRemoteTokens.ContainsKey(device.Key);
                string icon = device.IsAndroid ? "▯" : "▣";
                var node = new TreeNode(icon + " " + device.Name + (paired ? "  ✓" : "  · 未配对"))
                {
                    Tag = device,
                    ForeColor = paired ? Color.FromArgb(0, 96, 190) : Color.FromArgb(28, 34, 42)
                };
                if (paired)
                {
                    var folder = new TreeNode("📁 共享文件夹") { Tag = device, ForeColor = Color.FromArgb(35, 75, 120) };
                    node.Nodes.Add(folder);
                }
                shareDeviceTree.Nodes.Add(node);
                if (selectedKey == device.Key) selectedNode = paired && node.Nodes.Count > 0 ? node.Nodes[0] : node;
            }
            if (selectedNode != null) shareDeviceTree.SelectedNode = selectedNode;
            shareDeviceTree.EndUpdate();
            updatingDeviceList = false;
            if (devices.Count == 0 && selectedRemoteDevice == null)
                SetRemoteStatus("未发现正在开启共享的设备。请确认设备已开启共享并连接同一局域网。");
            else if (devices.Count > 0)
                SetRemoteStatus($"已发现 {devices.Count} 台开启共享的设备。选择左侧设备即可浏览。");
        }
        catch (Exception e) { updatingDeviceList = false; SetRemoteStatus("搜索设备失败：" + e.Message); }
        finally { refreshingDevices = false; }
    }

    List<ShareDevice> DiscoverShareDevices()
    {
        var found = new Dictionary<string, ShareDevice>(StringComparer.OrdinalIgnoreCase);
        using var udp = new UdpClient(0) { EnableBroadcast = true };
        udp.Client.ReceiveTimeout = 200;
        byte[] data = Encoding.UTF8.GetBytes("PCMONITOR_DISCOVER_V1");
        var targets = new HashSet<IPAddress> { IPAddress.Broadcast };
        var localAddresses = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var address in nic.GetIPProperties().UnicastAddresses)
            {
                if (address.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                localAddresses.Add(address.Address.ToString());
                if (address.IPv4Mask == null) continue;
                byte[] ip = address.Address.GetAddressBytes(), mask = address.IPv4Mask.GetAddressBytes();
                byte[] broadcast = new byte[4];
                for (int i = 0; i < 4; i++) broadcast[i] = (byte)(ip[i] | ~mask[i]);
                targets.Add(new IPAddress(broadcast));
            }
        }
        foreach (var target in targets)
            try { udp.Send(data, data.Length, new IPEndPoint(target, 8766)); } catch { }
        DateTime until = DateTime.UtcNow.AddMilliseconds(1800);
        while (DateTime.UtcNow < until)
        {
            try
            {
                IPEndPoint endpoint = new(IPAddress.Any, 0);
                byte[] bytes = udp.Receive(ref endpoint);
                string address = endpoint.Address.ToString();
                if (localAddresses.Contains(address)) continue;
                using var json = JsonDocument.Parse(bytes);
                var root = json.RootElement;
                string service = root.TryGetProperty("service", out var serviceValue) ? serviceValue.GetString() ?? "" : "";
                string name = root.TryGetProperty("name", out var nameValue) ? nameValue.GetString() ?? "设备" : "设备";
                int port = root.TryGetProperty("port", out var portValue) ? portValue.GetInt32() : 8765;
                bool ready = root.TryGetProperty("shareReady", out var readyValue) && readyValue.ValueKind == JsonValueKind.True;
                if (!ready) continue;
                if (service == "PCMONITOR_V1")
                    found["windows|" + address] = new ShareDevice(name, address, port, false);
                else if (service == "PCMONITOR_ANDROID_SHARE_V1")
                    found["android|" + address] = new ShareDevice(name, address, port, true);
            }
            catch (SocketException e) when (e.SocketErrorCode == SocketError.TimedOut || e.SocketErrorCode == SocketError.WouldBlock) { }
            catch (Exception) { }
        }
        return found.Values.OrderBy(x => x.Name, StringComparer.OrdinalIgnoreCase).ToList();
    }

    async Task SelectRemoteDeviceAsync(ShareDevice device)
    {
        selectedRemoteDevice = device;
        remoteToken = ""; remoteWritable = false;
        remotePath = ""; remoteAndroidParents.Clear(); remoteBackStack.Clear(); remoteForwardStack.Clear(); remoteItemCache.Clear();
        remoteTitle.Text = (device.IsAndroid ? "Android · " : "Windows · ") + device.Name + "  (" + device.Address + ")";
        remoteDisconnectButton.Enabled = false; remoteBackButton.Enabled = false;
        remoteFiles.Items.Clear();
        string key = device.Key;
        if (savedRemoteTokens.TryGetValue(key, out string? token) && !string.IsNullOrWhiteSpace(token))
        {
            remoteToken = token;
            try
            {
                await LoadRemoteDirectoryAsync();
                return;
            }
            catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.Unauthorized)
            {
                savedRemoteTokens.Remove(key); SaveSavedRemoteTokens();
                remoteToken = "";
            }
            catch (Exception e)
            {
                SetRemoteStatus("连接失败：" + e.Message);
                return;
            }
        }
        await PairRemoteDeviceAsync(device);
    }

    async Task PairRemoteDeviceAsync(ShareDevice device)
    {
        string? code = PromptAccessCode(device.Address);
        if (string.IsNullOrWhiteSpace(code) || !System.Text.RegularExpressions.Regex.IsMatch(code, "^[0-9]{6}$"))
        {
            SetRemoteStatus("尚未完成配对。输入访问码后即可保存连接，下次无需重复输入。");
            return;
        }
        try
        {
            string pairPath = device.IsAndroid ? "/share/pair" : "/pair";
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{device.Address}:{device.Port}{pairPath}");
            request.Headers.Add("X-Pair-Code", code);
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
            using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            remoteToken = json.RootElement.GetProperty("token").GetString() ?? throw new InvalidOperationException("对方没有返回配对令牌。");
            savedRemoteTokens[device.Key] = remoteToken;
            SaveSavedRemoteTokens();
            await LoadRemoteDirectoryAsync();
        }
        catch (Exception e) { SetRemoteStatus("配对失败：" + e.Message); }
    }

    async Task<JsonDocument> RemoteJsonAsync(string path)
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken))
            throw new InvalidOperationException("尚未连接共享设备。");
        using var request = new HttpRequestMessage(HttpMethod.Get, $"http://{selectedRemoteDevice.Address}:{selectedRemoteDevice.Port}{path}");
        request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
        using var response = await ShareHttp.SendAsync(request);
        response.EnsureSuccessStatusCode();
        return JsonDocument.Parse(await response.Content.ReadAsStringAsync());
    }

    bool IsRemoteWritable => selectedRemoteDevice != null && remoteWritable;

    void UpdateRemoteCommandState()
    {
        foreach (var button in remoteWriteButtons) button.Enabled = IsRemoteWritable;
        bool selectedFile = remoteFiles.SelectedItems.Count > 0 && remoteFiles.SelectedItems[0].Tag is RemoteShareItem item && !item.IsDirectory;
        if (remoteDownloadButton != null) remoteDownloadButton.Enabled = selectedFile && selectedRemoteDevice != null && !string.IsNullOrEmpty(remoteToken);
        remoteBackButton.Enabled = remoteBackStack.Count > 0;
        remoteForwardButton.Enabled = remoteForwardStack.Count > 0;
        remoteUpButton.Enabled = !string.IsNullOrEmpty(remotePath);
        remoteDisconnectButton.Enabled = !string.IsNullOrEmpty(remoteToken);
    }

    void RenderRemoteItems()
    {
        string query = remoteSearchBox.Text.Trim();
        remoteFiles.BeginUpdate();
        remoteFiles.Items.Clear();
        foreach (var item in remoteItemCache)
        {
            if (query.Length > 0 && !item.Name.Contains(query, StringComparison.OrdinalIgnoreCase)) continue;
            var row = new ListViewItem(item.Name) { Tag = item };
            row.SubItems.Add(item.LastModified > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(item.LastModified).ToLocalTime().ToString("yyyy-MM-dd HH:mm") : "—");
            row.SubItems.Add(item.IsDirectory ? "文件夹" : Path.GetExtension(item.Name).TrimStart('.').ToUpperInvariant() + " 文件");
            row.SubItems.Add(item.IsDirectory ? "—" : FormatSize(item.Size));
            remoteFiles.Items.Add(row);
        }
        remoteFiles.EndUpdate();
        UpdateRemoteCommandState();
    }

    async Task LoadRemoteDirectoryAsync()
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        SetRemoteStatus("");
        remoteFiles.Items.Clear();
        using (var info = await RemoteJsonAsync("/share/info"))
        {
            if (!info.RootElement.TryGetProperty("ready", out var ready) || !ready.GetBoolean())
                throw new InvalidOperationException("对方尚未选择共享目录或已停止共享。");
            remoteWritable = info.RootElement.TryGetProperty("writable", out var writable) && writable.ValueKind == JsonValueKind.True;
        }
        string query = selectedRemoteDevice.IsAndroid
            ? (string.IsNullOrEmpty(remotePath) ? "" : "?doc=" + Uri.EscapeDataString(remotePath))
            : "?path=" + Uri.EscapeDataString(remotePath);
        using var json = await RemoteJsonAsync("/share/list" + query);
        remoteItemCache.Clear();
        foreach (var item in json.RootElement.GetProperty("items").EnumerateArray())
        {
            string name = item.TryGetProperty("name", out var n) ? n.GetString() ?? "未命名" : "未命名";
            bool directory = item.TryGetProperty("isDirectory", out var d) && d.GetBoolean();
            string itemPath = selectedRemoteDevice.IsAndroid
                ? (item.TryGetProperty("doc", out var doc) ? doc.GetString() ?? "" : "")
                : (item.TryGetProperty("path", out var p) ? p.GetString() ?? "" : "");
            long size = item.TryGetProperty("size", out var z) && z.TryGetInt64(out long value) ? value : 0;
            long modified = item.TryGetProperty("lastModified", out var m) && m.TryGetInt64(out long timestamp) ? timestamp : 0;
            remoteItemCache.Add(new RemoteShareItem(name, itemPath, directory, size, modified));
        }
        remoteBackButton.Enabled = remoteBackStack.Count > 0;
        remoteForwardButton.Enabled = remoteForwardStack.Count > 0;
        remoteUpButton.Enabled = !string.IsNullOrEmpty(remotePath);
        remoteDisconnectButton.Enabled = true;
        RenderRemoteItems();
        UpdateRemoteCommandState();
    }

    async Task NavigateBackAsync()
    {
        if (remoteBackStack.Count == 0) return;
        remoteForwardStack.Push(remotePath);
        remotePath = remoteBackStack.Pop();
        await LoadRemoteDirectoryAsync();
    }

    async Task NavigateForwardAsync()
    {
        if (remoteForwardStack.Count == 0) return;
        remoteBackStack.Push(remotePath);
        remotePath = remoteForwardStack.Pop();
        await LoadRemoteDirectoryAsync();
    }

    async Task NavigateUpAsync()
    {
        if (string.IsNullOrEmpty(remotePath)) return;
        remoteBackStack.Push(remotePath);
        remoteForwardStack.Clear();
        if (remoteAndroidParents.Count > 0) remotePath = remoteAndroidParents.Pop();
        else
        {
            int slash = remotePath.LastIndexOf('/');
            remotePath = slash < 0 ? "" : remotePath[..slash];
        }
        await LoadRemoteDirectoryAsync();
    }

    async Task OpenSelectedRemoteItemAsync()
    {
        if (selectedRemoteDevice == null || remoteFiles.SelectedItems.Count == 0 ||
            remoteFiles.SelectedItems[0].Tag is not RemoteShareItem item || !item.IsDirectory) return;
        remoteBackStack.Push(remotePath);
        remoteForwardStack.Clear();
        if (selectedRemoteDevice.IsAndroid) remoteAndroidParents.Push(remotePath);
        remotePath = item.Path;
        try { await LoadRemoteDirectoryAsync(); }
        catch (Exception e) { SetRemoteStatus("打开目录失败：" + e.Message); }
    }

    async Task DownloadSelectedRemoteFileAsync()
    {
        if (selectedRemoteDevice == null || remoteFiles.SelectedItems.Count == 0 ||
            remoteFiles.SelectedItems[0].Tag is not RemoteShareItem item || item.IsDirectory)
        { SetRemoteStatus("请先单击选中一个文件，再点击下载。"); return; }
        if (string.IsNullOrWhiteSpace(downloadRoot) || !Directory.Exists(downloadRoot))
        {
            ChooseDownloadFolder();
            if (string.IsNullOrWhiteSpace(downloadRoot) || !Directory.Exists(downloadRoot)) return;
        }
        string destination = UniqueLocalDownloadPath(downloadRoot, item.Name);
        await DownloadRemoteFileAsync(item, destination);
    }

    string UniqueLocalDownloadPath(string folder, string name)
    {
        string candidate = Path.Combine(folder, name);
        if (!File.Exists(candidate) && !Directory.Exists(candidate)) return candidate;
        string baseName = Path.GetFileNameWithoutExtension(name), ext = Path.GetExtension(name);
        for (int i = 1; i < 10000; i++)
        {
            candidate = Path.Combine(folder, $"{baseName} ({i}){ext}");
            if (!File.Exists(candidate) && !Directory.Exists(candidate)) return candidate;
        }
        throw new IOException("下载目录中同名文件过多。");
    }

    async Task DownloadRemoteFileAsync(RemoteShareItem item, string destination)
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        string temporary = destination + ".pcmonitor-" + Guid.NewGuid().ToString("N") + ".part";
        using var cts = new CancellationTokenSource();
        activeDownloadCts = cts;
        cancelDownloadButton.Visible = true;
        cancelDownloadButton.Enabled = true;
        SetRemoteStatus("0B/" + FormatCompactSize(item.Size) + " · 0B/s");
        long transferred = 0, lastBytes = 0, lastUpdate = 0;
        var clock = Stopwatch.StartNew();
        try
        {
            string query = (selectedRemoteDevice.IsAndroid ? "?doc=" : "?path=") + Uri.EscapeDataString(item.Path);
            using var request = new HttpRequestMessage(HttpMethod.Get,
                $"http://{selectedRemoteDevice.Address}:{selectedRemoteDevice.Port}/share/download{query}");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            using var response = await ShareHttp.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cts.Token);
            response.EnsureSuccessStatusCode();
            long total = response.Content.Headers.ContentLength ?? item.Size;
            await using var input = await response.Content.ReadAsStreamAsync();
            await using var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 64 * 1024, useAsync: true);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = await input.ReadAsync(buffer.AsMemory(0, buffer.Length), cts.Token)) > 0)
            {
                await output.WriteAsync(buffer.AsMemory(0, read), cts.Token);
                transferred += read;
                long now = clock.ElapsedMilliseconds;
                if (now - lastUpdate >= 300)
                {
                    long speed = (transferred - lastBytes) * 1000 / Math.Max(1, now - lastUpdate);
                    SetRemoteStatus($"{FormatCompactSize(transferred)}/{FormatCompactSize(total)} · {FormatCompactSize(speed)}/s");
                    lastBytes = transferred; lastUpdate = now;
                }
            }
            File.Move(temporary, destination);
            SetRemoteStatus($"{FormatCompactSize(transferred)}/{FormatCompactSize(total)} · 完成");
        }
        catch (OperationCanceledException)
        {
            try { if (File.Exists(temporary)) File.Delete(temporary); } catch { }
            SetRemoteStatus("下载已中止，未完成文件已删除");
        }
        catch (Exception e)
        {
            try { if (File.Exists(temporary)) File.Delete(temporary); } catch { }
            SetRemoteStatus("下载失败：" + e.Message);
        }
        finally
        {
            activeDownloadCts = null;
            cancelDownloadButton.Visible = false;
            cancelDownloadButton.Enabled = true;
            cancelDownloadButton.Text = "中止";
        }
    }

    void AbortRemoteDownload()
    {
        activeDownloadCts?.Cancel();
        cancelDownloadButton.Enabled = false;
        cancelDownloadButton.Text = "停止中";
    }

    async Task CreateRemoteFolderAsync()
    {
        if (!IsRemoteWritable) return;
        string? name = PromptText("新建文件夹", "文件夹名称");
        if (string.IsNullOrWhiteSpace(name)) return;
        var body = new Dictionary<string, object?> { ["op"] = "mkdir", ["name"] = name };
        if (selectedRemoteDevice!.IsAndroid) body["parent"] = remotePath; else body["path"] = remotePath;
        await SendRemoteOperationAsync(body, "已创建文件夹");
    }

    void SetRemoteClipboard(string operation)
    {
        if (!IsRemoteWritable || remoteFiles.SelectedItems.Count == 0 || remoteFiles.SelectedItems[0].Tag is not RemoteShareItem item) return;
        clipboardItem = item; clipboardOperation = operation; clipboardParent = remotePath;
        SetRemoteStatus((operation == "move" ? "已剪切：" : "已复制：") + item.Name);
    }

    async Task PasteRemoteItemAsync()
    {
        if (!IsRemoteWritable || clipboardItem == null || string.IsNullOrEmpty(clipboardOperation)) return;
        var body = new Dictionary<string, object?> { ["op"] = clipboardOperation };
        if (selectedRemoteDevice!.IsAndroid)
        {
            body["doc"] = clipboardItem.Path; body["sourceParent"] = clipboardParent;
            body["destination"] = remotePath;
        }
        else { body["path"] = clipboardItem.Path; body["destination"] = remotePath; }
        await SendRemoteOperationAsync(body, clipboardOperation == "move" ? "已移动" : "已复制");
        if (clipboardOperation == "move") { clipboardItem = null; clipboardOperation = ""; }
    }

    async Task RenameRemoteItemAsync()
    {
        if (!IsRemoteWritable || remoteFiles.SelectedItems.Count == 0 || remoteFiles.SelectedItems[0].Tag is not RemoteShareItem item) return;
        string? name = PromptText("重命名", "新名称", item.Name);
        if (string.IsNullOrWhiteSpace(name)) return;
        var body = new Dictionary<string, object?> { ["op"] = "rename", ["name"] = name };
        body[selectedRemoteDevice!.IsAndroid ? "doc" : "path"] = item.Path;
        await SendRemoteOperationAsync(body, "已重命名");
    }

    async Task DeleteRemoteItemAsync()
    {
        if (!IsRemoteWritable || remoteFiles.SelectedItems.Count == 0 || remoteFiles.SelectedItems[0].Tag is not RemoteShareItem item) return;
        if (MessageBox.Show(this, $"确定删除“{item.Name}”吗？此操作无法撤销。", "删除确认", MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes) return;
        var body = new Dictionary<string, object?> { ["op"] = "delete" };
        body[selectedRemoteDevice!.IsAndroid ? "doc" : "path"] = item.Path;
        await SendRemoteOperationAsync(body, "已删除");
    }

    async Task SendRemoteOperationAsync(Dictionary<string, object?> body, string success)
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{selectedRemoteDevice.Address}:{selectedRemoteDevice.Port}/share/ops");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            request.Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json");
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
            SetRemoteStatus(success);
            await LoadRemoteDirectoryAsync();
        }
        catch (Exception e) { SetRemoteStatus("操作失败：" + e.Message); }
    }

    async Task ChooseAndUploadFilesAsync()
    {
        if (!IsRemoteWritable) { SetRemoteStatus("对方共享为只读模式，无法导入。"); return; }
        using var dialog = new OpenFileDialog { Title = "选择导入到远程共享目录的文件", Multiselect = true };
        if (dialog.ShowDialog(this) != DialogResult.OK) return;
        foreach (string file in dialog.FileNames) await UploadLocalFileAsync(file);
    }

    async Task UploadLocalFileAsync(string file)
    {
        if (!IsRemoteWritable || selectedRemoteDevice == null) return;
        var info = new FileInfo(file);
        long sent = 0, lastBytes = 0, lastAt = 0;
        var clock = Stopwatch.StartNew();
        try
        {
            string query = (selectedRemoteDevice.IsAndroid ? "?doc=" : "?path=") + Uri.EscapeDataString(remotePath) + "&name=" + Uri.EscapeDataString(info.Name);
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{selectedRemoteDevice.Address}:{selectedRemoteDevice.Port}/share/upload{query}");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 64 * 1024, useAsync: true);
            request.Content = new ProgressStreamContent(stream, info.Length, (current, total) =>
            {
                long now = clock.ElapsedMilliseconds;
                if (now - lastAt >= 300)
                {
                    long speed = (current - lastBytes) * 1000 / Math.Max(1, now - lastAt);
                    SetRemoteStatus($"{FormatCompactSize(current)}/{FormatCompactSize(total)} · {FormatCompactSize(speed)}/s");
                    lastAt = now; lastBytes = current;
                }
            });
            request.Content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/octet-stream");
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
            sent = info.Length;
            SetRemoteStatus($"{FormatCompactSize(sent)}/{FormatCompactSize(info.Length)} · 完成");
        }
        catch (Exception e) { SetRemoteStatus("导入失败：" + e.Message); }
        await LoadRemoteDirectoryAsync();
    }

    void UpdateRemoteCommandState()
    {
        foreach (var button in remoteWriteButtons) button.Enabled = IsRemoteWritable;
        bool fileSelected = remoteFiles.SelectedItems.Count > 0 && remoteFiles.SelectedItems[0].Tag is RemoteShareItem item && !item.IsDirectory;
        if (remoteDownloadButton != null) remoteDownloadButton.Enabled = fileSelected && selectedRemoteDevice != null && !string.IsNullOrEmpty(remoteToken);
    }

    string? PromptText(string title, string hint, string? initial = null)
    {
        using var prompt = new Form { Text = title, Width = 360, Height = 150, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var input = new TextBox { Dock = DockStyle.Top, Text = initial ?? "", PlaceholderText = hint };
        var ok = new Button { Text = "确定", DialogResult = DialogResult.OK, Dock = DockStyle.Bottom, Height = 32 };
        prompt.Controls.Add(input); prompt.Controls.Add(ok); prompt.AcceptButton = ok;
        return prompt.ShowDialog(this) == DialogResult.OK ? input.Text.Trim() : null;
    }

    async Task DisconnectRemoteAsync()
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        var device = selectedRemoteDevice;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{device.Address}:{device.Port}/share/disconnect");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
        }
        catch { }
        savedRemoteTokens.Remove(device.Key); SaveSavedRemoteTokens();
        selectedRemoteDevice = null; remoteToken = ""; remotePath = ""; remoteAndroidParents.Clear(); remoteBackStack.Clear(); remoteForwardStack.Clear();
        remoteFiles.Items.Clear(); remoteItemCache.Clear(); remoteTitle.Text = "已断开连接";
        remoteBackButton.Enabled = false; remoteForwardButton.Enabled = false; remoteUpButton.Enabled = false; remoteDisconnectButton.Enabled = false;
        remoteWritable = false; UpdateRemoteCommandState();
        SetRemoteStatus("已主动断开连接；下次连接需要重新输入访问码。");
        await RefreshShareDevicesAsync();
    }

    async Task DisconnectRemoteAsync()
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        var device = selectedRemoteDevice;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{device.Address}:{device.Port}/share/disconnect");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
        }
        catch { }
        savedRemoteTokens.Remove(device.Key); SaveSavedRemoteTokens();
        selectedRemoteDevice = null; remoteToken = ""; remotePath = ""; remoteAndroidParents.Clear();
        remoteFiles.Items.Clear(); remoteTitle.Text = "已断开连接";
        remoteBackButton.Enabled = false; remoteDisconnectButton.Enabled = false;
        remoteTransferProgress.Visible = false;
        SetRemoteStatus("已主动断开连接；下次连接需要重新输入访问码。");
        await RefreshShareDevicesAsync();
    }

    string? PromptAccessCode(string address)
    {
        using var prompt = new Form { Text = "输入设备访问码", Width = 350, Height = 175, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var label = new Label { Text = $"请输入设备共享页面显示的 6 位访问码（{address}）", Dock = DockStyle.Top, Height = 46, Padding = new Padding(8) };
        var input = new TextBox { Dock = DockStyle.Top, MaxLength = 6, Font = new Font("Segoe UI", 15), TextAlign = HorizontalAlignment.Center };
        var ok = new Button { Text = "连接", DialogResult = DialogResult.OK, Dock = DockStyle.Bottom, Height = 34 };
        prompt.Controls.Add(input); prompt.Controls.Add(label); prompt.Controls.Add(ok); prompt.AcceptButton = ok;
        return prompt.ShowDialog(this) == DialogResult.OK ? input.Text.Trim() : null;
    }

    void SetRemoteStatus(string message)
    {
        if (IsDisposed || !IsHandleCreated) return;
        if (InvokeRequired) { try { BeginInvoke((Action)(() => remoteTransferStatus.Text = message)); } catch { } }
        else remoteTransferStatus.Text = message;
    }

    static string FormatCompactSize(long size)
    {
        string[] units = { "B", "KB", "MB", "GB", "TB" };
        double value = Math.Max(0, size); int index = 0;
        while (value >= 1024 && index < units.Length - 1) { value /= 1024; index++; }
        return index == 0 ? $"{size}B" : $"{value:0.0}{units[index]}";
    }

    static string FormatSize(long size)
    {
        string[] units = { "B", "KB", "MB", "GB", "TB" };
        double value = size; int i = 0;
        while (value >= 1024 && i < units.Length - 1) { value /= 1024; i++; }
        return i == 0 ? $"{size} B" : $"{value:0.##} {units[i]}";
    }

    sealed class ProgressStreamContent : HttpContent
    {
        readonly Stream source;
        readonly long length;
        readonly Action<long, long> progress;
        public ProgressStreamContent(Stream source, long length, Action<long, long> progress)
        {
            this.source = source; this.length = length; this.progress = progress;
        }
        protected override async Task SerializeToStreamAsync(Stream target, TransportContext? context)
        {
            byte[] buffer = new byte[64 * 1024];
            long sent = 0;
            int read;
            while ((read = await source.ReadAsync(buffer, 0, buffer.Length)) > 0)
            {
                await target.WriteAsync(buffer, 0, read);
                sent += read;
                progress(sent, length);
            }
        }
        protected override bool TryComputeLength(out long value) { value = length; return true; }
        protected override void Dispose(bool disposing)
        {
            if (disposing) source.Dispose();
            base.Dispose(disposing);
        }
    }

    sealed record ShareDevice(string Name, string Address, int Port, bool IsAndroid)
    {
        public string Key => (IsAndroid ? "android|" : "windows|") + Address;
    }

    sealed class ShareDeviceEntry
    {
        public ShareDevice Device { get; }
        public ShareDeviceEntry(ShareDevice device, bool paired) { Device = device; Paired = paired; }
        public bool Paired { get; }
        public override string ToString() => $"{(Device.IsAndroid ? "📱 Android" : "🖥 Windows")} · {Device.Name}\n{Device.Address} · {(Paired ? "已配对" : "需配对")}";
    }

    sealed record RemoteShareItem(string Name, string Path, bool IsDirectory, long Size, long LastModified = 0);
}
