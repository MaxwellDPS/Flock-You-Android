package com.flockyou.ui.screens

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.sigpack.PackImportPreview
import com.flockyou.data.sigpack.SignaturePackLimits
import com.flockyou.data.sigpack.SignaturePackRepository
import com.flockyou.data.sigpack.SignaturePackState
import com.flockyou.data.sigpack.TrustedKey
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A pack file the user picked, parsed and verified but not stored yet. */
class PendingPackImport(val bytes: ByteArray, val preview: PackImportPreview)

@HiltViewModel
class SignaturePacksViewModel @Inject constructor(
    private val repository: SignaturePackRepository
) : ViewModel() {

    val state: StateFlow<SignaturePackState> = repository.state.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), SignaturePackState()
    )

    private val _pendingImport = MutableStateFlow<PendingPackImport?>(null)
    val pendingImport: StateFlow<PendingPackImport?> = _pendingImport.asStateFlow()

    /** Key text read from a picked file, waiting for a name and confirmation. */
    private val _pendingKeyText = MutableStateFlow<String?>(null)
    val pendingKeyText: StateFlow<String?> = _pendingKeyText.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun messageShown() {
        _message.value = null
    }

    fun onPackPicked(uri: Uri) {
        viewModelScope.launch {
            val bytes = repository.readDocument(uri).getOrElse {
                _message.value = it.message
                return@launch
            }
            repository.inspect(bytes).fold(
                onSuccess = { _pendingImport.value = PendingPackImport(bytes, it) },
                onFailure = { _message.value = it.message }
            )
        }
    }

    fun cancelImport() {
        _pendingImport.value = null
    }

    /** [acceptUnverified] is true only when the user ticked the warning's confirmation. */
    fun confirmImport(acceptUnverified: Boolean) {
        val pending = _pendingImport.value ?: return
        _pendingImport.value = null
        viewModelScope.launch {
            repository.install(pending.bytes, acceptUnverified).fold(
                onSuccess = { _message.value = "Installed ${it.name} v${it.version}" },
                onFailure = { _message.value = it.message }
            )
        }
    }

    fun setEnabled(packId: String, enabled: Boolean, acceptUnverified: Boolean = false) {
        viewModelScope.launch {
            if (!repository.setEnabled(packId, enabled, acceptUnverified)) {
                _message.value = "This pack cannot be enabled"
            }
        }
    }

    fun deletePack(packId: String) {
        viewModelScope.launch { repository.delete(packId) }
    }

    fun deleteBrokenFile(fileName: String) {
        viewModelScope.launch { repository.deleteBrokenFile(fileName) }
    }

    fun onKeyFilePicked(uri: Uri) {
        viewModelScope.launch {
            repository.readDocument(uri, SignaturePackLimits.MAX_KEY_TEXT_CHARS).fold(
                onSuccess = { _pendingKeyText.value = it.toString(Charsets.UTF_8) },
                onFailure = { _message.value = it.message }
            )
        }
    }

    fun startPasteKey() {
        _pendingKeyText.value = ""
    }

    fun cancelKey() {
        _pendingKeyText.value = null
    }

    fun parseKey(text: String, name: String): TrustedKey? = repository.parseKey(text, name)

    fun addKey(key: TrustedKey) {
        _pendingKeyText.value = null
        viewModelScope.launch {
            _message.value = repository.addTrustedKey(key) ?: "Trusted ${key.name}"
        }
    }

    fun removeKey(fingerprint: String) {
        viewModelScope.launch { repository.removeTrustedKey(fingerprint) }
    }
}
