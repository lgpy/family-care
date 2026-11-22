package io.github.lgpy.familycare.feature.medications.reminders

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat

/**
 * Whether a refused notification request should send the user to the app's
 * notification settings because Android never showed its dialog.
 *
 * `shouldShowRequestPermissionRationale` is read just before the request
 * ([rationaleBefore]) and again in the result ([rationaleAfter]):
 *
 * - never asked: false, then true after a refusal (the dialog was shown);
 * - second refusal: true, then false (the dialog was shown);
 * - permanently denied: false, then false (nothing was shown).
 *
 * Only a refusal with both false means the system stayed silent.
 */
fun shouldOpenNotificationSettings(
    granted: Boolean,
    rationaleBefore: Boolean,
    rationaleAfter: Boolean,
): Boolean = !granted && !rationaleBefore && !rationaleAfter

/**
 * Returns a function that requests `POST_NOTIFICATIONS` and, when Android
 * silently refuses, opens the app's notification settings instead.
 *
 * [onResult] receives whether the permission is now granted; it runs before
 * the settings screen is opened, which the caller may ignore.
 */
@Composable
fun rememberNotificationPermissionRequester(onResult: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnResult = rememberUpdatedState(onResult)
    // Saved, so a rotation while the system dialog is up keeps the reading.
    val rationaleBefore = rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val after = context.notificationRationale()
        if (shouldOpenNotificationSettings(granted, rationaleBefore.value, after)) {
            openAppNotificationSettings(context)
        }
        currentOnResult.value(granted)
    }
    return {
        rationaleBefore.value = context.notificationRationale()
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun Context.notificationRationale(): Boolean {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) {
            return ActivityCompat.shouldShowRequestPermissionRationale(
                current,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        current = current.baseContext
    }
    return false
}

/** Opens this app's notification settings, falling back to app details. */
fun openAppNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
