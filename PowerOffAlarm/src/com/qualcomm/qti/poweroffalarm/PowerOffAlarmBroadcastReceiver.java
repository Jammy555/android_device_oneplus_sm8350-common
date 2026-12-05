/*
 * Copyright (C) 2024 The LineageOS Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.qualcomm.qti.poweroffalarm;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public class PowerOffAlarmBroadcastReceiver extends BroadcastReceiver {
    private static final String ACTION_CANCEL_POWEROFF_ALARM = "org.codeaurora.poweroffalarm.action.CANCEL_ALARM";
    private static final String ACTION_SET_POWEROFF_ALARM = "org.codeaurora.poweroffalarm.action.SET_ALARM";
    private static final String ACTION_UPDATE_ALARM_STATUS = "org.codeaurora.poweroffalarm.action.UPDATE_ALARM";
    private static final String ALARM_BOOT_PROP = "ro.vendor.alarm_boot";
    private static final String ENCRYPTING_STATE = "trigger_restart_min_framework";
    private static final String EXTRA_SHUTDOWN = "shutdown";
    private static final int FAILURE = -1;
    private static final String PERSIST_ALARM_FOLDER = "/mnt/vendor/persist/alarm/";
    public static final String POWERALARM_TIME_PROPERTY = "persist.sys.poweralarm.time";
    private static final String SNOOZE_TIME = "snooze_time";
    private static final String STATUS = "status";
    private static final String TAG = "PowerOffAlarm";
    private static final String TIME = "time";
    private static final DateTimeFormatter dtf = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private String formatDateTime(long timeMillis) {
        Instant instant = Instant.ofEpochMilli(timeMillis);
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault()).format(dtf);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        Log.d(TAG, "Receive " + intent.getAction() + " intent. ");
        String action = intent.getAction();
        if (AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            AlarmManager am = context.getSystemService(AlarmManager.class);
            if (am != null) {
                AlarmManager.AlarmClockInfo nextAlarm = am.getNextAlarmClock();
                if (nextAlarm != null) {
                    long triggerTime = nextAlarm.getTriggerTime();
                    Log.d(TAG, "NEXT_ALARM_CLOCK_CHANGED: next alarm at " + triggerTime);
                    PowerOffAlarmUtils.saveSpecificAlarmTimeToPreference(context, triggerTime, PowerOffAlarmUtils.ALARM_TIME_TYPE);
                } else {
                    Log.d(TAG, "NEXT_ALARM_CLOCK_CHANGED: no upcoming alarm");
                    PowerOffAlarmUtils.saveSpecificAlarmTimeToPreference(context, 0L, PowerOffAlarmUtils.ALARM_TIME_TYPE);
                }
            }
        } else if (ACTION_SET_POWEROFF_ALARM.equals(action)) {
            int type = intent.getIntExtra("type", 0);
            long alarmTime = intent.getLongExtra(TIME, 0L);
            Log.d(TAG, "ACTION_SET_POWEROFF_ALARM: type:" + type + " time:" + alarmTime);
            PowerOffAlarmUtils.saveSpecificAlarmTimeToPreference(context, alarmTime, type);
        } else if (ACTION_CANCEL_POWEROFF_ALARM.equals(action)) {
            int type2 = intent.getIntExtra("type", 0);
            Log.d(TAG, "ACTION_CANCEL_POWEROFF_ALARM: type:" + type2 + " time:" + intent.getLongExtra(TIME, 0L));
            long cancelAlarmTimeInPref = PowerOffAlarmUtils.getSpecificAlarmTimeFromPreference(context, type2);
            if (cancelAlarmTimeInPref != 0) {
                PowerOffAlarmUtils.saveSpecificAlarmTimeToPreference(context, 0L, type2);
            }
        }
        long firstAlarmTime = PowerOffAlarmUtils.getFirstRtcAlarmTimeFromPreference(context);
        long currentTime = System.currentTimeMillis();
        String formatTime = formatDateTime(firstAlarmTime);
        Log.d(TAG, "currentTime: " + currentTime);
        Log.d(TAG, "update first rtc alarm time to RTC: " + firstAlarmTime + "  " + formatTime);
        if (firstAlarmTime - currentTime > 0) {
            long alarmTimeToRtc = PowerOffAlarmUtils.setAlarmToRtc(firstAlarmTime);
            if (alarmTimeToRtc != -1) {
                PowerOffAlarmUtils.saveRtcAlarmToPreference(context, alarmTimeToRtc);
                PowerOffAlarmUtils.updatePoweroffAlarmTimeToProperty(firstAlarmTime);
            }
        } else {
            int rtc = PowerOffAlarmUtils.cancelAlarmInRtc();
            if (rtc < 0) {
                Log.d(TAG, "Cancel alarm time in rtc failed ");
            }
            PowerOffAlarmUtils.updatePoweroffAlarmTimeToProperty(0L);
        }
        boolean shutdown = intent.getBooleanExtra(EXTRA_SHUTDOWN, false);
        if (shutdown) {
            Log.d(TAG, "auto shutdown for poweroff alarm");
            PowerOffAlarmUtils.shutdown(context);
        }
    }
}

