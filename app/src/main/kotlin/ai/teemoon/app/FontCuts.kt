// Android-only (1.2.2, no Swift source): settings › appearance › width, its font files read off the main thread. docs/ANDROID_NATIVE.md lists it.
package ai.teemoon.app

import ai.teemoon.providers.DiskLane
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The width cuts of the system's Roboto Flex, each loaded once, on a lane.
 *
 * Making the font family opens nothing: Compose opens a file font when text is first MEASURED in it, once per weight, on the thread
 * that measures — the main one, inside a frame (SettingsJourneysTest#appearanceChoicesStickAcrossARelaunch under the main-thread disk
 * guard, 2026-12-22). So a cut is a family whose typefaces are already built: the lane asks each font for its typeface, and the font
 * keeps it for whoever draws.
 */
internal class FlexCuts(private val file: File = ROBOTO_FLEX, private val lane: DiskLane = DiskLane.ordered("teemoon-font-cuts")) {
    /** One width's load. [await] is null where the system has no Roboto Flex: the width then reads as standard. */
    class Cut internal constructor(private val load: FutureTask<FontFamily?>) {
        val ready: Boolean get() = load.isDone
        fun await(): FontFamily? = load.get()
    }

    // the phone's bold text setting is part of a built typeface, and changes under a running process
    private val cuts = ConcurrentHashMap<Pair<AppFontWidth, Int>, Cut>()

    /** [width]'s cut, its load started by the first to ask; null for the standard width, which needs none. */
    fun of(context: Context, width: AppFontWidth): Cut? {
        if (width.wdth() == null) return null
        val app = context.applicationContext ?: context
        var started: FutureTask<FontFamily?>? = null
        val cut = cuts.computeIfAbsent(width to app.resources.configuration.fontWeightAdjustment) { Cut(FutureTask { load(app, width) }.also { started = it }) }
        started?.let { lane.run(it::run) }
        return cut
    }

    private fun load(context: Context, width: AppFontWidth): FontFamily? {
        val fonts = width.flexFonts(file) ?: return null
        if (fonts.any { (it as AndroidFont).typefaceLoader.loadBlocking(context, it) == null }) return null
        return FontFamily(fonts)
    }

    /**
     * At process start: the saved width's cut, so it is on its way while the app opens its stores and the first frame finds it
     * loaded. Nothing for the standard width. The preference is read on the lane too.
     */
    fun startSaved(context: Context) = lane.run {
        val saved = context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE)
        if (AppSettings.fontDesign(saved.getString(UserDefaultsKey.APP_FONT_DESIGN, null)) == AppFontDesign.STANDARD)
            of(context, AppSettings.fontWidth(saved.getString(UserDefaultsKey.APP_FONT_WIDTH, null)))
    }

    companion object { val system: FlexCuts by lazy { FlexCuts() } }
}

/** Tests give their own file and lane. */
internal val LocalFlexCuts = staticCompositionLocalOf { FlexCuts.system }

/**
 * The body face for the user's design and width, never a third one on the way: a width picked while the app is up keeps the face on
 * screen until its cut is loaded, then all text changes at once. The first frame has no face to keep, so it waits for a cut that is
 * still loading ([FlexCuts.startSaved] began it at process start) and never draws the standard width first.
 */
@Composable
internal fun bodyFamily(design: AppFontDesign, width: AppFontWidth, themeBody: FontFamily?): FontFamily {
    val cuts = LocalFlexCuts.current
    val context = LocalContext.current
    val cut = if (design == AppFontDesign.STANDARD) cuts.of(context, width) else null
    val drawn = remember { arrayOfNulls<FontFamily>(1) }
    var landed by remember { mutableIntStateOf(0) }
    val kept = drawn[0]
    if (cut != null && !cut.ready && kept != null) {
        LaunchedEffect(cut) { withContext(Dispatchers.IO) { cut.await() }; landed++ }
        @Suppress("UNUSED_EXPRESSION") landed   // read: the load's end draws this again
        return kept
    }
    return (themeBody ?: design.family(cut?.await())).also { drawn[0] = it }
}
