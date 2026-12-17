package com.mutzini.alarmcountdown;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives the exact "countdown starts" and "alarm time" alarms and wakes the service. */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Intent i = new Intent(context, AlarmService.class).setAction(AlarmService.ACT_REFRESH);
        try {
            context.startForegroundService(i);
        } catch (Exception ignored) {
            // exact alarms are allowed to start a foreground service; nothing else to do
        }
        if ("fire".equals(intent.getStringExtra("kind"))) {
            // register the next occurrence of repeating alarms
            AlarmCore.scheduleAll(context, false);
        }
    }
}
