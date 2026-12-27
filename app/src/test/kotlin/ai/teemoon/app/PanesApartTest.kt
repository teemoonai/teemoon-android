// protects: the chats list on the left and the panel on the right both read apart from the chat between them, in every theme, light and
// dark, on one tone (the maintainer 2026-12-27; the panel was on the chat's own ground in light). Read from the pixels of the real frame. The
// text on the panel's grounds and cards is held to 4.5:1.
package ai.teemoon.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1280dp-h800dp-mdpi", application = android.app.Application::class)
class PanesApartTest {
    @get:Rule val rule = createComposeRule()
    private var look by mutableStateOf(Themes.TEEMOON to false)
    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

    @Test fun bothPanesAreTheSameStepOffTheChatInEveryTheme() {
        // 1280 dp holds all three: the list, the chat, the panel. Empty pages, so each strip read is its ground alone.
        rule.setContent { key(look) { TeemoonTheme(theme = look.first, dark = look.second) {
            DuoChatFrame(true, SidebarFold(), DuoLayout.split(1280f, null), forceFold = false, inspector = { Box(Modifier.fillMaxSize()) },
                list = { ThreadsScreen(emptyList(), onOpen = {}, onNew = {}, onClose = {}, sidebar = true) }, chat = { Surface(color = TeemoonColors.background) { Box(Modifier.fillMaxSize()) } })
        } } }
        data class Row(val name: String, val dark: Boolean, val chat: Color, val list: Color, val panel: Color) {
            val step get() = abs(PaneTone.lightness(list) - PaneTone.lightness(chat))
        }
        val rows = Themes.all.flatMap { t -> listOf(false, true).map { d ->
            look = t to d; rule.waitForIdle()
            val px = rule.onRoot().captureToImage().toPixelMap()
            fun ground(from: Int, to: Int) = (from until to step 3).flatMap { x -> (200 until 700 step 3).map { px[x, it] } }.groupingBy { it }.eachCount().maxBy { it.value }.key
            Row(t.id.stored, d, ground(400, 860), ground(10, 360), ground(910, 1270))
        } }
        File("build/pane-tone").apply { mkdirs() }.resolve("panes.tsv").writeText(rows.joinToString("\n", "theme\tmode\tchat\tlist\tpanel\tstep L*\n") {
            "${it.name}\t${if (it.dark) "dark" else "light"}\t${hex(it.chat)}\t${hex(it.list)}\t${hex(it.panel)}\t${"%.2f".format(it.step)}" })
        // the floor: what teemoon light and mochi dark have on the list; the tones are iOS's (its PanelToneTests), theme by theme
        val floor = { r: Row -> if (r.dark) 6.14 else 3.84 }
        val wrong = rows.flatMap { r -> val at = "${r.name} ${if (r.dark) "dark" else "light"}"; val ios = IOS.getValue(r.name).let { if (r.dark) it.second else it.first }
            listOfNotNull("$at: the panel ${hex(r.panel)} is not the list's ${hex(r.list)}".takeIf { r.panel != r.list },
                "$at: the panes are ${"%.2f".format(r.step)} off the chat".takeIf { r.step < floor(r) }, "$at: ${hex(r.list)}, iOS $ios".takeIf { hex(r.list) != ios }) }
        assertEquals("a pane reads as the chat", emptyList<String>(), wrong)
    }

    private val IOS = mapOf("teemoon" to ("#EAE9E7" to "#141414"), "mochi" to ("#F3E9E7" to "#372B33"), "napCat" to ("#E8EAE2" to "#2A2F25"), "pond" to ("#E5ECE7" to "#202F27"),
        "slowSloth" to ("#E6ECE9" to "#222E2C"), "axolotl" to ("#F3E8ED" to "#2F232A"), "shiba" to ("#F3EBE1" to "#31261D"))

    /**
     * Words 4.5:1 on the ground and the cards; the state colours, one value on every surface, 4.25 (the default's red on its dark card is lowest),
     * both as iOS holds them; the secondary ink on a field 4.25, or the phone sheet's where that is less (dark's translucent fields).
     */
    @Test fun textReadsOnThePanelsGroundCardsAndFields() {
        fun measured(p: TeemoonPalette, card: Color): Map<String, Double> {
            val field = p.fill.compositeOver(card)
            val hues = listOf("accent" to p.tint, "link" to p.link, "ok" to p.green, "warning" to p.orange, "red" to p.red)
            val inks = listOf("ink" to p.label, "secondary" to p.secondaryLabel)
            return (listOf("ground" to p.groupedBackground, "card" to card).flatMap { (g, bg) -> (inks + hues).map { (i, c) -> "$i on the $g" to contrastRatio(c, bg) } } +
                inks.map { (i, c) -> "$i on a field" to contrastRatio(c, field) } + ("ink on a button" to contrastRatio(p.label, p.tertiaryBackground))).toMap()
        }
        val low = Themes.all.flatMap { t -> listOf(false, true).flatMap { d ->
            val at = "${t.id.stored} ${if (d) "dark" else "light"}"
            fun card(p: TeemoonPalette) = if (d) p.groupedCard else t.lightStyle.cardSurface
            val panel = t.palette(d).inspector(); val sheet = t.palette(d).elevated()
            val was = measured(sheet, card(sheet))
            measured(panel, card(panel)).filter { (k, v) -> v < (if (k == "secondary on a field") minOf(4.25, was.getValue(k)) else if (k.substringBefore(' ') in setOf("ok", "warning", "red")) 4.25 else 4.5) }.map { (k, v) -> "$at: $k %.2f, in the sheet %.2f".format(v, was.getValue(k)) } +
                listOfNotNull("$at: a card is the ground".takeIf { abs(PaneTone.lightness(card(panel)) - PaneTone.lightness(panel.groupedBackground)) < PaneTone.VISIBLE_STEP })
        } }
        assertEquals("the panel's text", emptyList<String>(), low)
    }
}
