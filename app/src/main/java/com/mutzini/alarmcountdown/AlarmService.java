package com.mutzini.alarmcountdown;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Foreground service that runs only while an alarm is inside its countdown window or ringing.
 * Keeps an ongoing countdown notification (with a live seconds chronometer), wakes the screen
 * with the full-screen countdown when the countdown starts, and plays the alarm at zero.
 */
public class AlarmService extends Service {
    static final int NID = 1, NID_RING = 2, NID_WAKE = 3;
    static final String CH_COUNT = "countdown", CH_WAKE = "countdown_screen", CH_RING = "alarm";
    static final String ACT_REFRESH = "refresh", ACT_DISMISS = "dismiss";
    static final int RED = 0xFFE4002B, INK = 0xFF111111;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::refresh;
    private final Set<String> cuedLead = new HashSet<>(), cuedWarn = new HashSet<>();
    private MediaPlayer mp;
    private Vibrator vib;
    private PowerManager.WakeLock wl;
    private String ringKey, cardClosedKey;
    private Floater fl;
    private boolean fg;

    // ---------- entry points ----------

    static void refresh(Context c) {
        Intent i = new Intent(c, AlarmService.class).setAction(ACT_REFRESH);
        try {
            c.startForegroundService(i);
        } catch (Exception e) {
            AlarmCore.kickLater(c);
        }
    }

    static Intent dismissIntent(Context c, String key) {
        return new Intent(c, AlarmService.class).setAction(ACT_DISMISS).putExtra("key", key);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        vib = getSystemService(Vibrator.class);
        fl = new Floater(this);
        createChannels(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!fg) {
            startFg(base(CH_COUNT).setContentTitle("카운트다운 알람").setContentText("준비 중").build());
            fg = true;
        }
        String act = intent == null ? null : intent.getAction();
        if (ACT_DISMISS.equals(act)) {
            String key = intent.getStringExtra("key");
            if (key != null) {
                AlarmCore.addDismissed(this, key);
                AlarmCore.turnOffOnce(this, AlarmCore.keyId(key));
            }
            stopRinging();
            AlarmCore.scheduleAll(this, false);
        }
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        fl.hideAll();
        stopRinging();
        releaseWake();
        super.onDestroy();
    }

