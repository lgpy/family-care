package io.github.lgpy.familycare.core.data.backend

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which server this install talks to: the one saved on the setup screen when
 * there is one, otherwise the one compiled into the build (the family's dev
 * and prod builds). A public build has neither until the user saves one, and
 * [current] is null: the app then shows the setup screen instead of sign-in.
 *
 * @param builtIn the environment compiled into `BuildConfig`, or null when
 *   the build ships without a server (the public "bring your own backend"
 *   build).
 */
class BackendSettings(
    private val store: BackendConfigStore,
    val builtIn: BackendConfig?,
) {

    private val _current = MutableStateFlow(store.load() ?: builtIn)

    /** The active server, or null while none is configured. */
    val current: StateFlow<BackendConfig?> = _current.asStateFlow()

    /**
     * Whether the active server was entered in the app rather than compiled
     * in. Custom servers keep their local database, key and session under
     * [BackendConfig.storageKey], separate from the built-in ones, and offer
     * email sign-in and "Change server".
     */
    val isCustom: Boolean get() = _current.value != null && _current.value != builtIn

    /** Saves the server from the setup screen and makes it the active one. */
    fun saveCustom(config: BackendConfig) {
        store.save(config)
        _current.value = config
    }
}
