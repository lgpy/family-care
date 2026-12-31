package io.github.lgpy.familycare.feature.appointments

import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Emits now and then at the start of every minute.
 *
 * Combined into anything that says "Today", "Tomorrow" or "Past", so a screen
 * left open overnight does not keep yesterday's words.
 */
internal fun minutes(clock: () -> Instant): Flow<Instant> = flow {
    while (true) {
        val now = clock()
        emit(now)
        delay(MINUTE - now.toEpochMilli() % MINUTE)
    }
}

private const val MINUTE = 60_000L
