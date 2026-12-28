package io.github.lgpy.familycare.ui.circle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.lgpy.familycare.core.domain.circle.AppInstallRepository
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Tells the circle which version this phone runs, each time the app comes to
 * the front (D42). The repository writes at most once a day per version.
 */
@Composable
fun RecordAppOpened() {
    val repository = koinInject<AppInstallRepository>()
    val scope = rememberCoroutineScope()

    LifecycleResumeEffect(repository) {
        scope.launch { repository.recordOpened() }
        onPauseOrDispose { }
    }
}
