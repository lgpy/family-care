package io.github.lgpy.familycare.ui.backend

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendConnectionLink
import io.github.lgpy.familycare.core.data.backend.BackendConfigDraft
import io.github.lgpy.familycare.core.data.backend.BackendConfigRules
import io.github.lgpy.familycare.core.data.backend.BackendField
import io.github.lgpy.familycare.core.data.backend.BackendSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why the form could not be saved yet. */
enum class BackendSaveProblem {
    /** The server could not be reached at all. */
    UNREACHABLE,
    /** The server answered but refused the publishable key. */
    INVALID_KEY,
}

enum class BackendLinkUiState {
    NONE,
    RECEIVED,
    INVALID,
}

data class BackendSetupUiState(
    val draft: BackendConfigDraft = BackendConfigDraft(),
    /** Link-specific review UI; never a permission to save or wipe. */
    val linkState: BackendLinkUiState = BackendLinkUiState.NONE,
    /** Fields that failed validation; shown under each field. */
    val errors: Set<BackendField> = emptySet(),
    val checking: Boolean = false,
    val problem: BackendSaveProblem? = null,
    /** The server was saved. [needsRestart] when another server was active before. */
    val saved: Boolean = false,
    val needsRestart: Boolean = false,
)

/**
 * The "Connect your server" / "Change server" screen logic (D36).
 *
 * @param initial the currently active server when changing it, null on first
 *   launch of the public build.
 * @param wipe deletes the local database, key and session of a custom server
 *   that is being replaced (never called for the family's built-in servers).
 */
class BackendSetupViewModel(
    initial: BackendConfig?,
    private val settings: BackendSettings,
    private val probe: BackendProbe,
    private val wipe: (String) -> Unit = {},
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        BackendSetupUiState(draft = BackendConfigRules.draftOf(initial)),
    )
    val uiState: StateFlow<BackendSetupUiState> = _uiState.asStateFlow()

    fun onDraftChange(draft: BackendConfigDraft) {
        _uiState.update { current ->
            val hadLinkNotice = current.linkState != BackendLinkUiState.NONE
            current.copy(
                draft = draft,
                errors = if (hadLinkNotice) emptySet() else current.errors,
                problem = null,
                // Once the operator edits, the old link is no longer the
                // thing being reviewed; never show a stale target host.
                linkState = BackendLinkUiState.NONE,
            )
        }
    }

    /**
     * Applies an untrusted link to the draft only. Deliberately no probe,
     * [BackendSettings.saveCustom], or wipe call lives in this path.
     */
    fun onConnectionLink(link: BackendConnectionLink?) {
        if (link == null || _uiState.value.checking || _uiState.value.saved) return
        when (link) {
            is BackendConnectionLink.Valid -> _uiState.update {
                it.copy(
                    draft = link.draft,
                    errors = emptySet(),
                    problem = null,
                    saved = false,
                    needsRestart = false,
                    linkState = BackendLinkUiState.RECEIVED,
                )
            }
            is BackendConnectionLink.Invalid -> _uiState.update {
                it.copy(
                    draft = link.draft,
                    errors = link.errors,
                    problem = null,
                    saved = false,
                    needsRestart = false,
                    linkState = BackendLinkUiState.INVALID,
                )
            }
        }
    }

    /** Validates, checks the server, then saves it. */
    fun submit() {
        val state = _uiState.value
        if (state.checking) return
        val errors = BackendConfigRules.errors(state.draft)
        if (errors.isNotEmpty()) {
            _uiState.update { it.copy(errors = errors, problem = null) }
            return
        }
        val config = BackendConfigRules.normalize(state.draft)
        _uiState.update { it.copy(errors = emptySet(), checking = true, problem = null) }
        viewModelScope.launch {
            val result = probe.check(config)
            val problem = when (result) {
                BackendProbeResult.Reachable -> null
                BackendProbeResult.InvalidKey -> BackendSaveProblem.INVALID_KEY
                BackendProbeResult.Unreachable -> BackendSaveProblem.UNREACHABLE
            }
            if (problem != null) {
                _uiState.update { it.copy(checking = false, problem = problem) }
                return@launch
            }
            val previous = settings.current.value
            val needsRestart = previous != null && previous != config
            if (needsRestart && settings.isCustom && previous != null) {
                runCatching { wipe(previous.storageKey) }
            }
            settings.saveCustom(config)
            _uiState.update { it.copy(checking = false, saved = true, needsRestart = needsRestart) }
        }
    }
}
