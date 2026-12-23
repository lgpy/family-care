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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** Named preflight failures; like [problem], these always block saving. */
    val probeFailures: List<BackendProbeFailure> = emptyList(),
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
                probeFailures = emptyList(),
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
    fun onConnectionLink(link: BackendConnectionLink?): Boolean {
        // During a probe the activity keeps the intent pending; the screen
        // retries when checking ends. A link received after a save becomes a
        // fresh draft for explicit review, never an automatic second save.
        if (link == null || _uiState.value.checking) return false
        when (link) {
            is BackendConnectionLink.Valid -> _uiState.update {
                it.copy(
                    draft = link.draft,
                    errors = emptySet(),
                    problem = null,
                    probeFailures = emptyList(),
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
                    probeFailures = emptyList(),
                    saved = false,
                    needsRestart = false,
                    linkState = BackendLinkUiState.INVALID,
                )
            }
        }
        return true
    }

    /** Validates, checks the server, then saves it. */
    fun submit() {
        val state = _uiState.value
        if (state.checking) return
        val errors = BackendConfigRules.errors(state.draft)
        if (errors.isNotEmpty()) {
            _uiState.update { it.copy(errors = errors, problem = null, probeFailures = emptyList()) }
            return
        }
        val config = BackendConfigRules.normalize(state.draft)
        _uiState.update {
            it.copy(errors = emptySet(), checking = true, problem = null, probeFailures = emptyList())
        }
        viewModelScope.launch {
            when (val result = probe.check(config)) {
                BackendProbeResult.Reachable -> Unit
                BackendProbeResult.InvalidKey -> {
                    _uiState.update { it.copy(checking = false, problem = BackendSaveProblem.INVALID_KEY) }
                    return@launch
                }
                BackendProbeResult.Unreachable -> {
                    _uiState.update { it.copy(checking = false, problem = BackendSaveProblem.UNREACHABLE) }
                    return@launch
                }
                is BackendProbeResult.Failed -> {
                    if (result.failures.isEmpty()) {
                        // A malformed/empty failure report must never become a save.
                        _uiState.update {
                            it.copy(checking = false, problem = BackendSaveProblem.UNREACHABLE)
                        }
                    } else {
                        _uiState.update { it.copy(checking = false, probeFailures = result.failures) }
                    }
                    return@launch
                }
            }
            val previous = settings.current.value
            val previousIsCustom = previous != null && previous != settings.builtIn
            val needsRestart = previous != null && previous != config
            withContext(ioDispatcher) {
                // Storage identity is the Supabase URL, not the whole config.
                // Rotating a key or changing PowerSync/Google settings must not
                // delete the live database for that same server.
                if (previous != null && previous.storageKey != config.storageKey && previousIsCustom) {
                    runCatching { wipe(previous.storageKey) }
                }
                settings.saveCustom(config)
            }
            _uiState.update { it.copy(checking = false, saved = true, needsRestart = needsRestart) }
        }
    }
}
