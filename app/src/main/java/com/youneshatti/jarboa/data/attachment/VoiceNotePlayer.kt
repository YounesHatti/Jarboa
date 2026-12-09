package com.youneshatti.jarboa.data.attachment

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

internal data class VoicePlayback(
    val file: File,
    val preparing: Boolean = false,
    val playing: Boolean = false,
    val positionMillis: Int = 0,
    val durationMillis: Int = 0,
    val error: String? = null,
)

/** One foreground player. Its only inputs are private, already verified files or local drafts. */
internal class VoiceNotePlayer(private val context: Context, private val scope: CoroutineScope) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }
        .build()
    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }
    private var receiverRegistered = false
    private var focusHeld = false
    private var player: MediaPlayer? = null
    private var progressJob: Job? = null
    private val mutableState = MutableStateFlow<VoicePlayback?>(null)
    val state = mutableState.asStateFlow()

    fun toggle(file: File) {
        val current = mutableState.value
        val active = player
        if (current?.file == file && active != null) {
            if (!current.preparing) {
                if (current.playing) pause() else play(active)
            }
            return
        }
        stop()
        mutableState.value = VoicePlayback(file, preparing = true)
        try {
            val next = MediaPlayer().also { player = it }
            next.setAudioAttributes(attributes)
            // A local descriptor precludes MediaPlayer making its own network request.
            file.inputStream().use { next.setDataSource(it.fd) }
            next.setOnPreparedListener {
                if (player === next) {
                    mutableState.value = VoicePlayback(file, durationMillis = next.duration.coerceAtLeast(0))
                    play(next)
                }
            }
            next.setOnCompletionListener {
                if (player === next) {
                    releaseAudio()
                    mutableState.value = mutableState.value?.copy(playing = false, positionMillis = 0)
                }
            }
            next.setOnErrorListener { _, _, _ ->
                if (player === next) fail("This audio could not be played.")
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            fail("This audio could not be played.")
        }
    }

    private fun play(active: MediaPlayer) {
        try {
            if (audioManager?.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                fail("Audio is busy. Try again.")
                return
            }
            focusHeld = true
            ContextCompat.registerReceiver(
                context, routeReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
            active.start()
            mutableState.value = mutableState.value?.copy(playing = true)
            progressJob = scope.launch {
                while (player === active && mutableState.value?.playing == true) {
                    delay(250)
                    if (player === active && mutableState.value?.playing == true) {
                        try {
                            mutableState.value = mutableState.value?.copy(positionMillis = active.currentPosition)
                        } catch (_: IllegalStateException) {
                            fail("This audio could not be played.")
                        }
                    }
                }
            }
        } catch (_: Exception) {
            fail("This audio could not be played.")
        }
    }

    private fun pause() {
        val active = player ?: return
        val current = mutableState.value?.takeIf { it.playing } ?: return
        try {
            active.pause()
            mutableState.value = current.copy(playing = false, positionMillis = active.currentPosition)
            releaseAudio()
        } catch (_: IllegalStateException) {
            fail("This audio could not be played.")
        }
    }

    private fun releaseAudio() {
        progressJob?.cancel()
        progressJob = null
        if (receiverRegistered) {
            receiverRegistered = false
            context.unregisterReceiver(routeReceiver)
        }
        if (focusHeld) {
            focusHeld = false
            audioManager?.abandonAudioFocusRequest(focusRequest)
        }
    }

    private fun fail(reason: String) {
        val file = mutableState.value?.file
        stop()
        if (file != null) mutableState.value = VoicePlayback(file, error = reason)
    }

    fun stop() {
        val old = player
        player = null
        mutableState.value = null
        old?.release()
        releaseAudio()
    }
}
