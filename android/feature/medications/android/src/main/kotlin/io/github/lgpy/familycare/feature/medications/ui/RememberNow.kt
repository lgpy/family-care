package io.github.lgpy.familycare.feature.medications.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDateTime
import kotlinx.coroutines.delay

/**
 * The phone's time, updated at the start of each minute and when the screen
 * comes back, so a countdown or a "Give all" that depends on it is never stale.
 */
@Composable
internal fun rememberNow(): State<LocalDateTime> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(initialValue = LocalDateTime.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = LocalDateTime.now()
                value = now
                delay(60_000L - now.second * 1_000L - now.nano / 1_000_000L)
            }
        }
    }
}