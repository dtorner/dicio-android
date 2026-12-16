package org.stypox.dicio.io.input

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Audio route shared by listening (microphone) and speaking (TTS) while a Bluetooth headset with
 * a microphone is connected (e.g. a helmet intercom):
 * - while held, other apps' audio is paused (transient audio focus);
 * - the microphone is routed to the headset through a SCO link, so the phone's own microphone
 *   (in a pocket, with wind noise) is not used;
 * - the TTS can play through the same SCO link ([retainIfRouted]), so the audio doesn't jump
 *   between the headset's call channel, the phone speaker and the headset's music channel
 *   between listening and answering.
 *
 * Holders are counted; when the last one releases, the route is kept for [LINGER_MILLIS] in case
 * the next step (answer, follow-up question) needs it again, and only then torn down.
 */
object BluetoothMicRouter {
    private val TAG = BluetoothMicRouter::class.simpleName
    private const val SCO_CONNECT_TIMEOUT_MILLIS = 1500L
    private const val SCO_SETTLE_MILLIS = 200L
    private const val POLL_MILLIS = 50L
    private const val LINGER_MILLIS = 1500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var audioManager: AudioManager? = null

    private var holders = 0
    private var pendingRelease: Job? = null
    private var setUp = false // focus requested and, if possible, SCO routed
    private var routedToBluetooth = false
    private var usedLegacySco = false
    private var previousMode = AudioManager.MODE_NORMAL
    private var focusRequest: AudioFocusRequest? = null
    private val legacyFocusListener = AudioManager.OnAudioFocusChangeListener { }

    private fun init(context: Context) {
        if (audioManager == null) {
            audioManager = getSystemService(context.applicationContext, AudioManager::class.java)
        }
    }

    /** Whether the route currently goes through a Bluetooth headset (SCO). */
    val isRoutedToBluetooth: Boolean
        @Synchronized get() = routedToBluetooth

    /**
     * For listening: pauses other audio and, if possible, routes the microphone to the Bluetooth
     * headset, waiting (at most [SCO_CONNECT_TIMEOUT_MILLIS]) for the link to be up so that the
     * first words are not lost. Must be balanced by [release].
     */
    suspend fun acquire(context: Context) {
        init(context)
        val am = audioManager ?: return
        val needsSetUp = synchronized(this) {
            holders += 1
            pendingRelease?.cancel()
            pendingRelease = null
            if (setUp) {
                false
            } else {
                setUp = true
                true
            }
        }
        if (!needsSetUp) {
            return // already routed (e.g. the TTS just finished answering)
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

    /**
     * For speaking: if the route currently goes through the Bluetooth headset, keeps it up while
     * speaking. Never sets up a new route (that would delay the answer). Must be balanced by
     * [release] only if it returned true.
     */
    @Synchronized
    fun retainIfRouted(): Boolean {
        if (!setUp || !routedToBluetooth || !isScoActive()) {
            return false
        }
        holders += 1
        pendingRelease?.cancel()
        pendingRelease = null
        return true
    }

    @Synchronized
    fun release() {
        if (holders == 0) {
            return
        }
        holders -= 1
        if (holders > 0 || !setUp) {
            return
        }
        pendingRelease?.cancel()
        pendingRelease = scope.launch {
            delay(LINGER_MILLIS)
            synchronized(this@BluetoothMicRouter) {
                if (holders == 0) {
                    tearDown()
                }
            }
        }
    }

    /**
     * Whether the SCO link is really up right now. Speaking with the voice communication usage
     * when it isn't would send the answer to the phone's earpiece instead of the helmet.
     */
    private fun isScoActive(): Boolean {
        val am = audioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !usedLegacySco) {
            am.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        } else {
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn
        }
    }

    private fun tearDown() {
        val am = audioManager ?: return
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
            setUp = false
            pendingRelease = null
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
        synchronized(this) { routedToBluetooth = true }

        // the request is asynchronous, wait for the device to actually be selected
        val selected = withTimeoutOrNull(SCO_CONNECT_TIMEOUT_MILLIS) {
            while (am.communicationDevice?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                delay(POLL_MILLIS)
            }
            true
        } ?: false

        if (!selected) {
            // the headset didn't open the link (busy, intercom in a group talk...): go back to
            // normal instead of leaving the audio in a half-switched state, and use the phone mic
            Log.w(TAG, "Bluetooth headset not selected in time, using the phone microphone")
            am.clearCommunicationDevice()
            am.mode = previousMode
            synchronized(this) { routedToBluetooth = false }
            return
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
        synchronized(this) {
            routedToBluetooth = true
            usedLegacySco = true
        }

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
}
