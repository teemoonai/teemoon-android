// design: Android leads (1.2.0 themes, the maintainer pm 2026-11-29 "Lets include themes in 1.2"). 1.2.0 ships teemoon (the
//         default: today's 1.2.0 look, unchanged) and six animals: mochi and nap cat from pm's set
//         (private notes), then pond, slow sloth, axolotl and shiba from the cute themes of round 2 (the maintainer
//         2026-12-01, "Add to 1.2.0"). Scope decision 2026-12-02 (themes-1.1.md:504, the maintainer: "i want to keep them around just
//         not in this build. I want some consistency for 1.2 and having only cute animals helps"): blue, mono, coconut can,
//         little bao, momo, onigiri and boba are kept for later in src/laterThemes (LaterThemes), outside the store build;
//         a saved one reads as ThemeMigration.hidden says. Cloud sheep joined them 2026-12-03 (the maintainer in pm: "i think we can
//         get rid of the sheep if its not cute ... with the body its the odd man out"). Butter tin was removed 2026-12-01
//         (themes-1.1.md:492). Values are pm's artifacts as read into
//         the private theme notes (THEME_VALUES.md, 1.2.0); where one failed its contrast floor it is re-solved at the same OKLCH hue, both values beside it. Every pair is held by ThemeContrastTest.
//         Derived roles (the dark sheet ladder, ink3, the fill, the platter) follow ThemeColors' rules, written out here
//         as values so iOS ports data, not a derivation.
//         Design kit 0.2.0 (iOS): the round-2 themes' LIGHT placeholders are the kit's, re-solved by iOS to keep
//         ink2's OKLCH hue and chroma (roles.placeholder); each holds Android's rule too, 3.07-3.09:1 on the white surface,
//         dimmer than ink2 (ThemeContrastTest). The DARK placeholders stay Android's: the kit's are solved on iOS's glass
//         composer, not Android's opaque panel (roles.placeholder's note; DesignTokensKitTest.darkPlaceholdersAreIOSGlass).
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.abs

object Themes {
    /** The cute themes' shape (mochi's): round 22/26, outlined 2dp, the ringed send. Declared first, as the themes below read it. */
    internal val CUTE_SHAPE = ThemeShape(bubbleRadius = 22.dp, panelRadius = 26.dp, outlineWidth = 2.dp, bubble = BubbleStyle.OUTLINE, send = SendShape.RINGED)

