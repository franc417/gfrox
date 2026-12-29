package com.gfrox.mpesa

import android.content.Context
import android.graphics.PixelFormat
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/** The payment in a few words, shown while Safaricom's screens are filled in behind. */
data class Summary(val verb: String, val amount: String = "", val detail: String = "", val next: String = "")

sealed class CoverState {
    object Working : CoverState()
    data class Choose(val title: String, val options: List<Option>, val extras: List<Option>) : CoverState()
    data class Warn(val message: String) : CoverState()
    data class Result(val title: String, val message: String, val problem: Boolean, val retry: Boolean) : CoverState()
}

class CoverActions(
    val pick: (Option) -> Unit, val proceed: () -> Unit, val cancel: () -> Unit, val retry: () -> Unit, val home: () -> Unit
)

/** Compose needs a lifecycle owner, and a window opened by a service has none of its own. */
private class CoverOwner : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** A full screen over M-PESA's dialogs: progress, the few choices only you can make, and how it ended. */
class Cover(ctx: Context, actions: CoverActions) {
    private val windows = ctx.getSystemService(WindowManager::class.java)
    private val state = mutableStateOf<Pair<Summary, CoverState>>(Summary("") to CoverState.Working)
    private val owner = CoverOwner()
    private val view = ComposeView(ctx)

    init {
        owner.start()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        val theme = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("theme", 0)
        view.setContent {
            val dark = when (theme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
            AppTheme(dark) { CoverScreen(state.value.first, state.value.second, actions) }
        }
        windows.addView(
            view,
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.OPAQUE
            )
        )
    }

    fun show(summary: Summary, next: CoverState) {
        state.value = summary to next
    }

    fun remove() {
        runCatching { windows.removeView(view) }
        owner.stop()
    }
}

@Composable
private fun CoverScreen(summary: Summary, state: CoverState, actions: CoverActions) {
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = 20.dp, bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("M-PESA", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                if (state !is CoverState.Result) TextButton(onClick = actions.cancel) { Text("Cancel") }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                // The same torn receipt as the balance card: what you're paying, then how it's going.
                Column(
                    Modifier.fillMaxWidth().clip(ReceiptShape).background(colors.surfaceVariant)
                        .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 32.dp)
                ) {
                    Text(summary.verb, color = muted, fontSize = 14.sp)
                    if (summary.amount.isNotEmpty()) Text(summary.amount, style = Tabular, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                    if (summary.detail.isNotEmpty()) Text(summary.detail, style = Tabular, fontSize = 14.sp)
                    Perforation(Modifier.padding(vertical = 18.dp))
                    when (state) {
                        CoverState.Working -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)))
                            Text("Talking to M-PESA", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
                            if (summary.next.isNotEmpty()) Text(summary.next, color = muted, fontSize = 14.sp)
                        }
                        is CoverState.Choose -> {
                            if (state.title.isNotEmpty()) Text(state.title, fontSize = 15.sp, color = muted)
                            state.options.forEachIndexed { i, option ->
                                if (i > 0) HorizontalDivider(color = colors.outlineVariant)
                                Row(
                                    Modifier.fillMaxWidth().clickable { actions.pick(option) }.padding(vertical = 15.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(option.label, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = muted)
                                }
                            }
                        }
                        is CoverState.Warn -> Text(state.message, fontSize = 16.sp)
                        is CoverState.Result -> {
                            Icon(
                                if (state.problem) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle, contentDescription = null,
                                tint = if (state.problem) LocalSignals.current.bad else LocalSignals.current.good,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(state.title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                            Text(state.message, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            val wide = Modifier.fillMaxWidth().height(52.dp)
            when (state) {
                is CoverState.Choose -> {
                    // Back, More and Home from M-PESA; leaving is what Cancel is for.
                    val extras = state.extras.filterNot { it.label.startsWith("exit", true) || it.label.startsWith("cancel", true) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        extras.forEach { extra ->
                            FilledTonalButton(onClick = { actions.pick(extra) }, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text(extra.label.lowercase().replaceFirstChar { it.uppercase() }, maxLines = 1)
                            }
                        }
                    }
                }
                is CoverState.Warn -> {
                    Button(onClick = actions.proceed, modifier = wide) { Text("Continue to PIN", fontWeight = FontWeight.Bold) }
                    TextButton(onClick = actions.cancel, modifier = Modifier.fillMaxWidth()) { Text("Don't buy") }
                }
                is CoverState.Result -> {
                    if (state.retry) {
                        Button(onClick = actions.retry, modifier = wide) { Text("Try again", fontWeight = FontWeight.Bold) }
                        TextButton(onClick = actions.home, modifier = Modifier.fillMaxWidth()) { Text("Go home") }
                    } else {
                        Button(onClick = actions.home, modifier = wide) { Text("Done", fontWeight = FontWeight.Bold) }
                    }
                }
                CoverState.Working -> Unit
            }
        }
    }
}
