// android-first: iOS port pending (1.2.2)
package ai.teemoon.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.first

/**
 * A page that can show a key in full ("autodetect keys", the key form) calls this once (the maintainer's call, 2026-12-23): the key is masked
 * again when the app leaves the foreground, and the window is kept out of screenshots, recordings and the recents thumbnail while a key is
 * [revealed], never longer. True once the key may be drawn whole: the flag goes on first, and the key a frame after it, or the system could
 * capture the key's first frame before it knew. The flag comes off only once the masked page has been drawn in the
 * foreground: taken off with the mask, the system could still capture the frame before it.
 */
@Composable
internal fun guardRevealedKey(revealed: Boolean, onMask: () -> Unit): Boolean {
    val window = LocalContext.current.window()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hold = remember(window) { SecureHold(window) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { if (revealed) onMask() }
    DisposableEffect(hold, revealed) { if (revealed) hold.take(); onDispose {} }
    var secured by remember(hold, revealed) { mutableStateOf(window == null) }   // no window, nothing to capture: a preview or a snapshot
    LaunchedEffect(hold, revealed) {
        if (revealed) { repeat(2) { withFrameNanos {} }; secured = true; return@LaunchedEffect }
        if (!hold.held) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        repeat(2) { withFrameNanos {} }
        hold.drop()
    }
    DisposableEffect(hold) { onDispose { hold.dropWhenGone() } }
    return revealed && secured
}

private class SecureHold(private val window: Window?) {
    var held = false; private set
    fun take() { if (!held) { held = true; window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    fun drop() { if (held) { held = false; window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    /** The page went with its key on it: the frame without it is drawn before the flag goes. No other page shows a key that soon. */
    fun dropWhenGone() { if (held) window?.decorView?.postDelayed(::drop, 100) }
}

private tailrec fun Context.window(): Window? = when (this) { is Activity -> window; is ContextWrapper -> baseContext.window(); else -> null }
