package com.youneshatti.jarboa.data.attachment

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

private const val MAX_RECORDING_MILLIS = 5 * 60 * 1000L

/** Returns true only after a complete recording has been finalized for explicit preview and send. */
@Suppress("DEPRECATION")
internal suspend fun recordVoiceNote(
    context: Context,
    file: File,
    finish: CompletableDeferred<Boolean>,
    onStarted: (Long) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    if (finish.isCompleted) return@withContext false
    check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
    try {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioChannels(1)
        recorder.setAudioEncodingBitRate(64_000)
        recorder.setOutputFile(file)
        recorder.setOnErrorListener { _, _, _ ->
            finish.completeExceptionally(IOException("Voice recording failed"))
        }
        recorder.prepare()

        // Activity pause and chat changes signal finish on the main thread. Check the
        // signal here too so a slow prepare cannot start the microphone after leaving.
        val started = withContext(Dispatchers.Main.immediate) {
            if (finish.isCompleted) {
                false
            } else {
                recorder.start()
                onStarted(SystemClock.elapsedRealtime())
                true
            }
        }
        if (!started) return@withContext false

        val keep = withTimeoutOrNull(MAX_RECORDING_MILLIS) { finish.await() } ?: true
        if (!keep) return@withContext false
        recorder.stop()
        check(file.length() in 1L..EncryptedAttachment.MAX_BYTES)
        true
    } finally {
        recorder.release()
    }
}
