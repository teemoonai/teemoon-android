// The themes kept for later (src/laterThemes; the maintainer 2026-12-02, private notes) as the default test run sees
// them: absent. A test that mixes shipping and later themes names a later one through here, so it compiles without the
// later source set and takes its later cases only with -Pteemoon.laterThemes=true. Tests about a later theme alone live in
// src/testLaterThemes.
package ai.teemoon.app


object LaterInTests {
    /** A later theme by its stored id when this build defines it, else null. */
    fun theme(stored: String): ThemeSpec? = Themes.defined.firstOrNull { it.id.stored == stored }
    val coconutCan: ThemeSpec? get() = theme("coconutCan")
    /** Whether the later themes are compiled in. */
    val on: Boolean get() = Themes.defined.size > Themes.all.size
}
