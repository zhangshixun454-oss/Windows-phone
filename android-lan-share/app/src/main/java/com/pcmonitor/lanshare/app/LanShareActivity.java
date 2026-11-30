package com.pcmonitor.lanshare.app;

import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.view.WindowManager;

import com.pcmonitor.lanshare.LanSharePanel;

public final class LanShareActivity extends Activity {
    private LanSharePanel panel;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        panel = new LanSharePanel(this, false);
        setContentView(panel);
    }
    @Override protected void onResume() { super.onResume(); if (panel != null) panel.resume(); }
    @Override protected void onPause() { if (panel != null) panel.pause(); super.onPause(); }
    @Override protected void onDestroy() { if (panel != null) panel.destroy(); super.onDestroy(); }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (panel != null) panel.onActivityResult(request, result, data);
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (panel != null) panel.onRequestPermissionsResult(request, permissions, results);
    }
}
