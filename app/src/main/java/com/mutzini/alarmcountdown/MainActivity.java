package com.mutzini.alarmcountdown;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

/** Hosts the countdown UI (assets/index.html) and bridges it to native alarms. */
public class MainActivity extends Activity {
    static volatile boolean visible;
    private static java.lang.ref.WeakReference<MainActivity> current = new java.lang.ref.WeakReference<>(null);

    /** Closes this screen if it is open (used when the alarm turns itself off). */
    static void closeIfOpen() {
        MainActivity a = current.get();
        if (a != null && !a.isFinishing()) a.runOnUiThread(a::finishAndRemoveTask);
    }
    private WebView web;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = new java.lang.ref.WeakReference<>(this);
        AlarmService.createChannels(this);

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setAllowFileAccess(true);
        ws.setTextZoom(100);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "AndroidAlarm");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        AlarmCore.scheduleAll(this, true);
        web.evaluateJavascript("window.__native&&window.__native()", null);
    }

    @Override
    protected void onPause() {
        visible = false;
        // show the floating countdown again now that the person leaves the app
        if (AlarmCore.nearest(this, System.currentTimeMillis()) != null) AlarmService.refresh(this);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        web.evaluateJavascript("window.__native&&window.__native()", null);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.__back?window.__back():false", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    private boolean notifOk() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private boolean fullOk() {
        return Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager.class).canUseFullScreenIntent();
    }

    private boolean batteryOk() {
        return getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        }
    }

    final class Bridge {
        @JavascriptInterface
        public String getState() {
            return AlarmCore.rawState(MainActivity.this);
        }

        @JavascriptInterface
        public String getDismissed() {
            return AlarmCore.dismissedJson(MainActivity.this);
        }

        @JavascriptInterface
        public void sync(String json) {
            AlarmCore.saveRaw(MainActivity.this, json);
            AlarmCore.scheduleAll(MainActivity.this, true);
        }

        @JavascriptInterface
        public void dismiss(String key) {
            try {
                startService(AlarmService.dismissIntent(MainActivity.this, key));
            } catch (Exception e) {
                AlarmCore.addDismissed(MainActivity.this, key);
                AlarmCore.turnOffOnce(MainActivity.this, AlarmCore.keyId(key));
            }
        }

        @JavascriptInterface
        public void keepOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public String perms() {
            JSONObject o = new JSONObject();
            try {
                o.put("notif", notifOk());
                o.put("exact", AlarmCore.canExact(MainActivity.this));
                o.put("full", fullOk());
                o.put("battery", batteryOk());
                o.put("overlay", Floater.allowed(MainActivity.this));
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        @JavascriptInterface
        public void openPerm(String which) {
            runOnUiThread(() -> {
                Uri pkg = Uri.parse("package:" + getPackageName());
                switch (which == null ? "" : which) {
                    case "notif":
                        if (Build.VERSION.SDK_INT >= 33
                                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                        } else {
                            open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                        }
                        break;
                    case "exact":
                        if (Build.VERSION.SDK_INT >= 31) {
                            open(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg));
                        }
                        break;
                    case "full":
                        if (Build.VERSION.SDK_INT >= 34) {
                            open(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg));
                        }
                        break;
                    case "overlay":
                        open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg));
                        break;
                    case "battery":
                        open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg));
                        break;
                    default:
                        open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg));
                }
            });
        }
    }
}
