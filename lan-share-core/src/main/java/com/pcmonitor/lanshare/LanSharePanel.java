package com.pcmonitor.lanshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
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
import android.text.TextWatcher;
import android.text.Editable;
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
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared UI for the integrated cover-screen page and the standalone LAN Share app. */
public final class LanSharePanel extends LinearLayout {
    public static final int REQUEST_TREE = 8201;
    public static final int REQUEST_DOWNLOAD = 8202;
    private static final int REQUEST_PERMISSIONS = 8203;
    private final Activity activity;
    private final boolean compact;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService discoveryIo = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    public static final int REQUEST_DOWNLOAD_TREE = 8204;
    public static final int REQUEST_IMPORT_FILE = 8205;
    private final TextView status, folderLabel, storageLabel, codeLabel, remoteTitle, transferStatus;
    private final LinearLayout deviceList, remoteList, toolbar;
    private final Button settingsButton, navBackButton, navForwardButton, navUpButton, refreshDevicesButton,
            disconnectButton, cancelDownloadButton;
    private final EditText searchBox;
    private final ProgressBar transferProgress;
    private final ArrayList<Button> writeButtons = new ArrayList<>();
    private final LinkedHashMap<String, RemoteDevice> discoveredDevices = new LinkedHashMap<>();
    private final ArrayList<RemoteItem> remoteItems = new ArrayList<>();
    private final LinkedHashMap<String, View> remoteRows = new LinkedHashMap<>();
    private final ExecutorService transferIo = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelDownload = new AtomicBoolean(false);
    private volatile HttpURLConnection activeDownloadConnection;
    private Uri activePartialDownloadUri;
    private String downloadTreeUriText = "", pendingImportName = "";
    private long pendingImportSize;
    private RemoteItem selectedRemoteItem;
    private boolean remoteWritable;
    private String lastTappedItem = "";
    private long lastTappedAt;
    private String clipboardOperation = "", clipboardPath = "", clipboardParent = "", clipboardName = "";
    private RemoteDevice selectedDevice;
    private long lastDiscoveryAt;
    private boolean discoveryRunning;
    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            refreshState();
            if (SystemClock.elapsedRealtime() - lastDiscoveryAt >= 5000) refreshDevices();
            handler.postDelayed(this, 1000);
        }
    };
    private boolean destroyed, pendingStart, pendingChoose, pendingBrowse;
    private String treeUriText = "";
    private String remoteHost = "", remoteToken = "", remotePath = "", pendingDownloadPath = "", pendingDownloadName = "";
    private long pendingDownloadSize;
    private int remotePort = 8765;
    private boolean remoteAndroid, remoteLoading;
    private int remoteGeneration;
    private final ArrayDeque<String> remoteParents = new ArrayDeque<>();

    public LanSharePanel(Activity activity, boolean compact) {
        super(activity);
        this.activity = activity;
        this.compact = compact;
        this.prefs = activity.getSharedPreferences(LanShareService.PREFS, Activity.MODE_PRIVATE);
        setOrientation(VERTICAL);
        setPadding(dp(compact ? 5 : 12), dp(compact ? 3 : 8), dp(compact ? 5 : 12), dp(compact ? 3 : 8));
        setBackgroundColor(0xfff4f7fb);

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = text("文件共享", compact ? 16 : 21, 0xff172334, true);
        titleRow.addView(heading, new LayoutParams(0, -2, 1));
        settingsButton = button("⚙");
        settingsButton.setTextSize(compact ? 19 : 22);
        settingsButton.setContentDescription("设置");
        titleRow.addView(settingsButton, new LayoutParams(dp(compact ? 38 : 44), dp(compact ? 34 : 40)));
        addView(titleRow, new LayoutParams(-1, -2));
        settingsButton.setOnClickListener(v -> openSettings());

        status = text("共享服务尚未开启", compact ? 9 : 12, 0xff65758a, false);
        addView(status, new LayoutParams(-1, -2));
        folderLabel = text("共享目录：尚未选择", compact ? 9 : 12, 0xff34445a, false);
        folderLabel.setMaxLines(1);
        folderLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(folderLabel, new LayoutParams(-1, -2));

        LinearLayout localInfo = new LinearLayout(activity);
        localInfo.setOrientation(HORIZONTAL);
        storageLabel = text("剩余存储：读取中…", compact ? 8 : 11, 0xff087e75, true);
        localInfo.addView(storageLabel, new LayoutParams(0, -2, 1));
        codeLabel = text("访问码：—", compact ? 8 : 11, 0xff9a6410, true);
        localInfo.addView(codeLabel, new LayoutParams(0, -2, 1));
        addView(localInfo, new LayoutParams(-1, -2));

        LinearLayout nav = new LinearLayout(activity);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(0xffe8eef6);
        navBackButton = iconButton("‹", "返回", () -> navigateHistory(-1));
        navForwardButton = iconButton("›", "前进", () -> navigateHistory(1));
        navUpButton = iconButton("↑", "上一级", this::navigateUp);
        refreshDevicesButton = iconButton("↻", "刷新", () -> {
            lastDiscoveryAt = 0;
            refreshDevices();
            loadRemote();
        });
        nav.addView(navBackButton, new LayoutParams(dp(34), dp(34)));
        nav.addView(navForwardButton, new LayoutParams(dp(34), dp(34)));
        nav.addView(navUpButton, new LayoutParams(dp(34), dp(34)));
        nav.addView(refreshDevicesButton, new LayoutParams(dp(34), dp(34)));
        searchBox = new EditText(activity);
        searchBox.setSingleLine(true);
        searchBox.setTextSize(compact ? 9 : 12);
        searchBox.setHint("搜索当前目录");
        searchBox.setPadding(dp(5), 0, dp(5), 0);
        searchBox.setBackgroundColor(Color.WHITE);
        LayoutParams searchLp = new LayoutParams(0, dp(compact ? 32 : 36), 1);
        searchLp.leftMargin = dp(3);
        nav.addView(searchBox, searchLp);
        addView(nav, new LayoutParams(-1, -2));
        navBackButton.setEnabled(false);
        navForwardButton.setEnabled(false);
        navUpButton.setEnabled(false);
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int st, int count, int after) { }
            public void onTextChanged(CharSequence s, int st, int before, int count) { renderRemoteItems(); }
            public void afterTextChanged(Editable e) { }
        });

        LinearLayout transferRow = new LinearLayout(activity);
        transferRow.setGravity(Gravity.CENTER_VERTICAL);
        transferStatus = text("", compact ? 8 : 10, 0xff34445a, true);
        transferRow.addView(transferStatus, new LayoutParams(0, -2, 1));
        cancelDownloadButton = button("中止");
        cancelDownloadButton.setTextSize(compact ? 9 : 11);
        cancelDownloadButton.setVisibility(GONE);
        cancelDownloadButton.setOnClickListener(v -> abortDownload());
        transferRow.addView(cancelDownloadButton, new LayoutParams(-2, dp(compact ? 28 : 32)));
        addView(transferRow, new LayoutParams(-1, -2));
        transferProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        transferProgress.setVisibility(GONE);

        toolbar = new LinearLayout(activity);
        toolbar.setOrientation(VERTICAL);
        toolbar.setPadding(0, dp(2), 0, dp(2));
        String[] glyphs = {"＋", "✂", "▢", "▣", "✎", "⌫", "↑", "↓", "⌕"};
        String[] descriptions = {"新建", "剪切", "复制", "粘贴", "重命名", "删除", "导入", "下载", "搜索"};
        Runnable[] actions = {
                this::createRemoteFolder, () -> setClipboard("move"), () -> setClipboard("copy"),
                this::pasteRemoteItem, this::renameRemoteItem, this::deleteRemoteItem,
                this::chooseImportFile, this::downloadSelected, this::focusSearch
        };
        int perRow = compact ? 5 : glyphs.length;
        for (int rowIndex = 0; rowIndex < (glyphs.length + perRow - 1) / perRow; rowIndex++) {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = rowIndex * perRow; i < Math.min(glyphs.length, (rowIndex + 1) * perRow); i++) {
                Button b = iconButton(glyphs[i], descriptions[i], actions[i]);
                LayoutParams lp = new LayoutParams(0, dp(compact ? 34 : 38), 1);
                lp.leftMargin = dp(1); lp.rightMargin = dp(1);
                row.addView(b, lp);
                if (i <= 6) writeButtons.add(b);
            }
            toolbar.addView(row, new LayoutParams(-1, -2));
        }
        addView(toolbar, new LayoutParams(-1, -2));

        LinearLayout browser = new LinearLayout(activity);
        browser.setOrientation(HORIZONTAL);
        LayoutParams browserLp = new LayoutParams(-1, 0, 1f);
        browserLp.topMargin = dp(3);
        addView(browser, browserLp);

        LinearLayout devicePane = new LinearLayout(activity);
        devicePane.setOrientation(VERTICAL);
        devicePane.setBackgroundColor(0xffeaf0f7);
        browser.addView(devicePane, new LayoutParams(0, -1, compact ? 0.34f : 0.29f));
        TextView deviceHeading = text("局域网设备", compact ? 9 : 12, 0xff26364a, true);
        deviceHeading.setPadding(dp(4), dp(4), dp(2), dp(4));
        devicePane.addView(deviceHeading, new LayoutParams(-1, -2));
        ScrollView deviceScroll = new ScrollView(activity);
        deviceList = new LinearLayout(activity);
        deviceList.setOrientation(VERTICAL);
        deviceScroll.addView(deviceList);
        devicePane.addView(deviceScroll, new LayoutParams(-1, -1));

        LinearLayout remotePane = new LinearLayout(activity);
        remotePane.setOrientation(VERTICAL);
        LayoutParams remotePaneLp = new LayoutParams(0, -1, compact ? 0.66f : 0.71f);
        remotePaneLp.leftMargin = dp(3);
        browser.addView(remotePane, remotePaneLp);
        LinearLayout remoteHeader = new LinearLayout(activity);
        remoteHeader.setGravity(Gravity.CENTER_VERTICAL);
        remoteHeader.setBackgroundColor(0xffe8eef6);
        remoteTitle = text("选择左侧设备", compact ? 9 : 12, 0xff1e5da8, true);
        remoteTitle.setSingleLine(true);
        remoteTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        remoteHeader.addView(remoteTitle, new LayoutParams(0, -2, 1));
        disconnectButton = iconButton("⛓", "断开连接", this::disconnectRemote);
        remoteHeader.addView(disconnectButton, new LayoutParams(dp(compact ? 32 : 40), dp(compact ? 30 : 34)));
        disconnectButton.setVisibility(GONE);
        remotePane.addView(remoteHeader, new LayoutParams(-1, -2));

        ScrollView remoteScroll = new ScrollView(activity);
        remoteList = new LinearLayout(activity);
        remoteList.setOrientation(VERTICAL);
        remoteList.setBackgroundColor(Color.WHITE);
        remoteScroll.addView(remoteList);
        remotePane.addView(remoteScroll, new LayoutParams(-1, 0, 1f));

        treeUriText = prefs.getString("tree_uri", "");
        downloadTreeUriText = prefs.getString("download_tree_uri", "");
        refreshState();
        addEmpty(deviceList, "正在搜索设备…");
        addEmpty(remoteList, "从左侧选择一台设备");
        lastDiscoveryAt = 0;
        updateToolPermissions();
    }

    private Button iconButton(String glyph, String description, Runnable action) {
        Button b = button(glyph);
        b.setContentDescription(description);
        b.setTextSize(compact ? 16 : 18);
        b.setTextColor(0xff27384d);
        b.setBackgroundColor(0xfff8fbff);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void openSettings() {
        boolean active = LanShareService.isActive(activity);
        boolean writable = prefs.getBoolean("allow_changes", false);
        String[] options = {
                "选择本机共享目录",
                active ? "停止共享" : "开启共享",
                "手动连接设备",
                "设置下载文件夹",
                "共享权限：" + (writable ? "允许更改" : "只读（默认）")
        };
        new AlertDialog.Builder(activity).setTitle("文件共享设置").setItems(options, (d, which) -> {
            if (which == 0) chooseFolder();
            else if (which == 1) onShareButton();
            else if (which == 2) manualConnectDialog();
            else if (which == 3) chooseDownloadFolder();
            else if (which == 4) {
                String[] modes = {"只读（其他设备只能浏览和下载）", "允许更改（已配对设备可上传和修改）"};
                new AlertDialog.Builder(activity).setTitle("共享权限").setSingleChoiceItems(modes, writable ? 1 : 0, (dialog, selected) -> {
                    boolean next = selected == 1;
                    prefs.edit().putBoolean("allow_changes", next).apply();
                    refreshState();
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show();
            }
        }).setNegativeButton("关闭", null).show();
    }

    private void chooseDownloadFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 26 && !downloadTreeUriText.isEmpty()) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(downloadTreeUriText));
        try { activity.startActivityForResult(i, REQUEST_DOWNLOAD_TREE); }
        catch (Exception e) { Toast.makeText(activity, "无法打开下载文件夹选择器", Toast.LENGTH_LONG).show(); }
    }

    private void chooseImportFile() {
        if (selectedDevice == null || remoteToken.isEmpty()) { Toast.makeText(activity, "请先连接目标设备", Toast.LENGTH_SHORT).show(); return; }
        if (!remoteWritable) { Toast.makeText(activity, "对方共享为只读模式，无法导入文件", Toast.LENGTH_LONG).show(); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { activity.startActivityForResult(i, REQUEST_IMPORT_FILE); }
        catch (Exception e) { Toast.makeText(activity, "无法打开文件选择器", Toast.LENGTH_LONG).show(); }
    }

    private void focusSearch() { searchBox.requestFocus(); searchBox.setSelection(searchBox.length()); }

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
        lastDiscoveryAt = 0;
        refreshDevices();
    }
    public void pause() { handler.removeCallbacks(refreshRunnable); }
    public void destroy() { destroyed = true; cancelDownload.set(true); HttpURLConnection c = activeDownloadConnection; if (c != null) c.disconnect(); handler.removeCallbacksAndMessages(null); io.shutdownNow(); discoveryIo.shutdownNow(); transferIo.shutdownNow(); }

    private void chooseFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 26 && !treeUriText.isEmpty()) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(treeUriText));
        try { activity.startActivityForResult(i, REQUEST_TREE); }
        catch (Exception e) { Toast.makeText(activity, "没有可用的系统文件夹选择器", Toast.LENGTH_LONG).show(); }
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_TREE || requestCode == REQUEST_DOWNLOAD_TREE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try {
                    int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    activity.getContentResolver().takePersistableUriPermission(uri, flags);
                    if (requestCode == REQUEST_TREE) {
                        treeUriText = uri.toString();
                        prefs.edit().putString("tree_uri", treeUriText).apply();
                        refreshState();
                        if (pendingChoose) { pendingChoose = false; requestSharePermissions(); }
                    } else {
                        downloadTreeUriText = uri.toString();
                        prefs.edit().putString("download_tree_uri", downloadTreeUriText).apply();
                        Toast.makeText(activity, "默认下载文件夹已保存", Toast.LENGTH_SHORT).show();
                        if (pendingDownloadPath.length() > 0) downloadSelected();
                    }
                } catch (Exception e) { Toast.makeText(activity, "无法保存文件夹访问权限，请重新选择", Toast.LENGTH_LONG).show(); }
            } else if (requestCode == REQUEST_TREE) pendingChoose = false;
            return;
        }
        if (requestCode == REQUEST_IMPORT_FILE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try { activity.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                catch (Exception ignored) { }
                uploadToRemote(uri);
            }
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
            if (nearbyGranted) refreshDevices();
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
        boolean writable = prefs.getBoolean("allow_changes", false);
        String permission = writable ? "允许已配对设备上传和修改文件" : "只读：其他设备只能浏览和下载";
        new AlertDialog.Builder(activity).setTitle("确认开启手机文件共享")
                .setMessage("共享目录「" + folder + "」。局域网内设备必须输入本机显示的 6 位访问码才能连接。\n\n共享时长：" + duration + "。\n共享权限：" + permission + "。")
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
        boolean writable = prefs.getBoolean("allow_changes", false);
        if (active) {
            if (expires > 0) {
                long seconds = Math.max(0, (expires - System.currentTimeMillis()) / 1000);
                status.setText("● 手机共享已开启 · 剩余 " + (seconds / 60) + " 分 " + (seconds % 60) + " 秒");
            } else status.setText("● 手机共享已开启 · 不限时");
            codeLabel.setText("手机访问码：" + code + "  · TCP " + LanShareService.TCP_PORT);
        } else {
            status.setText("共享服务尚未开启 · 权限：" + (writable ? "允许更改" : "只读（默认）"));
            codeLabel.setText("访问码：—");
        }
        codeLabel.setText(active ? codeLabel.getText() : "权限：" + (writable ? "允许更改" : "只读") + " · 访问码：—");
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

    private void refreshDevices() {
        if (destroyed || discoveryRunning) return;
        if (Build.VERSION.SDK_INT >= 36 && activity.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED) {
            if (!pendingBrowse) {
                pendingBrowse = true;
                activity.requestPermissions(new String[]{"android.permission.NEARBY_WIFI_DEVICES"}, REQUEST_PERMISSIONS);
            }
            return;
        }
        discoveryRunning = true;
        lastDiscoveryAt = SystemClock.elapsedRealtime();
        discoveryIo.execute(() -> {
            List<RemoteDevice> found = discoverAllDevices();
            activity.runOnUiThread(() -> {
                discoveryRunning = false;
                if (destroyed) return;
                discoveredDevices.clear();
                for (RemoteDevice device : found) discoveredDevices.put(device.key(), device);
                renderDevices();
                if (found.isEmpty() && selectedDevice == null) {
                    remoteTitle.setText("未发现共享设备");
                    remoteList.removeAllViews();
                    addEmpty(remoteList, "请确认其他设备已开启共享，并连接同一局域网");
                }
            });
        });
    }

    private List<RemoteDevice> discoverAllDevices() {
        LinkedHashMap<String, RemoteDevice> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(200);
            byte[] request = "PCMONITOR_DISCOVER_V1".getBytes(StandardCharsets.UTF_8);
            LinkedHashMap<String, InetAddress> targets = new LinkedHashMap<>();
            targets.put("255.255.255.255", InetAddress.getByName("255.255.255.255"));
            java.util.HashSet<String> localAddresses = new java.util.HashSet<>();
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress address : ni.getInterfaceAddresses()) {
                    InetAddress local = address.getAddress();
                    if (local != null) localAddresses.add(local.getHostAddress());
                    if (address.getBroadcast() != null) targets.put(address.getBroadcast().getHostAddress(), address.getBroadcast());
                }
            }
            for (InetAddress target : targets.values())
                try { socket.send(new DatagramPacket(request, request.length, target, LanShareService.UDP_PORT)); } catch (Exception ignored) { }
            long until = SystemClock.elapsedRealtime() + 1800;
            while (SystemClock.elapsedRealtime() < until) {
                try {
                    byte[] buffer = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    String ip = packet.getAddress().getHostAddress();
                    if (localAddresses.contains(ip)) continue;
                    JSONObject json = new JSONObject(new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8));
                    String service = json.optString("service");
                    String name = json.optString("name", service.contains("ANDROID") ? "Android" : "Windows PC");
                    int port = json.optInt("port", service.contains("ANDROID") ? LanShareService.TCP_PORT : 8765);
                    if ("PCMONITOR_ANDROID_SHARE_V1".equals(service) && json.optBoolean("shareReady", false))
                        found.put("android|" + ip, new RemoteDevice(name, ip, port, true));
                    else if ("PCMONITOR_V1".equals(service) && json.optBoolean("shareReady", false))
                        found.put("windows|" + ip, new RemoteDevice(name, ip, port, false));
                } catch (java.net.SocketTimeoutException ignored) { }
                catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return new ArrayList<>(found.values());
    }

    private String savedToken(RemoteDevice device) {
        try {
            JSONObject all = new JSONObject(prefs.getString("connections", "{}"));
            JSONObject entry = all.optJSONObject(device.key());
            return entry == null ? "" : entry.optString("token", "");
        } catch (Exception ignored) { return ""; }
    }

    private void saveConnection(RemoteDevice device, String token) {
        try {
            JSONObject all = new JSONObject(prefs.getString("connections", "{}"));
            JSONObject entry = new JSONObject();
            entry.put("name", device.name); entry.put("ip", device.ip);
            entry.put("port", device.port); entry.put("android", device.android);
            entry.put("token", token);
            all.put(device.key(), entry);
            prefs.edit().putString("connections", all.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void forgetConnection(RemoteDevice device) {
        try {
            JSONObject all = new JSONObject(prefs.getString("connections", "{}"));
            all.remove(device.key());
            prefs.edit().putString("connections", all.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void renderDevices() {
        deviceList.removeAllViews();
        if (discoveredDevices.isEmpty()) {
            addEmpty(deviceList, "暂未发现共享设备");
            return;
        }
        for (RemoteDevice device : discoveredDevices.values()) {
            boolean selected = selectedDevice != null && selectedDevice.key().equals(device.key());
            boolean paired = !savedToken(device).isEmpty();
            String label = (device.android ? "📱 " : "🖥 ") + device.name + "\\n" + device.ip +
                    "\\n" + (selected ? "● 当前查看" : paired ? "● 已配对" : "○ 点击配对");
            addRow(deviceList, label, true, () -> selectDevice(device));
            View row = deviceList.getChildAt(deviceList.getChildCount() - 1);
            if (selected && row != null) row.setBackgroundColor(0xff24405b);
        }
    }

    private void selectDevice(RemoteDevice device) {
        remoteGeneration++;
        remoteLoading = false;
        selectedDevice = device;
        remoteHost = device.ip; remotePort = device.port; remoteAndroid = device.android;
        remotePath = ""; remoteParents.clear();
        String token = savedToken(device);
        renderDevices();
        if (!token.isEmpty()) {
            remoteToken = token;
            remoteTitle.setText((device.android ? "手机 · " : "电脑 · ") + device.name);
            disconnectButton.setVisibility(VISIBLE);
            loadRemote();
        } else {
            remoteToken = "";
            pairDeviceDialog(device);
        }
    }

    private void pairDeviceDialog(RemoteDevice device) {
        EditText pin = new EditText(activity);
        pin.setSingleLine(true);
        pin.setHint("对方显示的 6 位访问码");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        new AlertDialog.Builder(activity).setTitle("首次连接 · " + device.name)
                .setMessage((device.android ? "Android 手机：" : "Windows 电脑：") + device.ip + "\\n只需输入一次；双方主动断开后才需要重新配对。")
                .setView(pin).setPositiveButton("配对并连接", (d, w) -> {
                    String code = pin.getText().toString().trim();
                    if (!code.matches("[0-9]{6}")) {
                        Toast.makeText(activity, "请输入 6 位数字访问码", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    status.setText("正在配对 " + device.name + "…");
                    io.execute(() -> {
                        try {
                            String pairPath = device.android ? "/share/pair" : "/pair";
                            JSONObject response = requestJson(device.ip, device.port, pairPath, null, code, true);
                            String token = response.getString("token");
                            saveConnection(device, token);
                            activity.runOnUiThread(() -> {
                                if (destroyed) return;
                                selectedDevice = device;
                                remoteHost = device.ip; remotePort = device.port;
                                remoteAndroid = device.android; remoteToken = token;
                                remotePath = ""; remoteParents.clear();
                                disconnectButton.setVisibility(VISIBLE);
                                renderDevices(); loadRemote();
                            });
                        } catch (Exception e) {
                            activity.runOnUiThread(() -> status.setText("配对失败：" + e.getMessage()));
                        }
                    });
                }).setNegativeButton("取消", null).show();
    }

    private void manualConnectDialog() {
        new AlertDialog.Builder(activity).setTitle("手动连接类型")
                .setItems(new String[]{"Windows 电脑", "Android 手机"}, (d, which) -> {
                    EditText input = new EditText(activity);
                    input.setSingleLine(true); input.setHint("设备 IPv4 地址");
                    new AlertDialog.Builder(activity).setTitle("手动输入设备 IP").setView(input)
                            .setPositiveButton("继续", (a, b) -> {
                                String ip = input.getText().toString().trim();
                                RemoteDevice device = new RemoteDevice(which == 0 ? "Windows PC" : "Android", ip,
                                        which == 0 ? 8765 : LanShareService.TCP_PORT, which == 1);
                                selectDevice(device);
                            }).setNegativeButton("取消", null).show();
                }).setNegativeButton("取消", null).show();
    }

    private void disconnectRemote() {
        if (selectedDevice == null || remoteHost.isEmpty() || remoteToken.isEmpty()) return;
        final RemoteDevice device = selectedDevice;
        final String host = remoteHost, token = remoteToken;
        final int port = remotePort;
        remoteGeneration++;
        remoteLoading = false;
        io.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + "/share/disconnect").openConnection();
                c.setConnectTimeout(3000); c.setReadTimeout(3000);
                c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setFixedLengthStreamingMode(0);
                try (OutputStream out = c.getOutputStream()) { }
                int code = c.getResponseCode();
                c.disconnect();
                if (code != 200) throw new IOException("HTTP " + code);
            } catch (Exception ignored) { }
            forgetConnection(device);
            activity.runOnUiThread(() -> {
                if (destroyed) return;
                remoteToken = ""; remoteHost = ""; remotePath = ""; remoteParents.clear();
                selectedDevice = null;
                remoteTitle.setText("已断开连接");
                disconnectButton.setVisibility(GONE); remoteBackButton.setVisibility(GONE);
                remoteList.removeAllViews(); addEmpty(remoteList, "已主动断开；下次连接需要重新输入访问码");
                status.setText("已断开设备连接");
                renderDevices();
            });
        });
    }

    private void loadRemote() {
        if (remoteHost.isEmpty() || remoteToken.isEmpty() || remoteLoading) return;
        remoteLoading = true;
        final int requestGeneration = remoteGeneration;
        final String host = remoteHost, pathAtRequest = remotePath, token = remoteToken;
        final int port = remotePort;
        final boolean fromAndroid = remoteAndroid;
        remoteTitle.setText((fromAndroid ? "手机 · " : "电脑 · ") + (selectedDevice == null ? host : selectedDevice.name));
        remoteBackButton.setVisibility(remotePath.isEmpty() ? GONE : VISIBLE);
        disconnectButton.setVisibility(remoteToken.isEmpty() ? GONE : VISIBLE);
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
                if (requestGeneration != remoteGeneration) return;
                remoteLoading = false;
                if (destroyed) return;
                remoteList.removeAllViews();
                if (message != null) {
                    addEmpty(remoteList, "读取失败：" + message);
                    if (message.contains("HTTP 401") && selectedDevice != null) {
                        forgetConnection(selectedDevice);
                        remoteToken = "";
                        disconnectButton.setVisibility(GONE);
                        pairDeviceDialog(selectedDevice);
                    }
                    return;
                }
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
        final int port;
        final boolean android;
        RemoteDevice(String name, String ip, int port, boolean android) {
            this.name = name; this.ip = ip; this.port = port; this.android = android;
        }
        String key() { return (android ? "android|" : "windows|") + ip; }
    }
}