// Every destructive control drawn with the red, measured on its real background in every theme, light and dark, with the smoke
// tour's measure (RenderedContrast: WCAG 2.x luminance and ratio, its 4.5:1 text floor). 2026-12-09 ("Yes"): the rows that
// draw the system red take iOS's Increase-Contrast red (DestructiveInk); theme reds stay. The Pixel smoke on 32b9b10f read
// "delete these chats" at 4.09:1 (#FF453A on the dark sheet card #2C2C2E), and "delete all chats", "remove key", "delete this
// setup" / "forget this computer" and "stop" draw the same pair.
//
// Data-driven: [REGISTRY] names every source line under app/src/main that uses the red ("TeemoonColors.red",
// "DestructiveInk.of(") or draws a destructive control ("destructive = " on an alert, "TrailingSwipe("). A line that no entry
// claims fails [everyRedUseIsRegistered] — a new destructive control is noticed and added here, with its ground — and an
// entry that claims no line fails too, so the list cannot go stale. The ink is read from the line itself (DestructiveInk.of
// or the palette's red), so this file does not change when a control's colour does.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DestructiveRedContrastTest {
    /** Where a control's text sits. Sheets draw dark on the ELEVATED palette (MainActivity: every sheet); light is not elevated. */
    enum class Ground {
        /** An InsetGroup row in a sheet: dark, the sheet card; light, InsetGroup's floating card (the light style's card surface). */
        SHEET_CARD,
        /** An AlertFor's destructive button: AlertColors' destructive on its button fill. */
        ALERT,
        /** RowsMenu (the chats list's long-press menu, in the chats sheet): TeemoonColors.secondaryBackground under the sheet's palette. */
        SHEET_MENU,
        /** A Material DropdownMenu: MenuDefaults' surfaceContainer, from the root scheme (secondaryBackground, not elevated). */
        MATERIAL_MENU,
        /** A trailing swipe's revealed button: its white label on the red fill (TeemoonColors.red, the sheet's palette). */
        SWIPE,
    }

    sealed class Use(val file: String, val anchor: String)
    /** A destructive control: measured. */
    class Destructive(val name: String, file: String, anchor: String, val ground: Ground) : Use(file, anchor)
    /** A red that is not a destructive control (an error, a failed status, a trust tone): listed so the grep is whole, not measured here. */
    class NotDestructive(file: String, anchor: String, @Suppress("unused") val why: String) : Use(file, anchor)

    companion object {
        private const val STATUS = "a failure or error status, not a control"
        private const val TRUST = "a trust tone (TrustVerdict/AttestationSummary), not a control"
        val REGISTRY: List<Use> = listOf(
            // ── destructive controls
            Destructive("delete these chats", "ThreadsScreen.kt", "ExposureFilterCopy.DELETE_THESE, style", Ground.SHEET_CARD),
            Destructive("delete all chats", "AppSettingsScreens.kt", "InsetRow(\"delete all chats\"", Ground.SHEET_CARD),
            Destructive("remove key", "AddEditProviderScreen.kt", "InsetRow(\"remove key\"", Ground.SHEET_CARD),
            Destructive("delete this setup / forget this computer", "AddEditProviderScreen.kt", "\"forget this computer\" else \"delete this setup\"", Ground.SHEET_CARD),
            Destructive("stop (ollama pull)", "OllamaDownloadScreen.kt", "InsetRow(\"stop\"", Ground.SHEET_CARD),
            Destructive("dismiss (failed ollama pull)", "OllamaDownloadScreen.kt", "Text(\"dismiss\"", Ground.SHEET_CARD),
            Destructive("chat row menu: delete", "ChatTitleRename.kt", "MenuRow(TitleCopy.DELETE", Ground.SHEET_MENU),
            Destructive("places menu: delete", "PlacesKeysScreens.kt", "DropdownMenuItem(text = { Text(\"delete\"", Ground.MATERIAL_MENU),
            Destructive("alert: delete place", "PlacesKeysScreens.kt", "AlertSpec(\"delete \$title?\"", Ground.ALERT),
            Destructive("alert: delete chats (filter)", "ThreadsScreen.kt", "destructive = setOf(ai.teemoon.chat.ExposureFilterCopy.DELETE)", Ground.ALERT),
            Destructive("alert: delete this chat", "ThreadsScreen.kt", "listOf(\"delete\" to onDelete, \"cancel\" to onCancel), onDismiss = onCancel, destructive", Ground.ALERT),
            Destructive("alert: delete all chats", "AppSettingsScreens.kt", "AlertSpec(\"are you sure?\"", Ground.ALERT),
            Destructive("alert: delete the export", "NearImportScreen.kt", "destructive = setOf(delete)", Ground.ALERT),
            Destructive("alert: send-gate destructive choice", "ChatScreen.kt", "destructive = ask.choices", Ground.ALERT),
            Destructive("alert: remove a not-sent question (#65 4a, item 6)", "ChatScreen.kt", "destructive = setOf(ai.teemoon.chat.HeldSendMachine.Copy.REMOVE)", Ground.ALERT),
            Destructive("alert colours, dark", "DesignKit.kt", "message = p.alertMessage, accent = p.tint, destructive = p.red", Ground.ALERT),
            Destructive("alert colours, light", "DesignKit.kt", "message = p.secondaryLabel, accent = p.tint, destructive = p.red", Ground.ALERT),
            Destructive("swipe (definition)", "DesignKit.kt", "fun TrailingSwipe(", Ground.SWIPE),
            Destructive("swipe fill", "DesignKit.kt", ".background(TeemoonColors.red).testTag(\"swipe.action\")", Ground.SWIPE),
            Destructive("swipe: chats list delete", "ThreadsScreen.kt", "TrailingSwipe(\"delete\", { pendingDeletion", Ground.SWIPE),
            Destructive("swipe: places delete", "PlacesKeysScreens.kt", "TrailingSwipe(\"delete\", onDelete", Ground.SWIPE),
            Destructive("swipe: setup delete", "AddEditProviderScreen.kt", "TrailingSwipe(\"delete\", onDelete", Ground.SWIPE),
            Destructive("swipe: where row", "SettingsScreen.kt", "TrailingSwipe(swipe.first", Ground.SWIPE),
            // ── reds that are not destructive controls
            NotDestructive("AddEditProviderScreen.kt", "that doesn't look like a valid url", STATUS),
            NotDestructive("AddEditProviderScreen.kt", "placeholderColor = if (model.keyFieldError != null) TeemoonColors.red", STATUS),
            NotDestructive("AddEditProviderScreen.kt", "provider.keyFieldErrorMark", STATUS),
            NotDestructive("AddEditProviderScreen.kt", "GroupFooter(it.lowercase(), color = TeemoonColors.red", STATUS),
            NotDestructive("AddEditProviderScreen.kt", "Modifier.size(14.dp).clip(CircleShape).background(TeemoonColors.red)", STATUS),
            NotDestructive("AddEditProviderScreen.kt", "FormMessage(help.title, help.steps, TeemoonColors.red", STATUS),
            // 1.2.2's add forms: a missing or refused key, nothing answering, an address that isn't one
            NotDestructive("AddPlaceForms.kt", "placeholderColor = if (missing) TeemoonColors.red", STATUS),
            NotDestructive("AddPlaceForms.kt", "Text(model.keyFieldError!!.lowercase()", STATUS),
            NotDestructive("AddPlaceForms.kt", "that doesn't look like a valid url", STATUS),
            NotDestructive("AddPlaceForms.kt", "Reveal(model.showsRejectedChecklist)", STATUS),
            NotDestructive("AddPlaceForms.kt", "Reveal(help != null)", STATUS),
            NotDestructive("AddPlaceForms.kt", "Reveal(model.keyRefused)", STATUS),
            NotDestructive("AddPlaceForms.kt", "Reveal(failure != null)", STATUS),
            NotDestructive("DesignKit.kt", "Text(\"not downloaded\"", STATUS),
            NotDestructive("DesignKit.kt", "Text(\"· not downloaded\"", STATUS),
            NotDestructive("WebSearchOffer.kt", "KeyCheck.REJECTED) TeemoonColors.red", STATUS),
            // a pasted text no key could be taken from: the field's own line
            NotDestructive("WebSearchOffer.kt", "run.refusal?.line?.let", STATUS),
            NotDestructive("OnboardingViews.kt", "model.refusal?.line?.let", STATUS),
            NotDestructive("AddPlaceForms.kt", "model.keyRefusal?.line?.let", STATUS),
            // : a key its provider refused (the add-several-keys row, the fix-it card, the B3 checklist's title)
            NotDestructive("AddKeysScreen.kt", "Check.Rejected -> KeyAddCopy.rejectedTitle", STATUS),
            NotDestructive("AddKeysScreen.kt", "Notice.NewGoogleKeyRefused -> return", STATUS),
            NotDestructive("OnboardingViews.kt", "if (model.rejected) Text(model.rejectedLine", STATUS),
            NotDestructive("OnboardingViews.kt", "Text(KeyAddCopy.rejectedTitle(provider)", STATUS),
            NotDestructive("TrustScreen.kt", "^node.status == ChainNode.Status.FAIL -> TeemoonColors.red", TRUST),
            NotDestructive("TrustScreen.kt", "val titleColor = when { node.dimmed", TRUST),
            NotDestructive("TrustScreen.kt", "ChainNode.Status.FAIL -> FilledCircleGlyph", TRUST),
            NotDestructive("TrustLadderViews.kt", "\"critical\" -> TeemoonColors.red", TRUST),
            NotDestructive("TrustLadderViews.kt", "SubHeader(\"live at deployed flags\"", TRUST),
            NotDestructive("TrustLadderViews.kt", "val color = if (unverified) TeemoonColors.red", TRUST),
            NotDestructive("TrustLadderViews.kt", "image.note?.let", TRUST),
            NotDestructive("TrustLadderViews.kt", "HASH_MISMATCH -> TeemoonColors.red", TRUST),
            NotDestructive("TrustLadderViews.kt", "Text(\"quote failed\"", TRUST),
            NotDestructive("TrustLadderViews.kt", "CardMark.FAILED -> SealGlyph(TeemoonColors.red", TRUST),
            NotDestructive("TrustLadderViews.kt", "TrustScopeLine.Tone.BROKEN -> TeemoonColors.red", TRUST),
            NotDestructive("ChatScreen.kt", "Text(\"error: \$it\"", STATUS),
            NotDestructive("ChatScreen.kt", "Text(\"error: \$lead\"", STATUS),   // the "couldn't save" notice (ChatUiState.notice)
            NotDestructive("ChatScreen.kt", "TrustTone.FAILED -> TeemoonColors.red; else", TRUST),
            NotDestructive("MessageViews.kt", "color = if (failed) TeemoonColors.red", STATUS),
            NotDestructive("OllamaDownloadScreen.kt", "CircledMark(\"!\", TeemoonColors.red", STATUS),
            NotDestructive("OllamaDownloadScreen.kt", "Text(\"failed\"", STATUS),
            NotDestructive("AppSettingsScreens.kt", "problem?.let { GroupFooter(it, color = TeemoonColors.red)", STATUS),
            NotDestructive("AppSettingsScreens.kt", "KeyCheckTone.BAD -> TeemoonColors.red", STATUS),
        )

        /**
         * The floor each control is held to where it is not the text floor (4.5), by the review's decision 2026-12-09 (both agreed):
         * entry name to (theme, dark) -> floor, null for the text floor. Every other control, and these in every other mode,
         * still assert 4.5.
         */
        val EXCEPTIONS: Map<String, (ThemeSpec, Boolean) -> Double?> = run {
            // Context-menu "delete" in LIGHT: today's red, 4.35-4.48 on the menus' light fills (#ECEAE6 4.48, mochi #FFE1E4
            // 4.40, nap cat #E2EAD5 4.35), as iOS's own context menus draw the system red; Apple's IC light red #E9152D reads
            // lower there (3.8), so it is no answer. 2026-12-09: light keeps today's red, held at 4.3. Dark takes the IC
            // red (DestructiveInk.menu) and asserts 4.5.
            val menu: (ThemeSpec, Boolean) -> Double? = { _, dark -> if (dark) null else 4.3 }
            // Swipe "delete": the white label on the red fill, as iOS draws it (white on systemRed; dark 2.43-3.41, light 5.39).
            // 2026-12-09: it stays; exempt from the floor (0.0), still measured and printed.
            val swipe: (ThemeSpec, Boolean) -> Double? = { _, _ -> 0.0 }
            mapOf("chat row menu: delete" to menu, "places menu: delete" to menu) +
                REGISTRY.filterIsInstance<Destructive>().filter { it.ground == Ground.SWIPE }.associate { it.name to swipe }
        }
    }

    private val main = File("src/main/kotlin").takeIf { it.isDirectory } ?: File("app/src/main/kotlin")
    private val tokens = listOf("TeemoonColors.red", "DestructiveInk.of(", "DestructiveInk.menu(", "destructive = ", "TrailingSwipe(")
    private fun isCode(line: String) = line.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }

    /** Each source line that uses the red or draws a destructive control, as file name to line. */
    private fun redLines(): List<Pair<String, String>> = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .flatMap { f -> f.readLines().filter { l -> isCode(l) && tokens.any { it in l } }.map { f.name to it } }.toList()

    /** An anchor starting "^" is the whole line (trimmed); any other, a part of it. */
    private fun claims(u: Use, file: String, line: String) = u.file == file &&
        (if (u.anchor.startsWith("^")) line.trim() == u.anchor.drop(1) else u.anchor in line)

    @Test fun everyRedUseIsRegistered() {
        val lines = redLines()
        assertTrue("found no red uses under ${main.absolutePath}", lines.size > 20)
        val out = mutableListOf<String>()
        for ((f, l) in lines) {
            val n = REGISTRY.count { claims(it, f, l) }
            if (n != 1) out += "$f: ${n} entries claim: ${l.trim().take(140)}"
        }
        for (u in REGISTRY) if (lines.none { (f, l) -> claims(u, f, l) }) out += "${u.file}: no line holds \"${u.anchor}\" (stale entry)"
        assertTrue("register each red use in DestructiveRedContrastTest.REGISTRY:\n" + out.joinToString("\n"), out.isEmpty())
    }

    /** The control's ink, read off its source line: DestructiveInk where the line draws it, else the palette's red. */
    private fun inkOf(line: String, p: TeemoonPalette): Color = when {
        "DestructiveInk.of(" in line -> DestructiveInk.of(p)
        "DestructiveInk.menu(" in line -> DestructiveInk.menu(p)
        else -> p.red
    }

    private fun ratio(fg: Color, bg: Color) = RenderedContrast.ratio(RenderedContrast.luminance(fg.toArgb()), RenderedContrast.luminance(bg.toArgb()))

    /** (ink, ground) for [u] in [t], [dark]; null where the control is not drawn. */
    private fun pair(u: Destructive, line: String, t: ThemeSpec, dark: Boolean): Pair<Color, Color> {
        val root = t.palette(dark); val sheet = if (dark) root.elevated() else root
        val ls = if (dark) null else t.lightStyle
        return when (u.ground) {
            Ground.SHEET_CARD -> inkOf(line, sheet) to (if (dark) sheet.groupedCard else t.lightStyle.cardSurface)
            Ground.SHEET_MENU -> inkOf(line, sheet) to sheet.secondaryBackground
            Ground.MATERIAL_MENU -> inkOf(line, sheet) to root.secondaryBackground
            Ground.ALERT -> AlertColors.of(sheet, ls).let { it.destructive to it.button }
            Ground.SWIPE -> Color.White to sheet.red
        }
    }

    @Test fun everyDestructiveControlReadsOnItsGroundInEveryThemeLightAndDark() {
        val text = RenderedContrast.floor(large = false)   // bodyLarge 17sp regular (rows, menus, alert buttons, the swipe label)
        val lines = redLines()
        val bad = mutableListOf<String>(); val table = mutableListOf<String>()
        val unknown = EXCEPTIONS.keys - REGISTRY.filterIsInstance<Destructive>().map { it.name }.toSet()
        assertTrue("exceptions name no registered control: $unknown", unknown.isEmpty())
        for (u in REGISTRY.filterIsInstance<Destructive>()) {
            val line = lines.first { (f, l) -> claims(u, f, l) }.second
            for (t in Themes.all) for (dark in listOf(true, false)) {
                val (ink, bg) = pair(u, line, t, dark)
                val r = ratio(ink, bg)
                val row = "${u.name} | ${t.name} ${if (dark) "dark" else "light"} | ${RenderedContrast.hex(ink.toArgb())} on ${RenderedContrast.hex(bg.toArgb())} | %.2f".format(r)
                val floor = EXCEPTIONS[u.name]?.invoke(t, dark) ?: text
                table += "$row | floor $floor"
                if (r < floor) bad += "$row (floor $floor)"
            }
        }
        println("DESTRUCTIVE\n" + table.joinToString("\n"))
        assertTrue("destructive controls under their floor:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
