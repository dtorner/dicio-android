package org.stypox.dicio.io.input.handsfree

import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.stypox.dicio.R
import org.stypox.dicio.di.SkillContextInternal
import org.stypox.dicio.di.SttInputDeviceWrapper
import org.stypox.dicio.eval.SkillEvaluator
import org.stypox.dicio.io.input.SttState
import org.stypox.dicio.util.BaseActivity
import javax.inject.Inject

/**
 * Small hands-free interface, opened by a headset voice command (e.g. "Hi Max" on a helmet
 * intercom, sent as VOICE_COMMAND) instead of the full Dicio screen. It shows a small card at
 * the bottom, over the lock screen, listens, answers, and closes by itself when done, so the
 * screen can go off again.
 *
 * Android only lets an app use the microphone while it has a visible window (or a foreground
 * service with a notification), so the screen has to turn on while this is open.
 */
@AndroidEntryPoint
class HandsFreeActivity : BaseActivity() {

    @Inject
    lateinit var skillEvaluator: SkillEvaluator
    @Inject
    lateinit var sttInputDevice: SttInputDeviceWrapper
    @Inject
    lateinit var skillContext: SkillContextInternal

    private var autoCloseJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()

        // interactions that already existed are not shown, only the ones of this session
        val interactionsBefore = skillEvaluator.state.value.interactions.size

        composeSetContent {
            HandsFreeCard(
                interactionsBefore = interactionsBefore,
                onDismiss = { finish() },
            )
        }

        startListening()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // "Hi Max" again while the card is open: listen again
        startListening()
    }

    // Note: no finish() in onStop(). When the activity is started with the screen off and the
    // phone locked, Android runs it through start/stop cycles while the screen turns on and the
    // lock screen settles, and finishing there killed the card (and the microphone) right away.
    // The auto-close loop below also closes the card when another app (player, call) is on top.

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        // the screen must stay on while listening, or Android cuts the microphone
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // opened from the lock screen (phone in a pocket): minimum brightness for this window only,
        // the system brightness goes back to normal as soon as the card closes
        val keyguard = ContextCompat.getSystemService(this, KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            window.attributes = window.attributes.apply {
                screenBrightness = MIN_BRIGHTNESS
            }
        }
    }

    private fun startListening() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStartMillis < DUPLICATE_INTENT_MILLIS) {
            // some headsets/phones send the voice command twice
            Log.w(TAG, "Ignoring duplicate voice command")
            return
        }
        lastStartMillis = now

        sttInputDevice.tryLoad(skillEvaluator::processInputEvent)
        scheduleAutoClose()
    }

    /**
     * Closes the card once nothing is happening anymore (not listening, not evaluating, not
     * speaking) for [IDLE_CLOSE_MILLIS], or after [MAX_OPEN_MILLIS] in any case.
     */
    private fun scheduleAutoClose() {
        autoCloseJob?.cancel()
        autoCloseJob = lifecycleScope.launch {
            val openedAt = SystemClock.elapsedRealtime()
            delay(START_GRACE_MILLIS) // let listening start
            var idleSince: Long? = null
            while (true) {
                delay(POLL_MILLIS)
                val now = SystemClock.elapsedRealtime()
                if (now - openedAt > MAX_OPEN_MILLIS) {
                    break
                }

                val stt = sttInputDevice.uiState.value
                val busy = stt is SttState.Listening ||
                    stt is SttState.WaitingForResult ||
                    stt is SttState.Loading ||
                    skillEvaluator.state.value.pendingQuestion != null ||
                    skillContext.speechOutputDevice.isSpeaking

                if (busy) {
                    idleSince = null
                } else if (idleSince == null) {
                    idleSince = now
                } else if (now - idleSince > idleCloseMillis(stt)) {
                    break
                }
            }
            finish()
        }
    }

    private fun idleCloseMillis(stt: SttState?): Long =
        if (needsSetup(stt)) SETUP_MESSAGE_MILLIS else IDLE_CLOSE_MILLIS

    @Composable
    private fun HandsFreeCard(interactionsBefore: Int, onDismiss: () -> Unit) {
        val stt by sttInputDevice.uiState.collectAsState()
        val log by skillEvaluator.state.collectAsState()

        val newInteractions = log.interactions.drop(interactionsBefore)
        val lastAnswer = newInteractions.lastOrNull()?.questionsAnswers?.lastOrNull()
        val pending = log.pendingQuestion

        // tapping outside the card closes it
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(12.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Start,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = if (stt is SttState.Listening) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = statusText(stt, pending != null),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    // what the user said, then the answer of the skill
                    val question = pending?.userInput ?: lastAnswer?.question
                    if (!question.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = question,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (pending == null && lastAnswer != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        lastAnswer.answer.GraphicalOutput(skillContext)
                    }
                }
            }
        }
    }

    @Composable
    private fun statusText(stt: SttState?, evaluating: Boolean): String = when {
        needsSetup(stt) -> stringResource(R.string.handsfree_setup_needed)
        stt is SttState.Listening -> stringResource(R.string.handsfree_listening)
        evaluating || stt is SttState.WaitingForResult || stt is SttState.Loading ->
            stringResource(R.string.handsfree_thinking)
        else -> stringResource(R.string.app_name)
    }

    private fun needsSetup(stt: SttState?): Boolean =
        stt is SttState.NoMicrophonePermission ||
            stt is SttState.NotAvailable ||
            stt is SttState.NotDownloaded ||
            stt is SttState.ErrorDownloading ||
            stt is SttState.ErrorUnzipping ||
            stt is SttState.ErrorLoading

    companion object {
        private val TAG = HandsFreeActivity::class.simpleName
        private const val DUPLICATE_INTENT_MILLIS = 1000L
        private const val START_GRACE_MILLIS = 1500L
        private const val POLL_MILLIS = 250L
        private const val IDLE_CLOSE_MILLIS = 1500L
        private const val SETUP_MESSAGE_MILLIS = 4000L
        private const val MAX_OPEN_MILLIS = 90_000L
        // 0 would mean "turn the backlight off" on some devices, keep it just above
        private const val MIN_BRIGHTNESS = 0.01f

        private var lastStartMillis = 0L
    }
}
