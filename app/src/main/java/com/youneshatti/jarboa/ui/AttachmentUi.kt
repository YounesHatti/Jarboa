package com.youneshatti.jarboa.ui

import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.youneshatti.jarboa.MainViewModel
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.isAudioAttachmentExtension
import com.youneshatti.jarboa.data.attachment.isImageAttachmentExtension
import com.youneshatti.jarboa.domain.model.DirectMessage
import com.youneshatti.jarboa.domain.model.MessageEncryption
import com.youneshatti.jarboa.domain.model.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun AttachButton(jid: String, viewModel: MainViewModel, enabled: Boolean) {
    var showPicker by remember { mutableStateOf(false) }
    val draft by viewModel.attachmentDraft.collectAsStateWithLifecycle()
    // Keep the recipient from the launch, even if a notification changes the visible chat.
    var pickerRecipient by rememberSaveable { mutableStateOf(jid) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.selectAttachment(pickerRecipient, it, true) }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.selectAttachment(pickerRecipient, it, false) }
    }
    IconButton(onClick = { showPicker = true }, enabled = enabled && draft == null) {
        Icon(Icons.Default.Add, contentDescription = "Attach photo or file")
    }
    if (showPicker) AlertDialog(
        onDismissRequest = { showPicker = false },
        title = { Text("Attach") },
        text = {
            Column {
                Text("Up to 25 MB, subject to your server's limit. Photos are resized and location metadata is removed. Files are sent unchanged.")
                TextButton(onClick = {
                    pickerRecipient = jid
                    showPicker = false
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("Photo") }
                TextButton(onClick = {
                    pickerRecipient = jid
                    showPicker = false
                    filePicker.launch(arrayOf("*/*"))
                }) { Text("File") }
            }
        },
        confirmButton = { TextButton(onClick = { showPicker = false }) { Text("Cancel") } },
    )
}

@Composable
internal fun AttachmentDraftCard(jid: String, viewModel: MainViewModel, canQueue: Boolean) {
    val current by viewModel.attachmentDraft.collectAsStateWithLifecycle()
    val draft = current ?: return
    val isAudio = draft.selected?.let { isAudioAttachmentExtension(it.extension) } == true
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (draft.jid != jid) Text("Attachment to ${draft.jid}", style = MaterialTheme.typography.labelMedium)
            draft.selected?.let { selected ->
                if (isAudio) {
                    VoiceNotePlayback(
                        selected.file,
                        viewModel.voicePlayback,
                        onToggle = { viewModel.toggleVoicePlayback(jid, selected.file) },
                        title = selected.name,
                        enabled = !draft.working && draft.jid == jid,
                    )
                } else {
                    Text(selected.name, maxLines = 2, style = MaterialTheme.typography.bodyMedium.forChatContent())
                    if (isImageAttachmentExtension(selected.extension)) {
                        PrivateImage(selected.file, Modifier.fillMaxWidth().heightIn(max = 100.dp))
                    }
                    Text("${(selected.size / 1024).coerceAtLeast(1)} KB", style = MaterialTheme.typography.labelSmall)
                }
            }
            draft.status?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            if (draft.working) TransferProgress(null)
            Row {
                TextButton(
                    onClick = viewModel::discardAttachment,
                    enabled = !draft.working || draft.selected == null,
                ) {
                    Text(when {
                        draft.working && draft.selected == null -> "Cancel preparation"
                        isAudio -> "Discard"
                        else -> "Remove"
                    })
                }
                if (!draft.working && draft.selected != null) TextButton(
                    onClick = viewModel::sendAttachment,
                    enabled = canQueue && draft.jid == jid,
                ) {
                    Text(when {
                        draft.needsRetry -> "Retry"
                        isAudio -> "Send voice note"
                        else -> "Send attachment"
                    })
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.AttachmentContent(
    message: DirectMessage,
    viewModel: MainViewModel,
    onPhotoLongPress: (() -> Unit)? = null,
) {
    val queuedAttachment = viewModel.queuedAttachment(message)
    if (queuedAttachment != null) {
        when {
            isImageAttachmentExtension(queuedAttachment.extension) ->
                PhotoAttachment(queuedAttachment, contentDescription = "Queued photo")
            isAudioAttachmentExtension(queuedAttachment.extension) ->
                Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp)) {
                    VoiceNotePlayback(
                        queuedAttachment,
                        viewModel.voicePlayback,
                        onToggle = { viewModel.toggleVoicePlayback(message.conversationJid, queuedAttachment) },
                    )
                }
            else -> Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
                Text("attachment.${queuedAttachment.extension}", style = MaterialTheme.typography.bodyLarge)
                Text("${(queuedAttachment.length() / 1024).coerceAtLeast(1)} KB", style = MaterialTheme.typography.labelSmall)
            }
        }
        if (message.status == MessageStatus.QUEUED) {
            val messageUpload = remember(message.id, viewModel) {
                viewModel.queuedUploadProgress.map { it?.takeIf { upload -> upload.messageId == message.id } }
                    .distinctUntilChanged()
            }
            val progress by messageUpload.collectAsStateWithLifecycle(initialValue = null)
            progress?.let { upload ->
                Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp)) {
                    Text(upload.status, style = MaterialTheme.typography.labelMedium)
                    TransferProgress(upload.percent)
                }
            }
        }
        return
    }
    if (message.queuedAttachmentFileName != null && message.body.isEmpty()) {
        Text("Attachment unavailable", modifier = Modifier.padding(14.dp))
        return
    }
    val attachment = remember(message.body) { EncryptedAttachment.parse(message.body) }
    val allowed = message.encryption == MessageEncryption.OMEMO_UNVERIFIED ||
        message.encryption == MessageEncryption.OMEMO_VERIFIED
    if (attachment == null || !allowed) {
        Text(
            if (!allowed) "Attachment unavailable: a trusted OMEMO message is required." else "Unsupported encrypted attachment.",
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp),
        )
        return
    }
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val transfer = transfers[message.id]
    val cached = viewModel.cachedAttachment(message.body)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { viewModel.saveAttachment(message.body, it) }
    }
    val isImage = attachment.isImage
    if (cached != null && isImage) {
        PhotoAttachment(cached, onSave = { save.launch(attachment.fileName) }, onLongPress = onPhotoLongPress)
        return
    }

    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
        val isAudio = attachment.isAudio
        if (cached != null && isAudio) {
            VoiceNotePlayback(
                cached,
                viewModel.voicePlayback,
                onToggle = { viewModel.toggleVoicePlayback(message.conversationJid, cached) },
            )
            AttachmentAction("Save a copy") { save.launch(attachment.fileName) }
            return@Column
        }
        val title = when {
            isImage -> "Photo"
            isAudio -> "Voice note"
            else -> attachment.fileName
        }
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (cached == null) {
            Text(transfer?.status ?: "Tap to download and verify", style = MaterialTheme.typography.bodySmall)
            if (transfer?.working == true) {
                TransferProgress(transfer.percent)
                AttachmentAction("Cancel download") { viewModel.cancelDownload(message.id) }
            } else {
                AttachmentAction(if (transfer == null) "Download" else "Retry download") {
                    viewModel.downloadAttachment(message)
                }
            }
        } else {
            Text("${(cached.length() / 1024).coerceAtLeast(1)} KB · Stored in Jarboa", style = MaterialTheme.typography.labelSmall)
            AttachmentAction("Save a copy") { save.launch(attachment.fileName) }
        }
    }
}

