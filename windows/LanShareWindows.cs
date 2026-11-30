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
    static readonly HttpClient ShareHttp = new() { Timeout = TimeSpan.FromMinutes(10) };

    void LoadShareRoot()
    {
        try
        {
            string file = ShareRootSettingsPath();
            if (File.Exists(file)) shareRoot = File.ReadAllText(file, Encoding.UTF8).Trim();
        }
        catch { shareRoot = ""; }
        UpdateShareStatus();
    }

    static string ShareRootSettingsPath()
    {
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PCMonitor");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, "lan-share-root.txt");
    }

    void ChooseShareFolder()
    {
        using var dialog = new FolderBrowserDialog
        {
            Description = "选择允许局域网设备只读浏览和下载的文件夹。此目录以外的文件不会被共享。",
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
        string label = Directory.Exists(root) ? $"Windows 共享目录：{root}（只读）" : "Windows 共享目录：尚未选择；服务已启动，选择目录后即可访问";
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
                    availableBytes = available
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

    async Task BrowseAndroidDevices()
    {
        try
        {
            var devices = await DiscoverAndroidDevices();
            if (devices.Count == 0)
            {
                MessageBox.Show(this, "未发现正在开启手机共享的 Android 设备。\n请在手机端确认开启共享，并确保电脑与手机连接同一局域网。", "PC Monitor", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
            using var chooser = new Form { Text = "选择 Android 共享设备", Width = 430, Height = 300, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
            var list = new ListBox { Dock = DockStyle.Fill };
            foreach (var d in devices) list.Items.Add($"{d.Name}  ·  {d.Address}:{d.Port}");
            var connect = new Button { Text = "连接并浏览", Dock = DockStyle.Bottom, Height = 38, DialogResult = DialogResult.OK };
            chooser.Controls.Add(list); chooser.Controls.Add(connect); chooser.AcceptButton = connect;
            if (chooser.ShowDialog(this) != DialogResult.OK || list.SelectedIndex < 0) return;
            var selected = devices[list.SelectedIndex];
            string? code = PromptAccessCode(selected.Address);
            if (string.IsNullOrWhiteSpace(code) || !System.Text.RegularExpressions.Regex.IsMatch(code, "^[0-9]{6}$")) return;
            using var request = new HttpRequestMessage(HttpMethod.Post, $"http://{selected.Address}:{selected.Port}/share/pair");
            request.Headers.Add("X-Pair-Code", code);
            using var response = await ShareHttp.SendAsync(request);
            response.EnsureSuccessStatusCode();
            using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            string token = json.RootElement.GetProperty("token").GetString() ?? throw new InvalidOperationException("手机没有返回访问令牌。");
            using var browser = new AndroidRemoteBrowserForm(selected.Name, selected.Address, selected.Port, token);
            browser.ShowDialog(this);
        }
        catch (Exception e)
        {
            MessageBox.Show(this, "连接 Android 共享失败：" + e.Message, "PC Monitor", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }

    string? PromptAccessCode(string address)
    {
        using var prompt = new Form { Text = "输入手机访问码", Width = 330, Height = 165, StartPosition = FormStartPosition.CenterParent, FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false };
        var label = new Label { Text = $"请输入手机共享页面显示的 6 位访问码（{address}）", Dock = DockStyle.Top, Height = 42, Padding = new Padding(8) };
        var input = new TextBox { Dock = DockStyle.Top, MaxLength = 6, Font = new Font("Segoe UI", 15), TextAlign = HorizontalAlignment.Center };
        var ok = new Button { Text = "确定", DialogResult = DialogResult.OK, Dock = DockStyle.Bottom, Height = 34 };
        prompt.Controls.Add(input); prompt.Controls.Add(label); prompt.Controls.Add(ok); prompt.AcceptButton = ok;
        return prompt.ShowDialog(this) == DialogResult.OK ? input.Text.Trim() : null;
    }

    async Task<List<AndroidShareDevice>> DiscoverAndroidDevices()
    {
        var found = new Dictionary<string, AndroidShareDevice>(StringComparer.OrdinalIgnoreCase);
        using var udp = new UdpClient(0) { EnableBroadcast = true };
        byte[] data = Encoding.UTF8.GetBytes("PCMONITOR_DISCOVER_V1");
        var targets = new HashSet<IPAddress> { IPAddress.Broadcast };
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up) continue;
            foreach (var address in nic.GetIPProperties().UnicastAddresses)
                if (address.Address.AddressFamily == AddressFamily.InterNetwork && address.IPv4Mask != null)
                {
                    byte[] ip = address.Address.GetAddressBytes(), mask = address.IPv4Mask.GetAddressBytes();
                    byte[] broadcast = new byte[4];
                    for (int i = 0; i < 4; i++) broadcast[i] = (byte)(ip[i] | ~mask[i]);
                    targets.Add(new IPAddress(broadcast));
                }
        }
        foreach (var target in targets)
            try { await udp.SendAsync(data, data.Length, new IPEndPoint(target, 8766)); } catch { }
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        while (!timeout.IsCancellationRequested)
        {
            try
            {
                var packet = await udp.ReceiveAsync(timeout.Token);
                using var json = JsonDocument.Parse(packet.Buffer);
                var root = json.RootElement;
                if (!root.TryGetProperty("service", out var service) || service.GetString() != "PCMONITOR_ANDROID_SHARE_V1") continue;
                string name = root.TryGetProperty("name", out var n) ? n.GetString() ?? "Android" : "Android";
                int port = root.TryGetProperty("port", out var p) ? p.GetInt32() : 8767;
                string address = packet.RemoteEndPoint.Address.ToString();
                found[address] = new AndroidShareDevice(name, address, port);
            }
            catch (OperationCanceledException) { break; }
            catch (Exception) { }
        }
        return found.Values.OrderBy(x => x.Name).ToList();
    }

    sealed record AndroidShareDevice(string Name, string Address, int Port);
}

sealed class AndroidRemoteBrowserForm : Form
{
    readonly string host;
    readonly int port;
    readonly string token;
    readonly HttpClient http = new() { Timeout = TimeSpan.FromMinutes(10) };
    readonly ListView list = new() { Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, GridLines = true };
    readonly Label status = new() { Dock = DockStyle.Top, Height = 30, TextAlign = ContentAlignment.MiddleLeft };
    readonly ProgressBar transferProgress = new() { Dock = DockStyle.Bottom, Height = 18, Minimum = 0, Maximum = 1000, Visible = false };
    readonly Button back = new() { Text = "返回上级", Dock = DockStyle.Top, Height = 32 };
    string currentDoc = "";
    readonly Stack<string> parentDocs = new();

    public AndroidRemoteBrowserForm(string name, string host, int port, string token)
    {
        this.host = host; this.port = port; this.token = token;
        Text = $"浏览手机共享 · {name}"; Width = 720; Height = 520; StartPosition = FormStartPosition.CenterParent;
        list.Columns.Add("名称", 420); list.Columns.Add("类型", 90); list.Columns.Add("大小", 130);
        var footer = new Panel { Dock = DockStyle.Bottom, Height = 50 };
        footer.Controls.Add(status);
        footer.Controls.Add(transferProgress);
        Controls.Add(list); Controls.Add(footer); Controls.Add(back);
        back.Click += async (_, _) => { if (parentDocs.Count > 0) currentDoc = parentDocs.Pop(); else currentDoc = ""; await LoadDirectory(); };
        list.DoubleClick += async (_, _) => await OpenSelected();
        Shown += async (_, _) => await LoadDirectory();
    }

    async Task<JsonDocument> GetJson(string path)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, $"http://{host}:{port}{path}");
        request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", token);
        using var response = await http.SendAsync(request);
        response.EnsureSuccessStatusCode();
        return JsonDocument.Parse(await response.Content.ReadAsStringAsync());
    }

    async Task LoadDirectory()
    {
        list.Items.Clear(); status.Text = "正在读取手机目录…"; back.Enabled = !string.IsNullOrEmpty(currentDoc);
        try
        {
            string query = currentDoc.Length == 0 ? "" : "?doc=" + Uri.EscapeDataString(currentDoc);
            using var json = await GetJson("/share/list" + query);
            foreach (var item in json.RootElement.GetProperty("items").EnumerateArray())
            {
                string name = item.TryGetProperty("name", out var n) ? n.GetString() ?? "未命名" : "未命名";
                string doc = item.GetProperty("doc").GetString() ?? "";
                bool directory = item.GetProperty("isDirectory").GetBoolean();
                long size = item.TryGetProperty("size", out var s) ? s.GetInt64() : 0;
                var row = new ListViewItem((directory ? "📁  " : "📄  ") + name);
                row.SubItems.Add(directory ? "文件夹" : "文件");
                row.SubItems.Add(directory ? "—" : FormatSize(size));
                row.Tag = new AndroidShareItem(name, doc, directory, size);
                list.Items.Add(row);
            }
            status.Text = $"手机共享目录 · {host} · {list.Items.Count} 项（双击文件夹进入，双击文件下载）";
        }
        catch (Exception e) { status.Text = "读取失败：" + e.Message; }
    }

    async Task OpenSelected()
    {
        if (list.SelectedItems.Count == 0 || list.SelectedItems[0].Tag is not AndroidShareItem item) return;
        if (item.IsDirectory) { parentDocs.Push(currentDoc); currentDoc = item.Doc; await LoadDirectory(); return; }
        using var save = new SaveFileDialog { FileName = item.Name, Title = "保存手机文件" };
        if (save.ShowDialog(this) != DialogResult.OK) return;
        status.Text = "正在下载：" + item.Name;
        transferProgress.Visible = true;
        transferProgress.Style = ProgressBarStyle.Continuous;
        transferProgress.Value = 0;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, $"http://{host}:{port}/share/download?doc={Uri.EscapeDataString(item.Doc)}");
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", token);
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead);
            response.EnsureSuccessStatusCode();
            long total = item.Size > 0 ? item.Size : response.Content.Headers.ContentLength ?? -1L;
            long transferred = 0L, lastBytes = 0L, lastUpdate = 0L;
            var clock = System.Diagnostics.Stopwatch.StartNew();
            await using var input = await response.Content.ReadAsStreamAsync();
            await using var output = new FileStream(save.FileName, FileMode.Create, FileAccess.Write, FileShare.None, 64 * 1024, useAsync: true);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = await input.ReadAsync(buffer.AsMemory(0, buffer.Length))) > 0)
            {
                await output.WriteAsync(buffer.AsMemory(0, read));
                transferred += read;
                long now = clock.ElapsedMilliseconds;
                if (now - lastUpdate >= 300)
                {
                    long speed = (transferred - lastBytes) * 1000L / Math.Max(1L, now - lastUpdate);
                    if (total > 0) transferProgress.Value = (int)Math.Clamp(transferred * 1000L / total, 0L, 1000L);
                    status.Text = $"下载中：{FormatSize(transferred)}" + (total > 0 ? $" / {FormatSize(total)}" : "") + $" · {FormatSize(speed)}/s";
                    lastBytes = transferred; lastUpdate = now;
                }
            }
            transferProgress.Value = 1000;
            long averageSpeed = transferred * 1000L / Math.Max(1L, clock.ElapsedMilliseconds);
            status.Text = $"下载完成：{FormatSize(transferred)} · 平均 {FormatSize(averageSpeed)}/s · {save.FileName}";
        }
        catch (Exception e) { transferProgress.Value = 0; status.Text = "下载失败：" + e.Message; }
    }

    static string FormatSize(long size)
    {
        string[] units = { "B", "KB", "MB", "GB", "TB" };
        double value = size; int i = 0;
        while (value >= 1024 && i < units.Length - 1) { value /= 1024; i++; }
        return i == 0 ? $"{size} B" : $"{value:0.##} {units[i]}";
    }

    sealed record AndroidShareItem(string Name, string Doc, bool IsDirectory, long Size);

    protected override void Dispose(bool disposing)
    {
        if (disposing) http.Dispose();
        base.Dispose(disposing);
    }
}
