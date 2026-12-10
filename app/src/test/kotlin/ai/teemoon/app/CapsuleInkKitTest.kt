// Kit 0.2.5's capsule ink (conformance/vendor/design/tokens.json, iOS release/1.1.2 f5530a53: contrast.capsuleInk and
// rules.capsuleInk; iOS teemoon/Settings/CapsuleInk.swift and teemoonTests/CapsuleInkTests.swift there) held against
// Android's CapsuleInk (ThemeEngine.kt) and the trust tones every compiled theme stores. The kit wins: a difference here is
// Android's to fix, never a reason to edit the kit.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class CapsuleInkKitTest {
    private val kit by lazy {
        Json.parseToJsonElement(CapsuleInkKitTest::class.java.getResourceAsStream("/design/tokens.json")!!.readBytes().decodeToString()).jsonObject
    }
    private val capsule by lazy { kit.getValue("contrast").jsonObject.getValue("capsuleInk").jsonObject }
    private val resolved by lazy { capsule.getValue("resolved").jsonObject }

    /** Kit tone → the trust tone a CapsuleTag draws ([CapsuleTone]: ok → green, warning → orange, danger → red). */
    private val tones = mapOf("ok" to CapsuleTone.OK, "warning" to CapsuleTone.WARNING, "danger" to CapsuleTone.DANGER)

    /** Kit card name → the theme's colour (`contrast.capsuleInk.cards`). */
    private fun card(c: ThemeColors, name: String): Color = when (name) {
        "card" -> c.card; "sheetCard" -> c.sheetCard; else -> error("unknown capsule card $name")
    }

    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

    @Test fun theConstantsAreAndroids() {
        assertEquals("fillAlpha", capsule.getValue("fillAlpha").jsonPrimitive.double, CapsuleInk.FILL_ALPHA.toDouble(), 1e-6)
        assertEquals("target", capsule.getValue("target").jsonPrimitive.double, CapsuleInk.TARGET, 1e-9)
        assertEquals("deviceBlend.floor", capsule.getValue("deviceBlend").jsonObject.getValue("floor").jsonPrimitive.double, CapsuleInk.FLOOR, 1e-9)
        assertEquals("text", capsule.getValue("floor").jsonPrimitive.content)
        assertEquals(tones.keys.toList(), capsule.getValue("tones").jsonArray.map { it.jsonPrimitive.content })
        // the fill is composited at the alpha an 8-bit channel stores: 38/255
        assertEquals(38, (CapsuleInk.FILL_ALPHA * 255).roundToInt())
        assertEquals(38, (Color.Red.copy(alpha = CapsuleInk.FILL_ALPHA).toArgb() ushr 24) and 0xFF)
        val rule = kit.getValue("rules").jsonObject.getValue("capsuleInk").jsonPrimitive.content
        assertTrue("rules.capsuleInk names the target", "4.6" in rule)
    }

    @Test fun theCardsAreAndroids() {
        val cards = capsule.getValue("cards").jsonObject
        assertEquals(listOf("card", "sheetCard"), cards.getValue("dark").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("card"), cards.getValue("light").jsonArray.map { it.jsonPrimitive.content })
        for (t in Themes.defined) for (dark in listOf(false, true)) {
            val c = t.colors(dark)
            val names = cards.getValue(if (dark) "dark" else "light").jsonArray.map { it.jsonPrimitive.content }
            assertEquals("${t.id.stored} ${if (dark) "dark" else "light"}", names.map { card(c, it) }.distinct(), CapsuleInk.cards(t, dark))
        }
    }

    /**
     * Every compiled theme × mode × tone: where the kit's `resolved` lists the tone, Android's stored tone, solved ink, each
     * composited fill and both ratios are the kit's; where it does not, the tone is its own ink.
     */
    @Test fun theResolvedTableIsAndroids() {
        val out = mutableListOf<String>()
        var listed = 0; var own = 0
        for (t in Themes.defined) for (dark in listOf(false, true)) {
            val mode = if (dark) "dark" else "light"
            val c = t.colors(dark)
            val p = t.palette(dark)
            val entries = resolved[t.id.stored]?.jsonObject?.get(mode)?.jsonObject
            for ((name, tone) in tones) {
                val key = "${t.id.stored} $mode $name"
                val stored = tone.of(p)
                // the palette's trust hue is the stored token the kit names (ok, warning, red)
                val token = when (tone) { CapsuleTone.OK -> c.ok; CapsuleTone.WARNING -> c.warning; CapsuleTone.DANGER -> c.danger }
                if (stored != token) out += "$key: the palette draws ${hex(stored)}, the token is ${hex(token)}"
                val ink = CapsuleInk.ink(stored, CapsuleInk.cards(t, dark))
                val e = entries?.get(name)?.jsonObject
                if (e == null) {
                    own++
                    if (ink != stored) out += "$key: not in the kit's resolved, so its own ink; Android solves ${hex(ink)} from ${hex(stored)}"
                    continue
                }
                listed++
                fun s(o: JsonObject, k: String) = o.getValue(k).jsonPrimitive.content
                if (s(e, "tone") != hex(stored)) out += "$key: tone kit ${s(e, "tone")}, Android ${hex(stored)}"
                if (s(e, "ink") != hex(ink)) out += "$key: ink kit ${s(e, "ink")}, Android ${hex(ink)}"
                for ((cardName, v) in e.getValue("on").jsonObject) {
                    val o = v.jsonObject
                    val fill = CapsuleInk.fill(stored, card(c, cardName))
                    if (s(o, "fill") != hex(fill)) out += "$key on $cardName: fill kit ${s(o, "fill")}, Android ${hex(fill)}"
                    val before = contrastRatio(stored, fill); val after = contrastRatio(ink, fill)
                    if (abs(before - o.getValue("before").jsonPrimitive.double) > 0.006) out += "$key on $cardName: before kit ${o["before"]}, Android %.3f".format(before)
                    if (abs(after - o.getValue("after").jsonPrimitive.double) > 0.006) out += "$key on $cardName: after kit ${o["after"]}, Android %.3f".format(after)
                }
                val names = e.getValue("on").jsonObject.keys
                val kitCards = capsule.getValue("cards").jsonObject.getValue(mode).jsonArray.map { it.jsonPrimitive.content }
                if (!kitCards.containsAll(names)) out += "$key: the kit lists cards $names, its rule names $kitCards"
            }
        }
        assertTrue("capsule ink vs kit 0.2.5:\n" + out.joinToString("\n"), out.isEmpty())
        assertTrue("some tones are resolved ($listed) and some are their own ink ($own)", listed > 0 && own > 0)
    }

    /** Every theme the kit resolves is a kit theme. */
    @Test fun theResolvedThemesAreKitThemes() {
        val themes = kit.getValue("themes").jsonObject.keys
        assertTrue((resolved.keys - themes).toString(), (resolved.keys - themes).isEmpty())
    }
}