    private void startFg(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NID, n);
        }
    }

    // ---------- main loop ----------

    /** True when the person is using the phone (screen on, unlocked) and our own screens are not in front. */
    private boolean overlayUsable(AlarmCore.Settings s) {
        if (!s.floatWin || !Floater.allowed(this)) return false;
        if (MainActivity.visible || AlarmActivity.visible) return false;
        PowerManager pm = getSystemService(PowerManager.class);
        KeyguardManager km = getSystemService(KeyguardManager.class);
        return pm.isInteractive() && !km.isKeyguardLocked();
    }

    private void refresh() {
        h.removeCallbacks(tick);
        long now = System.currentTimeMillis();
        AlarmCore.Entry e = AlarmCore.nearest(this, now);

        // ringing alarm ran out its time or was dismissed elsewhere
        if (ringKey != null && (e == null || !e.key.equals(ringKey))) {
            stopRinging();
            AlarmCore.scheduleAll(this, false);
            e = AlarmCore.nearest(this, now);
        }

        NotificationManager nm = getSystemService(NotificationManager.class);
        if (e == null) {
            fl.hideAll();
            nm.cancel(NID_WAKE);
            stopForeground(STOP_FOREGROUND_REMOVE);
            fg = false;
            releaseWake();
            stopSelf();
            return;
        }

        holdWake();
        AlarmCore.Settings s = AlarmCore.settings(this);
        boolean overlay = overlayUsable(s);
        long rem = e.t - now;

        if (rem <= 0) {
            fl.hidePill();
            // "turn off automatically at alarm time": stop, dismiss and close our screens
            long ringFor = s.autoOff < 0 ? AlarmCore.HOLD : Math.max(1500L, s.autoOff * 1000L);
            if (s.autoOff >= 0 && now >= e.t + ringFor) {
                AlarmCore.addDismissed(this, e.key);
                AlarmCore.turnOffOnce(this, AlarmCore.keyId(e.key));
                stopRinging();
                fl.hideAll();
                MainActivity.closeIfOpen();
                AlarmActivity.closeIfOpen();
                AlarmCore.scheduleAll(this, false);
                h.post(tick);
                return;
            }
            if (!e.key.equals(ringKey)) {
                ringKey = e.key;
                startRinging(s);
                nm.notify(NID_RING, ringNotif(e));
            }
            if (overlay && !e.key.equals(cardClosedKey)) {
                final String key = e.key;
                fl.showCard(e,
                        () -> startService(dismissIntent(this, key)),
                        () -> {
                            cardClosedKey = key;
                            try {
                                startActivity(new Intent(this, MainActivity.class)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                            } catch (Exception ignored) {
                            }
                        });
            } else {
                fl.hideCard();
            }
            nm.notify(NID, countNotif(e, true, true));
            long end = e.t + ringFor - now + 50;
            h.postDelayed(tick, Math.max(300, Math.min(1000, end)));
            return;
        }

        fl.hideCard();
        boolean urgent = rem <= s.warn * 1000L;
        if (overlay) fl.showPill(e, rem, s.lead * 1000L, urgent);
        else fl.hidePill();
        boolean pill = fl.pillShown();

        if (cuedLead.add(e.key)) {
            if (s.chime && !urgent) beep();
            if (s.wakeScreen && !pill) {
                nm.notify(NID_WAKE, wakeNotif(e));
                h.postDelayed(() -> nm.cancel(NID_WAKE), 6000);
            }
        }
        if (urgent && cuedWarn.add(e.key)) {
            if (s.chime) beep();
            if (s.vib) buzz(200);
            // red banner that drops down over whatever app is open (the red window does that job when shown)
            if (!pill) nm.notify(NID_WAKE, urgentBanner(e));
        }
        nm.notify(NID, countNotif(e, urgent, false));

        // every second while a number is on screen (status bar under a minute, or the floating window)
        long next;
        if (urgent || pill || s.floatWin) {
            long frac = rem % 1000;
            next = (frac == 0 ? 1000 : frac) + 20;
        } else {
            next = rem - s.warn * 1000L + 50;
        }
        h.postDelayed(tick, Math.max(200, next));
    }

    // ---------- notifications ----------

    static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);

        NotificationChannel count = new NotificationChannel(CH_COUNT, "카운트다운", NotificationManager.IMPORTANCE_LOW);
        count.setDescription("알람 전 초 단위 카운트다운");
        count.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        count.setShowBadge(false);
        nm.createNotificationChannel(count);

        NotificationChannel wake = new NotificationChannel(CH_WAKE, "카운트다운 화면 켜기", NotificationManager.IMPORTANCE_HIGH);
        wake.setDescription("카운트다운이 시작되면 잠금 화면 위에 카운트다운 화면을 띄워요");
        wake.setSound(null, null);
        wake.enableVibration(false);
        wake.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(wake);

        NotificationChannel ring = new NotificationChannel(CH_RING, "알람", NotificationManager.IMPORTANCE_HIGH);
        ring.setDescription("알람 시간이 되면 울려요");
        ring.setSound(null, null);
        ring.enableVibration(false);
        ring.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ring);
    }

    private Notification.Builder base(String channel) {
        return new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true);
    }

    private PendingIntent screenPi() {
        Intent i = new Intent(this, AlarmActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        return PendingIntent.getActivity(this, 10, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action dismissAction(AlarmCore.Entry e, boolean ringing) {
        PendingIntent p = PendingIntent.getService(this, 20, dismissIntent(this, e.key),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat),
                ringing ? "알람 끄기" : "이번 알람 건너뛰기", p).build();
    }

    static String label(AlarmCore.Alarm a) {
        return a.label == null || a.label.isEmpty() ? "알람" : a.label;
    }

    static String clock(long t) {
        return new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(t));
    }

    private Notification countNotif(AlarmCore.Entry e, boolean urgent, boolean ringing) {
        boolean live = urgent && !ringing;
        // Android 16+ shows "Live Update" notifications as a chip with the timer in the status bar,
        // but only when the notification is not colorized.
        boolean promote = live && Build.VERSION.SDK_INT >= 36;
        Notification.Builder b = base(CH_COUNT)
                .setContentTitle(label(e.a) + " · " + clock(e.t))
                .setContentText(ringing ? "알람 시간이에요" : urgent ? "곧 울려요" : "카운트다운 중")
                .setOngoing(true)
                .setCategory(ringing ? Notification.CATEGORY_ALARM : Notification.CATEGORY_REMINDER)
                .setColor(urgent || ringing ? RED : INK)
                .setColorized(!promote)
                .setContentIntent(screenPi())
                .addAction(dismissAction(e, ringing));
        if (!ringing) {
            b.setWhen(e.t).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true);
        }
        if (live) {
            // remaining seconds drawn as the status-bar icon, on every Android version
            long sec = Math.max(1, (e.t - System.currentTimeMillis() + 999) / 1000);
            b.setSmallIcon(secondsIcon(sec));
        }
        if (promote) {
            Bundle x = new Bundle();
            x.putBoolean("android.requestPromotedOngoing", true);
            b.addExtras(x);
        }
        return b.build();
    }

    private Notification urgentBanner(AlarmCore.Entry e) {
        return base(CH_WAKE)
                .setContentTitle(label(e.a) + " · 1분 이내")
                .setContentText(clock(e.t) + "에 울려요")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setColor(RED)
                .setWhen(e.t).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                .setContentIntent(screenPi())
                .setAutoCancel(true)
                .setTimeoutAfter(8000)
                .build();
    }

    /** White digits on transparent: the status bar tints it like any other notification icon. */
    private static Icon secondsIcon(long sec) {
        Bitmap bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextAlign(Paint.Align.CENTER);
        String t = String.valueOf(sec);
        p.setTextSize(t.length() >= 2 ? 76 : 88);
        p.setTextScaleX(t.length() >= 2 ? 0.92f : 1f);
        Paint.FontMetrics fm = p.getFontMetrics();
        float y = 48 - (fm.ascent + fm.descent) / 2;
        c.drawText(t, 48, y, p);
        return Icon.createWithBitmap(bmp);
    }

    private Notification wakeNotif(AlarmCore.Entry e) {
        return base(CH_WAKE)
                .setContentTitle(label(e.a) + " · " + clock(e.t))
                .setContentText("카운트다운이 시작됐어요")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setWhen(e.t).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                .setFullScreenIntent(screenPi(), true)
                .setContentIntent(screenPi())
                .setAutoCancel(true)
                .build();
    }

    private Notification ringNotif(AlarmCore.Entry e) {
        return base(CH_RING)
                .setContentTitle(label(e.a))
                .setContentText(clock(e.t) + " 알람 시간이에요")
                .setCategory(Notification.CATEGORY_ALARM)
                .setColor(RED)
                .setOngoing(true)
                .setFullScreenIntent(screenPi(), true)
                .setContentIntent(screenPi())
                .addAction(dismissAction(e, true))
                .build();
    }

    // ---------- sound, vibration, wake ----------

    private void startRinging(AlarmCore.Settings s) {
        stopSound();
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        if (s.sound) {
            try {
                Uri u = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM);
                if (u == null) u = Settings.System.DEFAULT_ALARM_ALERT_URI;
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                mp = new MediaPlayer();
                mp.setAudioAttributes(aa);
                mp.setDataSource(this, u);
                mp.setLooping(true);
                mp.prepare();
                mp.start();
            } catch (Exception ex) {
                stopSound();
                beep();
            }
        }
        if (s.vib && vib != null) {
            try {
                vib.vibrate(VibrationEffect.createWaveform(new long[]{0, 700, 500}, 1), aa);
            } catch (Exception ignored) {
            }
        }
    }

    private void stopSound() {
        if (mp != null) {
            try {
                mp.stop();
            } catch (Exception ignored) {
            }
            mp.release();
            mp = null;
        }
    }

    private void stopRinging() {
        ringKey = null;
        if (fl != null) fl.hideCard();
        stopSound();
        if (vib != null) vib.cancel();
        getSystemService(NotificationManager.class).cancel(NID_RING);
    }

    private void beep() {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_ALARM, 70);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 400);
            h.postDelayed(tg::release, 900);
        } catch (Exception ignored) {
        }
    }

    private void buzz(long ms) {
        if (vib == null) return;
        try {
            vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {
        }
    }

    private void holdWake() {
        if (wl == null) {
            PowerManager pm = getSystemService(PowerManager.class);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alarmcountdown:countdown");
            wl.setReferenceCounted(false);
        }
        if (!wl.isHeld()) wl.acquire(30 * 60 * 1000L);
    }

    private void releaseWake() {
        if (wl != null && wl.isHeld()) wl.release();
    }
}