    /**
     * teemoon: the 1.2.0 design system's pair (design/120-look; the split accent, the maintainer's "C", pm 2026-11-29) — exactly
     * [TeemoonPalette.dark] / [TeemoonPalette.light] of orange and [LightStyle.LIFT]. ThemeEngineTest holds the equality,
     * which is what keeps every default golden byte-identical.
     */
    val TEEMOON = ThemeSpec(
        id = ThemeId.TEEMOON, identity = Color(0xFFFF7A1A),
        dark = ThemeColors(
            ground = Color(0xFF000000), panel = Color(0xFF1C1C1E), card = Color(0xFF1C1C1E), raised = Color(0xFF2C2C2E), bubble = Color(0xFF1C1C1E),
            separator = Color(0xFF38383A), outline = Color(0xFF38383A),
            ink = Color(0xFFFFFFFF), ink2 = Color(0xFF98989F), ink3 = Color(0xFF78787C), fill = Color(0x5C787880),
            accentFill = Color(0xFFFF7A1A), onAccent = Color(0xFF000000), accentText = Color(0xFFFF7A1A), accentOnFill = Color(0xFFFF7A1A), link = Color(0xFFFF7A1A),
            title = Color(0xFFFFFFFF), placeholder = Color(0xFF68686F),
            ok = Palette.positiveText.dark, warning = Palette.warningText.dark, danger = Color(0xFFFF453A), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
        ),
        light = ThemeColors(
            ground = Color(0xFFF5F4F2), panel = Color(0xFFECEAE6), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFECEAE6),
            separator = Color(0xFFE6E3DE), outline = Color(0xFFE6E3DE),
            ink = Color(0xFF17140F), ink2 = Color(0xFF68625A), ink3 = Color(0xFF8A847B), fill = Color(0xFFEEECE8),
            accentFill = Color(0xFFFF7A1A), onAccent = Color(0xFF000000), accentText = Color(0xFFB65200), accentOnFill = Color(0xFFAC4D00), link = Color(0xFFB65200),
            title = Color(0xFF17140F), placeholder = Color(0xFF989189),
            ok = Palette.positiveText.light, warning = Palette.warningText.light, danger = Color(0xFFD70015), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
        ),
        lightStyle = LightStyle.LIFT,
        // the full moon B3, rising behind the composer (the maintainer 2026-12-03 via pm: "ok lets do b3"; the art's disc is r11 of a 32
        // box, so its opaque art spans 5/32..27/32 of the box). It peeks like the animals, deeper: [peek] 0.534 of the box above
        // the edge puts 0.45 of the disc below it (27/32 − 0.45 × 22/32), a moonrise (motion/PeekDepthTest.theMoonRisesHalfHidden).
        // The kit carries it since 0.2.4 (seat "peek", hides 0.45). The glow: dark only.
        // At the mock's size (pm 2026-12-03, "B3 means the mock's size"): a 76dp box (its disc ≈ 52dp), in a chat and on the
        // empty chat alike, keyboard down and up (pm 2026-12-05, one size everywhere: natural(); kit 0.2.7's mascotSlots
        // {peek 76, empty 76}; the 118dp empty slot is gone).
        character = ThemeCharacter(R.drawable.jump_moon, JumpReaction.TIP_AND_DROP, size = 76.dp, seat = CharacterSeat.PEEK, peek = 0.534f,
            glow = CharacterGlow(Color(0xFFEEF0F2), centerX = 0.5f, centerY = 0.5f, radius = 11f / 32f, blur = 1.5f / 32f, opacity = 0.32f)),
    )

    /**
     * mochi: the bunny, milk white and strawberry pink (pm's "Cute themes"). Display: Mochiy Pop One; body: M PLUS Rounded
     * 1c. A sticker title; bubbles, composer and send outlined 2dp in the outline colour; dots 2dp every 22dp; the bunny
     * peeks over the composer.
     */
    val MOCHI = ThemeSpec(
        id = ThemeId.MOCHI, identity = Color(0xFFFF8FA3),
        dark = ThemeColors(
            ground = Color(0xFF2A1E26), panel = Color(0xFF362730), card = Color(0xFF362730), raised = Color(0xFF4A3240), bubble = Color(0xFF4A3240),
            separator = Color(0xFF4E3743), outline = Color(0xFF7A5566),
            ink = Color(0xFFFFF1F3), ink2 = Color(0xFFD9BEC6), ink3 = Color(0xFF9A848C), fill = Color(0xFF53424B),
            accentFill = Color(0xFFFF9DB0), onAccent = Color(0xFF3B2A24), accentText = Color(0xFFFFA8BB), accentOnFill = Color(0xFFFFA8BB), link = Color(0xFFFFA8BB),
            title = Color(0xFFFF6F8E), placeholder = Color(0xFF887077),
            // the trust red re-solved at its hue (OKLCH 28.3°): #FF453A read 4.14:1 on the surface #362730 and 3.38:1 on the
            // sheet card #4A3240; #FE7A6B reads 6.26 / 5.51 / 4.51 on the ground, surface and sheet card
            ok = Palette.positiveText.dark, warning = Palette.warningText.dark, danger = Color(0xFFFE7A6B), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF362730), sheetCard = Color(0xFF4A3240), sheetRaised = Color(0xFF5C4552),
            raisedEdge = Color(0xFF9A848C), platter = Color(0xFF5C4552), alertMessage = Color(0xFFD9BEC6),
        ),
        light = ThemeColors(
            ground = Color(0xFFFFF4F2), panel = Color(0xFFFFE1E4), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFFFE1E4),
            separator = Color(0xFFD8CCC9), outline = Color(0xFF3B2A24),
            ink = Color(0xFF3B2A24), ink2 = Color(0xFF7A5E58), ink3 = Color(0xFF927974), fill = Color(0xFFF3E8E6),
            accentFill = Color(0xFFFF8FA3), onAccent = Color(0xFF3B2A24), accentText = Color(0xFFB4235A), accentOnFill = Color(0xFFB4235A), link = Color(0xFFB4235A),
            // the title re-solved at its hue (OKLCH 9.3°, lightness 0.724 → 0.572): pm's #FF6F8E read 2.46:1 on the ground
            // #FFF4F2 and 2.65:1 on white (the sticker's own stroke); #C93D61 reads 4.50 / 4.86
            title = Color(0xFFC93D61), placeholder = Color(0xFFAA8B85),
            ok = Palette.positiveText.light, warning = Palette.warningText.light, danger = Color(0xFFD70015), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF927974), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF7A5E58),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = ThemeShape(bubbleRadius = 22.dp, panelRadius = 26.dp, outlineWidth = 2.dp, bubble = BubbleStyle.OUTLINE, send = SendShape.RINGED),
        title = TitleStyle.STICKER,
        // the dots at the highest alpha where every text role still reads over a dot (kit 0.1.3, pm 2026-11-30): 0x38 → 0x26, 0x29 → 0x27
        // dark's dots 0x27 → 0x24 (kit 0.1.6, iOS): the title over them read 4.38:1, now 4.50 (ThemeContrastTest, "title over the pattern")
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x26FF8FA3), dark = Color(0x24FF9DB0), size = 2.dp, spacing = 22.dp)),
        // the mascot is the jump character: its slots make it peek at 62 and stand at 96 on the empty chat
        // peek 0.767, not the shared 0.78: kit 0.2.4's seat rule on Android's own drawing (ink 0.002..0.983) hides 22% of it (pm 2026-12-03, (a))
        character = ThemeCharacter(R.drawable.mascot_mochi, JumpReaction.SQUISH_HOP, mascot = MascotSlots(), seat = CharacterSeat.PEEK, peek = 0.767f),
    )


    /** nap cat: a sleepy cream cat on sage green (pm's "Cute themes"). Mochi's type, shape and sticker title; dots 2dp every 24dp; the cat (its "z"s are paths) peeks over the composer. */
    val NAP_CAT = ThemeSpec(
        id = ThemeId.NAP_CAT, identity = Color(0xFFA8C686),
        dark = ThemeColors(
            ground = Color(0xFF1D2219), panel = Color(0xFF262D21), card = Color(0xFF262D21), raised = Color(0xFF33402B), bubble = Color(0xFF33402B), separator = Color(0xFF394430), outline = Color(0xFF5B6E4C),
            ink = Color(0xFFF1F5E9), ink2 = Color(0xFFBCC8AD), ink3 = Color(0xFF86907B), fill = Color(0xFF41493A),
            accentFill = Color(0xFFB5D394), onAccent = Color(0xFF1D2219), accentText = Color(0xFFC3DCA6), accentOnFill = Color(0xFFC3DCA6), link = Color(0xFFC3DCA6), title = Color(0xFF9CC46F), placeholder = Color(0xFF6F7961),
            // the trust red re-solved at its hue (OKLCH 28.3°): #FF453A read 4.17:1 on the surface #262D21 and 3.23:1 on the sheet card #33402B; #FF8172 reads 6.67 / 5.84 / 4.52
            ok = Palette.positiveText.dark, warning = Palette.warningText.dark, danger = Color(0xFFFF8172), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF262D21), sheetCard = Color(0xFF33402B), sheetRaised = Color(0xFF46523E),
            raisedEdge = Color(0xFF86907B), platter = Color(0xFF46523E), alertMessage = Color(0xFFBCC8AD),
        ),
        light = ThemeColors(
            ground = Color(0xFFF4F6EE), panel = Color(0xFFE2EAD5), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFE2EAD5), separator = Color(0xFFCDCFC6), outline = Color(0xFF2F3328),
            ink = Color(0xFF2F3328), ink2 = Color(0xFF5D6552), ink3 = Color(0xFF7B8271), fill = Color(0xFFE8EAE2),
            accentFill = Color(0xFFA8C686), onAccent = Color(0xFF2F3328), accentText = Color(0xFF4D6B2A), accentOnFill = Color(0xFF4D6B2A), link = Color(0xFF4D6B2A), title = Color(0xFF3B5C0E), placeholder = Color(0xFF8C9581),
            // the title re-solved at its hue (OKLCH 131.1°, lightness 0.698 → 0.534): pm's #7FAF4E read 2.37:1 on the ground #F4F6EE
            // and 2.58:1 on white (the sticker's stroke); #4F7C13 read 4.56 / 4.97; kit 0.2.6 (iOS, the chat title's pill) darkens it to #3B5C0E, same hue
            ok = Palette.positiveText.light, warning = Palette.warningText.light, danger = Color(0xFFD70015), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF7B8271), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF5D6552),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = ThemeShape(bubbleRadius = 22.dp, panelRadius = 26.dp, outlineWidth = 2.dp, bubble = BubbleStyle.OUTLINE, send = SendShape.RINGED),
        title = TitleStyle.STICKER,
        // the dots at the highest alpha where every text role still reads over a dot (kit 0.1.3, pm 2026-11-30): light 0x29 → 0x1D; dark already passed
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x1D7FAF4E), dark = Color(0x1FB5D394), size = 2.dp, spacing = 24.dp)),
        // the mascot is the jump character: its slots make it peek at 62 and stand at 96 on the empty chat
        // peek 0.771: the kit 0.2.4 seat rule on Android's drawing (ink 0.053..0.973) hides 22% of it (pm 2026-12-03, (a))
        character = ThemeCharacter(R.drawable.mascot_nap_cat, JumpReaction.WAKE_HOP_PAT, mascot = MascotSlots(), seat = CharacterSeat.PEEK, peek = 0.771f),
    )

    /**
     * pond: a cheerful frog in matcha and lily-pad greens (pm's cute themes round 2, cute-themes-v3; the maintainer 2026-12-01 "Add to 1.2.0", the name a WORDING GO,
     * themes-1.1.md lines 475–476). Mochi's type, shape and sticker title; dots 3dp every 28dp. The mock's
     * values, re-solved where a rule failed (lightness only, at the role's OKLCH hue): light accentText #1E7A42 → #1D7941; light link #1E7A42 → #1D7941; light title #3DB36A → #058243 → #046132 (kit 0.2.6, the title pill); light danger #D70015 → #D30E19 (hue kept); light ok #147A3A → #137939 (hue kept); dark danger #FF453A → #FE7D6E (hue kept). Derived roles as the other cute
     * themes': dark sheet ladder panel / raised / raised + 10% ink, the dark fill ground + 23% ink2, light fill ground − 12, ink3
     * the lightest 3:1 step from ink2 toward the ground, the placeholder ink2 dimmed to ~3.1:1 on the composer.
     */
    val POND = ThemeSpec(
        id = ThemeId.POND, identity = Color(0xFF7FD19B),
        dark = ThemeColors(
            ground = Color(0xFF13221A), panel = Color(0xFF1B2E23), card = Color(0xFF1B2E23), raised = Color(0xFF24402F), bubble = Color(0xFF24402F), separator = Color(0xFF2D4236), outline = Color(0xFF3F6A50),
            ink = Color(0xFFEAF7EE), ink2 = Color(0xFFA9C9B4), ink3 = Color(0xFF708A79), fill = Color(0xFF36483D),
            accentFill = Color(0xFF8BDDA6), onAccent = Color(0xFF13221A), accentText = Color(0xFF8BDDA6), accentOnFill = Color(0xFF8BDDA6), link = Color(0xFF8BDDA6), title = Color(0xFF5FCB86), placeholder = Color(0xFF627B6B),
            ok = Color(0xFF5CC78C), warning = Color(0xFFFF9F0A), danger = Color(0xFFFE7D6E), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF1B2E23), sheetCard = Color(0xFF24402F), sheetRaised = Color(0xFF385242),
            raisedEdge = Color(0xFF708A79), platter = Color(0xFF385242), alertMessage = Color(0xFFA9C9B4),
        ),
        light = ThemeColors(
            ground = Color(0xFFF1F8F3), panel = Color(0xFFD9F0E0), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFD9F0E0), separator = Color(0xFFC7D1CA), outline = Color(0xFF1F3326),
            ink = Color(0xFF1F3326), ink2 = Color(0xFF4F6656), ink3 = Color(0xFF788A7D), fill = Color(0xFFE5ECE7),
            accentFill = Color(0xFF7FD19B), onAccent = Color(0xFF1F3326), accentText = Color(0xFF1D7941), accentOnFill = Color(0xFF1D7941), link = Color(0xFF1D7941), title = Color(0xFF046132), placeholder = Color(0xFF809987),
            ok = Color(0xFF137939), warning = Color(0xFFA84D08), danger = Color(0xFFD30E19), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF788A7D), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF4F6656),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = CUTE_SHAPE,
        title = TitleStyle.STICKER,
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x1F3DB36A), dark = Color(0x1F8BDDA6), size = 3.dp, spacing = 28.dp)),
        character = ThemeCharacter(R.drawable.jump_pond, JumpReaction.LEAP, mascot = MascotSlots(), seat = CharacterSeat.PEEK),
    )

    /**
     * slow sloth: a smiling sloth in canopy teal and cocoa (pm's cute themes round 2, cute-themes-v3; the maintainer 2026-12-01 "Add to 1.2.0", the name a WORDING GO,
     * themes-1.1.md lines 475–476). Mochi's type, shape and sticker title; dots 2dp every 24dp. The mock's
     * values, re-solved where a rule failed (lightness only, at the role's OKLCH hue): light title #3FAE92 → #028068 → #01604E (kit 0.2.6, the title pill); light danger #D70015 → #D30E19 (hue kept); light ok #147A3A → #137939 (hue kept); dark danger #FF453A → #FD796A (hue kept). Derived roles as the other cute
     * themes': dark sheet ladder panel / raised / raised + 10% ink, the dark fill ground + 23% ink2, light fill ground − 12, ink3
     * the lightest 3:1 step from ink2 toward the ground, the placeholder ink2 dimmed to ~3.1:1 on the composer.
     */
    val SLOW_SLOTH = ThemeSpec(
        id = ThemeId.SLOW_SLOTH, identity = Color(0xFF86CDB8),
        dark = ThemeColors(
            ground = Color(0xFF15211F), panel = Color(0xFF1D2C29), card = Color(0xFF1D2C29), raised = Color(0xFF283C38), bubble = Color(0xFF283C38), separator = Color(0xFF30413D), outline = Color(0xFF4E6E66),
            ink = Color(0xFFEEF7F4), ink2 = Color(0xFFB3CBC4), ink3 = Color(0xFF748782), fill = Color(0xFF394845),
            accentFill = Color(0xFF8FD3C1), onAccent = Color(0xFF15211F), accentText = Color(0xFF9EDCCB), accentOnFill = Color(0xFF9EDCCB), link = Color(0xFF9EDCCB), title = Color(0xFF62C2A8), placeholder = Color(0xFF657873),
            ok = Color(0xFF5CC78C), warning = Color(0xFFFF9F0A), danger = Color(0xFFFD796A), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF1D2C29), sheetCard = Color(0xFF283C38), sheetRaised = Color(0xFF3C4F4B),
            raisedEdge = Color(0xFF748782), platter = Color(0xFF3C4F4B), alertMessage = Color(0xFFB3CBC4),
        ),
        light = ThemeColors(
            ground = Color(0xFFF2F8F5), panel = Color(0xFFDCEEE8), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFDCEEE8), separator = Color(0xFFCACECA), outline = Color(0xFF2A2620),
            ink = Color(0xFF2A2620), ink2 = Color(0xFF5E5A50), ink3 = Color(0xFF87867E), fill = Color(0xFFE6ECE9),
            accentFill = Color(0xFF86CDB8), onAccent = Color(0xFF2A2620), accentText = Color(0xFF1F6E5E), accentOnFill = Color(0xFF1F6E5E), link = Color(0xFF1F6E5E), title = Color(0xFF01604E), placeholder = Color(0xFF979388),
            ok = Color(0xFF137939), warning = Color(0xFFA84D08), danger = Color(0xFFD30E19), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF87867E), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF5E5A50),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = CUTE_SHAPE,
        title = TitleStyle.STICKER,
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x213FAE92), dark = Color(0x1F8FD3C1), size = 2.dp, spacing = 24.dp)),
        character = ThemeCharacter(R.drawable.jump_slow_sloth, JumpReaction.SLOW_SWAY, mascot = MascotSlots(), seat = CharacterSeat.PEEK),
    )

    /**
     * axolotl: a pink axolotl with feathery gills, in sakura pink over pond bubbles (pm's cute themes round 2, cute-themes-v3; the maintainer 2026-12-01 "Add to 1.2.0", the name a WORDING GO,
     * themes-1.1.md lines 475–476). Mochi's type, shape and sticker title; dots 3dp every 26dp. The mock's
     * values, re-solved where a rule failed (lightness only, at the role's OKLCH hue): light title #FF6FA8 → #C63A78; light danger #D70015 → #D10817 (hue kept); light ok #147A3A → #117838 (hue kept); dark danger #FF453A → #FD6254 (hue kept). Derived roles as the other cute
     * themes': dark sheet ladder panel / raised / raised + 10% ink, the dark fill ground + 23% ink2, light fill ground − 12, ink3
     * the lightest 3:1 step from ink2 toward the ground, the placeholder ink2 dimmed to ~3.1:1 on the composer.
     */
    val AXOLOTL = ThemeSpec(
        id = ThemeId.AXOLOTL, identity = Color(0xFFFF9EC4),
        dark = ThemeColors(
            ground = Color(0xFF22161D), panel = Color(0xFF2D1D27), card = Color(0xFF2D1D27), raised = Color(0xFF3E2735), bubble = Color(0xFF3E2735), separator = Color(0xFF43323C), outline = Color(0xFF6E4A5E),
            ink = Color(0xFFFFF0F6), ink2 = Color(0xFFD8BCC9), ink3 = Color(0xFF8F7A84), fill = Color(0xFF4C3C45),
            accentFill = Color(0xFFFFA6C9), onAccent = Color(0xFF22161D), accentText = Color(0xFFFFB0CF), accentOnFill = Color(0xFFFFB0CF), link = Color(0xFFFFB0CF), title = Color(0xFFFF7FB4), placeholder = Color(0xFF7D6873),
            ok = Color(0xFF5CC78C), warning = Color(0xFFFF9F0A), danger = Color(0xFFFD6254), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF2D1D27), sheetCard = Color(0xFF3E2735), sheetRaised = Color(0xFF513B48),
            raisedEdge = Color(0xFF8F7A84), platter = Color(0xFF513B48), alertMessage = Color(0xFFD8BCC9),
        ),
        light = ThemeColors(
            ground = Color(0xFFFFF3F8), panel = Color(0xFFFFE0EC), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFFFE0EC), separator = Color(0xFFD8CAD0), outline = Color(0xFF3A2430),
            ink = Color(0xFF3A2430), ink2 = Color(0xFF6E5662), ink3 = Color(0xFF947F89), fill = Color(0xFFF3E7EC),
            accentFill = Color(0xFFFF9EC4), onAccent = Color(0xFF3A2430), accentText = Color(0xFFB0306A), accentOnFill = Color(0xFFB0306A), link = Color(0xFFB0306A), title = Color(0xFFC63A78), placeholder = Color(0xFFA68C99),
            ok = Color(0xFF117838), warning = Color(0xFFA84D08), danger = Color(0xFFD10817), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF947F89), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF6E5662),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = CUTE_SHAPE,
        title = TitleStyle.STICKER,
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x2850AAC8), dark = Color(0x2278C8DC), size = 3.dp, spacing = 26.dp)),
        character = ThemeCharacter(R.drawable.jump_axolotl, JumpReaction.WIGGLE, mascot = MascotSlots(), seat = CharacterSeat.PEEK),
    )

    /**
     * shiba: a toasty shiba in biscuit orange and cream (pm's cute themes round 2, cute-themes-v3; the maintainer 2026-12-01 "Add to 1.2.0", the name a WORDING GO,
     * themes-1.1.md lines 475–476). Mochi's type, shape and sticker title; dots 2dp every 24dp. The mock's
     * values, re-solved where a rule failed (lightness only, at the role's OKLCH hue): light title #E58A3A → #AC5D07; light danger #D70015 → #D00516 (hue kept); light ok #147A3A → #0E7737 (hue kept); dark danger #FF453A → #FF6D5E (hue kept). Derived roles as the other cute
     * themes': dark sheet ladder panel / raised / raised + 10% ink, the dark fill ground + 23% ink2, light fill ground − 12, ink3
     * the lightest 3:1 step from ink2 toward the ground, the placeholder ink2 dimmed to ~3.1:1 on the composer.
     */
    val SHIBA = ThemeSpec(
        id = ThemeId.SHIBA, identity = Color(0xFFF2A65E),
        dark = ThemeColors(
            ground = Color(0xFF241910), panel = Color(0xFF302217), card = Color(0xFF302217), raised = Color(0xFF42301F), bubble = Color(0xFF42301F), separator = Color(0xFF46362A), outline = Color(0xFF7A5638),
            ink = Color(0xFFFFF1E2), ink2 = Color(0xFFD6BFA6), ink3 = Color(0xFF8F7D6A), fill = Color(0xFF4D3F32),
            accentFill = Color(0xFFF4AE6B), onAccent = Color(0xFF241910), accentText = Color(0xFFF7B97E), accentOnFill = Color(0xFFF7B97E), link = Color(0xFFF7B97E), title = Color(0xFFF09A4C), placeholder = Color(0xFF806D5C),
            ok = Color(0xFF5CC78C), warning = Color(0xFFFF9F0A), danger = Color(0xFFFF6D5E), blue = Color(0xFF0A84FF), gray = Color(0xFF8E8E93),
            sheetGround = Color(0xFF302217), sheetCard = Color(0xFF42301F), sheetRaised = Color(0xFF554332),
            raisedEdge = Color(0xFF8F7D6A), platter = Color(0xFF554332), alertMessage = Color(0xFFD6BFA6),
        ),
        light = ThemeColors(
            ground = Color(0xFFFFF6EC), panel = Color(0xFFFBE3C8), card = Color(0xFFFFFFFF), raised = Color(0xFFFFFFFF), bubble = Color(0xFFFBE3C8), separator = Color(0xFFD8CCC1), outline = Color(0xFF3A2614),
            ink = Color(0xFF3A2614), ink2 = Color(0xFF6E553E), ink3 = Color(0xFF95806D), fill = Color(0xFFF3EAE0),
            accentFill = Color(0xFFF2A65E), onAccent = Color(0xFF3A2614), accentText = Color(0xFF9A4A0E), accentOnFill = Color(0xFF9A4A0E), link = Color(0xFF9A4A0E), title = Color(0xFFAC5D07), placeholder = Color(0xFFA98E75),
            ok = Color(0xFF0E7737), warning = Color(0xFFA84D08), danger = Color(0xFFD00516), blue = Color(0xFF1A5FD0), gray = Color(0xFF7A818C),
            raisedEdge = Color(0xFF95806D), platter = Color(0xFFFFFFFF), alertMessage = Color(0xFF6E553E),
        ),
        type = ThemeType(display = ThemeFonts.mochiyPopOne, body = ThemeFonts.mPlusRounded1c),
        shape = CUTE_SHAPE,
        title = TitleStyle.STICKER,
        background = ThemeBackground(pattern = ThemePattern(PatternKind.DOTS, light = Color(0x29E58A3A), dark = Color(0x1FF4AE6B), size = 2.dp, spacing = 24.dp)),
        character = ThemeCharacter(R.drawable.jump_shiba, JumpReaction.EAR_FLICK_HOP, part = R.drawable.jump_shiba_ears, mascot = MascotSlots(), seat = CharacterSeat.PEEK,
            peek = 0.793f),   // the kit 0.2.4 seat rule on Android's drawing (ink 0.134..0.979) hides 22% of it (pm 2026-12-03, (a))
    )

    /**
     * The themes 1.2.0 ships, in card order (the maintainer 2026-12-02, private notes: "I want some consistency for
     * 1.2 and having only cute animals helps"): teemoon and the six animals. Cloud sheep left them 2026-12-03 (the maintainer in pm:
     * "i think we can get rid of the sheep if its not cute ... with the body its the odd man out"). The rest are kept for
     * later (LaterThemes, in src/laterThemes, compiled in only with -Pteemoon.laterThemes=true); the store build holds none
     * of their data or art.
     */
    private val shipping: List<ThemeSpec> get() = listOf(TEEMOON, MOCHI, NAP_CAT, POND, SLOW_SLOTH, AXOLOTL, SHIBA)

    /**
     * Every theme this build defines, shown and hidden, in the kit's order (kit tests, the later themes' own checks). The
     * store build defines the shipping seven; a build with the later themes adds them at their places in the kit's order.
     */
    val defined: List<ThemeSpec> by lazy { ExtraThemes.defined(shipping) }

    /**
     * What the app offers: the appearance grid, the theme row and TalkBack's next / previous. The defined themes less the
     * hidden ones ([ThemeSpec.hidden]), so a build with the later themes offers the same seven as the store build.
     */
    val all: List<ThemeSpec> by lazy { defined.filterNot { it.hidden } }

    /** A defined theme by id (shown or hidden); a stored value goes through ThemeId.from, which only ever answers a shown one. */
    fun of(id: ThemeId): ThemeSpec = defined.first { it.id == id }
}

