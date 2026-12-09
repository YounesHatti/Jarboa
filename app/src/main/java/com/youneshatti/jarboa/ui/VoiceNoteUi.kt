package com.youneshatti.jarboa.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.youneshatti.jarboa.R
import com.youneshatti.jarboa.VoiceRecording
import com.youneshatti.jarboa.data.attachment.VoicePlayback
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File

@Composable
internal fun VoiceRecordButton(enabled: Boolean, onStart: () -> Unit, onPermissionDenied: () -> Unit) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var askingPermission by remember { mutableStateOf(false) }
    var startAfterPermission by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askingPermission = false
        if (granted) startAfterPermission = true else onPermissionDenied()
    }
    LaunchedEffect(startAfterPermission, lifecycleState, enabled) {
        if (startAfterPermission && lifecycleState == Lifecycle.State.RESUMED) {
            startAfterPermission = false
            if (enabled) onStart()
        }
    }
    FilledIconButton(
        enabled = enabled && !askingPermission && !startAfterPermission,
        modifier = Modifier.size(56.dp),
        onClick = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                onStart()
            } else {
                askingPermission = true
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
    ) {
        Icon(painterResource(R.drawable.ic_voice_mic), contentDescription = "Record voice note")
    }
}

@Composable
internal fun VoiceRecordingBar(
    recording: VoiceRecording,
    onFinish: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val elapsed by produceState(0L, recording.startedAt, recording.finishing) {
        val startedAt = recording.startedAt ?: return@produceState
        while (true) {
            value = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            if (recording.finishing) break
            delay(250)
        }
    }
    Row(
        modifier = modifier.fillMaxWidth().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                when {
                    recording.finishing -> "Finishing…"
                    recording.startedAt == null -> "Starting…"
                    else -> "Recording"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (recording.startedAt != null) {
                Text(voiceTime(elapsed), style = MaterialTheme.typography.labelMedium)
            }
        }
        TextButton(enabled = !recording.finishing, onClick = { onFinish(false) }) { Text("Discard") }
        Button(enabled = recording.startedAt != null && !recording.finishing, onClick = { onFinish(true) }) {
            Text("Stop")
        }
    }
}

@Composable
internal fun VoiceNotePlayback(
    file: File,
    playback: StateFlow<VoicePlayback?>,
    onToggle: () -> Unit,
    title: String = "Voice note",
    enabled: Boolean = true,
) {
    val matchingPlayback = remember(file, playback) {
        playback.map { it?.takeIf { current -> current.file == file } }.distinctUntilChanged()
    }
    val current by matchingPlayback.collectAsStateWithLifecycle(initialValue = null)
    val snapshot = current
    val color = LocalContentColor.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggle, enabled = enabled && snapshot?.preparing != true) {
            if (snapshot?.playing == true) {
                Icon(painterResource(R.drawable.ic_voice_pause), contentDescription = "Pause voice note")
            } else {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play voice note")
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            when {
                snapshot?.preparing == true -> Text("Loading audio…", style = MaterialTheme.typography.labelSmall)
                snapshot?.error != null -> Text(snapshot.error, style = MaterialTheme.typography.bodySmall)
                snapshot != null && snapshot.durationMillis > 0 -> {
                    LinearProgressIndicator(
                        progress = { (snapshot.positionMillis.toFloat() / snapshot.durationMillis).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        color = color,
                        trackColor = color.copy(alpha = 0.20f),
                    )
                    Text(
                        "${voiceTime(snapshot.positionMillis.toLong())} / ${voiceTime(snapshot.durationMillis.toLong())}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

private fun voiceTime(millis: Long): String {
    val seconds = millis / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
