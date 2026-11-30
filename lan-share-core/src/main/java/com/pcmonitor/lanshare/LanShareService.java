package com.pcmonitor.lanshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.security.SecureRandom;
import java.util.Locale;

public final class LanShareService extends Service {
    public static final String PREFS = "lan_share";
    public static final String ACTION_START = "com.pcmonitor.lanshare.START";
    public static final String ACTION_STOP = "com.pcmonitor.lanshare.STOP";
    public static final String EXTRA_TREE_URI = "tree_uri";
    public static final String EXTRA_DURATION_MINUTES = "duration_minutes";
    public static final String ACTION_STATE = "com.pcmonitor.lanshare.STATE";
    public static final int TCP_PORT = 8767;
    public static final int UDP_PORT = 8766;
    private static final int NOTIFICATION_ID = 8767;
    private static final String CHANNEL_ID = "lan_share_active";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LanShareServer server;
    private Runnable expiry;

    public static void start(Context context, Uri treeUri, int durationMinutes) {
        Intent i = new Intent(context, LanShareService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_TREE_URI, treeUri.toString());
        i.putExtra(EXTRA_DURATION_MINUTES, durationMinutes);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
        else context.startService(i);
    }

    public static void stop(Context context) {
        Intent i = new Intent(context, LanShareService.class);
        i.setAction(ACTION_STOP);
        context.startService(i);
    }

    public static boolean isActive(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("active", false);
    }

    public static String accessCode(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString("access_code", "");
    }

    public static long expiresAt(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getLong("expires_at", 0L);
    }

    @Override public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSharing();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) return START_NOT_STICKY;
        String uriText = intent.getStringExtra(EXTRA_TREE_URI);
        int duration = intent.getIntExtra(EXTRA_DURATION_MINUTES, 5);
        if (uriText == null || uriText.trim().isEmpty()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        stopServerOnly();
        String code = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));
        long expires = duration > 0 ? System.currentTimeMillis() + duration * 60_000L : 0L;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("active", true)
                .putString("access_code", code)
                .putString("tree_uri", uriText)
                .putLong("started_at", System.currentTimeMillis())
                .putLong("expires_at", expires)
                .putInt("duration_minutes", duration)
                .apply();
        startAsForeground(duration);
        try {
            server = new LanShareServer(getApplicationContext(), Uri.parse(uriText), code);
            server.start();
        } catch (Exception e) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("active", false).remove("access_code").apply();
            stopServerOnly();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            broadcastState("error", e.getMessage());
            return START_NOT_STICKY;
        }
        if (expiry != null) handler.removeCallbacks(expiry);
        if (duration > 0) {
            expiry = this::stopSharing;
            handler.postDelayed(expiry, duration * 60_000L);
        }
        broadcastState("active", "");
        return START_NOT_STICKY;
    }

    private void startAsForeground(int duration) {
        String title = "PC Monitor 局域网共享";
        boolean writable = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("allow_changes", false);
        String permission = writable ? "允许更改" : "只读";
        String body = duration > 0 ? permission + "共享已开启 · " + duration + " 分钟后自动关闭" : permission + "共享已开启 · 手动关闭前持续运行";
        Intent stopIntent = new Intent(this, LanShareService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 8767, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title).setContentText(body).setOngoing(true)
                .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause), "停止共享", stopPending).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION_ID, notification);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "局域网文件共享", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("显示当前文件共享状态，并提供快速停止操作");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private void stopServerOnly() {
        if (server != null) {
            try { server.close(); } catch (Exception ignored) { }
            server = null;
        }
    }

    private void stopSharing() {
        if (expiry != null) handler.removeCallbacks(expiry);
        expiry = null;
        stopServerOnly();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("active", false).remove("access_code").putLong("expires_at", 0L).apply();
        stopForeground(STOP_FOREGROUND_REMOVE);
        broadcastState("stopped", "");
        stopSelf();
    }

    private void broadcastState(String state, String message) {
        Intent i = new Intent(ACTION_STATE).setPackage(getPackageName());
        i.putExtra("state", state);
        i.putExtra("message", message == null ? "" : message);
        sendBroadcast(i);
    }

    @Override public void onDestroy() {
        if (expiry != null) handler.removeCallbacks(expiry);
        stopServerOnly();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
