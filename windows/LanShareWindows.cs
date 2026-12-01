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
    static readonly HttpClient ShareHttp = new(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false }) { Timeout = TimeSpan.FromMinutes(10) };
    readonly DeviceTree shareDeviceTree = new() { Dock = DockStyle.Fill, HideSelection = false, BorderStyle = BorderStyle.None, ShowLines = true, ShowPlusMinus = true };
    readonly ListView remoteFiles = new() { Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, GridLines = true, HideSelection = false, MultiSelect = false };
    readonly Label remoteTitle = new() { AutoSize = false, Text = "选择左侧设备以浏览共享文件", ForeColor = Color.FromArgb(35, 55, 80) };
    readonly Label remoteTransferStatus = new() { AutoSize = true, Text = "", ForeColor = Color.FromArgb(45, 65, 90) };
    readonly ProgressBar remoteTransferProgress = new() { Visible = false, Minimum = 0, Maximum = 1000 };
    readonly Button remoteBackButton = new() { Text = "↑ 上一级", Enabled = false, AutoSize = true };
    readonly Button remoteForwardButton = new() { Text = "→", Enabled = false, AutoSize = true };
    readonly Button remoteUpButton = new() { Text = "↑", Enabled = false, AutoSize = true };
    readonly Button remoteRefreshButton = new() { Text = "↻", AutoSize = true };
    readonly Button remoteSettingsButton = new() { Text = "⚙", AutoSize = true };
    readonly Button cancelDownloadButton = new() { Text = "中止", Visible = false, AutoSize = true };
    readonly TextBox remoteSearchBox = new() { Width = 220, Visible = false, PlaceholderText = "搜索当前设备中的文件" };
    readonly Dictionary<string, string> savedRemoteTokens = new(StringComparer.OrdinalIgnoreCase);
    readonly System.Windows.Forms.Timer deviceRefreshTimer = new() { Interval = 4000 };
    readonly List<RemoteShareItem> remoteItemCache = new();
    readonly ImageList remoteFileIcons = new() { ColorDepth = ColorDepth.Depth32Bit, ImageSize = new Size(20,20) };
    int remoteSortColumn = 0;
    bool remoteSortAscending = true;
    readonly List<Button> remoteWriteButtons = new();
    Button? remoteDownloadButton;
    bool remoteWritable;
    readonly Stack<string> remoteBackStack = new();
    readonly Stack<string> remoteForwardStack = new();
    bool refreshingDevices, updatingDeviceList, selectingDevice;
    readonly Dictionary<string, (ShareDevice Device, DateTime Seen)> discoveredShareDevices = new(StringComparer.OrdinalIgnoreCase);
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
        Add("共享目录：" + (Directory.Exists(GetShareRoot()) ? GetShareRoot() : "尚未选择"), () => { ChooseShareFolder(); dialog.Close(); });
        Add("下载目录：" + downloadRoot, () => { ChooseDownloadFolder(); dialog.Close(); });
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
                PersistTrustedTokens();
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
        tab.BackColor = Color.FromArgb(246,248,252);
        var root = new TableLayoutPanel { Dock=DockStyle.Fill, ColumnCount=1, RowCount=3, Padding=new Padding(8), Margin=Padding.Empty };
        root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
        root.RowStyles.Add(new RowStyle(SizeType.Absolute,64));
        root.RowStyles.Add(new RowStyle(SizeType.Absolute,0));
        root.RowStyles.Add(new RowStyle(SizeType.Percent,100));
        var top = new TableLayoutPanel { Dock=DockStyle.Fill, ColumnCount=3, RowCount=1, Margin=Padding.Empty, BackColor=Color.FromArgb(239,244,251) };
        top.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,190));
        top.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
        top.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,44));
        top.RowStyles.Add(new RowStyle(SizeType.Percent,100));
        var nav = new FlowLayoutPanel { Dock=DockStyle.Fill, WrapContents=false, Margin=Padding.Empty, Padding=new Padding(2,4,0,0) };
        remoteBackButton.Text="←"; remoteBackButton.Click += async (_,_)=>{try{await NavigateBackAsync();}catch(Exception e){SetRemoteStatus(e.Message);}};
        remoteForwardButton.Click += async (_,_)=>{try{await NavigateForwardAsync();}catch(Exception e){SetRemoteStatus(e.Message);}};
        remoteUpButton.Click += async (_,_)=>{try{await NavigateUpAsync();}catch(Exception e){SetRemoteStatus(e.Message);}};
        remoteRefreshButton.Click += async (_,_)=>{await RefreshShareDevicesAsync();try{await LoadRemoteDirectoryAsync();}catch(Exception e){SetRemoteStatus(e.Message);}};
        foreach(var button in new[]{remoteBackButton,remoteForwardButton,remoteUpButton,remoteRefreshButton})
        {
            button.AutoSize=false; button.Size=new Size(42,38); button.Margin=new Padding(1,0,1,0);
            button.Font=new Font("Segoe UI",11);
            button.Image=ShareToolbarIcon(button == remoteBackButton ? "返回" : button == remoteForwardButton ? "前进" : button == remoteUpButton ? "上一级" : "刷新");
            button.Text=""; button.ImageAlign=ContentAlignment.MiddleCenter; button.Padding=Padding.Empty;
            nav.Controls.Add(button);
        }
        top.Controls.Add(nav,0,0);
        var commands=new FlowLayoutPanel { Dock=DockStyle.Fill, WrapContents=false, AutoScroll=true, Margin=Padding.Empty, Padding=new Padding(2,4,2,0) };
        AddCommand(commands,"＋ 新建",async()=>await CreateRemoteFolderAsync());
        AddCommand(commands,"✂ 剪切",()=>SetRemoteClipboard("move"));
        AddCommand(commands,"▢ 复制",()=>SetRemoteClipboard("copy"));
        AddCommand(commands,"▣ 粘贴",async()=>await PasteRemoteItemAsync());
        AddCommand(commands,"✎ 重命名",async()=>await RenameRemoteItemAsync());
        AddCommand(commands,"⌫ 删除",async()=>await DeleteRemoteItemAsync());
        AddCommand(commands,"↑ 导入",async()=>await ChooseAndUploadFilesAsync());
        AddCommand(commands,"↓ 下载",async()=>await DownloadSelectedRemoteFileAsync());
        AddCommand(commands,"⌕ 搜索",()=>{string? query=PromptText("搜索当前目录","文件名",remoteSearchBox.Text);if(query!=null){remoteSearchBox.Text=query;RenderRemoteItems();}});
        top.Controls.Add(commands,1,0);
        remoteSettingsButton.Image=ShareToolbarIcon("设置"); remoteSettingsButton.Text=""; remoteSettingsButton.ImageAlign=ContentAlignment.MiddleCenter;
        remoteSettingsButton.AutoSize=false; remoteSettingsButton.Dock=DockStyle.Fill; remoteSettingsButton.Margin=new Padding(3,4,3,4);
        remoteSettingsButton.Click+=(_,_)=>ShowShareSettingsDialog(); top.Controls.Add(remoteSettingsButton,2,0);
        root.Controls.Add(top,0,0);
        var transferRow=new TableLayoutPanel { Dock=DockStyle.Fill, ColumnCount=2, RowCount=1, Margin=Padding.Empty };
        transferRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100)); transferRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        remoteTransferStatus.AutoSize=false; remoteTransferStatus.Dock=DockStyle.Fill; remoteTransferStatus.TextAlign=ContentAlignment.MiddleLeft; remoteTransferStatus.AutoEllipsis=true;
        remoteTransferStatus.Font=new Font("Segoe UI",9,FontStyle.Bold);
        cancelDownloadButton.Click+=(_,_)=>AbortRemoteDownload();
        transferRow.Controls.Add(remoteTransferStatus,0,0); transferRow.Controls.Add(cancelDownloadButton,1,0);
        root.Controls.Add(transferRow,0,1);
        void UpdateTransferRow(){root.RowStyles[1].Height=remoteTransferStatus.Text.Length>0||cancelDownloadButton.Visible?Math.Max(34,Font.Height+12):0;}
        remoteTransferStatus.TextChanged+=(_,_)=>UpdateTransferRow(); cancelDownloadButton.VisibleChanged+=(_,_)=>UpdateTransferRow();
        var split=new SplitContainer {Dock=DockStyle.Fill,FixedPanel=FixedPanel.Panel1,Margin=new Padding(0,4,0,0),BorderStyle=BorderStyle.FixedSingle};
        bool splitInitialized=false;
        void InitializeSplit(){if(splitInitialized||split.ClientSize.Width<650)return;split.Panel1MinSize=235;split.Panel2MinSize=350;split.SplitterDistance=Math.Min(295,split.ClientSize.Width-split.Panel2MinSize-split.SplitterWidth);splitInitialized=true;}
        split.SizeChanged+=(_,_)=>InitializeSplit();
        var left=new TableLayoutPanel{Dock=DockStyle.Fill,ColumnCount=2,RowCount=2,BackColor=Color.White,Padding=new Padding(6)};
        left.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));left.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,36));
        left.RowStyles.Add(new RowStyle(SizeType.Absolute,34));left.RowStyles.Add(new RowStyle(SizeType.Percent,100));
        var leftTitle=new Label{Text="局域网设备",Dock=DockStyle.Fill,TextAlign=ContentAlignment.MiddleLeft,Font=new Font("Microsoft YaHei UI",10,FontStyle.Bold)};
        var refresh=new Button{Text="↻",Dock=DockStyle.Fill,Margin=new Padding(2)};refresh.Click+=async(_,_)=>await RefreshShareDevicesAsync();
        left.Controls.Add(leftTitle,0,0);left.Controls.Add(refresh,1,0);
        shareDeviceTree.BackColor=Color.White;shareDeviceTree.ForeColor=Color.FromArgb(35,50,68);shareDeviceTree.Font=new Font("Microsoft YaHei UI",9);shareDeviceTree.ItemHeight=30;
        shareDeviceTree.DisconnectRequested+=async device=>await DisconnectRemoteAsync(device);
        shareDeviceTree.NodeMouseClick+=async(_,e)=>{
            if(e.Button!=MouseButtons.Left||updatingDeviceList||selectingDevice||activeDownloadCts!=null||e.Node.Tag is not ShareDevice device||e.X<e.Node.Bounds.Left)return;
            if(selectedRemoteDevice?.Key==device.Key&&!string.IsNullOrEmpty(remoteToken)&&e.Node.Parent==null){e.Node.Expand();return;}
            selectingDevice=true;try{await SelectRemoteDeviceAsync(device);}finally{selectingDevice=false;}
        };
        left.Controls.Add(shareDeviceTree,0,1);left.SetColumnSpan(shareDeviceTree,2);split.Panel1.Controls.Add(left);
        remoteFiles.BackColor=Color.White;remoteFiles.ForeColor=Color.FromArgb(35,48,65);remoteFiles.BorderStyle=BorderStyle.None;remoteFiles.Font=new Font("Microsoft YaHei UI",9);
        remoteFiles.HeaderStyle=ColumnHeaderStyle.Clickable;remoteFiles.Margin=Padding.Empty;
        remoteFiles.SmallImageList=remoteFileIcons;
        remoteFiles.ColumnClick+=(_,e)=>{if(remoteSortColumn==e.Column)remoteSortAscending=!remoteSortAscending;else{remoteSortColumn=e.Column;remoteSortAscending=true;}RenderRemoteItems();};
        remoteFiles.Columns.Clear();remoteFiles.Columns.Add("名称",360);remoteFiles.Columns.Add("修改日期",170);remoteFiles.Columns.Add("类型",130);remoteFiles.Columns.Add("大小",100); UpdateSortHeaders();
        void FitColumns(){
            int available=Math.Max(0,remoteFiles.ClientSize.Width-SystemInformation.VerticalScrollBarWidth-4);if(available<300)return;
            int date=Math.Max(145,(int)(available*.23)),type=Math.Max(85,(int)(available*.16)),size=Math.Max(78,(int)(available*.12));
            remoteFiles.Columns[0].Width=Math.Max(100,available-date-type-size);remoteFiles.Columns[1].Width=date;remoteFiles.Columns[2].Width=type;remoteFiles.Columns[3].Width=size;
        }
        remoteFiles.SizeChanged+=(_,_)=>FitColumns();remoteFiles.DoubleClick+=async(_,_)=>await OpenSelectedRemoteItemAsync();remoteFiles.SelectedIndexChanged+=(_,_)=>UpdateRemoteCommandState();
        remoteFiles.AllowDrop=true;remoteFiles.DragEnter+=(_,e)=>{if(e.Data?.GetDataPresent(DataFormats.FileDrop)==true&&IsRemoteWritable)e.Effect=DragDropEffects.Copy;};
        remoteFiles.DragDrop+=async(_,e)=>{if(e.Data?.GetData(DataFormats.FileDrop)is string[] files)foreach(string file in files)await UploadLocalFileAsync(file);};
        split.Panel2.Controls.Add(remoteFiles);root.Controls.Add(split,0,2);tab.Controls.Add(root);
        tab.Layout+=(_,_)=>{InitializeSplit();FitColumns();};deviceRefreshTimer.Tick+=async(_,_)=>await RefreshShareDevicesAsync();UpdateRemoteCommandState();
    }

    void AddCommand(FlowLayoutPanel panel, string caption, Func<Task> action)
    {
        var button = CreateShareCommand(caption);
        button.Click += async (_, _) => await action();
        panel.Controls.Add(button);
        if (caption.Contains("下载")) remoteDownloadButton = button;
        else if (!caption.Contains("搜索")) remoteWriteButtons.Add(button);
    }

    void AddCommand(FlowLayoutPanel panel, string caption, Action action)
    {
        var button = CreateShareCommand(caption);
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

    static string TrustedTokensPath()
    {
        string directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(directory);
        return Path.Combine(directory, "trusted-device-tokens.txt");
    }

    void LoadTrustedTokens()
    {
        try
        {
            if (!File.Exists(TrustedTokensPath())) return;
            foreach (string token in File.ReadAllLines(TrustedTokensPath(), Encoding.UTF8))
                if (System.Text.RegularExpressions.Regex.IsMatch(token.Trim(), "^[0-9A-Fa-f]{64}$")) tokens.TryAdd(token.Trim(), 0);
        }
        catch { }
    }

    void PersistTrustedTokens()
    {
        try { File.WriteAllLines(TrustedTokensPath(), tokens.Keys.OrderBy(x => x, StringComparer.Ordinal).ToArray(), Encoding.UTF8); }
        catch (Exception e) { SetStatus("无法保存配对设备凭据：" + e.Message); }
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
        if(refreshingDevices||IsDisposed||!IsHandleCreated)return;
        refreshingDevices=true;
        try{
            var devices=await Task.Run(DiscoverShareDevices);if(IsDisposed)return;
            var now=DateTime.UtcNow;
            foreach(var device in devices)discoveredShareDevices[device.Key]=(device,now);
            foreach(var key in discoveredShareDevices.Where(x=>now-x.Value.Seen>TimeSpan.FromSeconds(30)&&!savedRemoteTokens.ContainsKey(x.Key)).Select(x=>x.Key).ToArray())discoveredShareDevices.Remove(key);
            UpdateShareDeviceTree();
        }catch(Exception e){Debug.WriteLine("Device discovery: "+e.Message);}finally{refreshingDevices=false;}
    }

    void UpdateShareDeviceTree()
    {
        updatingDeviceList=true;shareDeviceTree.BeginUpdate();
        try{
            foreach(TreeNode node in shareDeviceTree.Nodes.Cast<TreeNode>().ToArray())if(!discoveredShareDevices.ContainsKey(node.Name))node.Remove();
            foreach(var entry in discoveredShareDevices.Values.OrderBy(x=>x.Device.Name,StringComparer.OrdinalIgnoreCase)){
                var device=entry.Device;bool paired=savedRemoteTokens.ContainsKey(device.Key);
                var node=shareDeviceTree.Nodes[device.Key];
                if(node==null){node=new TreeNode(device.Name){Name=device.Key,Tag=device};shareDeviceTree.Nodes.Add(node);}
                bool offline=DateTime.UtcNow-entry.Seen>TimeSpan.FromSeconds(30);
                string label=device.Name+(offline?" · 暂未响应":paired?"  ✓":" · 未配对");
                if(node.Text!=label)node.Text=label;
                node.Tag=device;node.ForeColor=paired?Color.FromArgb(0,96,190):Color.FromArgb(28,34,42);
                if(paired&&node.Nodes.Count==0)node.Nodes.Add(new TreeNode("共享文件夹"){Tag=device});
                else if(!paired&&node.Nodes.Count>0)node.Nodes.Clear();
                if(node.Nodes.Count>0)node.Nodes[0].Tag=device;
            }
        }finally{shareDeviceTree.EndUpdate();updatingDeviceList=false;shareDeviceTree.Invalidate();}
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
        DateTime retryAt = DateTime.UtcNow.AddMilliseconds(450);
        while (DateTime.UtcNow < until)
        {
            if (DateTime.UtcNow >= retryAt)
            {
                foreach(var target in targets) try { udp.Send(data,data.Length,new IPEndPoint(target,8766)); } catch {}
                retryAt = DateTime.UtcNow.AddMilliseconds(450);
            }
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
        clipboardItem = null; clipboardOperation = ""; remoteSearchBox.Clear();
        remoteToken = ""; remoteWritable = false;
        remotePath = ""; remoteBackStack.Clear(); remoteForwardStack.Clear(); remoteItemCache.Clear();
        remoteTitle.Text = (device.IsAndroid ? "Android · " : "Windows · ") + device.Name + "  (" + device.Address + ")";
        remoteBackButton.Enabled = false;
        remoteFiles.Items.Clear();
        string key = device.Key;
        if (!discoveredShareDevices.ContainsKey(key)) discoveredShareDevices[key]=(device,DateTime.UtcNow);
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
                savedRemoteTokens.Remove(key); SaveSavedRemoteTokens(); UpdateShareDeviceTree();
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
            discoveredShareDevices[device.Key] = (device, DateTime.UtcNow);
            UpdateShareDeviceTree();
            shareDeviceTree.Nodes[device.Key]?.Expand();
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
        if (remoteDownloadButton != null) remoteDownloadButton.Enabled = activeDownloadCts == null && selectedFile && selectedRemoteDevice != null && !string.IsNullOrEmpty(remoteToken);
        remoteBackButton.Enabled = remoteBackStack.Count > 0;
        remoteForwardButton.Enabled = remoteForwardStack.Count > 0;
        remoteUpButton.Enabled = !string.IsNullOrEmpty(remotePath);

    }

    static readonly string[] ShareColumnNames={"名称","修改日期","类型","大小"};
    void UpdateSortHeaders()
    {
        for(int i=0;i<remoteFiles.Columns.Count;i++)
            remoteFiles.Columns[i].Text=ShareColumnNames[i]+(i==remoteSortColumn?(remoteSortAscending?" ↑":" ↓"):"");
    }

    static string RemoteType(RemoteShareItem item)
    {
        if(item.IsDirectory)return "文件夹";
        string ext=Path.GetExtension(item.Name).TrimStart('.').ToUpperInvariant();
        return ext.Length==0?"文件":ext+" 文件";
    }

    static int CompareRemoteName(string left,string right)
    {
        return StrCmpLogicalW(left,right);
    }

    [System.Runtime.InteropServices.DllImport("shlwapi.dll",CharSet=System.Runtime.InteropServices.CharSet.Unicode,ExactSpelling=true)]
    static extern int StrCmpLogicalW(string x,string y);

    void RenderRemoteItems()
    {
        string query=remoteSearchBox.Text.Trim();
        string? selected=remoteFiles.SelectedItems.Count>0 && remoteFiles.SelectedItems[0].Tag is RemoteShareItem current?current.Path:null;
        var items=remoteItemCache.Where(item=>query.Length==0||item.Name.Contains(query,StringComparison.OrdinalIgnoreCase)).ToList();
        items.Sort((a,b)=>{
            if(a.IsDirectory!=b.IsDirectory)return a.IsDirectory?-1:1;
            int c=remoteSortColumn switch {
                1=>a.LastModified.CompareTo(b.LastModified),
                2=>CompareRemoteName(RemoteType(a),RemoteType(b)),
                3=>a.Size.CompareTo(b.Size),
                _=>CompareRemoteName(a.Name,b.Name)
            };
            if(c==0)c=CompareRemoteName(a.Name,b.Name);
            if(c==0)c=StringComparer.Ordinal.Compare(a.Path,b.Path);
            return remoteSortAscending?Math.Sign(c):-Math.Sign(c);
        });
        remoteFiles.BeginUpdate();
        try {
            remoteFiles.Items.Clear();
            UpdateSortHeaders();
            foreach(var item in items){
                var row=new ListViewItem(item.Name){Tag=item,ImageKey=RemoteIconKey(item)};
                row.SubItems.Add(item.LastModified>0?DateTimeOffset.FromUnixTimeMilliseconds(item.LastModified).ToLocalTime().ToString("yyyy-MM-dd HH:mm"):"—");
                row.SubItems.Add(RemoteType(item));
                row.SubItems.Add(item.IsDirectory?"—":FormatSize(item.Size));
                remoteFiles.Items.Add(row);
                if(item.Path==selected)row.Selected=true;
            }
        } finally {remoteFiles.EndUpdate();}
        UpdateRemoteCommandState();
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential,CharSet=System.Runtime.InteropServices.CharSet.Unicode)]
    struct ShareShellFileInfo {
        public IntPtr Icon;
        public int IconIndex;
        public uint Attributes;
        [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.ByValTStr,SizeConst=260)] public string DisplayName;
        [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.ByValTStr,SizeConst=80)] public string TypeName;
    }
    [System.Runtime.InteropServices.DllImport("shell32.dll",CharSet=System.Runtime.InteropServices.CharSet.Unicode,EntryPoint="SHGetFileInfoW")]
    static extern IntPtr ShareShellGetFileInfo(string path,uint attrs,ref ShareShellFileInfo info,uint size,uint flags);
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    static extern bool DestroyIcon(IntPtr icon);

    string RemoteIconKey(RemoteShareItem item)
    {
        string ext=item.IsDirectory?"":Path.GetExtension(item.Name).ToLowerInvariant();
        string key=item.IsDirectory?"folder":ext.Length==0?"generic":ext;
        if(remoteFileIcons.Images.ContainsKey(key))return key;
        string sample=item.IsDirectory?"Folder":"file"+ext;
        if(ext.Length>24||ext.Any(ch=>!char.IsLetterOrDigit(ch)&&ch!='.'))sample="file";
        var info=new ShareShellFileInfo();
        try {
            // Query associated icon using a synthetic name and file attributes; never open remote files.
            ShareShellGetFileInfo(sample,item.IsDirectory?0x10u:0x80u,ref info,(uint)System.Runtime.InteropServices.Marshal.SizeOf<ShareShellFileInfo>(),0x111u);
            if(info.Icon!=IntPtr.Zero){
                using var icon=(Icon)Icon.FromHandle(info.Icon).Clone();
                remoteFileIcons.Images.Add(key,icon);
            } else remoteFileIcons.Images.Add(key,SystemIcons.Application);
        } catch {remoteFileIcons.Images.Add(key,SystemIcons.Application);}
        finally {if(info.Icon!=IntPtr.Zero)DestroyIcon(info.Icon);}
        return key;
    }

    Button CreateShareCommand(string caption)
    {
        string label=caption.Substring(caption.IndexOf(' ')+1);
        var button=new Button {Text=label,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,MinimumSize=new Size(80,38),Padding=new Padding(7,0,7,0),Margin=new Padding(3,0,3,0),Font=new Font("Microsoft YaHei UI",9),Image=ShareToolbarIcon(label),TextImageRelation=TextImageRelation.ImageBeforeText,ImageAlign=ContentAlignment.MiddleLeft,TextAlign=ContentAlignment.MiddleCenter};
        return button;
    }

    static Bitmap ShareToolbarIcon(string name)
    {
        var bmp=new Bitmap(20,20);
        using var g=Graphics.FromImage(bmp);
        g.SmoothingMode=System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
        using var p=new Pen(Color.FromArgb(45,68,90),1.6f){StartCap=System.Drawing.Drawing2D.LineCap.Round,EndCap=System.Drawing.Drawing2D.LineCap.Round,LineJoin=System.Drawing.Drawing2D.LineJoin.Round};
        void L(int x,int y,int xx,int yy)=>g.DrawLine(p,x,y,xx,yy);
        switch(name){
            case "新建":L(3,10,17,10);L(10,3,10,17);break;
            case "剪切":g.DrawEllipse(p,2,2,5,5);g.DrawEllipse(p,2,13,5,5);L(6,6,17,17);L(6,14,17,3);break;
            case "复制":g.DrawRectangle(p,2,2,11,11);g.FillRectangle(Brushes.White,6,6,12,12);g.DrawRectangle(p,6,6,11,11);break;
            case "粘贴":g.DrawRectangle(p,4,4,12,14);g.FillRectangle(Brushes.White,7,2,6,5);g.DrawRectangle(p,7,2,6,5);break;
            case "重命名":g.DrawPolygon(p,new[]{new Point(3,13),new Point(14,2),new Point(18,6),new Point(7,17),new Point(2,18)});break;
            case "删除":L(2,5,18,5);L(7,2,13,2);g.DrawRectangle(p,5,5,10,13);L(8,8,8,15);L(12,8,12,15);break;
            case "导入":case "上一级":L(10,16,10,3);L(5,8,10,3);L(10,3,15,8);if(name=="导入")L(3,18,17,18);break;
            case "下载":L(10,2,10,14);L(5,9,10,14);L(10,14,15,9);L(3,18,17,18);break;
            case "搜索":g.DrawEllipse(p,2,2,11,11);L(12,12,18,18);break;
            case "返回":L(17,10,3,10);L(3,10,9,4);L(3,10,9,16);break;
            case "前进":L(3,10,17,10);L(17,10,11,4);L(17,10,11,16);break;
            case "刷新":g.DrawArc(p,3,3,14,14,-35,300);L(17,2,17,8);L(17,8,11,8);break;
            case "设置":g.DrawEllipse(p,4,4,12,12);g.DrawEllipse(p,8,8,4,4);for(int i=0;i<8;i++){double t=i*Math.PI/4;L((int)(10+6*Math.Cos(t)),(int)(10+6*Math.Sin(t)),(int)(10+9*Math.Cos(t)),(int)(10+9*Math.Sin(t)));}break;
        }
        return bmp;
    }

    async Task LoadRemoteDirectoryAsync()
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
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
        if (remoteBackStack.Count > 0)
        {
            remoteForwardStack.Push(remotePath);
            remotePath = remoteBackStack.Pop();
        }
        else if (selectedRemoteDevice?.IsAndroid == true) remotePath = "";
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
        remotePath = item.Path;
        try { await LoadRemoteDirectoryAsync(); }
        catch (Exception e) { SetRemoteStatus("打开目录失败：" + e.Message); }
    }

    async Task DownloadSelectedRemoteFileAsync()
    {
        if (activeDownloadCts != null) return;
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
        if (!IsSafeLeafName(name)) throw new IOException("远程文件名无效。");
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
        if (activeDownloadCts != null || selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return;
        var device = selectedRemoteDevice;
        string token = remoteToken;
        string temporary = Path.Combine(Path.GetDirectoryName(destination)!, ".pcmonitor-" + Guid.NewGuid().ToString("N") + ".part");
        using var cts = new CancellationTokenSource();
        activeDownloadCts = cts;
        cancelDownloadButton.Visible = true;
        cancelDownloadButton.Enabled = true;
        cancelDownloadButton.Text = "中止";
        UpdateRemoteCommandState();
        SetRemoteStatus("0B/" + FormatCompactSize(item.Size) + " · 0B/s");
        long transferred = 0, lastBytes = 0, lastUpdate = 0;
        long total = item.Size;
        bool created = false, complete = false, committed = false;
        var clock = Stopwatch.StartNew();
        try
        {
            string query = (device.IsAndroid ? "?doc=" : "?path=") + Uri.EscapeDataString(item.Path);
            using (var request = new HttpRequestMessage(HttpMethod.Get,
                $"http://{device.Address}:{device.Port}/share/download{query}"))
            {
                request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", token);
                using var response = await ShareHttp.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cts.Token);
                response.EnsureSuccessStatusCode();
                total = response.Content.Headers.ContentLength ?? item.Size;
                await using (var input = await response.Content.ReadAsStreamAsync(cts.Token))
                await using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 128 * 1024, useAsync: true))
                {
                    created = true;
                    byte[] buffer = new byte[128 * 1024];
                    int read;
                    while ((read = await input.ReadAsync(buffer.AsMemory(), cts.Token)) > 0)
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
                    if (total >= 0 && transferred != total) throw new IOException("下载长度与远程文件大小不一致，请刷新目录后重试。");
                    await output.FlushAsync(cts.Token);
                } // Both streams are closed before renaming. Required on Windows.
            }
            cts.Token.ThrowIfCancellationRequested();
            complete = true;
            // Never overwrite a file that appeared while the transfer was running.
            for (int attempt=0;;attempt++)
            {
                cts.Token.ThrowIfCancellationRequested();
                try { File.Move(temporary, destination); committed = true; break; }
                catch (IOException) when (attempt < 5)
                {
                    if (File.Exists(destination) || Directory.Exists(destination))
                        destination = UniqueLocalDownloadPath(Path.GetDirectoryName(destination)!, item.Name);
                    else await Task.Delay(200, cts.Token);
                }
            }
            SetRemoteStatus($"{FormatCompactSize(transferred)}/{FormatCompactSize(total)} · 完成");
        }
        catch (OperationCanceledException)
        {
            bool removed = !created || TryRemoveDownloadPart(temporary);
            SetRemoteStatus(removed ? "下载已中止，未完成文件已删除" : "下载已中止，临时文件无法删除：" + temporary);
        }
        catch (Exception e)
        {
            if (complete && !committed)
                SetRemoteStatus("文件已完整下载，但无法重命名；数据保留在：" + temporary + " · " + e.Message);
            else
            {
                bool removed = !created || TryRemoveDownloadPart(temporary);
                SetRemoteStatus("下载失败：" + e.Message + (removed ? "" : " · 临时文件未删除：" + temporary));
            }
        }
        finally
        {
            activeDownloadCts = null;
            cancelDownloadButton.Visible = false;
            cancelDownloadButton.Enabled = true;
            cancelDownloadButton.Text = "中止";
            UpdateRemoteCommandState();
        }
    }

    static bool TryRemoveDownloadPart(string path)
    {
        try { File.Delete(path); return !File.Exists(path); }
        catch { return false; }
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
        if (await SendRemoteOperationAsync(body, clipboardOperation == "move" ? "已移动" : "已复制") && clipboardOperation == "move") { clipboardItem = null; clipboardOperation = ""; }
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

    async Task<bool> SendRemoteOperationAsync(Dictionary<string, object?> body, string success)
    {
        if (selectedRemoteDevice == null || string.IsNullOrEmpty(remoteToken)) return false;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{selectedRemoteDevice.Address}:{selectedRemoteDevice.Port}/share/ops");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", remoteToken);
            request.Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json");
            using var response = await ShareHttp.SendAsync(request);
            string payload=await response.Content.ReadAsStringAsync();
            if(!response.IsSuccessStatusCode) {
                string detail=response.ReasonPhrase??"";
                try { using var err=JsonDocument.Parse(payload); if(err.RootElement.TryGetProperty("error",out var e))detail=e.GetString()??detail; } catch {}
                throw new IOException($"HTTP {(int)response.StatusCode} · {detail}");
            }
            using(var result=JsonDocument.Parse(payload))if(!result.RootElement.TryGetProperty("ok",out var ok)||ok.ValueKind!=JsonValueKind.True)throw new IOException("对方未确认操作成功");
            SetRemoteStatus(success);
            try {await LoadRemoteDirectoryAsync();} catch(Exception e){SetRemoteStatus(success+"，刷新失败："+e.Message);}
            return true;
        }
        catch (Exception e) { SetRemoteStatus("操作失败：" + e.Message); return false; }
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

    string? PromptText(string title, string hint, string? initial = null)
    {
        using var prompt = new Form { Text = title, Width = 360, Height = 150, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var input = new TextBox { Dock = DockStyle.Top, Text = initial ?? "", PlaceholderText = hint };
        var ok = new Button { Text = "确定", DialogResult = DialogResult.OK, Dock = DockStyle.Bottom, Height = 32 };
        prompt.Controls.Add(input); prompt.Controls.Add(ok); prompt.AcceptButton = ok;
        return prompt.ShowDialog(this) == DialogResult.OK ? input.Text.Trim() : null;
    }

    async Task DisconnectRemoteAsync(ShareDevice device)
    {
        if(!savedRemoteTokens.TryGetValue(device.Key,out string? token)||string.IsNullOrEmpty(token))return;
        if(MessageBox.Show(this,"断开与 "+device.Name+" 的配对？","断开连接",MessageBoxButtons.YesNo,MessageBoxIcon.Question)!=DialogResult.Yes)return;
        try{
            using var request=new HttpRequestMessage(HttpMethod.Post,$"http://{device.Address}:{device.Port}/share/disconnect");
            request.Headers.Authorization=new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer",token);
            using var timeout=new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var response=await ShareHttp.SendAsync(request,timeout.Token);
            if(response.StatusCode!=HttpStatusCode.Unauthorized)response.EnsureSuccessStatusCode();
        }catch(Exception e){SetRemoteStatus("断开失败："+e.Message);return;}
        savedRemoteTokens.Remove(device.Key);SaveSavedRemoteTokens();
        if(selectedRemoteDevice?.Key==device.Key){
            activeDownloadCts?.Cancel();selectedRemoteDevice=null;remoteToken="";remotePath="";remoteBackStack.Clear();remoteForwardStack.Clear();
            remoteFiles.Items.Clear();remoteItemCache.Clear();remoteWritable=false;UpdateRemoteCommandState();
        }
        UpdateShareDeviceTree();SetRemoteStatus("已断开："+device.Name);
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

    sealed class DeviceTree : TreeView
    {
        public event Action<ShareDevice>? DisconnectRequested;
        bool consumeMouseUp;
        public DeviceTree(){DrawMode=TreeViewDrawMode.OwnerDrawText;}
        Rectangle DisconnectRect(TreeNode node)=>new Rectangle(Math.Max(node.Bounds.Left,ClientSize.Width-88),node.Bounds.Top+3,82,Math.Max(20,node.Bounds.Height-6));
        protected override void OnDrawNode(DrawTreeNodeEventArgs e)
        {
            if(e.Node==null)return;
            var node=e.Node;bool deviceRow=node.Parent==null,paired=deviceRow&&node.Nodes.Count>0;
            int right=paired?DisconnectRect(node).Left-3:ClientSize.Width-3;
            var row=new Rectangle(e.Bounds.Left,e.Bounds.Top,Math.Max(0,ClientSize.Width-e.Bounds.Left),e.Bounds.Height);
            using(var bg=new SolidBrush((e.State&TreeNodeStates.Selected)!=0?Color.FromArgb(216,234,255):BackColor))e.Graphics.FillRectangle(bg,row);
            int x=e.Bounds.Left+2,y=e.Bounds.Top+(e.Bounds.Height-16)/2;
            using(var pen=new Pen(paired?Color.FromArgb(0,96,190):Color.FromArgb(55,65,78),1.5f)){
                if(deviceRow&&node.Tag is ShareDevice device){
                    if(device.IsAndroid){e.Graphics.DrawRectangle(pen,x+3,y,10,16);e.Graphics.DrawLine(pen,x+6,y+13,x+10,y+13);}
                    else{e.Graphics.DrawRectangle(pen,x,y,16,11);e.Graphics.DrawLine(pen,x+8,y+11,x+8,y+15);e.Graphics.DrawLine(pen,x+4,y+15,x+12,y+15);}
                }else{using var fill=new SolidBrush(Color.FromArgb(244,194,75));e.Graphics.FillRectangle(fill,x,y+3,16,12);e.Graphics.FillRectangle(fill,x,y,7,5);}
            }
            var textRect=new Rectangle(x+22,e.Bounds.Top,Math.Max(0,right-x-22),e.Bounds.Height);
            TextRenderer.DrawText(e.Graphics,node.Text,Font,textRect,node.ForeColor.IsEmpty?ForeColor:node.ForeColor,TextFormatFlags.VerticalCenter|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix|TextFormatFlags.SingleLine);
            if(paired){var rect=DisconnectRect(node);using var fill=new SolidBrush(Color.FromArgb(247,249,252));e.Graphics.FillRectangle(fill,rect);
                using var border=new Pen(Color.FromArgb(205,215,225));e.Graphics.DrawRectangle(border,rect.X,rect.Y,rect.Width-1,rect.Height-1);
                TextRenderer.DrawText(e.Graphics,"断开连接",Font,rect,Color.FromArgb(45,65,90),TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|TextFormatFlags.SingleLine);}
        }
        protected override void WndProc(ref Message m)
        {
            if(m.Msg==0x0201||m.Msg==0x0202){
                int value=m.LParam.ToInt32();var pt=new Point((short)(value&0xffff),(short)((value>>16)&0xffff));
                if(m.Msg==0x0201){
                    for(var n=TopNode;n!=null;n=n.NextVisibleNode){
                        if(n.Bounds.Top>pt.Y)break;
                        if(n.Parent==null&&n.Tag is ShareDevice&&n.Nodes.Count>0&&DisconnectRect(n).Contains(pt)){consumeMouseUp=true;return;}
                    }
                }else if(consumeMouseUp){
                    consumeMouseUp=false;
                    for(var n=TopNode;n!=null;n=n.NextVisibleNode){
                        if(n.Bounds.Top>pt.Y)break;
                        if(n.Parent==null&&n.Tag is ShareDevice device&&n.Nodes.Count>0&&DisconnectRect(n).Contains(pt)){BeginInvoke((Action)(()=>DisconnectRequested?.Invoke(device)));break;}
                    }
                    return;
                }
            }
            base.WndProc(ref m);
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
