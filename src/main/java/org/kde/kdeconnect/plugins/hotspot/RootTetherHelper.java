/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot;

import android.content.Context;
import android.net.TetheringManager;
import android.os.Looper;
import android.provider.Settings;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tiny helper launched through {@code su} and {@code app_process} on rooted devices.
 *
 * The app itself runs as an unprivileged UID, so an OEM tethering service may reject
 * its TetheringManager calls even after WRITE_SETTINGS is granted. A root process
 * can call the same API successfully. This class is intentionally dependency-free
 * and runs in a fresh process, not in the KDE Connect app process.
 */
public final class RootTetherHelper {
    private RootTetherHelper() {
    }

    public static void main(String[] args) {
        int exitCode = 1;
        try {
            Looper.prepareMainLooper();
            Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
            Object activityThread = activityThreadClass.getMethod("systemMain").invoke(null);
            Context context = (Context) activityThreadClass
                    .getMethod("getSystemContext")
                    .invoke(activityThread);
            TetheringManager manager = context.getSystemService(TetheringManager.class);
            if (manager == null) {
                System.err.println("TetheringManager unavailable");
                System.exit(2);
            }

            boolean enable = args.length == 0 || !"stop".equals(args[0]);
            System.out.println("canWrite=" + Settings.System.canWrite(context));

            ExecutorService executor = Executors.newSingleThreadExecutor();
            CountDownLatch latch = new CountDownLatch(1);
            final boolean[] success = {false};
            TetheringManager.TetheringRequest request =
                    new TetheringManager.TetheringRequest.Builder(
                            TetheringManager.TETHERING_WIFI).build();

            if (enable) {
                manager.startTethering(request, executor, new TetheringManager.StartTetheringCallback() {
                    @Override
                    public void onTetheringStarted() {
                        success[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onTetheringFailed(int error) {
                        // A previous request may already be active (for example if
                        // the normal app-initiated attempt left one behind).
                        if (error == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST) {
                            success[0] = true;
                        } else {
                            System.err.println("start failed: " + error);
                        }
                        latch.countDown();
                    }
                });
            } else {
                manager.stopTethering(request, executor, new TetheringManager.StopTetheringCallback() {
                    @Override
                    public void onStopTetheringSucceeded() {
                        success[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onStopTetheringFailed(int error) {
                        // The request may belong to the app's normal TetheringManager
                        // path, or the hotspot may already be off. Try the root-only
                        // "cmd wifi stop-softap" fallback after the callback.
                        if (error != TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST
                                && error != TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST) {
                            System.err.println("stop failed: " + error);
                        }
                        latch.countDown();
                    }
                });
            }

            latch.await();
            if (!enable && !success[0]) {
                // The TetheringManager request did not match an active request. The
                // root shell can stop the SoftAP directly, which also covers a hotspot
                // that was enabled outside KDE Connect.
                success[0] = stopSoftApFromRootShell();
            }
            exitCode = success[0] ? 0 : 1;
        } catch (Throwable throwable) {
            throwable.printStackTrace();
        }
        System.exit(exitCode);
    }

    private static boolean stopSoftApFromRootShell() {
        try {
            Process process = new ProcessBuilder("/system/bin/cmd", "wifi", "stop-softap")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                process.destroy();
                return false;
            }
            return process.exitValue() == 0;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }
}
