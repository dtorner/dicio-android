package org.stypox.dicio.io.input

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat.getSystemService
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * While Dicio listens:
 * - asks other apps to pause their audio (transient audio focus), so music doesn't cover the
 *   assistant and the user can hear the "listening" sound;
 * - if a Bluetooth headset with a microphone is connected (e.g. a helmet intercom), routes the
 *   microphone to it through a SCO link, so the phone's own microphone (in a pocket, with wind
 *   noise) is not used.
 *
 * Everything is undone by [release]. Both methods are safe to call more than once.
 */
class BluetoothMicRouter(context: Context) {
    private val audioManager: AudioManager? = getSystemService(context, AudioManager::class.java)

    private var acquired = false
    private var routedToBluetooth = false
    private var usedLegacySco = false
    private var previousMode = AudioManager.MODE_NORMAL
    private var focusRequest: AudioFocusRequest? = null
    private val legacyFocusListener = AudioManager.OnAudioFocusChangeListener { }

    /**
     * Pauses other audio and, if possible, routes the microphone to the Bluetooth headset,
     * waiting (at most [SCO_CONNECT_TIMEOUT_MILLIS]) for the link to be up so that the first
     * words are not lost.
     */
    suspend fun acquire() {
        val am = audioManager ?: return
        synchronized(this) {
            if (acquired) return
            acquired = true
        }

        requestAudioFocus(am)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                routeModern(am)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                routeLegacy(am)
            }
            // below Android 6 there is no reliable way to know whether a headset is connected
        } catch (e: Exception) {
            // never let audio routing problems prevent listening with the phone mic
            Log.e(TAG, "Could not route microphone to Bluetooth", e)
        }
    }

    fun release() {
        val am = audioManager ?: return
        synchronized(this) {
            if (!acquired) return
            acquired = false
        }

        try {
            if (routedToBluetooth) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !usedLegacySco) {
                    am.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    am.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    am.stopBluetoothSco()
                }
                am.mode = previousMode
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not restore audio routing", e)
        } finally {
            routedToBluetooth = false
            usedLegacySco = false
        }

        abandonAudioFocus(am)
    }

    private suspend fun routeModern(am: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val device = am.availableCommunicationDevices
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?: return // no Bluetooth headset: keep using the phone microphone

        previousMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (!am.setCommunicationDevice(device)) {
            am.mode = previousMode
            Log.w(TAG, "setCommunicationDevice refused the Bluetooth headset")
            return
        }
        routedToBluetooth = true

        // the request is asynchronous, wait for the device to actually be selected
        withTimeoutOrNull(SCO_CONNECT_TIMEOUT_MILLIS) {
            while (am.communicationDevice?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                delay(POLL_MILLIS)
            }
        }
        // the SCO audio link itself needs a little more time after the device is selected
        delay(SCO_SETTLE_MILLIS)
    }

    private suspend fun routeLegacy(am: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val hasBluetoothMic = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        @Suppress("DEPRECATION")
        if (!hasBluetoothMic || !am.isBluetoothScoAvailableOffCall) return

        previousMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        am.startBluetoothSco()
        @Suppress("DEPRECATION")
        am.isBluetoothScoOn = true
        routedToBluetooth = true
        usedLegacySco = true

        // there is no simple synchronous way to know when the link is up: wait a fixed time
        delay(SCO_CONNECT_TIMEOUT_MILLIS)
    }

    private fun requestAudioFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener { }
                .build()
            focusRequest = request
            am.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                legacyFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            )
        }
    }

    private fun abandonAudioFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(legacyFocusListener)
        }
    }

    companion object {
        private val TAG = BluetoothMicRouter::class.simpleName
        private const val SCO_CONNECT_TIMEOUT_MILLIS = 2000L
        private const val SCO_SETTLE_MILLIS = 300L
        private const val POLL_MILLIS = 100L
    }
}
