/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.content.Context
import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Runs [RootTetherHelper] in a root process. This is only used after the normal
 * TetheringManager path reports an OEM restriction and the user has rooted the
 * device. It is deliberately best-effort: any failure falls back to the normal
 * error UI.
 */
internal object RootTetherBridge {
    private const val TAG = "RootTetherBridge"
    private const val TIMEOUT_SECONDS = 20L

    fun setEnabled(context: Context, enable: Boolean): Boolean {
        val action = if (enable) "start" else "stop"
        val classPath = context.packageCodePath
        val helper = RootTetherHelper::class.java.name
        val command =
            "CLASSPATH='$classPath' /system/bin/app_process /system/bin $helper $action"

        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!finished) {
                process.destroy()
                Log.w(TAG, "Root hotspot helper timed out: $output")
                false
            } else {
                val success = process.exitValue() == 0
                if (success) {
                    Log.i(TAG, "Root hotspot helper succeeded: $output")
                } else {
                    Log.w(TAG, "Root hotspot helper failed (${process.exitValue()}): $output")
                }
                success
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not run root hotspot helper", e)
            false
        }
    }
}
