/*
 * Copyright (C) 2024 The LineageOS Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.qualcomm.qti.poweroffalarm;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.ServiceManager;
import android.preference.PreferenceManager;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import vendor.qti.hardware.alarm.IAlarm;

public class PowerOffAlarmUtils {
    private static final String ACTION_REQUEST_SHUTDOWN = "com.android.internal.intent.action.REQUEST_SHUTDOWN";
    private static final String ALARM_BOOT_PROP = "ro.vendor.alarm_boot";
    public static final int ALARM_STATUS_DISMISS = 3;
    public static final int ALARM_STATUS_NONE = 0;
    public static final int ALARM_STATUS_SNOOZE = 2;
    public static final int ALARM_STATUS_TO_FIRE = 1;
    public static final int ALARM_TIME_TYPE = 0;
    public static final int BOOT_UP_TIME_TYPE = 1;
    public static final long DEFAULT_ALARM_TIME = 0;
    private static final String EXTRA_KEY_CONFIRM = "android.intent.extra.KEY_CONFIRM";
    private static final int FAILURE = -1;
    public static final long MS_IN_ONE_MIN = 90000;
    public static final String POWERALARM_TIME_PROPERTY = "persist.sys.poweralarm.time";
    public static final String PREF_KEY_ALARM_TIME = "alarm_time";
    public static final String PREF_KEY_BOOT_UP_TIME = "boot_up_time";
    public static final String PREF_KEY_IS_FIRST_BOOT = "is_first_boot";
    public static final String PREF_KEY_RTC_ALARM_TIME = "rtc_alarm_time";
    private static final long SEC_TO_MS = 1000;
    private static final int SUCCESS = 0;
    private static final String TAG = "PowerOffAlarm";

    private static IAlarm getService() {
        try {
            IBinder binder = ServiceManager.getService("vendor.qti.hardware.alarm.IAlarm/default");
            if (binder == null) {
                Log.e(TAG, "vendor.qti.hardware.alarm.IAlarm/default not found");
                return null;
            }
            return IAlarm.Stub.asInterface(binder);
        } catch (Exception e) {
            Log.e(TAG, "failed to get alarm service: " + e.getMessage());
            return null;
        }
    }

    public static long setAlarmToRtc(long alarmTime) {
        Log.d(TAG, "setAlarmToRtc time: " + alarmTime);
        long currentTime = System.currentTimeMillis();
        getAlarmFromRtc();
        long rtcTime = getRtcTime();
        long timeDelta = alarmTime - currentTime;
        if (timeDelta <= 0) {
            Log.d(TAG, "setAlarmToRtc failed: alarm time is in one minute");
            return -1L;
        }
        long alarmTimeToRtc = (timeDelta / SEC_TO_MS) + rtcTime;
        try {
            IAlarm mProxy = getService();
            if (mProxy == null) {
                return -1L;
            }
            int ret = mProxy.setAlarm(alarmTimeToRtc);
            if (ret == 0) {
                Log.d(TAG, "getAlarmFromRtc:" + getAlarmFromRtc());
                return alarmTimeToRtc;
            }
            return -1L;
        } catch (Exception e) {
            e.printStackTrace();
            Log.d(TAG, e.toString());
            return -1L;
        }
    }

    public static long getRtcTime() {
        try {
            IAlarm mProxy = getService();
            if (mProxy == null) {
                return -1L;
            }
            long time = mProxy.getRtcTime();
            Log.d(TAG, "getRtcTime: " + time);
            return time;
        } catch (Exception e) {
            e.printStackTrace();
            Log.d(TAG, e.toString());
            return -1L;
        }
    }

    public static long getAlarmFromRtc() {
        Log.d(TAG, "getAlarmFromRtc");
        try {
            IAlarm mProxy = getService();
            if (mProxy == null) {
                return -1L;
            }
            long time = mProxy.getAlarm();
            return time;
        } catch (Exception e) {
            e.printStackTrace();
            Log.d(TAG, e.toString());
            return -1L;
        }
    }

    public static int cancelAlarmInRtc() {
        Log.d(TAG, "cancelAlarmInRtc");
        try {
            IAlarm mProxy = getService();
            if (mProxy == null) {
                return FAILURE;
            }
            int ret = mProxy.cancelAlarm();
            return ret;
        } catch (Exception e) {
            e.printStackTrace();
            Log.d(TAG, e.toString());
            return FAILURE;
        }
    }

    public static SharedPreferences getDefaultSharedPreferences(Context context) {
        Context storageContext = context.createDeviceProtectedStorageContext();
        return PreferenceManager.getDefaultSharedPreferences(storageContext);
    }

    public static void saveAlarmToPreference(Context context, long time) {
        getDefaultSharedPreferences(context).edit().putLong(PREF_KEY_ALARM_TIME, time).apply();
    }

    public static long getAlarmFromPreference(Context context) {
        return getDefaultSharedPreferences(context).getLong(PREF_KEY_ALARM_TIME, 0L);
    }

    public static void saveBootupTimeToPreference(Context context, long time) {
        getDefaultSharedPreferences(context).edit().putLong(PREF_KEY_BOOT_UP_TIME, time).apply();
    }

    public static long getBootupTimeFromPreference(Context context) {
        return getDefaultSharedPreferences(context).getLong(PREF_KEY_BOOT_UP_TIME, 0L);
    }

    public static long getSpecificAlarmTimeFromPreference(Context context, int type) {
        String name = getAlarmTypeName(type);
        if (name == null || "".equals(name)) {
            Log.d(TAG, "getSpecificTime: invalid type");
            return 0L;
        }
        return getDefaultSharedPreferences(context).getLong(name, 0L);
    }

    public static void saveSpecificAlarmTimeToPreference(Context context, long time, int type) {
        long alarmTimeToSave;
        String name = getAlarmTypeName(type);
        long currentTime = System.currentTimeMillis();
        Log.d(TAG, "saveSpecificTime, type=" + type + ", alarmTime=" + time + ", currentTime=" + currentTime);
        if (name == null || "".equals(name)) {
            Log.d(TAG, "saveSpecificTime: invalid alam type");
        } else if (time >= 0) {
            switch (type) {
                case 0:
                    alarmTimeToSave = time - MS_IN_ONE_MIN;
                    if (time - currentTime <= MS_IN_ONE_MIN) {
                        Log.d(TAG, "alarmTime is to close,set failed");
                        alarmTimeToSave = 0;
                        break;
                    }
                    break;
                case 1:
                    alarmTimeToSave = time;
                    break;
                default:
                    alarmTimeToSave = time;
                    break;
            }
            Log.d(TAG, "saveSpecificTime: " + alarmTimeToSave);
            getDefaultSharedPreferences(context).edit().putLong(name, alarmTimeToSave).apply();
        } else {
            Log.d(TAG, "saveSpecificTime: invalid alarm time");
        }
    }

    public static String getAlarmTypeName(int type) {
        switch (type) {
            case 0:
                return PREF_KEY_ALARM_TIME;
            case 1:
                return PREF_KEY_BOOT_UP_TIME;
            default:
                return "";
        }
    }

    public static long getFirstRtcAlarmTimeFromPreference(Context context) {
        List<Long> timeList = new ArrayList<>();
        long bootupTimeInPref = getSpecificAlarmTimeFromPreference(context, 1);
        long clockAlarmTimeInPref = getSpecificAlarmTimeFromPreference(context, 0);
        long currentTime = System.currentTimeMillis();
        Log.d(TAG, "bootupTimeInPref=" + bootupTimeInPref + ", clockAlarmTimeInPref=" + clockAlarmTimeInPref + ", currentTime=" + currentTime);
        if (clockAlarmTimeInPref > currentTime) {
            timeList.add(Long.valueOf(clockAlarmTimeInPref));
        }
        if (bootupTimeInPref > currentTime) {
            timeList.add(Long.valueOf(bootupTimeInPref));
        }
        int size = timeList.size();
        if (size > 0) {
            Collections.sort(timeList);
            Log.d(TAG, "valid alarm Time list: " + timeList.toString());
            return timeList.get(0).longValue();
        }
        Log.d(TAG, "valid alarm Time list size = 0");
        return 0L;
    }

    public static void updatePoweroffAlarmTimeToProperty(long alamTime) {
        // persist.sys.poweralarm.time has no consumers (power_off_alarm daemon
        // uses /mnt/vendor/persist/alarm/ + /dev/rtc0), and vendor_poweroffalarm_app
        // is denied property_socket writes to default_prop under Treble SEPolicy.
        Log.d(TAG, "POWERALARM_TIME_PROPERTY:" + alamTime);
    }

    public static void setProperty(String key, String value) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method set = c.getMethod("set", String.class, String.class);
            set.invoke(c, key, value);
        } catch (Exception e) {
            Log.w(TAG, "Cannot set property " + key + ": " + e.getMessage());
        }
    }

    public static void shutdown(Context context) {
        try {
            PowerManager powerManager = (PowerManager) context.getSystemService("power");
            Class<?> powerClass = Class.forName("android.os.PowerManager");
            Method shutdownMethod = powerClass.getMethod("shutdown", Boolean.TYPE, String.class, Boolean.TYPE);
            shutdownMethod.setAccessible(true);
            if (shutdownMethod != null) {
                Log.d(TAG, "shutdown...");
                shutdownMethod.invoke(powerManager, false, "POWER_OFF_ALARM", false);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void saveRtcAlarmToPreference(Context context, long time) {
        getDefaultSharedPreferences(context).edit().putLong(PREF_KEY_RTC_ALARM_TIME, time).apply();
    }

    public static long getRtcAlarmFromPreference(Context context) {
        return getDefaultSharedPreferences(context).getLong(PREF_KEY_RTC_ALARM_TIME, 0L);
    }
}

