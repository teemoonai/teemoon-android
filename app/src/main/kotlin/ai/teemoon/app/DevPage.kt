// Android-only (no Swift source): the seam a dev build's own settings pages come through.
package ai.teemoon.app

import androidx.compose.runtime.Composable

/**
 * A settings page only a dev build has. The list is `DevPages.all`, compiled from src/devTools for debug and
 * `-Pteemoon.devId=true` builds and from src/devToolsOff (empty) for every other variant, the store's above all, so main
 * names no dev page and holds none of its words. Shown under developer mode, as every dev surface is.
 */
internal class DevPage(val key: String, val label: String, val content: @Composable (onBack: () -> Unit) -> Unit)
