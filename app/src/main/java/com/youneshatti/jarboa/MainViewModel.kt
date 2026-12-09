package com.youneshatti.jarboa

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.youneshatti.jarboa.data.attachment.SelectedAttachment
import com.youneshatti.jarboa.data.attachment.EncryptedAttachment
import com.youneshatti.jarboa.data.attachment.AttachmentSendStage
import com.youneshatti.jarboa.data.attachment.VoiceNotePlayer
import com.youneshatti.jarboa.data.attachment.attachmentSendFailure
import com.youneshatti.jarboa.data.attachment.recordVoiceNote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.youneshatti.jarboa.domain.model.AccountConfig
import com.youneshatti.jarboa.domain.model.Conversation
import com.youneshatti.jarboa.domain.model.DirectMessage
import com.youneshatti.jarboa.domain.model.MessageStatus
import com.youneshatti.jarboa.domain.model.OmemoContactSecurity
import com.youneshatti.jarboa.domain.model.OmemoSessionState
import com.youneshatti.jarboa.domain.model.OmemoSessionStatus
import com.youneshatti.jarboa.domain.model.OmemoTrustLevel
import com.youneshatti.jarboa.domain.model.XmppConnectionState
import com.youneshatti.jarboa.domain.model.XmppContact
import com.youneshatti.jarboa.domain.validation.JidValidationResult
import com.youneshatti.jarboa.domain.validation.XmppAddressValidator
import com.youneshatti.jarboa.service.XmppConnectionService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    application: Application,
    private val container: AppContainer,
) : AndroidViewModel(application) {
    private val mutableSignedIn = MutableStateFlow(container.accountStore.hasAccount())
    private val mutableBusy = MutableStateFlow(false)
    private val mutableError = MutableStateFlow<String?>(null)
    private val mutableSelectedConversation = MutableStateFlow<String?>(null)
    private val foreground = MutableStateFlow(false)
    private val contactSecurityRefresh = MutableStateFlow(0L)
    private val mutableContactSecurity = MutableStateFlow<OmemoContactSecurity?>(null)
    private val mutableNotificationPrivacy = MutableStateFlow(container.settingsStore.hideNotificationContent)
    private val mutableComposerDrafts = MutableStateFlow<Map<String, ComposerDraft>>(emptyMap())
    private val mutableAttachmentDraft = MutableStateFlow<AttachmentDraft?>(null)
    private val mutableTransfers = MutableStateFlow<Map<String, AttachmentTransfer>>(emptyMap())
    private val mutableVoiceRecording = MutableStateFlow<VoiceRecording?>(null)
    private val voicePlayer = VoiceNotePlayer(application, viewModelScope)
    private var voiceFinish: CompletableDeferred<Boolean>? = null
    private var attachmentJob: Job? = null
    private val messageSendJobs = mutableSetOf<Job>()
    private val downloadJobs = mutableMapOf<String, Job>()
    internal val composerDrafts = mutableComposerDrafts.asStateFlow()
    val attachmentDraft = mutableAttachmentDraft.asStateFlow()
    val transfers = mutableTransfers.asStateFlow()
    internal val queuedUploadProgress = container.queuedUploadProgress
    internal val voiceRecording = mutableVoiceRecording.asStateFlow()
    internal val voicePlayback = voicePlayer.state

    val signedIn: StateFlow<Boolean> = mutableSignedIn.asStateFlow()
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()
    val error: StateFlow<String?> = mutableError.asStateFlow()
    val selectedConversation: StateFlow<String?> = mutableSelectedConversation.asStateFlow()
    val contactSecurity: StateFlow<OmemoContactSecurity?> = mutableContactSecurity.asStateFlow()
    val hideNotificationContent: StateFlow<Boolean> = mutableNotificationPrivacy.asStateFlow()
    val connectionState: StateFlow<XmppConnectionState> = container.xmppClient.connectionState
    val connectionDiagnostics: StateFlow<String> = container.xmppClient.connectionDiagnostics
    val omemoState: StateFlow<OmemoSessionState> = container.xmppClient.omemoState
    val contacts: StateFlow<List<XmppContact>> = container.xmppClient.contacts
    val conversations: StateFlow<List<Conversation>> = container.messageRepository.conversations.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    init {
        viewModelScope.launch {
            observeContactSecurity(
                requests = combine(
                    mutableSelectedConversation, foreground, connectionState, contactSecurityRefresh, omemoState,
                ) { jid, visible, connection, refresh, omemo ->
                    if (jid == null || !visible) null else ContactSecurityRequest(
                        jid = jid,
                        ready = connection is XmppConnectionState.Connected && omemo.status == OmemoSessionStatus.READY,
                        refresh = refresh,
                    )
                },
                prepare = { jid ->
                    try {
                        container.xmppClient.addContact(jid)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Roster updates must not prevent independent OMEMO discovery.
                    }
                },
                load = container.xmppClient::loadContactSecurity,
                publish = { mutableContactSecurity.value = it },
            )
        }
    }

    fun messages(jid: String): Flow<List<DirectMessage>> = container.messageRepository.messages(jid)

    fun signIn(jid: String, password: String, serverHost: String, serverPort: String) {
        if (mutableBusy.value) return
        val normalized = when (val validation = XmppAddressValidator.validate(jid)) {
            is JidValidationResult.Valid -> validation.normalizedJid
            is JidValidationResult.Invalid -> {
                mutableError.value = validation.message
                return
            }
        }
        if (password.isEmpty()) {
            mutableError.value = "Enter your XMPP password."
            return
        }
        val port = serverPort.toIntOrNull()
        if (port == null || port !in 1..65535) {
            mutableError.value = "Enter a valid server port."
            return
        }

        viewModelScope.launch {
            mutableBusy.value = true
            mutableError.value = null
            val result = runCatching {
                container.signIn(
                    AccountConfig(
                        jid = normalized,
                        serverHost = serverHost.trim().ifBlank { null },
                        serverPort = port,
                    ),
                    password.toCharArray(),
                )
            }
            result.onSuccess {
                mutableSignedIn.value = true
                XmppConnectionService.start(getApplication())
            }.onFailure {
                mutableError.value = signInFailureMessage(connectionState.value)
            }
            mutableBusy.value = false
        }
    }

    fun openConversation(jid: String) {
        val normalized = when (val validation = XmppAddressValidator.validate(jid)) {
            is JidValidationResult.Valid -> validation.normalizedJid
            is JidValidationResult.Invalid -> {
                mutableError.value = validation.message
                return
            }
        }
        if (mutableSelectedConversation.value != normalized) finishChatAudio()
        mutableSelectedConversation.value = normalized
        updateVisibleConversation()
    }

    fun openNotificationConversation(jid: String) {
        // The launcher Activity is exported. An external intent must not add a contact.
        val normalized = (XmppAddressValidator.validate(jid) as? JidValidationResult.Valid)
            ?.normalizedJid ?: return
        viewModelScope.launch {
            if (signedIn.value && container.messageRepository.hasConversation(normalized)) {
                openConversation(normalized)
            }
        }
    }

    fun setForeground(value: Boolean) {
        foreground.value = value
        if (!value) finishChatAudio()
        updateVisibleConversation()
    }

    private fun updateVisibleConversation() {
        container.setVisibleConversation(if (foreground.value) mutableSelectedConversation.value else null)
    }

    fun markConversationRead(jid: String) {
        viewModelScope.launch { container.markConversationRead(jid) }
    }

    fun closeConversation() {
        finishChatAudio()
        mutableSelectedConversation.value = null
        updateVisibleConversation()
        mutableContactSecurity.value = null
    }

    fun refreshContactSecurity(jid: String) {
        if (mutableSelectedConversation.value != jid) return
        contactSecurityRefresh.value += 1
    }

    fun setDeviceTrust(jid: String, deviceId: Int, fingerprint: String, trust: OmemoTrustLevel) {
        viewModelScope.launch {
            runCatching { container.xmppClient.setDeviceTrust(jid, deviceId, fingerprint, trust) }
                .onSuccess { refreshContactSecurity(jid) }
                .onFailure { failure ->
                    mutableError.value = failure.message ?: "The OMEMO trust decision could not be saved."
                }
        }
    }

    internal fun editComposerDraft(jid: String, edit: (ComposerDraft) -> ComposerDraft) {
        if (mutableBusy.value || !signedIn.value || mutableSelectedConversation.value != jid) return
        val current = mutableComposerDrafts.value[jid] ?: ComposerDraft()
        if (!current.saving) setComposerDraft(jid, edit(current))
    }

    private fun setComposerDraft(jid: String, draft: ComposerDraft) {
        mutableComposerDrafts.update { drafts ->
            if (draft == ComposerDraft()) drafts - jid else drafts + (jid to draft)
        }
    }

    internal fun sendMessage(jid: String, replyTo: DirectMessage?) {
        val draft = mutableComposerDrafts.value[jid] ?: return
        val message = draft.text.trim()
        if (draft.saving || message.isEmpty() || draft.replyToId != replyTo?.id ||
            !signedIn.value || mutableBusy.value || mutableSelectedConversation.value != jid
        ) return

        setComposerDraft(jid, draft.copy(saving = true, needsRetry = false))
        launchMessageSend {
            try {
                container.queueTextMessage(jid, message, replyTo) {
                    setComposerDraft(jid, ComposerDraft())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setComposerDraft(jid, draft.copy(needsRetry = true))
            }
        }
    }

    internal fun cancelQueuedMessage(message: DirectMessage) {
        if (mutableBusy.value || !signedIn.value || message.status != MessageStatus.QUEUED ||
            mutableSelectedConversation.value != message.conversationJid
        ) return
        launchMessageSend {
            try {
                queuedAttachment(message)?.let { file ->
                    if (voicePlayback.value?.file == file) voicePlayer.stop()
                }
                container.cancelQueuedMessage(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableError.value = "Jarboa could not cancel the queued message."
            }
        }
    }

    fun retryMessage(message: DirectMessage) {
        val jid = message.conversationJid
        if (!message.outgoing || message.status != MessageStatus.FAILED || !canSendTo(jid)) return
        launchMessageSend {
            try {
                container.retryMessage(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                refreshContactSecurity(jid)
            }
        }
    }

    private fun canSendTo(jid: String): Boolean =
        signedIn.value && !mutableBusy.value && mutableSelectedConversation.value == jid &&
            connectionState.value is XmppConnectionState.Connected &&
            omemoState.value.status == OmemoSessionStatus.READY &&
            contactSecurity.value?.let { it.jid == jid && it.canSend } == true

    private fun launchMessageSend(send: suspend () -> Unit) {
        trackMessageSend(viewModelScope.launch { send() })
    }

    private fun trackMessageSend(job: Job) {
        messageSendJobs.removeAll { it.isCompleted }
        messageSendJobs += job
    }

    fun setHideNotificationContent(hidden: Boolean) {
        container.settingsStore.hideNotificationContent = hidden
        mutableNotificationPrivacy.value = hidden
    }

    internal fun startVoiceNote(jid: String) {
        if (!foreground.value || !signedIn.value || mutableBusy.value || mutableSelectedConversation.value != jid ||
            mutableAttachmentDraft.value != null || mutableVoiceRecording.value != null || attachmentJob?.isActive == true
        ) return
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermissionDenied()
            return
        }

        voicePlayer.stop()
        val finish = CompletableDeferred<Boolean>()
        voiceFinish = finish
        mutableVoiceRecording.value = VoiceRecording(jid)
        attachmentJob = viewModelScope.launch {
            var temporaryFile: File? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    container.attachmentStore.createVoiceNoteFile().also { temporaryFile = it }
                }
                val keep = recordVoiceNote(app, file, finish) { startedAt ->
                    mutableVoiceRecording.update { it?.copy(startedAt = startedAt) }
                }
                if (keep && !mutableBusy.value && signedIn.value) {
                    mutableAttachmentDraft.value = AttachmentDraft(
                        jid, SelectedAttachment(file, "Voice note", "m4a"), queueOnSend = true,
                    )
                    temporaryFile = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (foreground.value && mutableSelectedConversation.value == jid) {
                    mutableError.value = "Jarboa could not record this note. Check microphone access and try a longer recording."
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { temporaryFile?.delete() }
                voiceFinish = null
                mutableVoiceRecording.value = null
            }
        }
    }

    internal fun finishVoiceNote(keep: Boolean) {
        if (voiceFinish?.complete(keep) == true) {
            mutableVoiceRecording.update { it?.copy(finishing = true) }
        }
    }

    internal fun microphonePermissionDenied() {
        mutableError.value = "Allow microphone access for Jarboa in Android’s app settings to record a voice note."
    }

    internal fun toggleVoicePlayback(jid: String, file: File) {
        if (foreground.value && signedIn.value && !mutableBusy.value &&
            mutableSelectedConversation.value == jid && mutableVoiceRecording.value == null
        ) {
            voicePlayer.toggle(file)
        }
    }

    private fun finishChatAudio() {
        finishVoiceNote(keep = true)
        voicePlayer.stop()
    }

    fun selectAttachment(jid: String, uri: Uri, photo: Boolean) {
        if (attachmentJob?.isActive == true || mutableVoiceRecording.value != null ||
            mutableAttachmentDraft.value != null || mutableBusy.value || !signedIn.value
        ) return
        attachmentJob = viewModelScope.launch {
            mutableAttachmentDraft.value = AttachmentDraft(jid, status = "Preparing attachment", working = true)
            try {
                val selected = container.attachmentStore.select(uri, photo)
                mutableAttachmentDraft.value = AttachmentDraft(jid, selected = selected, queueOnSend = photo)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                mutableAttachmentDraft.value = null
                mutableError.value = "This attachment could not be prepared. Choose a readable file or photo up to 25 MB."
            }
        }
    }

    fun sendAttachment() {
        val draft = mutableAttachmentDraft.value ?: return
        val selected = draft.selected ?: return
        if (attachmentJob?.isActive == true || mutableBusy.value || !signedIn.value ||
            mutableSelectedConversation.value != draft.jid
        ) return
        if (voicePlayback.value?.file == selected.file) voicePlayer.stop()
        if (draft.queueOnSend) {
            queueAttachment(draft, selected)
            return
        }
        if (!canSendTo(draft.jid)) return
        attachmentJob = viewModelScope.launch {
            val sendJob = currentCoroutineContext().job
            mutableAttachmentDraft.value = draft.copy(working = true, status = "Checking encryption")
            var stage = AttachmentSendStage.CHECKING
            var stored = false
            try {
                check(container.xmppClient.loadContactSecurity(draft.jid).canSend)
                val body = draft.uploadedBody ?: container.attachmentStore.upload(
                    selected, container.xmppClient::requestUploadSlot,
                ) { status, percent ->
                    stage = when (status) {
                        "Requesting upload" -> AttachmentSendStage.REQUESTING
                        "Encrypting" -> AttachmentSendStage.ENCRYPTING
                        "Uploading" -> AttachmentSendStage.UPLOADING
                        "Storing" -> AttachmentSendStage.STORING
                        else -> stage
                    }
                    mutableAttachmentDraft.update { it?.copy(status = status, percent = percent) }
                }
                stage = AttachmentSendStage.SAVING
                mutableAttachmentDraft.update {
                    it?.copy(uploadedBody = body, status = "Saving attachment", percent = null)
                }
                container.sendMessage(draft.jid, body) {
                    stored = true
                    trackMessageSend(sendJob)
                    attachmentJob = null
                    mutableAttachmentDraft.value = null
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (!stored) {
                    mutableAttachmentDraft.update {
                        it?.copy(working = false, needsRetry = true, status = attachmentSendFailure(stage, error), percent = null)
                    }
                }
                if (stored || stage == AttachmentSendStage.CHECKING) refreshContactSecurity(draft.jid)
            } finally {
                if (stored) withContext(NonCancellable + Dispatchers.IO) { selected.file.delete() }
            }
        }
    }

    private fun queueAttachment(draft: AttachmentDraft, selected: SelectedAttachment) {
        attachmentJob = viewModelScope.launch {
            mutableAttachmentDraft.value = draft.copy(working = true, status = "Saving attachment")
            try {
                container.queueAttachment(draft.jid, selected) { mutableAttachmentDraft.value = null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableAttachmentDraft.value = draft.copy(
                    status = "Couldn’t save the attachment. Your file is still here.",
                    needsRetry = true,
                )
            }
        }
    }

    fun discardAttachment() {
        if (mutableBusy.value || mutableAttachmentDraft.value == null) return
        val transfer = attachmentJob
        viewModelScope.launch {
            transfer?.cancelAndJoin()
            if (attachmentJob !== transfer) return@launch
            val discarded = mutableAttachmentDraft.value ?: return@launch
            mutableAttachmentDraft.value = null
            if (voicePlayback.value?.file == discarded.selected?.file) voicePlayer.stop()
            withContext(Dispatchers.IO) {
                discarded.selected?.file?.delete()
                discarded.uploadedBody?.let { container.attachmentStore.cached(it)?.delete() }
            }
        }
    }

    fun cachedAttachment(body: String): File? = container.attachmentStore.cached(body)

    internal fun queuedAttachment(message: DirectMessage): File? =
        message.queuedAttachmentFileName?.let(container.attachmentStore::queuedAttachment)

    fun downloadAttachment(message: DirectMessage) {
        if (downloadJobs[message.id]?.isActive == true || mutableBusy.value || !signedIn.value) return
        if (message.encryption !in setOf(
                com.youneshatti.jarboa.domain.model.MessageEncryption.OMEMO_UNVERIFIED,
                com.youneshatti.jarboa.domain.model.MessageEncryption.OMEMO_VERIFIED,
            ) || EncryptedAttachment.parse(message.body) == null) return
        downloadJobs[message.id] = viewModelScope.launch {
            mutableTransfers.update { it + (message.id to AttachmentTransfer("Waiting", working = true)) }
            try {
                container.attachmentStore.download(message.body) { status, percent ->
                    mutableTransfers.update { it + (message.id to AttachmentTransfer(status, percent, true)) }
                }
                mutableTransfers.update { it + (message.id to AttachmentTransfer("Downloaded")) }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) {
                mutableTransfers.update { it + (message.id to AttachmentTransfer("Download failed or encryption could not be verified. Tap to retry.")) }
            }
        }
    }

    fun saveAttachment(body: String, uri: Uri) {
        if (mutableBusy.value || !signedIn.value) return
        // Track exports alongside downloads so sign-out waits before erasing private files.
        val id = "save:$uri"
        downloadJobs[id] = viewModelScope.launch {
            try { container.attachmentStore.saveCopy(body, uri) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutableError.value = "The file could not be saved. Download it again and choose another destination." }
        }
    }

    fun cancelDownload(id: String) {
        viewModelScope.launch {
            downloadJobs[id]?.cancelAndJoin()
            mutableTransfers.update { it + (id to AttachmentTransfer("Download cancelled.")) }
        }
    }

    fun retryEncryption() {
        if (mutableBusy.value) return
        viewModelScope.launch {
            mutableBusy.value = true
            mutableError.value = null
            runCatching { container.retryEncryption() }
                .onSuccess { ready ->
                    if (ready) {
                        mutableSelectedConversation.value?.let(::refreshContactSecurity)
                    } else {
                        mutableError.value = omemoState.value.detail ?: "Encryption is not ready yet."
                    }
                }
                .onFailure {
                    mutableError.value = (connectionState.value as? XmppConnectionState.Failed)?.detail
                        ?: omemoState.value.detail ?: "Jarboa could not retry encryption."
                }
            mutableBusy.value = false
        }
    }

    fun dismissError() {
        mutableError.value = null
    }

    fun signOut() {
        container.setVisibleConversation(null)
        viewModelScope.launch {
            mutableBusy.value = true
            voicePlayer.stop()
            messageSendJobs.forEach { it.cancel() }
            attachmentJob?.cancelAndJoin()
            messageSendJobs.joinAll()
            messageSendJobs.clear()
            downloadJobs.values.toList().forEach { it.cancelAndJoin() }
            downloadJobs.clear()
            mutableComposerDrafts.value = emptyMap()
            mutableAttachmentDraft.value = null
            mutableTransfers.value = emptyMap()
            XmppConnectionService.stop(getApplication())
            runCatching { container.signOut() }
            mutableSelectedConversation.value = null
            mutableContactSecurity.value = null
            mutableSignedIn.value = false
            mutableBusy.value = false
        }
    }

    override fun onCleared() {
        voicePlayer.stop()
        super.onCleared()
    }

    class Factory(
        private val application: Application,
        private val container: AppContainer,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(MainViewModel::class.java))
            return MainViewModel(application, container) as T
        }
    }
}

internal data class VoiceRecording(val jid: String, val startedAt: Long? = null, val finishing: Boolean = false)

internal data class ComposerDraft(
    val text: String = "",
    val replyToId: String? = null,
    val saving: Boolean = false,
    val needsRetry: Boolean = false,
)

data class AttachmentDraft(
    val jid: String,
    val selected: SelectedAttachment? = null,
    val status: String? = null,
    val percent: Int? = null,
    val working: Boolean = false,
    val needsRetry: Boolean = false,
    val uploadedBody: String? = null,
    val queueOnSend: Boolean = false,
)

data class AttachmentTransfer(val status: String, val percent: Int? = null, val working: Boolean = false)

internal fun signInFailureMessage(connectionState: XmppConnectionState): String =
    (connectionState as? XmppConnectionState.Failed)?.detail
        ?: "Jarboa could not sign in. Check the account and server."
