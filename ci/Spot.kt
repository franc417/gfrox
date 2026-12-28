package com.gfrox.mpesa

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView

/** Emulator test only: logs where a button on the cover is, so it can be tapped without dumping the screen. */
@Composable
fun spot(name: String): Modifier {
    val view = LocalView.current
    return Modifier.onGloballyPositioned {
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        val p = it.positionInWindow()
        Log.i("cover", "$name ${at[0] + p.x.toInt() + it.size.width / 2} ${at[1] + p.y.toInt() + it.size.height / 2}")
    }
}
