// The design-token kit (conformance/vendor/design/tokens.json, iOS (fix/kit-ink-rows, merged into release/1.1.2 as 99a4ed54), kit 0.2.8; iOS
// docs/DESIGN_SYSTEM.md, "How Android consumes the kit") held against Themes.kt: every theme × mode × colour role, and
// every axis (type, shape, layout, title, replies, background, character, hero) and engine constant where Android has a
// value for it. The kit's eight hidden themes, its block inks, block face, poster layout, banner title, square / flat shape,
// reply treatments and hero art were Android's coconut can's (and its siblings'), deleted 2026-12-09 (the maintainer: "Delete them"):
// Android's themes are held at the kit's plain value on each of those axes, and the kit's own entries for them are
// [deletedWithTheHiddenThemes]. The kit wins: a difference here is a parity question for the maintainer, never a reason to edit the
// kit. The mapping follows iOS's own cross-check, tools/conformance/design_tokens_vs_android.py (iOS v1.3.0), and the kit's
// `roles.<role>.android` names. What Android draws that kit 0.2.0 does not carry yet is listed in [androidAhead] (Android
// leads visible changes; each waits for iOS), never deleted to match.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.roundToInt

class DesignTokensKitTest {
    private val bytes by lazy { DesignTokensKitTest::class.java.getResourceAsStream("/design/tokens.json")!!.readBytes() }
    private val kit by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }
    private val themes by lazy { kit.obj("themes") }
    private val roles by lazy { kit.obj("roles") }

    // ── the mapping ─────────────────────────────────────────────────────────────────────────────────────────────────

    /** Kit role → ThemeColors field, both modes. Three names differ: secondaryBackground is panel, bubbleFill is bubble, red is danger. */
    private val fields: Map<String, (ThemeColors) -> Color> = mapOf(
        "ground" to { it.ground }, "card" to { it.card }, "raised" to { it.raised }, "secondaryBackground" to { it.panel },
        "bubbleFill" to { it.bubble }, "separator" to { it.separator }, "outline" to { it.outline }, "ink" to { it.ink },
        "ink2" to { it.ink2 }, "ink3" to { it.ink3 }, "fill" to { it.fill }, "accentFill" to { it.accentFill },
        "onAccent" to { it.onAccent }, "accentText" to { it.accentText }, "accentOnFill" to { it.accentOnFill },
        "link" to { it.link }, "title" to { it.title }, "ok" to { it.ok }, "warning" to { it.warning }, "red" to { it.danger },
        "sheetGround" to { it.sheetGround }, "sheetCard" to { it.sheetCard }, "sheetRaised" to { it.sheetRaised },
        "raisedEdge" to { it.raisedEdge }, "platter" to { it.platter }, "alertMessage" to { it.alertMessage },
        // kit 0.2.0: the composer's hint (Android's role since 1ed70059, the maintainer 2026-11-30), tier "hint"
        "placeholder" to { it.placeholder },
    )

    /** Kit role → the theme's light chrome ([ThemeSpec.lightStyle]: LightStyle.LIFT for the default, ThemeColors.liftStyle() otherwise). */
    private val lightChrome: Map<String, (LightStyle) -> Color> = mapOf(
        "surface" to { it.surface }, "hairline" to { it.hairline }, "hairlineStrong" to { it.hairlineStrong },
        "chipSelectedFill" to { it.chipSelectedFill }, "panelEdge" to { it.panelEdge }, "sendIdle" to { it.sendIdle },
        "sendIdleGlyph" to { it.sendIdleGlyph }, "stopFill" to { it.stopFill }, "stopGlyph" to { it.stopGlyph },
        "bubbleEdge" to { it.bubbleEdge },
    )

    /** The chrome roles' dark side, where the kit's `roles.<role>.android` names one ("LightStyle.surface (dark: card)", …). */
    private val darkChrome: Map<String, (ThemeColors) -> Color> = mapOf(
        "surface" to { it.card }, "hairline" to { it.separator }, "hairlineStrong" to { it.separator },
        "panelEdge" to { it.separator }, "chipSelectedFill" to { it.raised },
        // the stop button while a reply streams: DesignKit's dark disc is the theme's own fill, its square the ink
        // (kit 0.1.2: dark stopFill aliases `fill`, iOS, after the review's 2026-11-30 parity check)
        "stopFill" to { it.fill }, "stopGlyph" to { it.ink },
    )

    /** The optional roles: absent in the kit is null / empty on Android. */
    private val optional = setOf("rim", "titleCycle")

    /**
     * Kit roles with no Android counterpart in that mode, each with its reason. A kit role in neither the maps above nor
     * here fails [everyKitRoleIsMappedOrListedAsUnmapped], so a new role cannot pass unread.
     */
    private val unmappedDark = mapOf(
        "sendIdle" to "the dark idle send is drawn in DesignKit's composer (the accent fill at 30%), not theme data; the kit names no dark Android field",
        "sendIdleGlyph" to "the dark idle arrow is drawn in DesignKit's composer (TintFill.ink), not theme data; the kit names no dark Android field",
        "bubbleEdge" to "dark draws no bubble edge field (LightStyle is light only); the kit's dark edge is transparent",
    )

    /**
     * Platform values the KIT itself marks as iOS's: roles.placeholder's note says iOS's DARK placeholders are solved on
     * iOS's Liquid Glass composer (about #353536 over the ground), not on Android's opaque panel. Android's dark values are
     * solved on what Android draws (ThemeContrastTest.theComposerInksReadOnTheFillActuallyDrawn: 3.0-3.3, dimmer than ink2);
     * the kit's measure 3.77-4.66 on Android's panel. [darkPlaceholdersAreIOSGlass] fails if the kit drops that note, so the
     * exemption cannot outlive it.
     */
    private val iosGlassDark = setOf("placeholder")
    private val iosGlassNote = "iOS's dark values are solved on the drawn glass"

    /** Kit values outside the colour roles that Android holds in no named value. */
    private val unmappedOther = mapOf(
        "typography.*.postScriptName" to "Android loads a bundled res/font file, not a font by PostScript name; the id is compared",
        "engine.sticker.drop" to "a literal (1.5.dp) inside ThemeTitle, not a named value",
        "engine.sticker.shadowOpacity" to "a literal (0.22f) inside ThemeTitle, not a named value",
    )

    /**
     * Kit entries Android maps to nothing since the hidden themes were deleted (2026-12-09, the maintainer: "Delete them"; the tag
     * archive/hidden-themes holds the code that drew them). The kit is iOS's and is not edited here: these stay in it until
     * iOS drops them. Android's seven themes are held at the plain value of each axis ([everyAxisIsAndroids]).
     */
    private val deletedWithTheHiddenThemes = mapOf(
        "themes.<hidden>" to "blue, mono, coconutCan, cloudSheep, littleBao, momo, onigiri, boba: deleted; each reads as its ThemeMigration.hidden row",
        "themes.*.{light,dark}.blocks" to "the block inks: no Android theme draws a block (every shown theme's is null in the kit)",
        "themes.*.typography.block" to "the block face: no Android theme sets one (null for every shown theme)",
        "themes.*.layout poster, title banner, shape corners square / flat, replies, hero" to "held at plain / sticker, round, not flat, none, null",
        "engine.poster" to "the poster layout's sizes and approved copy: no poster is drawn",
        "contrast.blocksPairs" to "the block ink pairs: no block is drawn",
    )

    private val fonts: Map<String, FontFamily> = mapOf(
        "mochiyPopOne" to ThemeFonts.mochiyPopOne, "mPlusRounded1c" to ThemeFonts.mPlusRounded1c,
    )

    /**
     * A kit asset name → Android's drawable: iOS's catalog name in snake case without the "Theme" prefix (ThemeMascotMochi →
     * mascot_mochi, JumpShibaEars → jump_shiba_ears; iOS took the Jump* names from Android in 9492c7a0).
     */
    private fun drawable(asset: String): Int {
        val name = Regex("(?<!^)(?=[A-Z])").replace(asset, "_").lowercase().removePrefix("theme_")
        return runCatching { R.drawable::class.java.getField(name).getInt(null) }.getOrElse { error("kit asset $asset: no drawable $name") }
    }

    // ── the comparison ──────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * A kit colour as ARGB. iOS stores some alphas exactly (0.08, 0.3, 0.14, …) where Android's sRGB Color packs alpha in 8
     * bits (0.08 → 20/255): the kit's alpha is rounded to the nearest /255, which is the pixel both apps draw. Two fully
     * transparent colours are equal whatever their hex.
     */
    private fun kitArgb(leaf: JsonObject): Int {
        val hex = leaf.str("\$value")
        require(hex.length == 7 && hex[0] == '#') { "not #RRGGBB: $hex" }
        val a = (leaf.getValue("alpha").jsonPrimitive.double * 255).roundToInt()
        return (a shl 24) or hex.substring(1).toInt(16)
    }

    private fun hex(argb: Int) = "#%06X@%d/255".format(argb and 0xFFFFFF, (argb ushr 24) and 0xFF)

    private fun same(kitLeaf: JsonObject, android: Color): Boolean {
        val k = kitArgb(kitLeaf); val a = android.toArgb()
        return k == a || ((k ushr 24) == 0 && (a ushr 24) == 0)
    }

    private fun JsonElement?.orNull(): JsonElement? = this?.takeIf { it !is JsonNull }

    /** The modes a role has values in (`roles.<role>.modes`; absent: both). The sheet ladder is dark-only since 0.2.0. */
    private fun modesOf(role: String): List<String> =
        roles[role]?.jsonObject?.get("modes")?.jsonArray?.map { it.jsonPrimitive.content } ?: listOf("light", "dark")

    @Test fun theVendoredBytesAreIOSsKit() {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("tokens.json sha256 (iOS / release/1.1.2 99a4ed54, kit 0.2.8)", "38792eb52274839935930e0d1e6cadf398360a662603a5de691e576d1062fbf7", sha)
        assertEquals("designtokens", kit.str("fixtureClass"))
        assertEquals("0.2.8", kit.str("kitVersion"))   // 0.2.8: the six later standers' character.ink is their outline rows (held by motion/CharacterSeatKitTest); 0.2.7: every character's mascotSlots.empty = its peek (one size everywhere, 2026-12-05); 0.2.6: nap cat, pond and slow sloth's light titles darker (3B5C0E, 046132, 01604E); 0.2.5's contrast.capsuleInk is held by CapsuleInkKitTest
    }

    /**
     * Kit 0.2.0 carries all 15 of Android's themes of the time (the round-2 cute themes, proposed from Android, joined at 0.2.0),
     * in order. Seven were kept for later from 2026-12-02 (the planning notes:504), and cloud sheep from 2026-12-03; all
     * eight were deleted 2026-12-09 (the maintainer: "Delete them"): Android defines the other seven, in the kit's order, and each kit
     * theme it does not define has a migration row.
     */
    @Test fun theKitsThemesAreAndroidsInOrder() {
        val order = kit.getValue("order").jsonArray.map { it.jsonPrimitive.content }
        val defined = Themes.all.map { it.id.stored }
        assertEquals(order.filter { it in defined }, defined)
        assertEquals(themes.keys, order.toSet())
        for (id in order - defined.toSet()) assertTrue("$id: not defined here, so it has a migration row", id in ThemeMigration.hidden)
        for (t in Themes.all) { val i = order.indexOf(t.id.stored)
            val kt = themes.obj(t.id.stored)
            assertEquals("${t.id.stored}.order", i, kt.getValue("order").jsonPrimitive.int)
            assertEquals("${t.id.stored}.name", kt.str("name"), t.name)
        }
    }

    /**
     * Kit 0.2.2: `hidden: true` on the themes kept for later (absent on the shown ones), and `themeMigration`, the
     * closed maps a saved hidden or removed id and a 1.1.x tint read through. Kit 0.2.3 (iOS) adds cloud sheep
     * (the maintainer 2026-12-03: "with the body its the odd man out"): hidden, its row → teemoon, and purple → teemoon. Both
     * tables are Android's own, row for row, with no exceptions:
     * every theme Android defines is a shown one (a kit theme it does not define must be a hidden one),
     * ThemeMigration.hidden (butter tin has no theme record, only its row) and ThemeMigration.tints over every AppTintColor.
     */
    @Test fun theKitsHiddenThemesAndMigrationAreAndroids() {
        val hiddenInKit = themes.filterValues { (it.jsonObject["hidden"]?.jsonPrimitive?.boolean) == true }.keys
        for ((id, kt) in themes) kt.jsonObject["hidden"]?.let { assertEquals("$id.hidden is true or absent", true, it.jsonPrimitive.boolean) }
        for (t in Themes.all) assertTrue("${t.id.stored} is shown in the kit", t.id.stored !in hiddenInKit)
        for (id in themes.keys - Themes.all.map { it.id.stored }.toSet()) assertTrue("$id: not compiled in, so hidden in the kit", id in hiddenInKit)
        val migration = kit.obj("themeMigration")
        fun table(name: String) = migration.obj(name).mapValues { it.value.jsonPrimitive.content }
        assertEquals("themeMigration.hidden", ThemeMigration.hidden.mapValues { it.value.stored }, table("hidden"))
        assertEquals("every hidden theme has a row; the rest are removed ids with no record", hiddenInKit, table("hidden").keys intersect themes.keys)
        assertEquals("themeMigration.tints", AppTintColor.entries.associate { it.name.lowercase() to ThemeMigration.of(it).stored }, table("tints"))
        val shown = themes.keys - hiddenInKit
        for ((key, target) in table("hidden") + table("tints")) assertTrue("$key → $target is a shown theme", target in shown)
    }

    @Test fun everyKitRoleIsMappedOrListedAsUnmapped() {
        val known = fields.keys + lightChrome.keys + optional
        assertEquals("kit roles vs this test's mapping: map or list the new one", roles.keys, known)
        assertEquals("placeholder's tier", "hint", roles.obj("placeholder").str("tier"))
        assertEquals("placeholder's Android name", "placeholder", roles.obj("placeholder").str("android"))
        val missing = mutableListOf<String>()
        for ((id, kt) in themes) for (mode in listOf("light", "dark")) {
            val modeObj = kt.jsonObject.obj(mode)
            assertEquals("$id.$mode: a mode holds `color` and `blocks`", setOf("blocks", "color"), modeObj.keys)
            for (role in modeObj.obj("color").keys) {
                val mapped = role in fields || role in optional ||
                    (mode == "light" && role in lightChrome) || (mode == "dark" && (role in darkChrome || role in unmappedDark))
                if (!mapped) missing += "$id.$mode.$role"
            }
        }
        assertTrue("kit roles neither mapped nor listed as unmapped:\n" + missing.joinToString("\n"), missing.isEmpty())
        // a listed gap that the kit no longer has is a stale entry
        assertTrue(lightChrome.keys.containsAll(unmappedDark.keys + darkChrome.keys))
    }

    /**
     * Kit 0.2.0's sheet ladder is dark-only (`modes: ["dark"]`, null in light). Android draws it in dark only: a light sheet's
     * close control sits on the ground with the light style's surface for its disc (SheetControlSurface), a light alert is the
     * light style's card (AlertColors), and no light set gives the ladder a value of its own (they keep ThemeColors' defaults,
     * which nothing light draws).
     */
    @Test fun theSheetLadderIsDarkOnly() {
        val ladder = listOf("sheetGround", "sheetCard", "sheetRaised")
        for (r in ladder) assertEquals("$r: modes", listOf("dark"), modesOf(r))
        for ((id, kt) in themes) for (r in ladder) {
            assertTrue("$id.light.$r is null in the kit", kt.jsonObject.obj("light").obj("color")[r] is JsonNull)
            assertTrue("$id.dark.$r is set in the kit", kt.jsonObject.obj("dark").obj("color")[r].orNull() != null)
        }
        val defaults = Themes.TEEMOON.light
        for (t in Themes.all) {
            assertEquals("${t.name}: the light sheet control's ground", t.light.ground, SheetControlSurface.ground(t, dark = false))
            val disc = SheetControlSurface.fill(t, dark = false)
            assertEquals("${t.name}: the light sheet control's disc", t.lightStyle.surface, disc)
            for ((r, f) in listOf<Pair<String, (ThemeColors) -> Color>>("sheetGround" to { it.sheetGround }, "sheetCard" to { it.sheetCard }, "sheetRaised" to { it.sheetRaised }))
                assertEquals("${t.name}: no light $r of its own", f(defaults), f(t.light))
        }
    }

    @Test fun darkPlaceholdersAreIOSGlass() {
        val note = roles.obj("placeholder").str("\$description")
        assertTrue("roles.placeholder no longer marks the dark values as iOS's glass: drop [iosGlassDark] and map them\n$note", iosGlassNote in note)
        // Android's own dark placeholders hold Android's rule on its opaque panel (the full check is ThemeContrastTest's)
        for (t in Themes.all) {
            val drawn = ComposerSurface.fill(t, dark = true); val c = ComposerSurface.colors(t, dark = true)
            val r = contrastRatio(c.placeholder, drawn)
            assertTrue("${t.name} dark placeholder %.2f on Android's composer".format(r), r in 3.0..3.3 && r < contrastRatio(c.ink2, drawn))
        }
    }

    @Test fun everyThemeModeAndColourRoleIsAndroids() {
        val diffs = mutableListOf<String>()
        var compared = 0
        var glass = 0
        fun cmp(where: String, leaf: JsonElement?, android: Color?) {
            val kitLeaf = leaf.orNull()?.jsonObject
            if (kitLeaf == null && android == null) return
            compared++
            if (kitLeaf == null || android == null) { diffs += "$where: kit ${kitLeaf?.let { hex(kitArgb(it)) }} vs android ${android?.let { hex(it.toArgb()) }}"; return }
            if (!same(kitLeaf, android)) diffs += "$where: kit ${hex(kitArgb(kitLeaf))} vs android ${hex(android.toArgb())}"
        }
        for (t in Themes.all) {
            val id = t.id.stored
            val kt = themes.obj(id)
            cmp("$id.identity", kt["identity"], t.identity)
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                val kc = kt.obj(mode).obj("color")
                val c = t.colors(dark)
                for ((role, f) in fields) {
                    if (mode !in modesOf(role)) continue   // the dark-only sheet ladder: theSheetLadderIsDarkOnly
                    if (dark && role in iosGlassDark) { glass++; continue }   // darkPlaceholdersAreIOSGlass
                    cmp("$id.$mode.$role", kc[role], f(c))
                }
                cmp("$id.$mode.rim", kc["rim"], c.rim)
                val cycle = kc["titleCycle"].orNull()?.jsonObject ?: JsonObject(emptyMap())
                if (cycle.keys != (1..c.titleCycle.size).map { "$it" }.toSet()) diffs += "$id.$mode.titleCycle: kit keys ${cycle.keys} vs android ${c.titleCycle.size} colours"
                for ((i, w) in c.titleCycle.withIndex()) cmp("$id.$mode.titleCycle.${i + 1}", cycle["${i + 1}"], w)
                if (dark) for ((role, f) in darkChrome) cmp("$id.dark.$role", kc[role], f(c))
                else for ((role, f) in lightChrome) cmp("$id.light.$role", kc[role], f(t.lightStyle))
            }
        }
        assertTrue("compared $compared colours; differences:\n" + diffs.joinToString("\n"), diffs.isEmpty())
        assertEquals("one dark placeholder per theme left to iOS's glass", Themes.all.size, glass)
        // every theme × (identity + light: 27 roles less the 3 dark-only + 10 chrome; dark: 27 less the glass placeholder + 7
        // chrome); no shown theme has a rim or word-art (those were the coconut can's)
        assertEquals(Themes.all.size * (1 + (27 - 3 + 10) + (27 - 1 + 7)), compared)
    }

    /** The block inks (the palette axis's `blocks`): no Android theme draws a block, so every shown theme's is null in the kit. */
    @Test fun noShownThemeCarriesBlockInks() {
        for (t in Themes.all) for (mode in listOf("light", "dark"))
            assertTrue("${t.id.stored}.$mode.blocks is null in the kit", themes.obj(t.id.stored).obj(mode)["blocks"].orNull() == null)
    }

    private fun camel(enumName: String) = enumName.lowercase().split("_").let { w -> w.first() + w.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) } }

    /**
     * Theme rows where Android is ahead of the kit (Android leads visible changes), each named: [everyAxisIsAndroids] skips
     * exactly these rows and fails once the kit agrees, so the entry is removed when the kit catches up. The kit's character
     * fields (ink, hides, glow, rules.characterSeat) are held per character by motion/CharacterSeatKitTest. Empty again since
     * kit 0.2.7 (iOS): its mascotSlots.empty is each character's peek, the one size Android draws (2026-12-05,
     * after the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing").
     */
    private val pendingThemeRows = emptyMap<String, String>()

    @Test fun everyAxisIsAndroids() {
        val diffs = mutableListOf<String>()
        fun check(where: String, kitV: Any?, android: Any?) {
            if (where in pendingThemeRows) { if (kitV == android) diffs += "$where: the kit agrees now (kit $kitV); remove the pending entry \"${pendingThemeRows[where]}\""; return }
            if (kitV != android) diffs += "$where: kit $kitV vs android $android"
        }
        for (t in Themes.all) {
            val id = t.id.stored
            val kt = themes.obj(id)
            assertEquals("$id: theme keys", setOf("background", "character", "dark", "hero", "identity", "layout", "light", "name", "order", "replies", "shape", "title", "typography") , kt.keys)  // kit 0.2.2: `hidden` on a hidden theme only, and Android defines none
            // type: the font by id (typography.*.postScriptName is listed unmapped); no block face ([deletedWithTheHiddenThemes])
            val ty = kt.obj("typography")
            assertEquals(setOf("block", "body", "display"), ty.keys)
            for ((slot, android) in listOf("display" to t.type.display, "body" to t.type.body)) {
                val k = ty[slot].orNull()?.jsonObject
                k?.let { assertEquals(setOf("id", "postScriptName"), it.keys) }
                val kitFont = k?.let { fonts[it.str("id")] ?: error("$id.typography.$slot: unknown font id ${it.str("id")}") }
                if (kitFont !== android) diffs += "$id.typography.$slot: kit ${k?.str("id")} vs android ${fonts.entries.firstOrNull { it.value === android }?.key ?: android}"
            }
            check("$id.typography.block", ty["block"].orNull(), null)
            // shape
            val s = kt.obj("shape")
            assertEquals(setOf("bubbleStyle", "corners", "flat", "outlineWidth", "radius", "sendShape"), s.keys)
            check("$id.shape.radius.bubble", s.obj("radius").num("bubble"), t.shape.bubbleRadius.value.toDouble())
            check("$id.shape.radius.panel", s.obj("radius").num("panel"), t.shape.panelRadius.value.toDouble())
            check("$id.shape.outlineWidth", s.num("outlineWidth"), t.shape.outlineWidth.value.toDouble())
            check("$id.shape.bubbleStyle", s.str("bubbleStyle"), t.shape.bubble.name.lowercase())
            check("$id.shape.sendShape", s.str("sendShape"), t.shape.send.name.lowercase())
            // every corner round and every chrome floating (square / flat left with the coconut can)
            check("$id.shape.corners", s.str("corners"), "round")
            check("$id.shape.flat", s.getValue("flat").jsonPrimitive.boolean, false)
            // layout (plain: the poster left with the coconut can) and title (word-art is the palette's titleCycle on a plain title)
            check("$id.layout", kt.str("layout"), "plain")
            val ti = kt.obj("title")
            check("$id.title.style", ti.str("style"), t.title.name.lowercase())
            check("$id.title.wordArtPlace", ti["wordArtPlace"].orNull()?.jsonPrimitive?.content, if (t.title == TitleStyle.PLAIN && t.light.titleCycle.isNotEmpty()) "chat" else null)
            // replies: none (the reply treatments left with the coconut can)
            check("$id.replies", kt.getValue("replies").jsonArray.map { it.jsonPrimitive.content }.toSet(), emptySet<String>())
            // background: two layers, the tiled pattern and the art
            val kb = kt.obj("background")
            assertEquals(setOf("art", "pattern"), kb.keys)
            val kp = kb["pattern"].orNull()?.jsonObject; val bp = t.background.pattern
            if (kp == null || bp == null) check("$id.background.pattern", kp != null, bp != null)
            else {
                assertEquals(setOf("dark", "kind", "light", "size", "spacing"), kp.keys)
                check("$id.background.pattern.kind", kp.str("kind"), bp.kind.name.lowercase())
                if (!same(kp.obj("light"), bp.light)) diffs += "$id.background.pattern.light: kit ${hex(kitArgb(kp.obj("light")))} vs android ${hex(bp.light.toArgb())}"
                if (!same(kp.obj("dark"), bp.dark)) diffs += "$id.background.pattern.dark: kit ${hex(kitArgb(kp.obj("dark")))} vs android ${hex(bp.dark.toArgb())}"
                check("$id.background.pattern.size", kp.num("size"), bp.size.value.toDouble())
                check("$id.background.pattern.spacing", kp.num("spacing"), bp.spacing.value.toDouble())
            }
            val ka = kb["art"].orNull()?.jsonObject; val ba = t.background.art
            if (ka == null || ba == null) check("$id.background.art", ka != null, ba != null)
            else {
                assertEquals(setOf("asset", "dark", "light", "place", "size", "spacing"), ka.keys)
                check("$id.background.art.asset", drawable(ka.str("asset")), ba.drawable)
                if (!same(ka.obj("light"), ba.light)) diffs += "$id.background.art.light: kit ${hex(kitArgb(ka.obj("light")))} vs android ${hex(ba.light.toArgb())}"
                if (!same(ka.obj("dark"), ba.dark)) diffs += "$id.background.art.dark: kit ${hex(kitArgb(ka.obj("dark")))} vs android ${hex(ba.dark.toArgb())}"
                check("$id.background.art.size", ka.num("size"), ba.size.value.toDouble())
                check("$id.background.art.spacing", ka.num("spacing"), ba.spacing.value.toDouble())
                // a placed element (the coconut can's palm) in the screen's proportions; Android keeps Float, so to 1e-6
                val pl = ka["place"].orNull()?.jsonObject; val p = ba.place
                if (pl == null || p == null) check("$id.background.art.place", pl != null, p != null)
                else for ((k, v) in listOf("width" to p.width, "overhang" to p.overhang, "bottom" to p.bottom, "maxHeight" to p.maxHeight))
                    if (kotlin.math.abs(pl.num(k) - v.toDouble()) > 1e-6) diffs += "$id.background.art.place.$k: kit ${pl.num(k)} vs android $v"
            }
            // character: every theme has one (the jump character); the mascot slots where it shows on the card
            val kc = kt["character"].orNull()?.jsonObject; val c = t.character
            if (kc == null || c == null) check("$id.character", kc != null, c != null)
            else {
                assertEquals(setOf("asset", "cue", "glow", "hides", "ink", "mascotSlots", "part", "reaction", "seat", "size"), kc.keys)  // kit 0.2.4: ink, hides, glow (motion/CharacterSeatKitTest)
                check("$id.character.asset", drawable(kc.str("asset")), c.drawable)
                check("$id.character.part", kc["part"].orNull()?.let { drawable(it.jsonPrimitive.content) } ?: 0, c.part)
                check("$id.character.reaction", kc.str("reaction"), camel(c.reaction.name))
                // kit 0.2.4 (iOS DesignTokensKit.slotted): `size` is the object size (iOS ThemeMascot.objectSize, Android
                // ThemeCharacter's default), and `mascotSlots` is the sizes it is drawn at, in a chat and on the empty chat,
                // whenever they are not that: a card mascot's slots, or teemoon's own 76 (Android: its size, no card mascot).
                // Kit 0.2.7: one size, the empty slot = the peek. So the sizes Android draws are held, whichever field carries them.
                val objectSize = ThemeCharacter(0, JumpReaction.LEAP).size.value.toDouble()
                check("$id.character.size", kc.num("size"), objectSize)
                // what Android draws: one size, in a chat and on the empty chat alike (2026-12-05)
                val drawn = c.drawn.value.toDouble() to c.drawn.value.toDouble()
                val slotted = drawn.takeIf { c.mascot != null || it != objectSize to objectSize }
                // kit 0.2.1: the seat on the composer's top edge, "peek" (an animal behind it) or "stand" (an object whole)
                check("$id.character.seat", kc.str("seat"), c.seat.name.lowercase())
                // cue "still": the Reduce Motion stand-in for the beckon is a still pose (JumpReactions.cue), the same engine
                // rule for every character; Android has no other cue to set (jumpBeckon)
                check("$id.character.cue", kc.str("cue"), if (jumpBeckon(jumpAvailable = true, still = true) == JumpBeckon.STILL) "still" else "?")
                val ks = kc["mascotSlots"].orNull()?.jsonObject
                if (ks == null || slotted == null) check("$id.character.mascotSlots", ks != null, slotted != null)
                else {
                    check("$id.character.mascotSlots.peek", ks.num("peek"), slotted.first)
                    check("$id.character.mascotSlots.empty", ks.num("empty"), slotted.second)
                }
                // and the drawn sizes themselves: the slots', else the object size
                check("$id.character drawn in a chat", ks?.num("peek") ?: kc.num("size"), drawn.first)
                check("$id.character drawn on the empty chat", ks?.num("empty") ?: kc.num("size"), drawn.second)
            }
            // hero: none (the hero art left with the coconut can)
            check("$id.hero", kt["hero"].orNull(), null)
        }
        assertTrue("differences:\n" + diffs.joinToString("\n"), diffs.isEmpty())
    }

    @Test fun theEngineConstantsAreAndroids() {
        val e = kit.obj("engine")
        assertEquals("engine keys: map or list the new one", setOf("mascot", "migrationAchromaticChroma", "poster", "rimWidth", "sticker"), e.keys)
        assertEquals(setOf("dark", "drop", "minScale", "shadowOpacity", "stroke"), e.obj("sticker").keys)   // drop and shadowOpacity: unmappedOther
        val dark = e.obj("sticker").obj("dark")
        assertEquals(setOf("edge", "shadowOpacity", "stroke"), dark.keys)
        assertEquals("sticker.dark.stroke", dark.num("stroke"), StickerEdge.of(dark = true).stroke.value.toDouble(), 1e-6)
        assertEquals("sticker.dark.edge", dark.str("edge"), StickerEdge.of(dark = true).edge.kit)
        assertEquals("sticker.dark.shadowOpacity", dark.num("shadowOpacity"), if (StickerEdge.of(dark = true).shadow) 0.22 else 0.0, 1e-6)
        assertEquals("sticker light edge", "white", StickerEdge.of(dark = false).edge.kit)
        assertEquals("sticker.minScale", e.obj("sticker").num("minScale"), TITLE_SHRINK_FLOOR.toDouble(), 1e-6)
        assertTrue(unmappedOther.keys.containsAll(listOf("engine.sticker.drop", "engine.sticker.shadowOpacity")))
        assertEquals(setOf("bob", "bobPeriod", "end", "minBand", "minSize", "peekFraction"), e.obj("mascot").keys)
        assertEquals("mascot.minSize", e.obj("mascot").num("minSize"), MascotFit.MIN_SIZE.value.toDouble(), 1e-6)
        val tol = 1e-6
        assertEquals("rimWidth", e.num("rimWidth"), RIM_WIDTH.value.toDouble(), tol)
        assertEquals("sticker.stroke", e.obj("sticker").num("stroke"), STICKER_STROKE.value.toDouble(), tol)
        assertEquals("mascot.peekFraction", e.obj("mascot").num("peekFraction"), MascotPlacement.PEEK.toDouble(), tol)
        assertEquals("mascot.minBand", e.obj("mascot").num("minBand"), MascotPlacement.MIN_BAND.value.toDouble(), tol)
        assertEquals("mascot.end", e.obj("mascot").num("end"), MascotPlacement.END.value.toDouble(), tol)
        assertEquals("mascot.bob", e.obj("mascot").num("bob"), MascotMotion.BOB.value.toDouble(), tol)
        assertEquals("mascot.bobPeriod (s)", e.obj("mascot").num("bobPeriod"), MascotMotion.PERIOD_MS / 1000.0, tol)
        assertEquals("migrationAchromaticChroma", e.num("migrationAchromaticChroma"), ThemeMigration.ACHROMATIC, tol)

        // engine.poster (kit 0.2.0): the poster layout's sizes and its approved copy; no poster is drawn ([deletedWithTheHiddenThemes])
        assertTrue("engine.poster" in deletedWithTheHiddenThemes)
    }

    /**
     * The kit's contrast pairs are the set ThemeContrastTest measures on Android's values, and every colour above equals the
     * kit's, so the ratios are not measured twice here. This holds what that cannot see: every pair names a role this test
     * maps, the sheet control's rule is Android's, and the pairs expand over Android's themes (iOS DesignTokensKit.measure: a
     * pair's `when` is the theme's title style; "pattern" is the pattern layer, else the art). The kit's pairCount is over its
     * fifteen themes and its block pairs, which Android no longer defines or draws ([deletedWithTheHiddenThemes]).
     */
    @Test fun theKitsContrastPairsNameMappedRolesAndExpandToItsCount() {
        val c = kit.obj("contrast")
        // capsuleInk (kit 0.2.5) is held by CapsuleInkKitTest
        assertEquals(setOf("blocksPairs", "capsuleInk", "floors", "knownBelow", "pairCount", "pairs", "sheetControl"), c.keys)
        val floors = c.obj("floors")
        assertEquals("the glyph floor is the sheet control's", floors.num("glyph"), SheetControlSurface.FLOOR, 0.0)
        assertEquals("sheetControl.nearGround", c.obj("sheetControl").num("nearGround"), SheetControlSurface.NEAR_GROUND, 0.0)
        var expanded = 0
        for (p in c.getValue("pairs").jsonArray.map { it.jsonObject }) {
            val modes = p.getValue("modes").jsonArray.map { it.jsonPrimitive.content }
            for (side in listOf("fg", "bg", "fgOver", "bgOver")) {
                val role = p[side]?.jsonPrimitive?.content ?: continue
                if (role.startsWith("#")) continue
                for (mode in modes) assertTrue("pair ${p}: $side $role has no Android value in $mode",
                    role in fields || role in optional || (mode == "light" && role in lightChrome) || (mode == "dark" && role in darkChrome)
                        || role == "pattern")
                for (mode in modes) assertTrue("pair ${p}: $side $role has no kit value in $mode", mode in modesOf(role) || role == "pattern")
            }
            p["control"]?.jsonPrimitive?.content?.let { assertEquals("sheetCloseBack", it) }
            for (t in Themes.all) for (mode in modes) {
                val w = p["when"]?.jsonPrimitive?.content
                if (w != null && w != t.title.name.lowercase()) continue
                if (p.str("bg") == "pattern" && t.background.pattern == null && t.background.art == null) continue
                expanded += if (p.str("fg") == "titleCycle") t.colors(mode == "dark").titleCycle.size else 1
            }
        }
        assertTrue("contrast.blocksPairs" in deletedWithTheHiddenThemes)
        assertTrue("the kit's pairCount covers more than Android's seven themes", expanded in 1 until c.getValue("pairCount").jsonPrimitive.int)
    }

    private fun JsonObject.obj(k: String) = getValue(k).jsonObject
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.num(k: String) = getValue(k).jsonPrimitive.double
}
