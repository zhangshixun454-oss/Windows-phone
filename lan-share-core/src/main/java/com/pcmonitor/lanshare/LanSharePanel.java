package com.pcmonitor.lanshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared UI for the integrated cover-screen page and the standalone LAN Share app. */
public final class LanSharePanel extends LinearLayout {
    public static final int REQUEST_TREE = 8201;
    public static final int REQUEST_DOWNLOAD = 8202;
    private static final int REQUEST_PERMISSIONS = 8203;
    private final Activity activity;
    private final boolean compact;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private final TextView status, folderLabel, storageLabel, codeLabel, remoteTitle, transferStatus;
    private final LinearLayout localList, remoteList;
    private final Button chooseButton, shareButton, browseButton, browsePhoneButton, remoteBackButton;
    private final ProgressBar transferProgress;
    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            refreshState();
            handler.postDelayed(this, 1000);
        }
    };
    private boolean destroyed, pendingStart, pendingChoose, pendingBrowse, pendingPhoneBrowse;
    private String treeUriText = "";
    private String remoteHost = "", remoteToken = "", remotePath = "", pendingDownloadPath = "", pendingDownloadName = "";
    private long pendingDownloadSize;
    private int remotePort = 8765;
    private boolean remoteAndroid, remoteLoading;
    private final ArrayDeque<String> remoteParents = new ArrayDeque<>();

    public LanSharePanel(Activity activity, boolean compact) {
        super(activity);
        this.activity = activity;
        this.compact = compact;
        this.prefs = activity.getSharedPreferences(LanShareService.PREFS, Activity.MODE_PRIVATE);
        setOrientation(VERTICAL);
        setPadding(dp(compact ? 8 : 14), dp(compact ? 4 : 10), dp(compact ? 8 : 14), dp(compact ? 4 : 10));
        setBackgroundColor(0xff10151d);

        TextView heading = text("局域网文件共享", compact ? 17 : 21, 0xffe8f0f8, true);
        addView(heading, new LayoutParams(-1, -2));
        status = text("共享服务尚未开启", compact ? 10 : 12, 0xffa7b9cb, false);
        status.setPadding(0, dp(3), 0, dp(4));
        addView(status, new LayoutParams(-1, -2));

        folderLabel = text("共享目录：尚未选择", compact ? 10 : 13, 0xffd1deea, false);
        folderLabel.setMaxLines(2);
        addView(folderLabel, new LayoutParams(-1, -2));
        storageLabel = text("剩余存储：读取中…", compact ? 10 : 12, 0xff55dec1, true);
        addView(storageLabel, new LayoutParams(-1, -2));
        codeLabel = text("访问码：—", compact ? 11 : 13, 0xffffc36c, true);
        addView(codeLabel, new LayoutParams(-1, -2));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(HORIZONTAL);
        chooseButton = button("选择目录");
        shareButton = button("开启共享");
        actions.addView(chooseButton, new LayoutParams(0, dp(compact ? 38 : 44), 1));
        LayoutParams gap = new LayoutParams(dp(6), 1);
        actions.addView(new View(activity), gap);
        actions.addView(shareButton, new LayoutParams(0, dp(compact ? 38 : 44), 1));
        addView(actions, new LayoutParams(-1, -2));
        chooseButton.setOnClickListener(v -> chooseFolder());
        shareButton.setOnClickListener(v -> onShareButton());

        LinearLayout localHeader = new LinearLayout(activity);
        localHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView localTitle = text("共享目录文件", compact ? 12 : 14, 0xffe0e8f0, true);
        localHeader.addView(localTitle, new LayoutParams(0, -2, 1));
        browseButton = button(compact ? "浏览电脑" : "浏览电脑共享");
        browsePhoneButton = button(compact ? "浏览手机" : "浏览手机共享");
        browseButton.setTextSize(compact ? 10 : 12);
        browsePhoneButton.setTextSize(compact ? 10 : 12);
        localHeader.addView(browseButton, new LayoutParams(0, dp(compact ? 34 : 40), 1));
        LayoutParams phoneBrowseLp = new LayoutParams(0, dp(compact ? 34 : 40), 1);
        phoneBrowseLp.leftMargin = dp(4);
        localHeader.addView(browsePhoneButton, phoneBrowseLp);
        addView(localHeader, new LayoutParams(-1, -2));
        browseButton.setOnClickListener(v -> browseWindows());
        browsePhoneButton.setOnClickListener(v -> browseAndroidDevices());

        ScrollView localScroll = new ScrollView(activity);
        localList = new LinearLayout(activity);
        localList.setOrientation(VERTICAL);
        localScroll.addView(localList);
        LayoutParams localLp = new LayoutParams(-1, 0, compact ? 0.85f : 1f);
        localLp.topMargin = dp(2);
        addView(localScroll, localLp);

        remoteTitle = text("电脑共享文件", compact ? 12 : 14, 0xff91afff, true);
        remoteTitle.setPadding(0, dp(5), 0, dp(2));
        addView(remoteTitle, new LayoutParams(-1, -2));
        remoteBackButton = button("← 返回上级目录");
        remoteBackButton.setVisibility(GONE);
        remoteBackButton.setOnClickListener(v -> {
            if (remotePath.isEmpty()) return;
            if (remoteAndroid) remotePath = remoteParents.isEmpty() ? "" : remoteParents.pop();
            else { int slash = remotePath.lastIndexOf('/'); remotePath = slash < 0 ? "" : remotePath.substring(0, slash); }
            loadRemote();
        });
        addView(remoteBackButton, new LayoutParams(-1, dp(compact ? 32 : 38)));
        transferStatus = text("传输状态：空闲", compact ? 9 : 11, 0xffa7b9cb, false);
        addView(transferStatus, new LayoutParams(-1, -2));
        transferProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        transferProgress.setMax(1000);
        transferProgress.setProgress(0);
        addView(transferProgress, new LayoutParams(-1, dp(compact ? 4 : 6)));
        ScrollView remoteScroll = new ScrollView(activity);
        remoteList = new LinearLayout(activity);
        remoteList.setOrientation(VERTICAL);
        remoteScroll.addView(remoteList);
        LayoutParams remoteLp = new LayoutParams(-1, 0, compact ? 0.75f : 0.9f);
        addView(remoteScroll, remoteLp);

        treeUriText = prefs.getString("tree_uri", "");
        refreshState();
        refreshLocalFiles();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(value); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }
    private Button button(String value) {
        Button b = new Button(activity); b.setText(value); b.setAllCaps(false);
        b.setTextSize(compact ? 11 : 13); b.setMinHeight(0); b.setMinimumHeight(0);
        return b;
    }

    public void resume() {
        if (destroyed) return;
        handler.removeCallbacks(refreshRunnable);
        handler.post(refreshRunnable);
        refreshLocalFiles();
    }
    public void pause() { handler.removeCallbacks(refreshRunnable); }
    public void destroy() { destroyed = true; handler.removeCallbacksAndMessages(null); io.shutdownNow(); }

    private void chooseFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 26 && !treeUriText.isEmpty()) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(treeUriText));
        try { activity.startActivityForResult(i, REQUEST_TREE); }
        catch (Exception e) { Toast.makeText(activity, "没有可用的系统文件夹选择器", Toast.LENGTH_LONG).show(); }
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_TREE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try {
                    activity.getContentResolver().takePersistableUriPermission(uri, data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
                    treeUriText = uri.toString();
                    prefs.edit().putString("tree_uri", treeUriText).apply();
                    refreshState(); refreshLocalFiles();
                    if (pendingChoose) { pendingChoose = false; requestSharePermissions(); }
                } catch (Exception e) { Toast.makeText(activity, "无法保存此目录的访问权限，请重新选择", Toast.LENGTH_LONG).show(); }
            } else pendingChoose = false;
            return;
        }
        if (requestCode == REQUEST_DOWNLOAD) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) downloadTo(data.getData());
            else { pendingDownloadPath = ""; pendingDownloadName = ""; }
        }
    }

    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQUEST_PERMISSIONS) return;
        boolean nearbyGranted = Build.VERSION.SDK_INT < 36 || activity.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") == PackageManager.PERMISSION_GRANTED;
        if (pendingStart) {
            pendingStart = false;
            if (!nearbyGranted) Toast.makeText(activity, "未授予“附近设备”权限；如果系统启用了局域网访问保护，设备发现和传输可能无法工作。", Toast.LENGTH_LONG).show();
            chooseTimeout();
        }
        if (pendingBrowse) {
            pendingBrowse = false;
            if (nearbyGranted) browseWindows(); else manualHostDialog();
        }
        if (pendingPhoneBrowse) {
            pendingPhoneBrowse = false;
            if (nearbyGranted) browseAndroidDevices(); else manualAndroidHostDialog();
        }
    }

    private void onShareButton() {
        if (LanShareService.isActive(activity)) {
            new AlertDialog.Builder(activity).setTitle("停止文件共享")
                    .setMessage("停止后，其他设备将无法继续访问此目录。")
                    .setPositiveButton("停止共享", (d, w) -> { LanShareService.stop(activity); refreshState(); })
                    .setNegativeButton("取消", null).show();
            return;
        }
        if (treeUriText.isEmpty()) { pendingChoose = true; chooseFolder(); return; }
        requestSharePermissions();
    }

    private void requestSharePermissions() {
        ArrayList<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 36 && activity.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED)
            missing.add("android.permission.NEARBY_WIFI_DEVICES");
        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            missing.add("android.permission.POST_NOTIFICATIONS");
        if (!missing.isEmpty()) {
            pendingStart = true;
            activity.requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
        } else chooseTimeout();
    }

    private void chooseTimeout() {
        final int[] selected = {0};
        String[] options = {"5 分钟后自动关闭", "10 分钟后自动关闭", "不限时（需要手动关闭）"};
        new AlertDialog.Builder(activity).setTitle("选择共享时长")
                .setSingleChoiceItems(options, 0, (d, which) -> selected[0] = which)
                .setPositiveButton("下一步", (d, w) -> confirmStart(selected[0] == 0 ? 5 : selected[0] == 1 ? 10 : 0))
                .setNegativeButton("取消", null).show();
    }

    private void confirmStart(int minutes) {
        String duration = minutes == 0 ? "不限时，直到你手动停止" : minutes + " 分钟后自动停止";
        String folder = folderName(Uri.parse(treeUriText));
        new AlertDialog.Builder(activity).setTitle("确认开启手机文件共享")
                .setMessage("即将只读共享目录「" + folder + "」。局域网内的设备还必须输入本机显示的 6 位访问码才能浏览和下载文件。\n\n共享时长：" + duration + "。\n\n不会允许其他设备修改或删除手机文件。")
                .setPositiveButton("确认开启", (d, w) -> {
                    try { LanShareService.start(activity, Uri.parse(treeUriText), minutes); refreshState(); }
                    catch (Exception e) { Toast.makeText(activity, "启动共享失败：" + e.getMessage(), Toast.LENGTH_LONG).show(); }
                }).setNegativeButton("取消", null).show();
    }

    private void refreshState() {
        boolean active = LanShareService.isActive(activity);
        String code = LanShareService.accessCode(activity);
        long expires = LanShareService.expiresAt(activity);
        String folder = treeUriText.isEmpty() ? "尚未选择" : folderName(Uri.parse(treeUriText));
        folderLabel.setText("共享目录：" + folder);
        shareButton.setText(active ? "停止共享" : "开启共享");
        if (active) {
            if (expires > 0) {
                long seconds = Math.max(0, (expires - System.currentTimeMillis()) / 1000);
                status.setText("● 手机共享已开启 · 剩余 " + (seconds / 60) + " 分 " + (seconds % 60) + " 秒");
            } else status.setText("● 手机共享已开启 · 不限时");
            codeLabel.setText("手机访问码：" + code + "  · TCP " + LanShareService.TCP_PORT);
        } else {
            status.setText("共享服务尚未开启；选择目录后可临时开放只读访问");
            codeLabel.setText("访问码：—");
        }
        try {
            StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath());
            storageLabel.setText("手机剩余存储：" + android.text.format.Formatter.formatFileSize(activity, stat.getAvailableBytes()));
        } catch (Exception e) { storageLabel.setText("手机剩余存储：暂不可读取"); }
    }

    private String folderName(Uri uri) {
        try {
            String id = DocumentsContract.getTreeDocumentId(uri);
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(uri, id);
            try (android.database.Cursor c = activity.getContentResolver().query(doc, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            }
        } catch (Exception ignored) { }
        return "已选择目录";
    }

    private void refreshLocalFiles() {
        localList.removeAllViews();
        if (treeUriText.isEmpty()) { addEmpty(localList, "先选择一个共享目录"); return; }
        io.execute(() -> {
            ArrayList<String> rows = new ArrayList<>();
            try {
                Uri tree = Uri.parse(treeUriText);
                String id = DocumentsContract.getTreeDocumentId(tree);
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
                String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
                try (android.database.Cursor c = activity.getContentResolver().query(children, columns, null, null, null)) {
                    if (c != null) while (c.moveToNext() && rows.size() < 60) {
                        String name = c.getString(0);
                        String mime = c.getString(1);
                        int sizeColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                        long size = sizeColumn < 0 || c.isNull(sizeColumn) ? 0 : c.getLong(sizeColumn);
                        rows.add((DocumentsContract.Document.MIME_TYPE_DIR.equals(mime) ? "📁  " : "📄  ") + name + (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime) ? "" : "  ·  " + android.text.format.Formatter.formatFileSize(activity, size)));
                    }
                }
            } catch (Exception e) { rows.add("无法读取所选目录，请重新选择"); }
            final ArrayList<String> snapshot = rows;
            activity.runOnUiThread(() -> {
                if (destroyed) return;
                localList.removeAllViews();
                if (snapshot.isEmpty()) addEmpty(localList, "目录为空");
                else for (String row : snapshot) addRow(localList, row, false, null);
            });
        });
    }

    private void browseWindows() {
        if (Build.VERSION.SDK_INT >= 36 && activity.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED) {
            pendingBrowse = true;
            activity.requestPermissions(new String[]{"android.permission.NEARBY_WIFI_DEVICES"}, REQUEST_PERMISSIONS);
            return;
        }
        String storedHost = activity.getSharedPreferences("monitor", Activity.MODE_PRIVATE).getString("host", "");
        String storedToken = activity.getSharedPreferences("monitor", Activity.MODE_PRIVATE).getString("token", "");
        if (!storedHost.isEmpty() && !storedToken.isEmpty()) {
            remoteHost = storedHost; remoteToken = storedToken; remotePort = 8765; remoteAndroid = false;
            remotePath = ""; remoteParents.clear(); loadRemote(); return;
        }
        status.setText("正在搜索局域网 Windows 电脑…");
        io.execute(() -> {
            List<RemoteDevice> found = discoverWindows();
            activity.runOnUiThread(() -> {
                if (destroyed) return;
                if (found.isEmpty()) { manualHostDialog(); return; }
                String[] labels = new String[found.size()];
                for (int i = 0; i < found.size(); i++) labels[i] = found.get(i).name + "  ·  " + found.get(i).ip;
                new AlertDialog.Builder(activity).setTitle("选择 Windows 电脑").setItems(labels, (d, which) -> pairDialog(found.get(which).ip))
                        .setNegativeButton("取消", null).show();
            });
        });
    }

    private void browseAndroidDevices() {
        if (Build.VERSION.SDK_INT >= 36 && activity.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED) {
            pendingPhoneBrowse = true;
            activity.requestPermissions(new String[]{"android.permission.NEARBY_WIFI_DEVICES"}, REQUEST_PERMISSIONS);
            return;
        }
        status.setText("正在搜索已开启共享的 Android 手机…");
        io.execute(() -> {
            List<RemoteDevice> found = discoverAndroidDevices();
            activity.runOnUiThread(() -> {
                if (destroyed) return;
                if (found.isEmpty()) { manualAndroidHostDialog(); return; }
                String[] labels = new String[found.size()];
                for (int i = 0; i < found.size(); i++) labels[i] = found.get(i).name + "  ·  " + found.get(i).ip;
                new AlertDialog.Builder(activity).setTitle("选择手机共享设备").setItems(labels, (d, which) -> pairAndroidDialog(found.get(which).ip))
                        .setNegativeButton("取消", null).show();
            });
        });
    }

    private void manualAndroidHostDialog() {
        EditText input = new EditText(activity); input.setSingleLine(true); input.setHint("共享手机 IPv4 地址"); input.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(activity).setTitle("未发现共享手机").setMessage("请确认另一部手机已开启共享、连接同一局域网，并检查路由器是否允许设备互访。也可以手动输入手机 IP。")
                .setView(input).setPositiveButton("下一步", (d, w) -> pairAndroidDialog(input.getText().toString().trim()))
                .setNegativeButton("取消", null).show();
    }

    private void pairAndroidDialog(String ip) {
        EditText pin = new EditText(activity); pin.setSingleLine(true); pin.setHint("共享手机显示的 6 位访问码"); pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        new AlertDialog.Builder(activity).setTitle("连接 Android 手机共享").setMessage("手机：" + ip + "\n请输入对方共享页面显示的 6 位访问码。")
                .setView(pin).setPositiveButton("连接", (d, w) -> {
                    String code = pin.getText().toString().trim();
                    if (!code.matches("[0-9]{6}")) { Toast.makeText(activity, "请输入 6 位数字访问码", Toast.LENGTH_SHORT).show(); return; }
                    status.setText("正在连接手机共享…");
                    io.execute(() -> {
                        try {
                            JSONObject response = requestJson(ip, LanShareService.TCP_PORT, "/share/pair", null, code, true);
                            String token = response.getString("token");
                            activity.runOnUiThread(() -> {
                                remoteHost = ip; remotePort = LanShareService.TCP_PORT; remoteAndroid = true;
                                remoteToken = token; remotePath = ""; remoteParents.clear(); loadRemote();
                            });
                        } catch (Exception e) { activity.runOnUiThread(() -> status.setText("连接手机失败：" + e.getMessage())); }
                    });
                }).setNegativeButton("取消", null).show();
    }

    private List<RemoteDevice> discoverAndroidDevices() {
        LinkedHashMap<String, RemoteDevice> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true); socket.setSoTimeout(350);
            byte[] request = "PCMONITOR_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);
            ArrayList<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                for (java.net.InterfaceAddress address : ni.getInterfaceAddresses())
                    if (address.getBroadcast() != null) targets.add(address.getBroadcast());
            }
            for (InetAddress address : targets)
                try { socket.send(new DatagramPacket(request, request.length, address, LanShareService.UDP_PORT)); } catch (Exception ignored) { }
            long until = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < until) {
                try {
                    byte[] buffer = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    JSONObject json = new JSONObject(new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8));
                    if (!"PCMONITOR_ANDROID_SHARE_V1".equals(json.optString("service")) || !json.optBoolean("shareReady", false)) continue;
                    String ip = packet.getAddress().getHostAddress();
                    found.put(ip, new RemoteDevice(json.optString("name", "Android"), ip));
                } catch (java.net.SocketTimeoutException ignored) { }
                catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(found.values());
    }

    private void manualHostDialog() {
        EditText input = new EditText(activity); input.setSingleLine(true); input.setHint("Windows 电脑 IPv4 地址"); input.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(activity).setTitle("未发现 Windows 电脑").setMessage("可检查同一局域网和 Windows 防火墙，或手动输入电脑 IP。")
                .setView(input).setPositiveButton("下一步", (d, w) -> pairDialog(input.getText().toString().trim()))
                .setNegativeButton("取消", null).show();
    }

    private void pairDialog(String ip) {
        EditText pin = new EditText(activity); pin.setSingleLine(true); pin.setHint("Windows 端 6 位配对码"); pin.setInputType(InputType.TYPE_CLASS_NUMBER); pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        new AlertDialog.Builder(activity).setTitle("连接 Windows 文件共享").setMessage("电脑：" + ip + "\n请输入 PC Monitor Windows 窗口中显示的 6 位配对码。")
                .setView(pin).setPositiveButton("连接", (d, w) -> {
                    String code = pin.getText().toString().trim();
                    if (!code.matches("[0-9]{6}")) { Toast.makeText(activity, "请输入 6 位数字配对码", Toast.LENGTH_SHORT).show(); return; }
                    status.setText("正在连接 Windows 文件共享…");
                    io.execute(() -> {
                        try {
                            JSONObject response = requestJson(ip, 8765, "/pair", null, code, true);
                            String token = response.getString("token");
                            activity.runOnUiThread(() -> { remoteHost = ip; remoteToken = token; remotePort = 8765; remoteAndroid = false; remotePath = ""; remoteParents.clear(); loadRemote(); });
                        } catch (Exception e) { activity.runOnUiThread(() -> status.setText("连接失败：" + e.getMessage())); }
                    });
                }).setNegativeButton("取消", null).show();
    }

    private void loadRemote() {
        if (remoteHost.isEmpty() || remoteToken.isEmpty() || remoteLoading) return;
        remoteLoading = true;
        final String host = remoteHost, pathAtRequest = remotePath, token = remoteToken;
        final int port = remotePort;
        final boolean fromAndroid = remoteAndroid;
        remoteTitle.setText((fromAndroid ? "手机共享文件 · " : "电脑共享文件 · ") + host);
        remoteBackButton.setVisibility(remotePath.isEmpty() ? GONE : VISIBLE);
        remoteList.removeAllViews(); addEmpty(remoteList, "正在读取目录…");
        io.execute(() -> {
            JSONObject result = null; String error = null;
            try {
                JSONObject info = requestJson(host, port, "/share/info", token, null, false);
                if (!info.optBoolean("ready", false)) throw new Exception(fromAndroid ? "手机共享已停止" : "Windows 尚未选择共享目录");
                String query = fromAndroid
                        ? (pathAtRequest.isEmpty() ? "" : "?doc=" + URLEncoder.encode(pathAtRequest, "UTF-8"))
                        : "?path=" + URLEncoder.encode(pathAtRequest, "UTF-8");
                result = requestJson(host, port, "/share/list" + query, token, null, false);
            } catch (Exception e) { error = e.getMessage(); }
            final JSONObject snapshot = result; final String message = error;
            activity.runOnUiThread(() -> {
                remoteLoading = false;
                if (destroyed) return;
                remoteList.removeAllViews();
                if (message != null) { addEmpty(remoteList, "读取失败：" + message); return; }
                JSONArray items = snapshot.optJSONArray("items");
                if (items == null || items.length() == 0) addEmpty(remoteList, "此目录为空");
                else for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i); if (item == null) continue;
                    String name = item.optString("name", "未命名文件");
                    boolean directory = item.optBoolean("isDirectory", false);
                    String itemPath = fromAndroid ? item.optString("doc", "") : item.optString("path", "");
                    long size = item.optLong("size", 0L);
                    String label = (directory ? "📁  " : "📄  ") + name + (directory ? "" : "  ·  " + android.text.format.Formatter.formatFileSize(activity, size));
                    addRow(remoteList, label, true, () -> {
                        if (directory) {
                            if (remoteAndroid) remoteParents.push(remotePath);
                            remotePath = itemPath; loadRemote();
                        } else beginDownload(itemPath, name, size);
                    });
                }
                status.setText((fromAndroid ? "已连接手机共享：" : "已连接 Windows 文件共享：") + host);
            });
        });
    }

    private void beginDownload(String path, String name, long size) {
        pendingDownloadPath = path; pendingDownloadName = name; pendingDownloadSize = size;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, name);
        try { activity.startActivityForResult(i, REQUEST_DOWNLOAD); }
        catch (Exception e) { Toast.makeText(activity, "无法打开系统保存位置选择器", Toast.LENGTH_LONG).show(); }
    }

    private void downloadTo(Uri destination) {
        final String path = pendingDownloadPath, name = pendingDownloadName;
        final long expectedSize = pendingDownloadSize;
        final String host = remoteHost, token = remoteToken;
        final int port = remotePort;
        final boolean fromAndroid = remoteAndroid;
        pendingDownloadPath = ""; pendingDownloadName = ""; pendingDownloadSize = 0L;
        if (path.isEmpty()) return;
        activity.runOnUiThread(() -> {
            status.setText("正在下载：" + name);
            transferProgress.setIndeterminate(false); transferProgress.setProgress(0);
            transferStatus.setText("下载准备中：" + name);
        });
        io.execute(() -> {
            String error = null;
            long transferred = 0L;
            long transferStartedAt = SystemClock.elapsedRealtime();
            try {
                String query = (fromAndroid ? "?doc=" : "?path=") + URLEncoder.encode(path, "UTF-8");
                String url = "http://" + host + ":" + port + "/share/download" + query;
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(60_000); c.setRequestProperty("Authorization", "Bearer " + token);
                try {
                    int code = c.getResponseCode(); if (code != 200) throw new IOException("HTTP " + code);
                    long total = c.getContentLengthLong();
                    if (total <= 0) total = expectedSize;
                    final long totalBytes = total;
                    try (InputStream in = c.getInputStream(); OutputStream out = activity.getContentResolver().openOutputStream(destination, "w")) {
                        if (out == null) throw new IOException("无法写入目标文件");
                        byte[] buffer = new byte[64 * 1024]; int n;
                        long lastUi = SystemClock.elapsedRealtime(), lastBytes = 0L;
                        while ((n = in.read(buffer)) != -1) {
                            if (n <= 0) continue;
                            out.write(buffer, 0, n); transferred += n;
                            long now = SystemClock.elapsedRealtime();
                            if (now - lastUi >= 300) {
                                long speed = (transferred - lastBytes) * 1000L / Math.max(1L, now - lastUi);
                                long current = transferred;
                                int progress = totalBytes > 0 ? (int)Math.min(1000L, current * 1000L / totalBytes) : 0;
                                activity.runOnUiThread(() -> {
                                    transferProgress.setIndeterminate(totalBytes <= 0);
                                    if (totalBytes > 0) transferProgress.setProgress(progress);
                                    transferStatus.setText("下载中 · " + android.text.format.Formatter.formatFileSize(activity, current) +
                                            (totalBytes > 0 ? " / " + android.text.format.Formatter.formatFileSize(activity, totalBytes) : "") +
                                            " · " + android.text.format.Formatter.formatFileSize(activity, speed) + "/s");
                                });
                                lastUi = now; lastBytes = current;
                            }
                        }
                        out.flush();
                    }
                } finally { c.disconnect(); }
            } catch (Exception e) { error = e.getMessage(); }
            final String message = error;
            final long done = transferred;
            activity.runOnUiThread(() -> {
                if (message == null) {
                    transferProgress.setIndeterminate(false); transferProgress.setProgress(1000);
                    long averageSpeed = done * 1000L / Math.max(1L, SystemClock.elapsedRealtime() - transferStartedAt);
                    transferStatus.setText("下载完成 · " + android.text.format.Formatter.formatFileSize(activity, done) +
                            " · 平均 " + android.text.format.Formatter.formatFileSize(activity, averageSpeed) + "/s · " + name);
                    status.setText("下载完成：" + name);
                } else {
                    transferProgress.setIndeterminate(false); transferProgress.setProgress(0);
                    transferStatus.setText("下载失败 · " + message);
                    status.setText("下载失败：" + message);
                }
            });
        });
    }

    private void addEmpty(LinearLayout parent, String message) {
        TextView t = text(message, compact ? 10 : 12, 0xff8294a7, false);
        t.setPadding(dp(6), dp(6), dp(6), dp(6)); parent.addView(t, new LayoutParams(-1, -2));
    }

    private void addRow(LinearLayout parent, String label, boolean clickable, Runnable action) {
        TextView row = text(label, compact ? 10 : 12, 0xffd8e4ef, false);
        row.setPadding(dp(7), dp(compact ? 4 : 7), dp(7), dp(compact ? 4 : 7));
        row.setBackgroundColor(0xff1a2430);
        LayoutParams lp = new LayoutParams(-1, -2); lp.bottomMargin = dp(2); parent.addView(row, lp);
        if (clickable && action != null) { row.setClickable(true); row.setOnClickListener(v -> action.run()); }
    }

    private List<RemoteDevice> discoverWindows() {
        LinkedHashMap<String, RemoteDevice> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true); socket.setSoTimeout(350);
            byte[] request = "PCMONITOR_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);
            ArrayList<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                for (java.net.InterfaceAddress address : ni.getInterfaceAddresses()) if (address.getBroadcast() != null) targets.add(address.getBroadcast());
            }
            for (InetAddress address : targets) try { socket.send(new DatagramPacket(request, request.length, address, LanShareService.UDP_PORT)); } catch (Exception ignored) { }
            long until = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < until) {
                try {
                    byte[] buffer = new byte[2048]; DatagramPacket packet = new DatagramPacket(buffer, buffer.length); socket.receive(packet);
                    JSONObject json = new JSONObject(new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8));
                    if ("PCMONITOR_V1".equals(json.optString("service"))) {
                        String ip = packet.getAddress().getHostAddress();
                        found.put(ip, new RemoteDevice(json.optString("name", "Windows PC"), ip));
                    }
                } catch (java.net.SocketTimeoutException ignored) { }
                catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(found.values());
    }

    private JSONObject requestJson(String host, int port, String path, String token, String pin, boolean post) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection();
        c.setConnectTimeout(5000); c.setReadTimeout(10_000); c.setUseCaches(false); c.setInstanceFollowRedirects(false);
        try {
            if (post) { c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(0); c.setRequestProperty("X-Pair-Code", pin); try (OutputStream out = c.getOutputStream()) { } }
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            int code = c.getResponseCode();
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            try (InputStream in = c.getInputStream(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] b = new byte[4096]; int n;
                while ((n = in.read(b)) != -1) { if (out.size() + n > 2_000_000) throw new java.io.IOException("响应过大"); out.write(b, 0, n); }
                return new JSONObject(out.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }

    private static final class RemoteDevice {
        final String name, ip;
        RemoteDevice(String name, String ip) { this.name = name; this.ip = ip; }
    }
}