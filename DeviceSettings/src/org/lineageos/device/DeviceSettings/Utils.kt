/*
 * Copyright (C) 2018 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.DeviceSettings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

/** Same file the preference-based UI used (`PreferenceManager.getDefaultSharedPreferences`). */
fun Context.defaultPrefs(): SharedPreferences =
    getSharedPreferences("${packageName}_preferences", Context.MODE_PRIVATE)

object Utils {

    private const val TAG = "DeviceSettingsUtils"
    private const val UI_PREFS = "band_lock_prefs"
    private const val KEY_DYNAMIC_COLORS = "use_dynamic_colors"

    /** Write a string value to the specified file using NIO. */
    @JvmStatic
    fun writeValue(filename: String?, value: String?) {
        if (filename == null || value == null) return
        try {
            Files.write(Paths.get(filename), value.toByteArray(Charsets.UTF_8), StandardOpenOption.WRITE)
        } catch (e: IOException) {
            Log.e(TAG, "Failed to write value to $filename", e)
        }
    }

    /** Reads the first line of a file, trimmed; null if unreadable or empty. */
    @JvmStatic
    fun readLine(filename: String?): String? {
        if (filename == null) return null
        return try {
            Files.readAllLines(Paths.get(filename), Charsets.UTF_8).firstOrNull()?.trim()
        } catch (e: IOException) {
            null
        }
    }

    @JvmStatic
    fun getFileValue(filename: String?, defValue: String): String = readLine(filename) ?: defValue

    @JvmStatic
    fun getFileValueAsBoolean(filename: String?, defValue: Boolean): Boolean {
        val v = readLine(filename) ?: return defValue
        return v != "0"
    }

    @JvmStatic
    fun fileExists(filename: String?): Boolean = filename != null && File(filename).exists()

    @JvmStatic
    fun fileWritable(filename: String?): Boolean = filename != null && File(filename).canWrite()

    /** User choice between Material You colours and the warm-peach fallback palette. */
    @JvmStatic
    fun useDynamicColors(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DYNAMIC_COLORS, true)

    @JvmStatic
    fun setUseDynamicColors(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DYNAMIC_COLORS, enabled).apply()
    }
}
