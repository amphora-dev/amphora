package app.amphora.sdk.internal.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat
import app.amphora.sdk.internal.AmphoraLog

/**
 * Host-side audio integration for a running `:wine` session:
 * - requests [AudioManager.AUDIOFOCUS_GAIN] with [AudioAttributes.USAGE_GAME] so other media
 *   apps pause cleanly while a game runs;
 * - observes [AudioManager.ACTION_AUDIO_BECOMING_NOISY] (headphone / Bluetooth disconnect) for
 *   diagnostics while `wineaaudio.drv` handles AAudio stream reopen on its error callback.
 *
 * All operations are best-effort: on Android 15+, background focus denial or missing audio service
 * must never block or fail session startup.
 */
internal class SessionAudio(private val context: Context, private val log: (String) -> Unit) {
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiver: BroadcastReceiver? = null
    private var acquired = false
    private var focusLost = false

    fun acquire() {
        if (acquired) return
        acquired = true

        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                        log("audio becoming noisy (output route disconnected)")
                    }
                }
            }
        try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiver = receiver
        } catch (e: RuntimeException) {
            AmphoraLog.w("failed to register ACTION_AUDIO_BECOMING_NOISY receiver", e)
        }

        requestFocus()
    }

    /** Re-requests audio focus when returning to the foreground after a permanent focus loss. */
    fun onForeground() {
        if (!acquired || !focusLost) return
        requestFocus()
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        val request =
            focusRequest ?: run {
                val attrs =
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS) {
                            focusLost = true
                        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                            focusLost = false
                        }
                        log("audio focus change: ${focusChangeName(change)}")
                    }.build()
                    .also { focusRequest = it }
            }
        try {
            val result = am.requestAudioFocus(request)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focusLost = false
            log("audio focus request: ${focusResultName(result)}")
        } catch (e: RuntimeException) {
            AmphoraLog.w("requestAudioFocus failed", e)
            log("warn: audio focus request failed: ${e.message}")
        }
    }

    fun release() {
        if (!acquired) return
        acquired = false
        focusLost = false

        noisyReceiver?.let { receiver ->
            noisyReceiver = null
            try {
                context.unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                AmphoraLog.w("ACTION_AUDIO_BECOMING_NOISY receiver already unregistered", e)
            }
        }
        focusRequest?.let { request ->
            focusRequest = null
            try {
                audioManager?.abandonAudioFocusRequest(request)
            } catch (e: RuntimeException) {
                AmphoraLog.w("abandonAudioFocusRequest failed", e)
            }
        }
    }

    private fun focusResultName(result: Int): String = when (result) {
        AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "GRANTED"
        AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "DELAYED"
        AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "FAILED"
        else -> "UNKNOWN($result)"
    }

    private fun focusChangeName(change: Int): String = when (change) {
        AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
        AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_TRANSIENT_CAN_DUCK"
        else -> "UNKNOWN($change)"
    }
}