/**
 * What a saved choice reads as, as data (kit 0.2.2 `themeMigration`; iOS holds the identical tables). Prefs only
 * (AppSettings.appTheme): no Room, and the stored value is never rewritten, so a theme that comes back brings its users
 * back with it. Every target is a SHOWN theme, never a chain (ThemeEngineTest.everyMigrationTargetIsShown).
 */
object ThemeMigration {
    const val ACHROMATIC = 0.04

    /**
     * A hidden or removed theme's stored id → the shown theme it reads as (ThemeId.from). Hidden 2026-12-02 (the maintainer, pm
     * private notes, "i want to keep them around just not in this build"): blue, mono, the coconut can,
     * little bao, onigiri and boba read as teemoon; momo, the other peach-pink animal, as mochi. Butter tin, removed
     * 2026-12-01 (themes-1.1.md:492) and read as blue until blue was hidden, now reads as teemoon directly. Cloud sheep,
     * kept for later 2026-12-03 (the maintainer in pm: "i think we can get rid of the sheep if its not cute ... with the body its the
     * odd man out"), reads as teemoon: no shown animal is near its lavender, and the default is the neutral landing. These ids are
     * the only trace of the later themes in the store build (tools/check_release_themes.py allows them here and nowhere
     * else): a saved one must still read as something the user chose to keep, never fall through.
     */
    val hidden: Map<String, ThemeId> = mapOf(
        "blue" to ThemeId.TEEMOON, "mono" to ThemeId.TEEMOON, "coconutCan" to ThemeId.TEEMOON, "littleBao" to ThemeId.TEEMOON,
        "momo" to ThemeId.MOCHI, "onigiri" to ThemeId.TEEMOON, "boba" to ThemeId.TEEMOON, "butterTin" to ThemeId.TEEMOON,
        "cloudSheep" to ThemeId.TEEMOON,
    )

