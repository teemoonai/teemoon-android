// design: the store build's ExtraThemes, the stand-in for src/laterThemes (the maintainer 2026-12-02, private notes): no later
//         themes, no fonts. app/build.gradle.kts compiles this file unless -Pteemoon.laterThemes=true.
package ai.teemoon.app

import androidx.compose.ui.text.font.FontFamily

/** The hook Themes.defined reads: named apart from LaterThemes, so the store binary carries no later theme's class name. */
object ExtraThemes {
    /** Themes.defined: the shipping themes only. */
    fun defined(shipping: List<ThemeSpec>): List<ThemeSpec> = shipping

    /** The kit's font ids for the later themes' fonts: none here. */
    val fonts: Map<String, FontFamily> get() = emptyMap()
}