@Composable
internal fun ColumnScope.PhotoAttachment(
    file: File,
    onSave: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    contentDescription: String = "Decrypted photo",
) {
    val result by rememberPrivateImage(file, maxDimension = 640)
    val preview = result?.getOrNull()
    if (preview == null) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
            Text(
                if (result == null) "Loading photo…" else "Image preview unavailable",
                style = MaterialTheme.typography.bodySmall,
            )
            if (result != null && onSave != null) AttachmentAction("Save a copy", onSave)
        }
        return
    }

    var expanded by remember(file.path) { mutableStateOf(false) }
    // Keep the whole image visible. Bound the frame for unusually wide or tall photos.
    val ratio = (preview.width.toFloat() / preview.height).coerceIn(0.72f, 2.5f)
    Image(
        bitmap = preview,
        contentDescription = contentDescription,
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .sizeIn(maxWidth = 320.dp, maxHeight = 272.dp)
            .aspectRatio(ratio)
            .background(Color.Black)
            .combinedClickable(
                onClickLabel = "Open photo",
                onLongClickLabel = "Message actions",
                onLongClick = onLongPress,
                onClick = { expanded = true },
            ),
        contentScale = ContentScale.Fit,
    )

    if (expanded) {
        val close = { expanded = false }
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val fullImage by rememberPrivateImage(file, maxDimension = 1600)
            Surface(modifier = Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                Column {
                    Image(
                        bitmap = fullImage?.getOrNull() ?: preview,
                        contentDescription = contentDescription,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentScale = ContentScale.Fit,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        AttachmentAction("Close", close)
                        if (onSave != null) AttachmentAction("Save a copy", onSave)
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
    ) { Text(label) }
}

@Composable
private fun TransferProgress(percent: Int?) {
    if (percent == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    else {
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
        Text("$percent%", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PrivateImage(file: File, modifier: Modifier, maxDimension: Int = 640) {
    val result by rememberPrivateImage(file, maxDimension)
    result?.let { decoded ->
        val bitmap = decoded.getOrNull()
        if (bitmap != null) {
            Image(bitmap, contentDescription = "Decrypted photo", modifier = modifier, contentScale = ContentScale.Fit)
        } else {
            Text("Image preview unavailable", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun rememberPrivateImage(file: File, maxDimension: Int): State<Result<ImageBitmap>?> =
    key(file.path, maxDimension) {
        produceState<Result<ImageBitmap>?>(initialValue = null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                        val size = info.size
                        require(size.width.toLong() * size.height <= 64_000_000)
                        val scale = minOf(1.0, maxDimension.toDouble() / maxOf(size.width, size.height))
                        decoder.setTargetSize((size.width * scale).toInt().coerceAtLeast(1), (size.height * scale).toInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }.asImageBitmap()
                }
            }
        }
    }
