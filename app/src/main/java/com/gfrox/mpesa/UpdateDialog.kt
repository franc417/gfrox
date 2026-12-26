package com.gfrox.mpesa

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

@Composable
fun UpdateDialog(state: UpdateState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var auto by remember { mutableStateOf(Updater.isAuto(ctx)) }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                when (state) {
                    is UpdateState.Available -> "Update available"
                    is UpdateState.Downloading -> "Downloading update"
                    is UpdateState.Ready -> "Update ready"
                    is UpdateState.Installing -> "Installing"
                    is UpdateState.Failed -> "Update didn't finish"
                    UpdateState.Checking -> "Checking for updates"
                    else -> "You're up to date"
                }
            )
        },
        text = {
            Column {
                when (state) {
                    is UpdateState.Available ->
                        Text("Build ${state.release.build} is ready (${mb(state.release.size)}). You have build ${Updater.currentBuild(ctx)}.")
                    is UpdateState.Downloading -> {
                        LinearProgressIndicator(
                            progress = { state.done.toFloat() / state.release.size.coerceAtLeast(1L) }, modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("${state.note}: ${mb(state.done)} of ${mb(state.release.size)}. You can close this and the download carries on.")
                    }
                    is UpdateState.Ready -> Text(
                        if (Build.VERSION.SDK_INT >= 31 && auto) "Build ${state.release.build} is downloaded. It installs on its own once you leave the app."
                        else "Build ${state.release.build} is downloaded and ready to install."
                    )
                    is UpdateState.Installing -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(10.dp))
                        Text("Waiting for Android to install it. The app closes when it's done; open it again.")
                    }
                    is UpdateState.Failed -> Text(state.message)
                    UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> Text("Build ${Updater.currentBuild(ctx)} is the latest.")
                }
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Update automatically", Modifier.weight(1f))
                    Switch(checked = auto, onCheckedChange = { auto = it; Updater.setAuto(ctx, it); if (it) Updater.check(ctx) })
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = { Updater.start(ctx, state.release) }) { Text("Update") }
                is UpdateState.Ready -> TextButton(onClick = { Updater.start(ctx, state.release) }) { Text("Install now") }
                is UpdateState.Downloading -> TextButton(onClick = { Updater.cancel(ctx) }) { Text("Stop download") }
                is UpdateState.Failed -> TextButton(onClick = {
                    val r = state.release
                    if (r != null) Updater.start(ctx, r) else Updater.check(ctx)
                }) { Text("Retry") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}
