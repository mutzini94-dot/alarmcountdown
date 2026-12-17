package com.mutzini.alarmcountdown;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Full-screen countdown / ringing screen shown over the lock screen. */
public class AlarmActivity extends Activity {
    private static final int RED = 0xFFE4002B, DARK_RED = 0xFF9E001E, INK = 0xFF111111;

    static volatile boolean visible;
    private static java.lang.ref.WeakReference<AlarmActivity> current = new java.lang.ref.WeakReference<>(null);

    /** Closes this screen if it is open (used when the alarm turns itself off). */
    static void closeIfOpen() {
        AlarmActivity a = current.get();
        if (a != null && !a.isFinishing()) a.runOnUiThread(a::finishAndRemoveTask);
    }
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView tvNow, tvLabel, tvNum, tvSub;
    private Button btnMain;
    private String curKey;
    private long curT;

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            render();
            h.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = new java.lang.ref.WeakReference<>(this);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(float sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create("sans-serif-condensed", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setFontFeatureSettings("tnum");
        t.setIncludeFontPadding(false);
        return t;
    }

    private Button button(String label, boolean filled) {
        Button bt = new Button(this);
        bt.setText(label);
        bt.setAllCaps(false);
        bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        bt.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        if (filled) {
            bg.setColor(Color.WHITE);
            bt.setTextColor(RED);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(2), Color.WHITE);
            bt.setTextColor(Color.WHITE);
        }
        bt.setBackground(bg);
        bt.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(60));
        lp.topMargin = dp(12);
        bt.setLayoutParams(lp);
        return bt;
    }

    private void build() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(24), dp(32), dp(24), dp(32));
        root.setBackgroundColor(INK);

        TextView nowCap = text(14, true);
        nowCap.setText("현재 시각");
        nowCap.setAlpha(.8f);
        tvNow = text(34, true);

        View rule = new View(this);
        rule.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2));
        rp.topMargin = dp(12);
        rp.bottomMargin = dp(28);
        rule.setLayoutParams(rp);

        tvLabel = text(20, true);
        tvLabel.setMaxLines(2);
        tvNum = text(96, true);
        tvNum.setPadding(0, dp(10), 0, dp(10));
        tvNum.setMaxLines(1);
        tvSub = text(17, false);
        tvSub.setAlpha(.9f);

        View space = new View(this);
        space.setLayoutParams(new LinearLayout.LayoutParams(1, dp(28)));

        btnMain = button("알람 끄기", true);
        btnMain.setOnClickListener(v -> dismiss());
        Button btnClose = button("닫기", false);
        btnClose.setOnClickListener(v -> finish());

        root.addView(nowCap);
        root.addView(tvNow);
        root.addView(rule);
        root.addView(tvLabel);
        root.addView(tvNum);
        root.addView(tvSub);
        root.addView(space);
        root.addView(btnMain);
        root.addView(btnClose);
        setContentView(root);
    }

    private void dismiss() {
        if (curKey == null) return;
        try {
            startService(AlarmService.dismissIntent(this, curKey));
        } catch (Exception e) {
            AlarmCore.addDismissed(this, curKey);
            AlarmCore.turnOffOnce(this, AlarmCore.keyId(curKey));
        }
        finish();
    }

    private static String fmt(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        long hh = s / 3600, mm = (s % 3600) / 60, ss = s % 60;
        return hh > 0 ? String.format(Locale.US, "%d:%02d:%02d", hh, mm, ss)
                : String.format(Locale.US, "%02d:%02d", mm, ss);
    }

    private void render() {
        long now = System.currentTimeMillis();
        tvNow.setText(AlarmService.clock(now));
        AlarmCore.Entry e = AlarmCore.nearest(this, now);
        if (e == null) {
            finish();
            return;
        }
        AlarmCore.Settings s = AlarmCore.settings(this);
        curKey = e.key;
        curT = e.t;
        long rem = e.t - now;
        tvLabel.setText(AlarmService.label(e.a) + " · " + AlarmService.clock(e.t));
        if (rem <= 0) {
            tvNum.setText("00:00");
            tvSub.setText("알람 시간이에요");
            root.setBackgroundColor((now / 400) % 2 == 0 ? RED : DARK_RED);
            btnMain.setText("알람 끄기");
        } else if (rem <= s.warn * 1000L) {
            tvNum.setText(fmt(rem));
            tvSub.setText("곧 울려요");
            root.setBackgroundColor(RED);
            btnMain.setText("이번 알람 건너뛰기");
        } else {
            tvNum.setText(fmt(rem));
            tvSub.setText("카운트다운 중");
            root.setBackgroundColor(INK);
            btnMain.setText("이번 알람 건너뛰기");
        }
        btnMain.setTextColor(rem <= s.warn * 1000L ? RED : INK);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        h.removeCallbacks(loop);
        h.post(loop);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(loop);
        visible = false;
        if (AlarmCore.nearest(this, System.currentTimeMillis()) != null) AlarmService.refresh(this);
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }
}
