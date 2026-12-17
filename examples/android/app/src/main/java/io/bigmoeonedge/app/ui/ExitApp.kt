package io.bigmoeonedge.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import io.bigmoeonedge.app.engine.Engine

/**
 * Exit: shuts the whole app down. The engine service stops the server and removes its notification
 * ([Engine.stop], as Stop engine does); then the activity and its task are closed. The engine comes
 * back only when the person opens the app again, which starts it (MainActivity.onCreate).
 */
internal fun exitApp(context: Context) {
    Engine.stop(context)
    context.findActivity()?.finishAndRemoveTask()
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The confirmation both Exit controls show: "Exiting application", with Cancel and Exit. */
@Composable
internal fun ExitConfirmDialog(onDismiss: () -> Unit, onExit: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exiting application") },
        confirmButton = { TextButton(onClick = onExit) { Text("Exit") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
