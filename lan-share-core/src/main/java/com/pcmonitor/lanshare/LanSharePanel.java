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
    private String searchQuery = "";
    private final Button downloadButton;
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
    private final ArrayDeque<String> remoteForwardPaths = new ArrayDeque<>();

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
        TextView heading = text("文件共享", compact ? 12 : 18, 0xff172334, true);
        fitHeader(heading, compact ? 12 : 18);
        titleRow.addView(heading, new LayoutParams(0, -1, 1.05f));

        status = text("共享服务尚未开启", 12, 0xff65758a, false);
        folderLabel = text("共享目录：尚未选择", 12, 0xff34445a, false);
        LinearLayout nav = new LinearLayout(activity);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        navBackButton = iconButton("‹", "返回", () -> navigateHistory(-1));
        navForwardButton = iconButton("›", "前进", () -> navigateHistory(1));
        navUpButton = iconButton("↑", "上一级", this::navigateUp);
        refreshDevicesButton = iconButton("↻", "刷新", () -> {
            lastDiscoveryAt = 0;
            refreshDevices();
            loadRemote();
        });
        for (Button b : new Button[]{navBackButton, navForwardButton, navUpButton, refreshDevicesButton})
            nav.addView(b, new LayoutParams(0, -1, 1));
        titleRow.addView(nav, new LayoutParams(0, -1, 1.9f));
        navBackButton.setEnabled(false);
        navForwardButton.setEnabled(false);
        navUpButton.setEnabled(false);

        storageLabel = text("剩余：—", compact ? 9 : 12, 0xff087e75, true);
        fitHeader(storageLabel, compact ? 9 : 12);
        titleRow.addView(storageLabel, new LayoutParams(0, -1, 1.15f));
        codeLabel = text("访问码：—", compact ? 9 : 12, 0xff9a6410, true);
        fitHeader(codeLabel, compact ? 9 : 12);
        titleRow.addView(codeLabel, new LayoutParams(0, -1, 1.25f));
        settingsButton = iconButton("⚙", "设置", this::openSettings);
        titleRow.addView(settingsButton, new LayoutParams(dp(compact ? 26 : 36), -1));
        addView(titleRow, new LayoutParams(-1, dp(compact ? 32 : 42)));

        LinearLayout transferRow = new LinearLayout(activity);
        transferRow.setGravity(Gravity.CENTER_VERTICAL);
        transferStatus = text("", compact ? 8 : 10, 0xff34445a, true);
        transferRow.addView(transferStatus, new LayoutParams(0, -2, 1));
        cancelDownloadButton = button("中止");
        cancelDownloadButton.setTextSize(compact ? 9 : 11);
        cancelDownloadButton.setVisibility(GONE);
        cancelDownloadButton.setOnClickListener(v -> abortDownload());
        transferRow.addView(cancelDownloadButton, new LayoutParams(-2, dp(compact ? 28 : 32)));
        transferRow.setVisibility(GONE);
        transferStatus.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {
                transferRow.setVisibility(s.length() == 0 ? GONE : VISIBLE);
            }
            public void afterTextChanged(Editable e) {}
        });
        addView(transferRow, new LayoutParams(-1, -2));
        transferProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        transferProgress.setVisibility(GONE);

        toolbar = new LinearLayout(activity);
        toolbar.setOrientation(HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(0, dp(2), 0, dp(2));
        String[] glyphs = {"＋", "✂", "▢", "▣", "✎", "⌫", "↑", "↓", "⌕"};
        String[] descriptions = {"新建", "剪切", "复制", "粘贴", "重命名", "删除", "导入", "下载", "搜索"};
        Runnable[] actions = {
            this::createRemoteFolder, () -> setClipboard("move"), () -> setClipboard("copy"),
            this::pasteRemoteItem, this::renameRemoteItem, this::deleteRemoteItem,
            this::chooseImportFile, this::downloadSelected, this::focusSearch
        };
        Button download = null;
        for (int i = 0; i < glyphs.length; i++) {
            Button button = iconButton(glyphs[i], descriptions[i], actions[i]);
            LayoutParams lp = new LayoutParams(0, dp(compact ? 30 : 38), 1);
            toolbar.addView(button, lp);
            if (i <= 6) writeButtons.add(button);
            if (i == 7) download = button;
        }
        downloadButton = download;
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

    private void fitHeader(TextView view, int maxSp) {
        view.setSingleLine(true);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        view.setAutoSizeTextTypeUniformWithConfiguration(6, maxSp, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
    }

    private Button iconButton(String glyph, String description, Runnable action) {
        Button b = new Button(activity) {
            final android.graphics.Paint p = new android.graphics.Paint(3);
            void line(android.graphics.Canvas c, float x, float y, float x2, float y2) {
                c.drawLine(x, y, x2, y2, p);
            }
            void arrow(android.graphics.Canvas c, boolean up) {
                float y = up ? 4 : 20, z = up ? 10 : 14;
                line(c, 12, 4, 12, 20); line(c, 6, z, 12, y); line(c, 12, y, 18, z);
            }
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                float size = Math.min(dp(compact ? 15 : 19), Math.min(getWidth(), getHeight()) * .70f);
                if (size <= 0) return;
                canvas.save();
                canvas.translate((getWidth()-size)/2, (getHeight()-size)/2);
                canvas.scale(size/24f, size/24f);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeWidth(1.8f); p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                p.setColor(isEnabled() ? 0xff27384d : 0xffa1aab6);
                switch (description) {
                    case "返回": line(canvas,15,5,8,12); line(canvas,8,12,15,19); break;
                    case "前进": line(canvas,9,5,16,12); line(canvas,16,12,9,19); break;
                    case "上一级": case "导入": arrow(canvas,true); if(description.equals("导入"))line(canvas,5,21,19,21); break;
                    case "下载": arrow(canvas,false); line(canvas,5,22,19,22); break;
                    case "刷新": canvas.drawArc(4,4,20,20,-35,300,false,p); line(canvas,20,4,20,10); line(canvas,20,10,14,10); break;
                    case "新建": line(canvas,4,12,20,12); line(canvas,12,4,12,20); break;
                    case "剪切": canvas.drawCircle(6,6,3,p); canvas.drawCircle(6,18,3,p); line(canvas,8,8,21,20); line(canvas,8,16,21,4); break;
                    case "复制": canvas.drawRoundRect(3,3,16,16,2,2,p); canvas.drawRoundRect(8,8,21,21,2,2,p); break;
                    case "粘贴": canvas.drawRoundRect(4,5,20,22,2,2,p); canvas.drawRoundRect(8,2,16,7,1,1,p); break;
                    case "重命名": line(canvas,4,17,16,5); line(canvas,16,5,20,9); line(canvas,20,9,8,21); line(canvas,8,21,3,22); line(canvas,3,22,4,17); break;
                    case "删除": line(canvas,3,6,21,6); line(canvas,9,3,15,3); canvas.drawRoundRect(6,6,18,22,1,1,p); line(canvas,10,10,10,18); line(canvas,14,10,14,18); break;
                    case "搜索": canvas.drawCircle(10,10,6.5f,p); line(canvas,15,15,21,21); break;
                    case "断开连接": canvas.drawRoundRect(3,4,11,13,3,3,p); canvas.drawRoundRect(13,11,21,20,3,3,p); line(canvas,3,21,21,3); break;
                    case "设置":
                        canvas.drawCircle(12,12,6.5f,p); canvas.drawCircle(12,12,2.7f,p);
                        for(int i=0;i<8;i++){canvas.save();canvas.rotate(i*45,12,12);line(canvas,12,2,12,5);canvas.restore();}
                        break;
                }
                canvas.restore();
            }
        };
        b.setText("");
        b.setContentDescription(description);
        b.setTooltipText(description);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(0,0,0,0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x220b5fa5),
            new android.graphics.drawable.ColorDrawable(0xfff4f7fb), null));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void openSettings() {
        boolean active = LanShareService.isActive(activity);
        boolean writable = prefs.getBoolean("allow_changes", false);
        long remaining = Math.max(0, (LanShareService.expiresAt(activity) - System.currentTimeMillis()) / 1000);
        String serviceState = !active ? "共享服务尚未开启（点击开启）" :
            LanShareService.expiresAt(activity) > 0 ? "共享服务已开启 · 剩余 " + (remaining / 60) + " 分 " + (remaining % 60) + " 秒（点击停止）" :
            "共享服务已开启 · 不限时（点击停止）";
        String[] options = {
                "共享目录：" + (treeUriText.isEmpty() ? "尚未选择" : folderName(Uri.parse(treeUriText))) + "（点击修改）",
                serviceState,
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

    private void focusSearch() {
        EditText input = new EditText(activity);
        input.setSingleLine(true); input.setHint("搜索当前目录"); input.setText(searchQuery);
        input.setSelection(input.length());
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("搜索当前目录").setView(input)
            .setPositiveButton("搜索", (d,w) -> { searchQuery = input.getText().toString().trim(); renderRemoteItems(); })
            .setNeutralButton("清除搜索", (d,w) -> { searchQuery = ""; renderRemoteItems(); })
            .setNegativeButton("取消", null).create();
        input.requestFocus(); dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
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
            codeLabel.setText("访问码：" + code);
        } else {
            status.setText("共享服务尚未开启 · 权限：" + (writable ? "允许更改" : "只读（默认）"));
            codeLabel.setText("访问码：—");
        }
        try {
            StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath());
            storageLabel.setText("剩余：" + android.text.format.Formatter.formatFileSize(activity, stat.getAvailableBytes()));
        } catch (Exception e) { storageLabel.setText("剩余：暂不可读取"); }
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
            String label = (device.android ? "📱 " : "🖥 ") + device.name + "\n" + device.ip +
                    "\n" + (selected ? "● 当前查看" : paired ? "● 已配对" : "○ 点击配对");
            addRow(deviceList, label, true, () -> selectDevice(device));
            View row = deviceList.getChildAt(deviceList.getChildCount() - 1);
            if (row instanceof TextView) ((TextView) row).setTextColor(paired ? 0xff1769bd : 0xff202b39);
            if (selected && row != null) row.setBackgroundColor(0xffd8eaff);
        }
    }

    private void selectDevice(RemoteDevice device) {
        if (selectedDevice == null || !device.ip.equals(selectedDevice.ip) || device.port != selectedDevice.port) {
            clipboardOperation = ""; clipboardPath = ""; clipboardParent = ""; clipboardName = "";
        }
        remoteGeneration++;
        remoteLoading = false;
        selectedDevice = device;
        remoteHost = device.ip; remotePort = device.port; remoteAndroid = device.android;
        remotePath = ""; remoteParents.clear(); remoteForwardPaths.clear(); remoteItems.clear(); selectedRemoteItem = null; remoteWritable = false; searchQuery = "";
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
                                remotePath = ""; remoteParents.clear(); remoteForwardPaths.clear();
                                disconnectButton.setVisibility(VISIBLE);
                                renderDevices(); loadRemote();
                            });
                        } catch (Exception e) {
                            activity.runOnUiThread(() -> Toast.makeText(activity, "配对失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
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
                HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + "/share/disconnect").openConnection(java.net.Proxy.NO_PROXY);
                c.setConnectTimeout(3000); c.setReadTimeout(3000);
                c.setInstanceFollowRedirects(false); c.setRequestMethod("POST"); c.setDoOutput(true);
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
                remoteToken = ""; remoteHost = ""; remotePath = ""; remoteParents.clear(); remoteForwardPaths.clear(); remoteItems.clear(); selectedRemoteItem = null; remoteWritable = false;
                selectedDevice = null;
                remoteTitle.setText("已断开连接");
                disconnectButton.setVisibility(GONE); navUpButton.setEnabled(false); navBackButton.setEnabled(false); navForwardButton.setEnabled(false);
                remoteList.removeAllViews(); addEmpty(remoteList, "已主动断开；下次连接需要重新输入访问码");
                status.setText("已断开设备连接");
                renderDevices();
            });
        });
    }

    private void navigateHistory(int direction) {
        if (direction < 0) { navigateUp(); return; }
        if (remoteForwardPaths.isEmpty()) return;
        remoteParents.push(remotePath);
        remotePath = remoteForwardPaths.pop();
        loadRemote();
    }

    private void navigateUp() {
        if (remotePath.isEmpty()) return;
        remoteForwardPaths.push(remotePath);
        if (!remoteParents.isEmpty()) remotePath = remoteParents.pop();
        else if (!remoteAndroid) {
            int slash = remotePath.lastIndexOf('/');
            remotePath = slash < 0 ? "" : remotePath.substring(0, slash);
        } else remotePath = "";
        loadRemote();
    }

    private void openRemoteDirectory(RemoteItem item) {
        if (!item.isDirectory) return;
        remoteParents.push(remotePath);
        remoteForwardPaths.clear();
        remotePath = item.path;
        loadRemote();
    }

    private void loadRemote() {
        if (remoteHost.isEmpty() || remoteToken.isEmpty() || remoteLoading) return;
        remoteLoading = true;
        final int requestGeneration = remoteGeneration;
        final String host = remoteHost, pathAtRequest = remotePath, token = remoteToken;
        final int port = remotePort;
        final boolean fromAndroid = remoteAndroid;
        remoteTitle.setText((fromAndroid ? "手机 · " : "电脑 · ") + (selectedDevice == null ? host : selectedDevice.name));
        navUpButton.setEnabled(!remotePath.isEmpty());
        navBackButton.setEnabled(!remoteParents.isEmpty());
        navForwardButton.setEnabled(!remoteForwardPaths.isEmpty());
        disconnectButton.setVisibility(VISIBLE);
        remoteList.removeAllViews(); addEmpty(remoteList, "正在读取目录…");
        io.execute(() -> {
            JSONObject result = null, info = null; String error = null;
            try {
                info = requestJson(host, port, "/share/info", token, null, false);
                if (!info.optBoolean("ready", false)) throw new Exception(fromAndroid ? "手机共享已停止" : "Windows 尚未选择共享目录");
                String query = fromAndroid
                        ? (pathAtRequest.isEmpty() ? "" : "?doc=" + URLEncoder.encode(pathAtRequest, "UTF-8"))
                        : "?path=" + URLEncoder.encode(pathAtRequest, "UTF-8");
                result = requestJson(host, port, "/share/list" + query, token, null, false);
            } catch (Exception e) { error = e.getMessage(); }
            final JSONObject snapshot = result, infoSnapshot = info; final String message = error;
            activity.runOnUiThread(() -> {
                if (requestGeneration != remoteGeneration) return;
                remoteLoading = false;
                if (destroyed) return;
                if (message != null) {
                    remoteList.removeAllViews(); addEmpty(remoteList, "读取失败：" + message);
                    if (message.contains("HTTP 401") && selectedDevice != null) {
                        forgetConnection(selectedDevice);
                        remoteToken = "";
                        disconnectButton.setVisibility(GONE);
                        pairDeviceDialog(selectedDevice);
                    }
                    updateToolPermissions();
                    return;
                }
                remoteWritable = infoSnapshot != null && infoSnapshot.optBoolean("writable", false);
                remoteItems.clear();
                JSONArray items = snapshot == null ? null : snapshot.optJSONArray("items");
                if (items != null) for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i); if (item == null) continue;
                    String name = item.optString("name", "未命名文件");
                    boolean directory = item.optBoolean("isDirectory", false);
                    String itemPath = fromAndroid ? item.optString("doc", "") : item.optString("path", "");
                    long size = item.optLong("size", 0L);
                    long modified = item.optLong("lastModified", 0L);
                    remoteItems.add(new RemoteItem(name, itemPath, directory, size, modified));
                }
                selectedRemoteItem = null;
                renderRemoteItems();
                updateToolPermissions();
                status.setText((fromAndroid ? "已连接手机共享：" : "已连接 Windows 文件共享：") + host +
                        " · " + (remoteWritable ? "允许更改" : "只读"));
            });
        });
    }

    private void renderRemoteItems() {
        remoteList.removeAllViews();
        remoteRows.clear();
        String query = searchQuery.toLowerCase(Locale.ROOT);
        int shown = 0;
        for (RemoteItem item : remoteItems) {
            if (!query.isEmpty() && !item.name.toLowerCase(Locale.ROOT).contains(query)) continue;
            String key = item.path;
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(VERTICAL);
            row.setPadding(dp(5), dp(compact ? 4 : 7), dp(4), dp(compact ? 4 : 7));
            row.setBackgroundColor(selectedRemoteItem != null && selectedRemoteItem.path.equals(key) ? 0xffd8eaff : Color.WHITE);
            TextView name = text((item.isDirectory ? "📁  " : "📄  ") + item.name, compact ? 9 : 12, 0xff172334, true);
            name.setMaxLines(1); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LayoutParams(-1, -2));
            String meta = item.isDirectory ? "文件夹" : "文件 · " + android.text.format.Formatter.formatFileSize(activity, item.size);
            if (item.lastModified > 0) meta += " · " + new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new java.util.Date(item.lastModified));
            TextView detail = text(meta, compact ? 7 : 9, 0xff6d7b8c, false);
            row.addView(detail, new LayoutParams(-1, -2));
            LayoutParams lp = new LayoutParams(-1, -2); lp.bottomMargin = dp(1);
            remoteList.addView(row, lp);
            remoteRows.put(key, row);
            row.setOnClickListener(v -> {
                long now = SystemClock.uptimeMillis();
                boolean doubleTap = key.equals(lastTappedItem) && now - lastTappedAt <= 420;
                selectedRemoteItem = item;
                lastTappedItem = key; lastTappedAt = now;
                for (Map.Entry<String, View> entry : remoteRows.entrySet())
                    entry.getValue().setBackgroundColor(entry.getKey().equals(key) ? 0xffd8eaff : Color.WHITE);
                updateToolPermissions();
                if (doubleTap && item.isDirectory) {
                    lastTappedItem = "";
                    openRemoteDirectory(item);
                }
            });
            shown++;
        }
        if (shown == 0) addEmpty(remoteList, query.isEmpty() ? "此目录为空" : "没有匹配的文件");
    }

    private void updateToolPermissions() {
        boolean connected = !remoteToken.isEmpty() && selectedDevice != null;
        for (Button b : writeButtons) b.setEnabled(connected && remoteWritable);
        boolean fileSelected = selectedRemoteItem != null && !selectedRemoteItem.isDirectory;
        if (downloadButton != null) downloadButton.setEnabled(connected && fileSelected);
        navBackButton.setEnabled(!remoteParents.isEmpty());
        navForwardButton.setEnabled(!remoteForwardPaths.isEmpty());
        navUpButton.setEnabled(!remotePath.isEmpty());
    }

    private void createRemoteFolder() {
        if (!remoteWritable || selectedDevice == null) return;
        EditText input = new EditText(activity); input.setSingleLine(true); input.setHint("文件夹名称");
        new AlertDialog.Builder(activity).setTitle("新建文件夹").setView(input)
                .setPositiveButton("创建", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || name.indexOf((char) 92) >= 0) { Toast.makeText(activity, "文件夹名称无效", Toast.LENGTH_SHORT).show(); return; }
                    JSONObject body = new JSONObject();
                    try {
                        body.put("op", "mkdir");
                        if (remoteAndroid) body.put("parent", remotePath); else body.put("path", remotePath);
                        body.put("name", name);
                    } catch (Exception ignored) { }
                    runRemoteOperation(body, "已创建文件夹");
                }).setNegativeButton("取消", null).show();
    }

    private void setClipboard(String operation) {
        if (!remoteWritable || selectedRemoteItem == null) return;
        clipboardOperation = operation;
        clipboardPath = selectedRemoteItem.path;
        clipboardParent = remotePath;
        clipboardName = selectedRemoteItem.name;
        Toast.makeText(activity, (operation.equals("move") ? "已剪切：" : "已复制：") + clipboardName, Toast.LENGTH_SHORT).show();
    }

    private void pasteRemoteItem() {
        if (!remoteWritable || clipboardOperation.isEmpty() || selectedDevice == null) return;
        JSONObject body = new JSONObject();
        try {
            body.put("op", clipboardOperation);
            if (remoteAndroid) {
                body.put("doc", clipboardPath);
                body.put("sourceParent", clipboardParent);
                body.put("destination", remotePath);
            } else {
                body.put("path", clipboardPath);
                body.put("destination", remotePath);
            }
        } catch (Exception ignored) { }
        final String operation = clipboardOperation, source = clipboardPath;
        runRemoteOperation(body, operation.equals("move") ? "已移动" : "已复制", () -> {
            if (operation.equals("move") && operation.equals(clipboardOperation) && source.equals(clipboardPath)) {
                clipboardOperation = ""; clipboardPath = ""; clipboardParent = ""; clipboardName = "";
            }
        });
    }

    private void renameRemoteItem() {
        if (!remoteWritable || selectedRemoteItem == null) return;
        EditText input = new EditText(activity); input.setSingleLine(true); input.setText(selectedRemoteItem.name);
        new AlertDialog.Builder(activity).setTitle("重命名").setView(input)
                .setPositiveButton("确定", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || name.indexOf((char) 92) >= 0) return;
                    JSONObject body = new JSONObject();
                    try { body.put("op", "rename"); body.put(remoteAndroid ? "doc" : "path", selectedRemoteItem.path); body.put("name", name); }
                    catch (Exception ignored) { }
                    runRemoteOperation(body, "已重命名");
                }).setNegativeButton("取消", null).show();
    }

    private void deleteRemoteItem() {
        if (!remoteWritable || selectedRemoteItem == null) return;
        RemoteItem item = selectedRemoteItem;
        new AlertDialog.Builder(activity).setTitle("删除确认")
                .setMessage("确定删除「" + item.name + "」吗？此操作无法撤销。")
                .setPositiveButton("删除", (d, w) -> {
                    JSONObject body = new JSONObject();
                    try { body.put("op", "delete"); body.put(remoteAndroid ? "doc" : "path", item.path); }
                    catch (Exception ignored) { }
                    runRemoteOperation(body, "已删除");
                }).setNegativeButton("取消", null).show();
    }

    private void runRemoteOperation(JSONObject body, String success) {
        runRemoteOperation(body, success, null);
    }

    private void runRemoteOperation(JSONObject body, String success, Runnable onSuccess) {
        if (selectedDevice == null || remoteToken.isEmpty()) return;
        final String host = remoteHost, token = remoteToken;
        final int port = remotePort, generation = remoteGeneration;
        io.execute(() -> {
            String error = null;
            try {
                JSONObject result = requestJsonPost(host, port, "/share/ops", token, body);
                if (!result.optBoolean("ok", false)) throw new IOException("对方未确认操作成功");
            } catch (Exception e) { error = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final String message = error;
            activity.runOnUiThread(() -> {
                if (destroyed || generation != remoteGeneration) return;
                if (message != null) Toast.makeText(activity, "操作失败：" + message, Toast.LENGTH_LONG).show();
                else {
                    if (onSuccess != null) onSuccess.run();
                    Toast.makeText(activity, success, Toast.LENGTH_SHORT).show();
                }
                loadRemote();
            });
        });
    }

    private void downloadSelected() {
        if (selectedRemoteItem == null || selectedRemoteItem.isDirectory) {
            Toast.makeText(activity, "请先单击选中一个文件", Toast.LENGTH_SHORT).show(); return;
        }
        if (downloadTreeUriText.isEmpty()) {
            pendingDownloadPath = selectedRemoteItem.path;
            pendingDownloadName = selectedRemoteItem.name;
            pendingDownloadSize = selectedRemoteItem.size;
            chooseDownloadFolder();
            return;
        }
        startDownloadToDefaultFolder();
    }

    private void startDownloadToDefaultFolder() {
        if (selectedRemoteItem == null || selectedRemoteItem.isDirectory || selectedDevice == null || remoteToken.isEmpty()) return;
        final RemoteItem item = selectedRemoteItem;
        final String host = remoteHost, token = remoteToken, treeText = downloadTreeUriText;
        final int port = remotePort;
        final boolean fromAndroid = remoteAndroid;
        cancelDownload.set(false);
        cancelDownloadButton.setEnabled(true);
        cancelDownloadButton.setText("中止");
        cancelDownloadButton.setVisibility(VISIBLE);
        transferStatus.setText("0B/" + formatCompactSize(item.size) + " · 0B/s");
        transferIo.execute(() -> {
            String error = null;
            long transferred = 0L, lastBytes = 0L, lastAt = SystemClock.elapsedRealtime();
            Uri partial = null;
            HttpURLConnection connection = null;
            try {
                Uri tree = Uri.parse(treeText);
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
                String tempName = item.name + ".pcmonitor-" + System.currentTimeMillis() + ".part";
                partial = DocumentsContract.createDocument(activity.getContentResolver(), parent, "application/octet-stream", tempName);
                if (partial == null) throw new IOException("无法在默认下载文件夹创建文件");
                activePartialDownloadUri = partial;
                String query = (fromAndroid ? "?doc=" : "?path=") + URLEncoder.encode(item.path, "UTF-8");
                connection = (HttpURLConnection) new URL("http://" + host + ":" + port + "/share/download" + query).openConnection(java.net.Proxy.NO_PROXY);
                activeDownloadConnection = connection;
                connection.setConnectTimeout(8000); connection.setReadTimeout(60_000);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                int code = connection.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                long total = connection.getContentLengthLong() > 0 ? connection.getContentLengthLong() : item.size;
                try (InputStream in = connection.getInputStream();
                     OutputStream out = activity.getContentResolver().openOutputStream(partial, "w")) {
                    if (out == null) throw new IOException("无法写入默认下载文件夹");
                    byte[] buffer = new byte[64 * 1024]; int n;
                    while ((n = in.read(buffer)) != -1) {
                        if (cancelDownload.get()) throw new IOException("download_aborted");
                        if (n <= 0) continue;
                        out.write(buffer, 0, n); transferred += n;
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastAt >= 300) {
                            long speed = (transferred - lastBytes) * 1000L / Math.max(1L, now - lastAt);
                            String line = formatCompactSize(transferred) + "/" + formatCompactSize(total) + " · " + formatCompactSize(speed) + "/s";
                            activity.runOnUiThread(() -> transferStatus.setText(line));
                            lastAt = now; lastBytes = transferred;
                        }
                    }
                    out.flush();
                }
                if (cancelDownload.get()) throw new IOException("download_aborted");
                String finalName = uniqueDownloadName(tree, item.name);
                Uri renamed = DocumentsContract.renameDocument(activity.getContentResolver(), partial, finalName);
                if (renamed == null) throw new IOException("无法完成文件重命名");
                partial = null;
            } catch (Exception e) {
                error = cancelDownload.get() || "download_aborted".equals(e.getMessage()) ? "download_aborted" : e.getMessage();
            } finally {
                if (connection != null) connection.disconnect();
                activeDownloadConnection = null;
                if (partial != null) try { DocumentsContract.deleteDocument(activity.getContentResolver(), partial); } catch (Exception ignored) { }
                activePartialDownloadUri = null;
            }
            final String message = error;
            final long done = transferred;
            activity.runOnUiThread(() -> {
                cancelDownloadButton.setVisibility(GONE);
                if (message == null) {
                    transferStatus.setText(formatCompactSize(done) + "/" + formatCompactSize(item.size) + " · 完成");
                    status.setText("下载完成：" + item.name);
                } else if (message.equals("download_aborted")) {
                    transferStatus.setText("下载已中止");
                    status.setText("已中止下载并删除未完成文件");
                } else {
                    transferStatus.setText("下载失败：" + message);
                    status.setText("下载失败：" + message);
                }
            });
        });
    }

    private String uniqueDownloadName(Uri tree, String requested) throws Exception {
        ArrayList<String> names = new ArrayList<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (android.database.Cursor c = activity.getContentResolver().query(children,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) while (c.moveToNext()) names.add(c.getString(0));
        }
        if (!names.contains(requested)) return requested;
        int dot = requested.lastIndexOf('.');
        String base = dot > 0 ? requested.substring(0, dot) : requested;
        String ext = dot > 0 ? requested.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            String candidate = base + " (" + i + ")" + ext;
            if (!names.contains(candidate)) return candidate;
        }
        throw new IOException("下载目录中同名文件过多");
    }

    private void abortDownload() {
        cancelDownload.set(true);
        HttpURLConnection c = activeDownloadConnection;
        if (c != null) c.disconnect();
        cancelDownloadButton.setEnabled(false);
        cancelDownloadButton.setText("停止中");
    }

    private void uploadToRemote(Uri uri) {
        if (selectedDevice == null || remoteToken.isEmpty() || !remoteWritable) return;
        String name = "upload.bin"; long size = -1;
        try (android.database.Cursor c = activity.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (Exception ignored) { }
        if (size < 0) { Toast.makeText(activity, "无法读取文件大小，暂不支持导入该文件", Toast.LENGTH_LONG).show(); return; }
        final String fileName = name, host = remoteHost, token = remoteToken, parentPath = remotePath;
        final long fileSize = size; final int port = remotePort; final boolean toAndroid = remoteAndroid;
        transferStatus.setText("0B/" + formatCompactSize(fileSize) + " · 0B/s");
        transferIo.execute(() -> {
            String error = null; long sent = 0, lastBytes = 0, lastAt = SystemClock.elapsedRealtime();
            HttpURLConnection c = null;
            try {
                String query = (toAndroid ? "?doc=" : "?path=") + URLEncoder.encode(parentPath, "UTF-8") + "&name=" + URLEncoder.encode(fileName, "UTF-8");
                c = (HttpURLConnection) new URL("http://" + host + ":" + port + "/share/upload" + query).openConnection(java.net.Proxy.NO_PROXY);
                c.setConnectTimeout(8000); c.setReadTimeout(60_000); c.setInstanceFollowRedirects(false); c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setFixedLengthStreamingMode(fileSize); c.setRequestProperty("Authorization", "Bearer " + token);
                c.setRequestProperty("Content-Type", "application/octet-stream");
                try (InputStream in = activity.getContentResolver().openInputStream(uri); OutputStream out = c.getOutputStream()) {
                    if (in == null) throw new IOException("无法读取本地文件");
                    byte[] buffer = new byte[64 * 1024]; int n;
                    while ((n = in.read(buffer)) != -1) {
                        if (n <= 0) continue;
                        out.write(buffer, 0, n); sent += n;
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastAt >= 300) {
                            long speed = (sent - lastBytes) * 1000L / Math.max(1L, now - lastAt);
                            String line = formatCompactSize(sent) + "/" + formatCompactSize(fileSize) + " · " + formatCompactSize(speed) + "/s";
                            activity.runOnUiThread(() -> transferStatus.setText(line));
                            lastAt = now; lastBytes = sent;
                        }
                    }
                }
                int code = c.getResponseCode();
                if (code != 201 && code != 200) throw new IOException("HTTP " + code);
            } catch (Exception e) { error = e.getMessage(); }
            finally { if (c != null) c.disconnect(); }
            final String message = error;
            activity.runOnUiThread(() -> {
                if (message != null) transferStatus.setText("导入失败：" + message);
                else { transferStatus.setText(formatCompactSize(fileSize) + "/" + formatCompactSize(fileSize) + " · 完成"); loadRemote(); }
            });
        });
    }

    private void importLocalFile() {
        chooseImportFile();
    }

    private String formatCompactSize(long bytes) {
        if (bytes < 0) return "—";
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes; int index = 0;
        while (value >= 1024 && index < units.length - 1) { value /= 1024; index++; }
        return index == 0 ? bytes + "B" : String.format(Locale.US, "%.1f%s", value, units[index]);
    }

    private void addEmpty(LinearLayout parent, String message) {
        TextView t = text(message, compact ? 10 : 12, 0xff8294a7, false);
        t.setPadding(dp(6), dp(6), dp(6), dp(6)); parent.addView(t, new LayoutParams(-1, -2));
    }

    private void addRow(LinearLayout parent, String label, boolean clickable, Runnable action) {
        TextView row = text(label, compact ? 10 : 12, 0xff26364a, false);
        row.setPadding(dp(7), dp(compact ? 4 : 7), dp(7), dp(compact ? 4 : 7));
        row.setBackgroundColor(0xfff7f9fc);
        LayoutParams lp = new LayoutParams(-1, -2); lp.bottomMargin = dp(2); parent.addView(row, lp);
        if (clickable && action != null) { row.setClickable(true); row.setOnClickListener(v -> action.run()); }
    }

    private JSONObject requestJsonPost(String host, int port, String path, String token, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection(java.net.Proxy.NO_PROXY);
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        c.setConnectTimeout(5000); c.setReadTimeout(600_000); c.setUseCaches(false);
        c.setInstanceFollowRedirects(false); c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(bytes.length);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setRequestProperty("Authorization", "Bearer " + token);
        try {
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            int code = c.getResponseCode();
            InputStream response = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = "";
            if (response != null) try (InputStream in = response; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] b = new byte[4096]; int n;
                while ((n = in.read(b)) != -1) { if (out.size() + n > 1_000_000) throw new IOException("响应过大"); out.write(b, 0, n); }
                text = out.toString("UTF-8");
            }
            if (code < 200 || code >= 300) {
                String error = "HTTP " + code;
                try { error = new JSONObject(text).optString("error", error); } catch (Exception ignored) { }
                throw new IOException(error);
            }
            return text.isEmpty() ? new JSONObject() : new JSONObject(text);
        } finally { c.disconnect(); }
    }

    private JSONObject requestJson(String host, int port, String path, String token, String pin, boolean post) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection(java.net.Proxy.NO_PROXY);
        c.setConnectTimeout(5000); c.setReadTimeout(10_000); c.setUseCaches(false); c.setInstanceFollowRedirects(false);
        try {
            if (post) { c.setInstanceFollowRedirects(false); c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(0); c.setRequestProperty("X-Pair-Code", pin); try (OutputStream out = c.getOutputStream()) { } }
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

    private static final class RemoteItem {
        final String name, path;
        final boolean isDirectory;
        final long size, lastModified;
        RemoteItem(String name, String path, boolean isDirectory, long size, long lastModified) {
            this.name = name; this.path = path; this.isDirectory = isDirectory; this.size = size; this.lastModified = lastModified;
        }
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