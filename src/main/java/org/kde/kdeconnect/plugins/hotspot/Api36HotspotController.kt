/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.content.Context
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor

/**
 * Android 16 (API 36) finally exposes [TetheringManager] in the public SDK.
 *
 * Even there, toggling hotspots is restricted: the platform accepts either the
 * signature-level TETHER_PRIVILEGED permission or the special WRITE_SETTINGS
 * permission. The latter can be granted by the user in system settings, but some
 * OEMs with a carrier provisioning app still reject the request. All failures are
 * reported back to the other device so its UI can fall back to opening the system
 * hotspot settings.
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class Api36HotspotController(context: Context) : HotspotController {
    private val context = context.applicationContext
    private val tetheringManager = context.getSystemService(TetheringManager::class.java)
    private val executor: Executor = ContextCompat.getMainExecutor(this.context)

    private var lastKnownEnabled: Boolean? = null
    private var activeRequest: TetheringManager.TetheringRequest? = null
    private var stateCallback: ((Boolean) -> Unit)? = null

    private val eventCallback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            val enabled = interfaces.any { it.type == TetheringManager.TETHERING_WIFI }
            lastKnownEnabled = enabled
            stateCallback?.invoke(enabled)
        }
    }

    override val available: Boolean
        get() = tetheringManager != null

    override fun start(onStateChanged: (Boolean) -> Unit) {
        stateCallback = onStateChanged
        try {
            tetheringManager?.registerTetheringEventCallback(executor, eventCallback)
        } catch (e: Throwable) {
            Log.w(TAG, "Could not register tethering callback", e)
        }
    }

    override fun stop() {
        stateCallback = null
        try {
            tetheringManager?.unregisterTetheringEventCallback(eventCallback)
        } catch (e: Throwable) {
            Log.w(TAG, "Could not unregister tethering callback", e)
        }
    }

    override fun currentEnabled(): Boolean? = lastKnownEnabled

    override fun setEnabled(enable: Boolean, callback: (HotspotResult) -> Unit) {
        val manager = tetheringManager
        if (manager == null) {
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.UNSUPPORTED))
            return
        }

        // Don't short-circuit on the cached state: it can lag behind a manual change
        // in system settings. The platform calls below are made idempotent by
        // handling DUPLICATE_REQUEST/UNKNOWN_REQUEST explicitly.
        if (enable) {
            startHotspot(manager, callback)
        } else {
            stopHotspot(manager, callback)
        }
    }

    private fun startHotspot(
        manager: TetheringManager,
        callback: (HotspotResult) -> Unit,
    ) {
        val request = activeRequest ?: try {
            TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
        } catch (e: Exception) {
            Log.e(TAG, "Could not build tethering request", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.FAILED))
            return
        }
        activeRequest = request

        try {
            manager.startTethering(
                request,
                executor,
                object : TetheringManager.StartTetheringCallback {
                    override fun onTetheringStarted() {
                        lastKnownEnabled = true
                        activeRequest = request
                        callback(HotspotResult(enabled = true))
                    }

                    override fun onTetheringFailed(error: Int) {
                        Log.w(
                            TAG,
                            "onTetheringFailed error=$error canWrite=${Settings.System.canWrite(context)}",
                        )
                        if (error == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST) {
                            // Someone (including an earlier KDE Connect request) already
                            // enabled the hotspot. The requested state is reached.
                            lastKnownEnabled = true
                            callback(HotspotResult(enabled = true))
                            return
                        }
                        if (activeRequest === request) {
                            activeRequest = null
                        }
                        callback(HotspotResult(enabled = lastKnownEnabled, error = mapError(error)))
                    }
                },
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "No permission to start tethering", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = permissionError()))
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "Tethering start is not supported", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.UNSUPPORTED))
        } catch (e: LinkageError) {
            Log.w(TAG, "Tethering start API is unavailable", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.UNSUPPORTED))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start tethering", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.FAILED))
        }
    }

    private fun stopHotspot(
        manager: TetheringManager,
        callback: (HotspotResult) -> Unit,
        retryWithNewRequest: Boolean = true,
    ) {
        // If the hotspot was turned on outside KDE Connect we don't have the original
        // request. A request with the same type is the closest public API we have; if
        // the platform rejects it, retry once with a fresh request, then fall back to
        // the manual settings UI.
        val request = activeRequest ?: try {
            TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
        } catch (e: Exception) {
            Log.e(TAG, "Could not build tethering request", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.FAILED))
            return
        }

        try {
            manager.stopTethering(
                request,
                executor,
                object : TetheringManager.StopTetheringCallback {
                    override fun onStopTetheringSucceeded() {
                        lastKnownEnabled = false
                        activeRequest = null
                        callback(HotspotResult(enabled = false))
                    }

                    override fun onStopTetheringFailed(error: Int) {
                        if (error == TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST) {
                            if (lastKnownEnabled == false) {
                                // Already off: stopping is idempotent.
                                callback(HotspotResult(enabled = false))
                            } else if (retryWithNewRequest && activeRequest != null) {
                                activeRequest = null
                                stopHotspot(manager, callback, retryWithNewRequest = false)
                            } else {
                                // The hotspot may have been enabled outside KDE Connect,
                                // so its request is unknown to us. Don't claim success.
                                callback(
                                    HotspotResult(
                                        enabled = lastKnownEnabled,
                                        error = HotspotError.FAILED,
                                    ),
                                )
                            }
                            return
                        }
                        if (error == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST) {
                            if (lastKnownEnabled == false) {
                                callback(HotspotResult(enabled = false))
                            } else {
                                callback(
                                    HotspotResult(
                                        enabled = lastKnownEnabled,
                                        error = HotspotError.FAILED,
                                    ),
                                )
                            }
                            return
                        }
                        callback(HotspotResult(enabled = lastKnownEnabled, error = mapError(error)))
                    }
                },
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "No permission to stop tethering", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = permissionError()))
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "Tethering stop is not supported", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.UNSUPPORTED))
        } catch (e: LinkageError) {
            Log.w(TAG, "Tethering stop API is unavailable", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.UNSUPPORTED))
        } catch (e: Exception) {
            Log.e(TAG, "Could not stop tethering", e)
            callback(HotspotResult(enabled = lastKnownEnabled, error = HotspotError.FAILED))
        }
    }

    /**
     * WRITE_SETTINGS is not enough on some OEM builds: the system returns the
     * permission error even when the user granted it, because a vendor service
     * additionally requires a signature/privileged permission.
     */
    private fun permissionError(): HotspotError =
        if (Settings.System.canWrite(context)) {
            HotspotError.RESTRICTED
        } else {
            HotspotError.PERMISSION
        }

    private fun mapError(error: Int): HotspotError = when (error) {
        TetheringManager.TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION,
        TetheringManager.TETHER_ERROR_NO_ACCESS_TETHERING_PERMISSION -> permissionError()

        TetheringManager.TETHER_ERROR_UNSUPPORTED,
        TetheringManager.TETHER_ERROR_UNKNOWN_TYPE,
        TetheringManager.TETHER_ERROR_SERVICE_UNAVAIL -> HotspotError.UNSUPPORTED

        TetheringManager.TETHER_ERROR_PROVISIONING_FAILED,
        TetheringManager.TETHER_ERROR_ENTITLEMENT_UNKNOWN -> HotspotError.PROVISIONING

        else -> HotspotError.FAILED
    }

    override fun openHotspotSettings() = HotspotIntents.openHotspotSettings(context)

    override fun openWriteSettings() = HotspotIntents.openWriteSettings(context)

    companion object {
        private const val TAG = "Api36Hotspot"
    }
}
