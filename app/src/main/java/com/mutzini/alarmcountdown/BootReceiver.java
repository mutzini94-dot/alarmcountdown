package com.mutzini.alarmcountdown;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarms registered with AlarmManager are lost on reboot or clock changes: register them again. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        AlarmCore.scheduleAll(context, true);
    }
}
