package com.mutzini.alarmcountdown;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Shared state (written by the web UI), occurrence math and AlarmManager scheduling. */
public final class AlarmCore {
    private AlarmCore() {}

    static final long HOLD = 60_000L;               // how long an alarm keeps ringing
    static final String PREF = "alarm_store";
    static final String ACTION_ALARM = "com.mutzini.alarmcountdown.ALARM";
    private static final int KICK_CODE = 1;

    static final class Alarm {
        String id = "", label = "", time = "00:00:00", type = "once", date = "";
        int[] days = new int[0];
        boolean on;
    }

    static final class Settings {
        int lead = 180, warn = 60;
        boolean sound = true, chime = true, vib = true, wakeScreen = true, floatWin = true;
        int autoOff = -1;  // seconds after alarm time to turn it off and close; -1 = ring for HOLD
    }

    static final class Entry {
        Alarm a;
        long t;
        String key;
    }

    // ---------- storage ----------

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static String rawState(Context c) {
        return sp(c).getString("state", "");
    }

    static void saveRaw(Context c, String json) {
        sp(c).edit().putString("state", json == null ? "" : json).commit();
    }

    static JSONObject stateObj(Context c) {
        try {
            String s = rawState(c);
            return s.isEmpty() ? new JSONObject() : new JSONObject(s);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static Alarm parse(JSONObject o) {
        Alarm a = new Alarm();
        a.id = o.optString("id", "");
        a.label = o.optString("label", "");
        a.time = o.optString("time", "00:00:00");
        a.type = o.optString("type", "once");
        a.date = o.optString("date", "");
        a.on = o.optBoolean("on", false);
        JSONArray d = o.optJSONArray("days");
        if (d != null) {
            a.days = new int[d.length()];
            for (int i = 0; i < d.length(); i++) a.days[i] = d.optInt(i, -1);
        }
        return a;
    }

    static List<Alarm> alarms(JSONObject st) {
        List<Alarm> out = new ArrayList<>();
        JSONArray arr = st.optJSONArray("alarms");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(parse(o));
        }
        return out;
    }

    static Settings settings(JSONObject st) {
        Settings s = new Settings();
        JSONObject o = st.optJSONObject("S");
        if (o == null) return s;
        s.lead = Math.max(5, o.optInt("lead", 180));
        s.warn = Math.max(1, Math.min(s.lead, o.optInt("warn", 60)));
        s.sound = o.optBoolean("sound", true);
        s.chime = o.optBoolean("chime", true);
        s.vib = o.optBoolean("vib", true);
        s.wakeScreen = o.optBoolean("wakeScreen", true);
        s.floatWin = o.optBoolean("floatWin", true);
        s.autoOff = o.optInt("autoOff", -1);
        return s;
    }

    static Settings settings(Context c) {
        return settings(stateObj(c));
    }

    static Set<String> dismissed(Context c) {
        return new HashSet<>(sp(c).getStringSet("dismissed", new HashSet<>()));
    }

    static String dismissedJson(Context c) {
        JSONArray a = new JSONArray();
        for (String k : dismissed(c)) a.put(k);
        return a.toString();
    }

    static void addDismissed(Context c, String key) {
        Set<String> s = dismissed(c);
        long cutoff = System.currentTimeMillis() - 86_400_000L;
        Set<String> keep = new HashSet<>();
        for (String k : s) {
            if (keyTime(k) >= cutoff) keep.add(k);
        }
        keep.add(key);
        sp(c).edit().putStringSet("dismissed", keep).commit();
    }

    static long keyTime(String key) {
        int i = key.lastIndexOf(':');
        if (i < 0) return 0;
        try {
            return Long.parseLong(key.substring(i + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String keyId(String key) {
        int i = key.lastIndexOf(':');
        return i < 0 ? key : key.substring(0, i);
    }

    /** Turns a one-time alarm off (after it rang or was skipped). */
    static void turnOffOnce(Context c, String id) {
        JSONObject st = stateObj(c);
        JSONArray arr = st.optJSONArray("alarms");
        if (arr == null) return;
        boolean dirty = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id")) && "once".equals(o.optString("type"))) {
                try {
                    o.put("on", false);
                    dirty = true;
                } catch (JSONException ignored) {
                }
            }
        }
        if (dirty) saveRaw(c, st.toString());
    }

    // ---------- time math ----------

    static int[] hms(String t) {
        int[] r = new int[3];
        String[] p = (t == null ? "" : t).split(":");
        for (int i = 0; i < 3 && i < p.length; i++) {
            try {
                r[i] = Integer.parseInt(p[i].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return r;
    }

    static boolean hasDay(int[] days, int d) {
        for (int x : days) if (x == d) return true;
        return false;
    }

    /** First occurrence at or after {@code from}, or -1. Days use JS numbering: 0 = Sunday. */
    static long nextFrom(Alarm a, long from) {
        int[] x = hms(a.time);
        if ("once".equals(a.type)) {
            String[] d = a.date.split("-");
            if (d.length < 3) return -1;
            try {
                Calendar c = Calendar.getInstance();
                c.clear();
                c.set(Integer.parseInt(d[0]), Integer.parseInt(d[1]) - 1, Integer.parseInt(d[2]), x[0], x[1], x[2]);
                long t = c.getTimeInMillis();
                return t >= from ? t : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        if (a.days == null || a.days.length == 0) return -1;
        Calendar base = Calendar.getInstance();
        base.setTimeInMillis(from);
        for (int i = -1; i <= 8; i++) {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(base.get(Calendar.YEAR), base.get(Calendar.MONTH), base.get(Calendar.DAY_OF_MONTH) + i, x[0], x[1], x[2]);
            long t = c.getTimeInMillis();
            int dow = c.get(Calendar.DAY_OF_WEEK) - 1;
            if (t >= from && hasDay(a.days, dow)) return t;
        }
        return -1;
    }

    /** Nearest alarm that is counting down (inside the lead window) or ringing (inside HOLD). */
    static Entry nearest(Context c, long now) {
        JSONObject st = stateObj(c);
        Settings s = settings(st);
        Set<String> dis = dismissed(c);
        Entry best = null;
        for (Alarm a : alarms(st)) {
            if (!a.on) continue;
            long t = nextFrom(a, now - HOLD + 1);
            if (t < 0) continue;
            if (dis.contains(a.id + ":" + t)) {
                if (!"repeat".equals(a.type)) continue;
                t = nextFrom(a, t + 1);
                if (t < 0) continue;
            }
            if (t > now + s.lead * 1000L) continue;
            if (best == null || t < best.t) {
                best = new Entry();
                best.a = a;
                best.t = t;
                best.key = a.id + ":" + t;
            }
        }
        return best;
    }

    // ---------- scheduling ----------

    private static PendingIntent pi(Context c, int code, String kind) {
        Intent i = new Intent(c, AlarmReceiver.class)
                .setAction(ACTION_ALARM)
                .setData(Uri.parse("alarmcd://a/" + code))
                .putExtra("kind", kind);
        return PendingIntent.getBroadcast(c, code, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static boolean canExact(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
    }

    /** Alarm-clock alarm: exact, wakes the device from Doze, and lets the receiver start the service. */
    private static void setClock(Context c, long at, int code, String kind) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent p = pi(c, code, kind);
        try {
            if (canExact(c)) {
                PendingIntent show = PendingIntent.getActivity(c, 0,
                        new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), p);
                return;
            }
        } catch (SecurityException ignored) {
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
    }

    /** Exact alarm that does not show in the status bar as "next alarm". */
    private static void setExact(Context c, long at, int code, String kind) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent p = pi(c, code, kind);
        try {
            if (canExact(c)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
                return;
            }
        } catch (SecurityException ignored) {
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
    }

    /** Wakes the service shortly through an alarm when it can't be started directly. */
    static void kickLater(Context c) {
        setClock(c, System.currentTimeMillis() + 1000, KICK_CODE, "kick");
    }

    static void scheduleAll(Context c) {
        scheduleAll(c, true);
    }

    /**
     * Re-registers every enabled alarm: a "lead" alarm when the countdown should start
     * and a "fire" alarm at the alarm time. Optionally starts the countdown service now.
     */
    static void scheduleAll(Context c, boolean kick) {
        long now = System.currentTimeMillis();
        JSONObject st = stateObj(c);
        Settings s = settings(st);

        // one-time alarms whose time (plus ringing window) has passed are turned off
        JSONArray arr = st.optJSONArray("alarms");
        boolean dirty = false;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !o.optBoolean("on") || !"once".equals(o.optString("type"))) continue;
                if (nextFrom(parse(o), now - HOLD + 1) < 0) {
                    try {
                        o.put("on", false);
                        dirty = true;
                    } catch (JSONException ignored) {
                    }
                }
            }
        }
        if (dirty) saveRaw(c, st.toString());

        AlarmManager am = c.getSystemService(AlarmManager.class);
        SharedPreferences p = sp(c);
        for (String code : p.getStringSet("codes", new HashSet<>())) {
            try {
                PendingIntent old = pi(c, Integer.parseInt(code), "");
                am.cancel(old);
                old.cancel();
            } catch (NumberFormatException ignored) {
            }
        }

        Set<String> codes = new HashSet<>();
        boolean inWindow = false;
        for (Alarm a : alarms(st)) {
            if (!a.on) continue;
            long t = nextFrom(a, now + 1);
            if (t < 0) continue;
            int base = (a.id.hashCode() & 0x0FFFFFFF) << 1;
            if (base < 10) base += 10;
            long leadAt = t - s.lead * 1000L;
            if (leadAt > now) {
                setExact(c, leadAt, base, "lead");
                codes.add(String.valueOf(base));
            } else {
                inWindow = true;
            }
            setClock(c, t, base + 1, "fire");
            codes.add(String.valueOf(base + 1));
        }
        p.edit().putStringSet("codes", codes).commit();

        if (kick && (inWindow || nearest(c, now) != null)) AlarmService.refresh(c);
    }
}
