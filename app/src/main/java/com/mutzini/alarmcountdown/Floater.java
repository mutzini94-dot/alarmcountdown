package com.mutzini.alarmcountdown;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Windows drawn over other apps ("display over other apps" permission):
 * a small draggable countdown window, and the alarm popup card at zero.
 */
final class Floater {
    private static final int RED = 0xFFE4002B, INK = 0xFF111111;

    private final Context c;
    private final WindowManager wm;

    private View pill;
    private WindowManager.LayoutParams pillLp;
    private GradientDrawable pillBg, trackBg;
    private TextView pillLabel, pillNum;
    private View pillFill;

    private View card;
    private String cardKey;
    private TextView cardNow;

    Floater(Context c) {
        this.c = c;
        this.wm = c.getSystemService(WindowManager.class);
    }

    static boolean allowed(Context c) {
        return Settings.canDrawOverlays(c);
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    private TextView text(float sp, boolean bold) {
        TextView t = new TextView(c);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.create("sans-serif-condensed", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setFontFeatureSettings("tnum");
        t.setIncludeFontPadding(false);
        return t;
    }

    private WindowManager.LayoutParams params(int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    static String fmt(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        long hh = s / 3600, mm = (s % 3600) / 60, ss = s % 60;
        return hh > 0 ? String.format(Locale.US, "%d:%02d:%02d", hh, mm, ss)
                : String.format(Locale.US, "%02d:%02d", mm, ss);
    }

    private void openApp() {
        try {
            c.startActivity(new Intent(c, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Exception ignored) {
        }
    }

    // ---------- countdown window ----------

    void showPill(AlarmCore.Entry e, long rem, long leadMs, boolean urgent) {
        if (pill == null && !buildPill()) return;
        pillLabel.setText(AlarmService.label(e.a));
        pillNum.setText(fmt(rem));
        float frac = Math.max(0f, Math.min(1f, rem / (float) Math.max(1, leadMs)));
        pillFill.setScaleX(frac);
        pillBg.setColor(urgent ? RED : INK);
        pillBg.setStroke(urgent ? dp(4) : 0, 0x66FF8FA3);
        trackBg.setColor(urgent ? 0x59FFFFFF : 0xFF3A3A3A);
        pill.setContentDescription(AlarmService.label(e.a) + "까지 " + fmt(rem) + " 남음. 탭하면 앱 열기");
    }

    @SuppressLint("ClickableViewAccessibility")
    private boolean buildPill() {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(14), dp(10), dp(14), dp(12));
        pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(18));
        pillBg.setColor(INK);
        v.setBackground(pillBg);
        v.setElevation(dp(8));

        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ic = new ImageView(c);
        ic.setImageResource(R.drawable.ic_stat);
        ic.setColorFilter(Color.WHITE);
        top.addView(ic, new LinearLayout.LayoutParams(dp(14), dp(14)));
        pillLabel = text(12, true);
        pillLabel.setSingleLine(true);
        pillLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lp.leftMargin = dp(6);
        top.addView(pillLabel, lp);
        v.addView(top);

        pillNum = text(36, true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(4);
        v.addView(pillNum, np);

        FrameLayout track = new FrameLayout(c);
        trackBg = new GradientDrawable();
        trackBg.setCornerRadius(dp(2));
        trackBg.setColor(0xFF3A3A3A);
        track.setBackground(trackBg);
        pillFill = new View(c);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setCornerRadius(dp(2));
        fillBg.setColor(Color.WHITE);
        pillFill.setBackground(fillBg);
        pillFill.setPivotX(0);
        track.addView(pillFill, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(4)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        tp.topMargin = dp(8);
        v.addView(track, tp);

        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        SharedPreferences sp = AlarmCore.sp(c);
        pillLp = params(dp(156), WindowManager.LayoutParams.WRAP_CONTENT);
        pillLp.x = sp.getInt("float_x", dm.widthPixels - dp(156) - dp(16));
        pillLp.y = sp.getInt("float_y", (int) (dm.heightPixels * 0.58f));
        pillLp.x = Math.max(0, Math.min(pillLp.x, dm.widthPixels - dp(156)));
        pillLp.y = Math.max(0, Math.min(pillLp.y, dm.heightPixels - dp(110)));

        final int slop = ViewConfiguration.get(c).getScaledTouchSlop();
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean drag;

            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        startX = pillLp.x;
                        startY = pillLp.y;
                        drag = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - downX, dy = ev.getRawY() - downY;
                        if (!drag && Math.hypot(dx, dy) > slop) drag = true;
                        if (drag) {
                            pillLp.x = startX + (int) dx;
                            pillLp.y = startY + (int) dy;
                            try {
                                wm.updateViewLayout(view, pillLp);
                            } catch (Exception ignored) {
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (drag) {
                            AlarmCore.sp(c).edit().putInt("float_x", pillLp.x).putInt("float_y", pillLp.y).apply();
                        } else {
                            view.performClick();
                            openApp();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            wm.addView(v, pillLp);
            pill = v;
            return true;
        } catch (Exception ex) {
            pill = null;
            return false;
        }
    }

    void hidePill() {
        if (pill != null) {
            try {
                wm.removeView(pill);
            } catch (Exception ignored) {
            }
            pill = null;
        }
    }

    boolean pillShown() {
        return pill != null;
    }

    // ---------- alarm popup ----------

    private Button button(String label, boolean filled, int h) {
        Button bt = new Button(c);
        bt.setText(label);
        bt.setAllCaps(false);
        bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, filled ? 18 : 16);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(h));
        lp.topMargin = dp(10);
        bt.setLayoutParams(lp);
        return bt;
    }

    void showCard(AlarmCore.Entry e, Runnable onDismiss, Runnable onOpen) {
        if (card != null && e.key.equals(cardKey)) {
            cardNow.setText(AlarmService.clock(System.currentTimeMillis()));
            return;
        }
        hideCard();

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0x8C000000);
        root.setClickable(true);

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(22), dp(22), dp(22));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));
        bg.setColor(RED);
        bg.setStroke(dp(6), 0x55FF8FA3);
        box.setBackground(bg);
        box.setElevation(dp(16));
        box.setClickable(true);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView cap = text(14, true);
        cap.setText("현재 시각");
        row.addView(cap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        cardNow = text(26, true);
        cardNow.setText(AlarmService.clock(System.currentTimeMillis()));
        row.addView(cardNow);
        box.addView(row);

        View rule = new View(c);
        rule.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2));
        rp.topMargin = dp(10);
        box.addView(rule, rp);

        TextView label = text(18, true);
        label.setText(AlarmService.label(e.a) + " · " + AlarmService.clock(e.t));
        label.setMaxLines(2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(20);
        box.addView(label, lp);

        TextView num = text(80, true);
        num.setText("00:00");
        num.setPadding(0, dp(8), 0, dp(8));
        box.addView(num);

        TextView sub = text(15, false);
        sub.setText("알람 시간이에요 · 알람음과 진동이 울리는 중");
        box.addView(sub);

        Button off = button("알람 끄기", true, 58);
        off.setOnClickListener(x -> {
            hideCard();
            onDismiss.run();
        });
        ((LinearLayout.LayoutParams) off.getLayoutParams()).topMargin = dp(22);
        box.addView(off);
        Button open = button("앱에서 보기", false, 52);
        open.setOnClickListener(x -> {
            hideCard();
            onOpen.run();
        });
        box.addView(open);

        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        bp.leftMargin = dp(16);
        bp.rightMargin = dp(16);
        root.addView(box, bp);

        WindowManager.LayoutParams wlp = params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        try {
            wm.addView(root, wlp);
            card = root;
            cardKey = e.key;
        } catch (Exception ex) {
            card = null;
            cardKey = null;
        }
    }

    boolean cardShownFor(String key) {
        return card != null && key.equals(cardKey);
    }

    void hideCard() {
        if (card != null) {
            try {
                wm.removeView(card);
            } catch (Exception ignored) {
            }
            card = null;
        }
    }

    void hideAll() {
        hidePill();
        hideCard();
    }
}