    /**
     * The 1.1.x tint → the theme an upgrade settles on (pm DECISION 2026-11-29: "a saved tint maps to the nearest theme on
     * upgrade"). Decided by [nearest] over the seven themes of pm's set; a tint whose theme is now hidden goes where that
     * theme's saved choices go ([hidden]): blue, teal and mint (blue), yellow (the coconut can), gray and monochrome (mono)
     * read as teemoon, as does indigo (butter tin, then blue; pm 2026-12-02), and purple (cloud sheep until it was kept for
     * later, the maintainer 2026-12-03 in pm: "with the body its the odd man out"). Explicit, so no build lands a store user on a
     * theme it does not offer.
     */
    val tints: Map<AppTintColor, ThemeId> = mapOf(
        AppTintColor.ORANGE to ThemeId.TEEMOON, AppTintColor.BROWN to ThemeId.TEEMOON,
        AppTintColor.BLUE to ThemeId.TEEMOON, AppTintColor.TEAL to ThemeId.TEEMOON, AppTintColor.MINT to ThemeId.TEEMOON,
        AppTintColor.INDIGO to ThemeId.TEEMOON, AppTintColor.YELLOW to ThemeId.TEEMOON,
        AppTintColor.GREEN to ThemeId.NAP_CAT, AppTintColor.PURPLE to ThemeId.TEEMOON,
        AppTintColor.PINK to ThemeId.MOCHI, AppTintColor.RED to ThemeId.MOCHI,
        AppTintColor.GRAY to ThemeId.TEEMOON, AppTintColor.MONOCHROME to ThemeId.TEEMOON,
    )

    /** The theme a saved 1.1.x tint settles on: [tints]; the default for a tint this table does not know. */
    fun of(tint: AppTintColor): ThemeId = tints[tint] ?: ThemeId.TEEMOON

    /**
     * How [tints] was decided: nearest by OKLCH hue between the tint (its dark value, the one 1.1.x drew most) and each
     * theme's [ThemeSpec.identity]; a tint with no hue to speak of (monochrome, gray: chroma under [ACHROMATIC]) goes to the
     * nearest achromatic theme, else the default. Kept for the later themes' check that the table still follows it.
     */
    fun nearest(tint: AppTintColor, themes: List<ThemeSpec>): ThemeId {
        val (_, c, h) = Oklch.of(TeemoonPalette.tintColor(tint, dark = true))
        if (tint == AppTintColor.ORANGE) return ThemeId.TEEMOON   // the default's own tint, whatever else is near it
        val achromatic = c < ACHROMATIC
        val pool = themes.filter { (Oklch.of(it.identity).c < ACHROMATIC) == achromatic }
        if (pool.isEmpty()) return ThemeId.TEEMOON
        return pool.minBy { hueDistance(h, Oklch.of(it.identity).h) }.id
    }

    private fun hueDistance(a: Double, b: Double): Double { val d = abs(a - b) % 360.0; return if (d > 180.0) 360.0 - d else d }
}
