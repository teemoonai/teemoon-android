# Where the Android app is deliberately Android

The port is faithful to teemoon-ios in behavior, bytes and design. A handful of things are done the Android way because an
iOS-shaped answer would feel wrong on a phone that has a back gesture, kills
backgrounded apps, and draws its own launcher. This is the complete list; keep
it current when you add one. Everything here was checked on the `teemoon`
AVD (1080x2400, API 35) on 2026-09-03 unless a line says otherwise.

| Behavior | iOS | Android (this app) | Where |
|---|---|---|---|
| Response cache | `URLCache.shared` had to be zeroed: CFNetwork archives a cacheable response together with the request that made it, Authorization header included, and every `.default` session reads it live | nothing to disable — OkHttp has no shared cache and no client here is given one. The fix is an ABSENCE, held by `behavior_ledger.py`'s `sourceAbsent` rule rather than by code | ledger rule |
| Mobile-data prompt | a SwiftUI `.alert` modifier on the view, which resolves the gate itself | the gate is consulted in `AppState`, which exposes `pendingCellularDownload`; the screen renders it with `AlertFor`. Same question, same copy — but the holder decides and the UI draws, which is where Compose puts that split | `AppState.startAndSelect` |
| Wait for wi-fi | URLSession `allowsExpensiveNetworkAccess = false` pauses and resumes the task by itself | Android has no per-request equivalent: `LocalModelDownloader` parks a `WIFI_ONLY` job on `NetworkPathObserver.mobileData` before and during the transfer (the partial survives) and resumes from it on wi-fi; the row reads "waiting for wi-fi". The prompt above was not actually drawn, and the answer was dropped, until 2026-09-24 (journey G3) | `LocalModelDownloader.start`, `SettingsScreen` |
| On-device thinking | declared ON (`LocalLanguageModel.defaultEnableThinking`) but never passed to LiteRT, so gemma does not think; the answer is bounded by `answerReserveTokens` = 4800, not the declared 1024 | the same two values, passed to the runtime explicitly (`LocalDefaults`): thinking off, 4800. The first port passed the declarations instead, so only Android thought, and a tool round's second think block leaked into the bubble (Pixel, 2026-10-12). `emitAnswerOnly` stays as the guard for a bundle that thinks anyway | `LocalDefaults`, `LiteRTTransport.turn` |
| On-device search payload | 2048 tokens of sources on the one bundle it runs (8192-token window) | the same 2048 on the general bundle, a quarter of the window on a smaller one: a Tensor bundle's window is 4096, compiled in, and there 2048 of sources met the ceiling mid-answer (Pixel 10 Pro, 2026-10-12). `GroundingBudget.maxTokens(count, onDevice, contextTokens)` — iOS adopts it unchanged if it ever ships a small-window bundle | `GroundingBudget`, `BraveWebSearchTool(contextTokens)`, `ChatGeneration.makeGroundingTools` |
| Download resume | a background `URLSession` returns opaque resume data, which `downloadTask(withResumeData:)` takes back | a ranged request (`Range: bytes=N-`) against the kept `.part` file; 206 appends, 200 or 416 starts over. No opaque token exists on this side, and none is needed — the bytes on disk **are** the resume state. A remote file that changed underneath a resume yields a mixed file, caught by the checksum that is verified before the file is moved into place | `LocalModelDownloader.liveFetch` |
| Structure | chat is the root; list, Where, settings are sheets | same | `MainActivity.Root` |
| Back gesture / button | none | chat → opens the chats list; list → leaves the app; a sheet → the chat; a settings page → its parent | `MainActivity.Root` (`PredictiveBackHandler`) |
| Predictive back | n/a | the screen being left follows the finger: a pushed page slides toward its edge at the finger's speed with its parent coming in (the pop, seeked linearly), a sheet narrows 48 dp and sinks 24 dp from its bottom edge (Material 3's bottom-sheet preview), the chat recedes to 95%; release runs on from there, cancel springs back. `enableOnBackInvokedCallback` is on. Until motion-pass item 1 (2026-11-14) the progress was read and never used. Verified on the JVM (`MotionCheckBackTest`, the gesture played frame by frame); not yet on a device with gesture navigation | `MainActivity.Root`, `PredictiveBack.kt`, `IosSheet` (`back`) |
| Pages inside a sheet | the system push: the page slides the whole width over a parallaxed parent | Material's shared axis X: the page moves 30 dp and fades through (the old one out in the first 35% of 300 ms); a back swipe from either edge takes it the finger's way. The maintainer's "do all for 1.1.0" on the review's recommendation (motion-pass item 10, 2026-11-14) | `PredictiveBack.SheetPages`, `Motion.axis*` |
| Process death | rare; SwiftUI restores | the route and the current thread are saved state (`rememberSaveable` + `RouteCodec`); the app comes back where it was | `MainActivity` |
| Theme change | pinned dark (`UIUserInterfaceStyle: Dark`), so none; iOS has no appearance setting | follows the system's light/dark setting since 1.1.2 (`resolvesDark`, `isSystemInDarkTheme()`); no in-app row, as iOS has none. Android leads this visible change (the maintainer 2026-11-20, trial): light is "Lift", picked 2026-11-25 ("Lift is good"). Dark draws exactly as through 1.1.1 — every light-only drawing hangs off `LocalLightStyle`, which is null in dark, and every dark golden is unchanged. `configChanges="uiMode"` keeps a system switch in place (no recreate): the theme recomposes and the bars are re-styled | `Theme.kt`, `MainActivity`, manifest |
| Light appearance (Lift) | none (pinned dark) | a cool grey ground (#F1F2F4) under white floating objects: header capsules and the composer at 10dp elevation, cards 3dp, the user bubble 2dp, every edge a 0.5dp hairline (#1B2433 at 14%); composer chips are transparent hairline pills (selected = a faint fill and the strong hairline); the chat chrome draws 1.5dp hairline glyphs (`LightGlyphs.kt`: menu, settings, +, close, chevron) (dark too since 2026-11-29, q13: one glyph per action); the header is one two-line capsule (the title, then the existing trust caption); the where chip reads `model · place` in monospace 12.5sp beside iOS's web button, the magnifier and "web" as a hairline pill (the maintainer 2026-11-25: not round 2b's globe alone), which drops its word only where dark's does (`ComposerPanel.webIconOnly`); short of room the place shortens and goes before the model, which keeps a 4-character floor, and at accessibility sizes the where chip is its glyph (`fitNameAndPlace`); section labels and list times are mono 11sp / 14sp at 0.12em, lowercase; replies 17 / 26sp at 22dp margins with 24dp between turns; the send is a quiet disc idle (the ink at 8% over the composer), #C2410C (the text orange, 5.18:1; #E25B0B until the 1.1.2 light polish) with a white arrow when ready, an ink disc with a light square while it can stop (no "sending" look: the app has no such state). The title band stays solid (round 2b's mock faded its foot, which let reply text show under the header). Also light (design review of 1.1.2 light): alerts are a white card with the hairline, their actions in the light accent and red (`AlertColors`, held at AA by `PaletteContrastTest`); the title capsule's sides shrink from 18 to 6 dp before its caption is cut, so light never cuts a caption dark shows whole; the chats list is one floating card (`liftCardSegment`: shadow and hairline on the outer edges of each row), and a row's red delete layer is laid only while the row is moved; the empty chat's moon has a white lit side, a faint-ink unlit side and a hairline ring; the image viewer is the same black room as in dark, its dialog edge to edge with light bar icons; the window and splash ground is #F1F2F4 under a light framework theme (`values/`), black under the dark one (`values-night/`), so framework UI (text selection, Toast, autofill) follows; the where chip draws a place whole or from its first 4 characters and an ellipsis, never fewer, and a status beside the name is in the name's mono. A sheet page's scrolling viewport ends above the gesture bar in light (`GroupedPage`), so no white card sits under the bar's handle at rest; dark keeps the viewport to the sheet's edge and the safe area at the content's end. Also light (1.1.2 light polish, the maintainer 2026-11-28, "Park themes, fix light"): the composer's placeholder is the secondary ink (#5D6470, was the tertiary at 4.08:1 on the ground); the settings tints are a light set of their own (`TeemoonPalette.tintColor`; the maintainer 2026-11-28, "If you need to revise tints or redesign tints then do so"): each near OKLCH L 0.54, at 4.5:1 on the ground and on white, no two closer than ΔE00 10 (red leans crimson away from the orange, yellow is an ochre, mint a deeper sea green), as orange takes `Palette.accentText`; iOS's light tints are its system colours, several under 4.5:1 as text. The developer request card is a white card with a 1dp #D5DAE1 edge, its row labels sans and only its data mono, the url wrapping whole (dark keeps the grey panel, mono labels and the one-line scrolling url); the sources chip is one capsule with the count, without dark's stack of peeks (iOS draws the stack by design, `SourceStackChipView`). Unchanged on purpose: the chats list's date buckets stay uppercase (TODAY, EARLIER) as dark draws them; the appearance page's row glyphs are ink like the settings root's; "choose where" keeps its orange pill — it is the screen's one action when nothing is equipped; the code card stays dark in light, a terminal on the page. Compose `Modifier.shadow` is Android's elevation; iOS would draw this with materials. Since the design-system draft (2026-11-29, branch design/120-ds-draft), in both appearances: the title has no capsule; chrome glyphs and text pills are ink; the ready send is the user's tint (not the fixed #C2410C) with the palette's on-tint arrow; links are one fixed blue (#1A5FD0 / #0099FF); row icons and selected checks are ink; the dark verified green is #5CC78C; the first-run pill is #C2410C | `Theme.LightStyle`, `DesignKit` (`floatingSurface`, `lightChip`, `Composer`, `WhereChip`), `LightGlyphs.kt`; `PaletteContrastTest`, `LiftMeasureTest`, `ComposerPanelTest`, the `*LightSnapshotTest` goldens |
| Keyboard appearance | the keyboard takes the appearance of the app it types into, so the pinned-dark app gets a dark keyboard | the keyboard (IME) is a separate app that follows the system theme and its own theme setting; Android has no API for an app to ask for a dark keyboard. On a light-mode phone the keyboard stays light under the dark app — the user sets the keyboard's own theme to dark (or runs the phone dark). Captures force the AVD's AOSP keyboard dark (`tools/parity_capture_compose.sh`) | none (platform) |
| Edge-to-edge | free | `enableEdgeToEdge()`; every screen consumes status, navigation and keyboard insets itself (`imePadding`). Light and dark take the same path (`SystemBarStyle.auto`). The "light header under the status bar" of the 1.1.2 light mocks was the AVD's, not the app's: once, right after a fresh `avd.sh` boot, the system reported a 74 px status bar while drawing the 136 px cutout bar, and the app padded what it was told; any configuration change (the dark captures' `cmd uimode night yes`) re-lays the bar out. Not reproduced since (2026-11-25) | `DesignKit.GroupedPage`, `ChatScreen` |
| Keyboard | rises with the field; scroll/tap dismisses | same: the composer rises with the keyboard; a tap outside a field or a scroll of the transcript dismisses. `adjustResize` alone does nothing under edge-to-edge on API 35+ | `ChatScreen`, `GroupedPage` |
| Keyboard action key | return = newline | the soft keyboard's action key is **send** (Android chat convention) with sentence capitalization; a hardware return inserts a newline on a multi-line field (Compose behavior, not exercised on the AVD) | `DesignKit.Composer` |
| Sheets | UIKit sheet: floating at rest (8pt side insets, corners concentric with the screen's, ~53pt on the iPhone), edge to edge at the large detent, a 57 x 3.5pt grabber 6pt under the top, medium / large detents, elevated ground (iOS, the where sheet's reference) | the same geometry, the side inset easing to 0 as the sheet rises and the corner the display's own radius less the inset (`RoundedCorner`; 52dp where the display reports none, so 44dp at rest), drawn by `IosSheet` (an anchored-draggable of our own): Material 3's modal bottom sheet has only a fixed 50% half detent and no custom detents, which is why "browse near.ai" fell off the half sheet; the Material look (edge-to-edge, 28dp top corners) is deliberately not used. The header's round buttons nest in that corner (2026-12-14, after the maintainer's "it doesnt look right next to the circle buttons"): `SheetButtons.inset` = the sheet's current corner less 22, from the top and the side alike, so a 44dp disc's centre is the corner arc's centre — worked out per device from the display's radius (22dp where it reports none) and re-laid, not recomposed, as a drag changes the corner; the corner is the same native round rect as before (`SheetButtonInsetTest`). The theme pattern rides with the sheet: UIKit draws a sheet page's `ThemePattern` in the page's own coordinates, so its dots move with a drag; here `IosSheet` provides its frame (`LocalSheetPatternFrame`) and `themePattern` anchors the grid to the sheet's top-left instead of the root, filling the 16dp strip above the page as iOS's safe-area-ignoring ground does (the maintainer 2026-12-09: "Ios actually looks like a sheet is pulled but android doesnt"; `SheetGroundTest`) | `IosSheet`, `ThemeDecor.themePattern` |
| Sheet toolbar | pinned above the sheet's scrolling list | the same: `GroupedPage(header = …)` keeps the bar fixed; only the content scrolls | `GroupedPage` |
| Alert | `.alert` with stacked actions | `AlertFor` — a card with stacked pill actions; Material's dialog wraps three text buttons onto two lines | `AlertFor` |
| UI-test seeding | `--uitesting` + UITEST_SEED_* env, keys from staged host files | the `uitesting` launch extra + `seed_*` extras on a debuggable build armed by the instrumentation runner or a run-as token file (`UiTestSeeding.consumeArm`), keys from files in the app's private dir, including `seed_attestation=degraded` | `UiTestSeeding`, `tools/parity_seed_android.sh` |
| Parity captures | XCUITest `ParityCaptureUITests` drives the simulator by accessibility labels and saves attachments | `ParityCaptureTest` (androidTest) — a Compose UI test in the app process: launches `MainActivity` with the seeding extras per state, drives by semantics (`onNodeWithTag` / text), and saves `UiAutomation.takeScreenshot()` PNGs to the external files dir; `tools/parity_capture_compose.sh` clears, stages keys, runs the class, pulls. | in-process semantics beat a uiautomator tree dump per action: every state in ~4 min, and the harness cannot mis-tap a key into the composer |
| Transcript edges (composer edge v3) | `GlassEdgeFadeView` (the maintainer 2026-12-04, via review): the transcript runs to the screen's bottom, fully sharp to the panel's top with no band, tint or ground above it; from the panel's middle down (its ramp hidden under the panel) a blur through the margin to the screen's bottom, faint and heavily blurred since the maintainer's "Match" (2026-12-05, via review, Claude iOS's strip: at most 0.12 of the text's contrast, links included, a 6-8 pt blur, no tint beyond the ground's wash; was a plain 2 pt gaussian keeping at least 0.45); the panel glass (85% fill); the top blurred behind the title bar only, under the ground at 0.8; Reduce Transparency keeps the solid ground, from the panel's top down, the margin hidden | a `RenderEffect` blur of the transcript's own graphics layer (`ComposerEdgeHost`), masked by `ChatGlassFade`'s blur weights, at the bottom a 7 dp BlurEffect radius (`MARGIN_BLUR_RADIUS`; HWUI's sigma is 0.57735 x radius + 0.5 px, ~4.2 dp, Claude iOS's measured ~3-4 pt) under the ground's wash at 0.86 rising with the blur weight (`MARGIN_WASH`, a plain gradient: no offscreen pass added; 0.82 until fix/120-composer-bleed, the maintainer 2026-12-09: read as iOS's stills are, `ComposerBleedTest`, the strip kept 0.051-0.056 of the text's contrast against iOS's 0.051), 10 dp at the top (the mock's CSS), the list run on through the navigation bar so text reaches the screen's bottom (its end rule unchanged: the content padding grows by the same). The blur's ramp starts at the middle of a 44 dp panel (`PANEL_RAMP`, iOS's measured band ramp): the Compose host knows the panel's top, not its height, and every panel is taller. The default dark panel is iOS's glass as drawn (`ComposerGlass`, the maintainer 2026-12-04 "the composer is too transparent"): iOS draws Liquid Glass over the system's #1C1C1E at 85%, which blurs its whole backdrop, the ground's dots included; Compose has neither, so the host lays the plain ground under the panel's shape (the dots are the screen's background, under the host) and the panel takes `ComposerGlass.fill` at 85%, the colour that lands on iOS's glass as a test phone renders it over each ground (`ComposerPanelFillTest`: iOS's simulator `iosDarkGlass` moved by `ComposerGlass.DEVICE`, the simulator-to-iPhone step read on sloth dark, within 2/255, no dot through; `ComposerBleedTest` on the AVD: dE76 <= 3 to the iPhone). Until fix/120-composer-fill (the maintainer 2026-12-09, "Composer still shows alot though") the transcript lay under it blurred 18 dp, and a bright line half under the panel's top drew light streaks through the fill's 15%; his iPhone's glass shows none, so no transcript is drawn under the panel. A peeker's part below the panel's top is not drawn (`peekAboveEdge`; the maintainer 2026-12-09, "I can clearly see the moon in the composer blurred but visible"): the panel hides it as iOS's does; the Lift light panel and the poster's composer keep their own surfaces. Layoutlib (Paparazzi) has no `RenderEffect`: the page's ground, whole from the panel's top down and across the panel's rows, easing over the last 12 dp above the panel's bottom to 0.9 in the margin under it, so the margin's text shows faint (0.10 of its contrast, the blurred strip's read since 2026-12-05; it was half, 2026-12-04) instead of hidden ( `ChatGlassFade.solidBottomStops`; iOS has no such state, its Reduce Transparency hides the margin), the title bar solid (Material's default bar, the maintainer 2026-11-14, with its ground 8 dp below the round buttons). Reduce Transparency: Android has no such setting; the nearest is High contrast text (`Settings.Secure` `high_text_contrast_enabled`), which draws the same solid ground with the margin hidden, as iOS's Reduce Transparency (`systemReducesTransparency`; chosen with the port, the maintainer may pick another). Its snapshots show the solid ground, at 0.9 in the margin | Compose has no backdrop blur an overlay can sample, so the blurred copy is the transcript's own layer, not what is behind it; the cross-fade of the two over the ramp is iOS's mask alpha. `ChatEdgesTest` (the solid ground, 412/360 dp, light, font 2.0, keyboard up) fails on any transcript pixel inside the title band or beside or under the panel's rows down to where the margin's ease starts; `ChatFadeBandTest`, `ComposerEdgeBandsTest`, `ComposerEdgeBlurTest` (every theme, light and dark, both font scales, keyboard down and up: the band starts at the panel's top, the last line above it), `ComposerEdgeMarginTest` (a rendered model, the JVM draws no blur: text and an underlined link through HWUI's blur and the wash keep at most 0.12 of their contrast, light and dark, and the radius read back off the line is 6-8 dp) and the smoke tour's `composerEdgeSharp` hold the blur |
| Chat title pill (the maintainer 2026-12-05 "Good"; iOS, 2026-12-04 variant C "Just copy [Claude iOS]") | The title and its caption in ONE pill (min 44, sides 16, vertical 3, corner 22) of the round buttons' Liquid Glass with the theme's ground at 85% on top; the sticker's edge off inside it (it reads as a halo); Reduce Transparency: the solid ground | `TitlePill` (`NavBar(titlePill = …)`): the glass is the round buttons' own fill (`chromeBackground`: dark's secondary background, Lift's surface), opaque, the ground at 85% over it; the SOLID edge mode (the high-contrast stand-in, layoutlib) takes the solid ground. 2 dp above and below, not 3: Android's two lines are 40 dp (iOS 30 pt), 3 dp would make the pill 46 dp and the title block 2 dp taller than the round buttons it sits between (and its measured height is what the list's padding and the edge bands read) | Compose has no backdrop glass, so the transcript never shows through the pill; the contrast iOS measures in pixels over the chat is here the colour arithmetic (`TitlePillTest`: title, word-art colours and caption at 4.5:1 on the pill in every theme, light and dark, glass and solid). Light titles of nap cat, pond and slow sloth are designtokens 0.2.6's (3B5C0E, 046132, 01604E). `TitlePillSnapshotTest` holds it per theme |
| Chat title edge (the maintainer 2026-12-05 "Good"; iOS, replacing the earlier "top blur behind the bar only") | iOS 26's soft scroll-edge effect (`topEdgeEffect = .soft`): a progressive blur that is strongest at the top and runs out to nothing ~46-50 pt below the pills, under a faint dim; no smeared row and no cut line; matches Claude iOS's top row by row (behind the pills ink 0.11 / sharpness 0.24, line 1 0.35 / 0.34, line 2 0.50 / 0.87, line 3 0.44 / 0.99). Below iOS 26 and under Reduce Transparency: the older band, kept | `TitleEdgeBands` (TitleEdge.kt): a BLENDED blur (fix/120-title-edge-rect, the maintainer 2026-12-06: the stepped bands cut the line under the pills in half and, with `TileMode.Clamp`, drew a hard-edged rectangle): copies of the transcript blurred at 4.5, 1.1 and 0.5 dp and the sharp picture, every row a mix of two neighbours with weights adding to 1 over 12-14 dp ramps, added up (`BlendMode.Plus`) in one group layer; every bound of it a whole row (fix/120-title-blur-image, the maintainer 2026-12-08: a mask starting a fraction into a row left that row unmasked, a one-row line across a photo under the pills); each copy takes its weights before its blur (`TileMode.Decal`), and the transcript fades in over 16 dp (quadratic) from the host's top (the status bar's foot, where Android's text ends). Sharp by 30 dp below the pills (the maintainer 2026-12-06: "like [Claude iOS]'s", sharp by 45), the ground's dim 10-30% gone at 28 dp. SOLID (high-contrast, layoutlib): no blur, the title bar's ground runs out over 10 dp (`titleRunOut`) | Compose has no variable-radius blur and no backdrop blur. The render thread's cost scales with the NUMBER of offscreen passes, not their pixels (the composer edge's 6 passes cost ~4 ms a frame; half- and quarter-resolution blurs gave nothing), so the edge is 4 passes: 3 blurred copies and the group. `TitleEdgeProfileTest` ports iOS's `profile.py` / `lines.py` and holds a model of the bands (the JVM draws no `RenderEffect`) to iOS's `profile.csv` within 0.08 ink / 0.12 sharpness; `tools/title_edge_profile.py` is the same script for a screenshot of the device |
| Jump to the latest message | since 1.2.0 (`JumpToLatest.swift`), with its own motion and sizes in pt | Android leads this visible change (the maintainer 2026-11-20, trial; picked variant B 2026-11-26): a round chevron button 8dp above the composer panel, its right edge on the send button's (the maintainer picked right-aligned 2026-11-28), shown past one screen from the end and hidden back within 50dp of it (the follow's own re-attach threshold). The Android parts: the disc is 44dp growing 12dp per font-scale step to 56dp at 2.0 inside a touch target of at least 48dp (Android's minimum; iOS's is 44pt); light draws it on the composer's `floatingSurface` (Compose elevation, no material), dark on a raised #3A3A3C fill with a 1dp #636366 edge; it floats over the transcript with no band behind it (the maintainer 2026-11-28: the text runs on around it), legible by its own solid surface, as Compose has no backdrop blur an overlay can sample (iOS draws glass over a plate); the tap is `animateScrollToItem` onto the slack spacer, which for a far target moves most of the way at once and animates the last stretch (M3 fade and scale, 200/150 ms, for the button) | `JumpToLatest.kt`, `ChatScreen`; `JumpToLatestTest`, `JumpToLatestScreenTest`, the `JumpToLatest*SnapshotTest` goldens |
| Jump characters and the quick theme switch (1.2.0) | since 1.2.0 (`JumpCharacter.swift`), with its own motion | Android leads (via 2026-11-30): every theme's character (`ThemeSpec.jump`) stands at the composer's top corner and is the jump to latest when it would show (variant A's badge cue); a tap jumps and plays the theme's reaction (≤600 ms, `MotionSpecs.reaction`; none under Reduce Motion); a long press (260 ms) opens the theme row (the maintainer's pick, the row picker v3, 2026-12-03: `ThemeRow.kt`; every theme's character pops up from behind the composer in seven equal slots along its top edge at its seat depth, a wave from the finger; the slot nearest the finger hops with its name, the neighbours lean, past a 10dp slop the chat re-themes live through a 0.2 s ease-in-out crossfade of ONE picture of the app taken at each re-theme (iOS snapshots the transcript; Compose has no per-view snapshot, so the app under the row is pictured, and the app is drawn into the picture's layer only for that frame), the end of a chat at its end kept in place as a theme's face reflows the rows, a `SegmentTick` haptic per change and no other (none on the open or the lift, as iOS); the lift keeps it with a drawn pop, a double hop, sparkles (the glyphs ✦ ♥ ✦ ✧ ♥ in the pick's accent) and a hop home; a lift on the start cancels); Reduce Motion fades only; TalkBack has "next theme" / "previous theme" (DRAFT words). Android's parts: the 48dp touch target round a character that may draw smaller; Compose haptics; the live region that announces a switch | `JumpCharacter.kt`, `ThemeRow.kt`, `ThemeEngine.kt`; `JumpCharacterLogicTest`, `JumpCharacterTest`, `ThemeRowGeometryTest`, `ThemeRowTest`, `ThemeRowFitTest`, `ThemeRowSweepTest`, `ThemeRowSnapshotTest` |
| The end grows after the turn (the developer card) | the card is a trailing subview counted in `contentSize`; the same bug is open there ("second send stops short at the debug card") | a lazy list has no content size to watch, and the follow's pin runs on the reply's text and the turn's flags, resting ~1 s after the turn. So a reader at the end stays there when the last row (the reply with the card under it) grows under an unchanged room after that, back on the true end for a reader within the follow's 50 dp band (iOS); never while a reply streams, against a glide, a finger or a fling, for an interrupted or held reader, or for one scrolled up (the maintainer on the Pixel, line/112 c3b860db: on near.ai the title request's row lands on the card seconds after the reply). It shrinks too: developer mode turned off after the turn takes the card out of the row and the list clamps to its own end, past the row by its item gap and the slack, so the reader at the end is put back on the row's bottom, never further back than that trailing room (iOS's "big gap where the card used to be", the maintainer 2026-12-13). A section the reader opens by hand (the busy card's "details", a request row, "thought for 4s") is not followed: it unfolds below its line in 0.15 s (`Motion.disclosure`) and nothing above it moves while it fits; one that would end behind the composer brings the chat up with it in the same frames, just enough to show it and never past its own line (`openingScroll`); closing holds the reserve it needs again (the maintainer 2026-12-26; iOS rides to the card's foot) | `TranscriptEndGrowth` (TranscriptFollow.kt), `DisclosureTap` (MessageViews.kt), `ChatScreen`; `TranscriptEndGrowthTest`, `DisclosureStaysPutTest`, `FollowDebugCardTest`, `DeveloperCardToggleTest`, `ProofClipsTest#followDebugCard` |
| A retry on a failure card | the card's picture fades, its room stays under the question (`CardRoomLeft`, docs/MOTION.md there) | the card goes at once and is not faded; the room is the list's slack item, set in the composition that takes the card out (`CardRoom`): the question stays until the reply has filled it, and what a short reply or a second failure leaves goes in one 0.15 s ride about a second after the turn has landed. A lazy list clamps inside its own layout, so 32 dp more than needed is kept while it waits | `RetryHoldsTheQuestionTest` |
| The follow while a reply streams and at its end (the maintainer 2026-12-16: "the screen jumping around a few lines when generation is happening especially at end of generation", DeepSeek on near.ai) | the follow glide is a display-link write re-aimed in flight; the settle pin at the turn's end SNAPS ("settle and thread-open still snap"); the persisted row appears with its reasoning folded | the follow glide is a per-frame scroll the transcript owns (`FollowGlider`), re-aimed in flight with no dead frame (cancelling `animateScrollBy` and starting another stood still a frame, so a fast stream was followed every other frame); a glide in flight is never cut short and its last few dp snapped; the turn-end settle GLIDES — FollowGlide's 0.12 s for a wrap-sized move, its 0.40 s smoothstep for a card-sized one — and re-aims a glide still in flight (it snapped up to 268 dp in one frame: the developer card, a closed fence's final height, the reveal's last lines); the thread-open window still snaps. The reasoning block's turn-end fold tells the transcript first (`LocalThinkFold`): a block wholly above the reader takes its height off the row's scroll offset in the same measure pass (`requestScrollToItem`), so the answer under the reader stays (it moved 483–748 dp). iOS to mirror (the report) | `FollowStep`, `FollowGlider`, `ThinkFoldAnchor` (TranscriptFollow.kt), `ChatScreen`, `AssistantMessageView`; `StreamJumpReplayTest` |
| Markdown parse timing | Textual, patched to resolve during body evaluation (constraint 10) | the renderer's synchronous `parseMarkdown` in composition, never its coroutine `String` entry | the coroutine entry paints an empty document for a frame per chunk; the list re-anchored to the top on every one |
| Blocking network calls | `URLSession` is asynchronous; a request can be issued from anywhere | every synchronous OkHttp call hops to `Dispatchers.IO` inside its own seam, and `MainThreadNetworkTest` calls each seam from Main against the fake server | Android throws `NetworkOnMainThreadException` for a blocking call on Main — the Brave tool swallowed it as "check your network connection" and every search failed instantly (2026-09-08) |
| "all N models" on the add/edit form | opens the catalogue browser as a sheet over the form | the group expands in place ("fewer" folds it back) | the browser is a sheet-over-sheet on iOS; here the form is already the child sheet, and a third layer has no idiom |
| Empty threads | never created (a Thread exists from the first send) | a row exists from "new chat" on (the chat screen needs an id) but the list reads only threads with a message, and "new chat" reuses an empty one | `ChatDao.observeThreadsWithMessages`, `ChatRepository.newOrCurrentThread` |
| Model info in the browser | row context menu | long-press the row; tap equips | `ModelBrowserScreen` |
| Delete a row iOS lets you swipe (a `ready now` model, a place in places & keys, an Ollama model on the form) | trailing swipe, or the context menu where there is one; the same one action | trailing swipe (`TrailingSwipe`, a `SwipeToDismissBox` that springs back) AND a long-press menu item, the same one action; no leading swipe | `DesignKit`, `SettingsScreen`, `PlacesKeysScreens`, `AddEditProviderScreen`; `WhereSheetContractTest`, `PlacesKeysContractTest` |
| Wide markdown tables | horizontal scroll inside the transcript | the table scrolls horizontally in its own container (the renderer's default), the page never does | `MarkdownBody` |
| Delete a chat | swipe action | swipe from the trailing edge (`SwipeToDismissBox`) or long-press; both confirm | `ThreadsScreen` |
| Text selection | `.textSelection(.enabled)`; a reply's long press is its context menu (Think Harder, Copy) and a double tap selects a word (8c19327) | the same: a reply's long press opens the menu — "think harder" (newest finished reply), "copy" — and a double tap selects the word under the finger in a `SelectionContainer`, with Android's handles and copy toolbar. The container's own long press is moved out of reach with a `LocalViewConfiguration` whose long-press timeout is an hour, so the menu is the only long press. The thinking block is not selectable. Until 1.0.6 the long press WAS the selection; the maintainer chose the menu on 2026-10-19 so Think Harder has a home, and the double tap (iOS build 57) on 2026-10-21 | `MessageViews.AssistantMessageView`, `ReplySelection`, `ReplyContextMenu` |
| Haptics | impact / selection generators | Compose haptics gated by the chats setting: confirm on send, long-press feedback on the list | `ChatScreen`, `ThreadsScreen` |
| On-device accelerator | one Apple GPU stack; LiteRT is given no backend choice at runtime | a chip-compiled NPU bundle when one is installed (`LocalModelCatalog.npuBundles` → `requireNpu`, one rung); otherwise a ladder, gpu then cpu (4 threads), where a rung is accepted ONLY after it decodes a real token and the verdict is cached. The Tensor dispatcher ships in `jniLibs` and is found by the runtime LISTING `nativeLibraryDir`, which needs `useLegacyPackaging = true`; `<uses-native-library>` names the vendor libraries API 31+ would otherwise refuse. On a Snapdragon 8 Elite the Qualcomm dispatcher (shipped renamed) and the QNN v79 runtime are linked in by `NpuDispatch`; on Android 17 the manifest's `android.hardware.npu` declaration is what lets the NPU Manager schedule the work | `BackendLadder`, `LiteRtLmEngineFactory`, `ondevice/src/main/jniLibs/README.md`, `app/build.gradle.kts`, `AndroidManifest.xml` |
| Launcher icon | the moon on black, light/dark/tinted variants | the same moon as an adaptive icon (foreground disc in the safe zone, black background) with a **monochrome** layer for Android 13+ themed icons | `res/mipmap-*` |
| Splash | LaunchScreen | the Android 12+ system splash: the launcher icon on the window ground, which is black in every system theme since the app is pinned dark (no `values-night`) | `res/values*/themes.xml`, `res/values/colors.xml` |
| Share / clipboard | share sheet; pasteboard | the attestation report goes through Android's chooser; sensitive copies clear after 120 s, as on iOS | `MainActivity`, `Clipboard.kt` |
| Share to teemoon | a share extension writes the items to the App Group; teemoon opens a new chat with them as a draft when it next becomes active (iOS cannot open its app from a share extension) | the share sheet opens teemoon itself (`ACTION_SEND` / `SEND_MULTIPLE`, cold start and `onNewIntent`): a new chat on the last-used place, the photos in the strip through the picker's intake (the isolated decoder, metadata stripped, 20 MB and 10 photos), text or a link in the field with the caret after it and the keyboard up; never sent. The maintainer 2026-11-14, as other chat apps do it, in 1.1.0 on both apps. A single near.ai `.json` is still the import. A photo stream is read only from another app's `content:` provider: a `file:` URI or teemoon's own authority is the couldn't-read tile, never opened (1.1.1 audit B9, `PickedImages.sharedStream`) | `imaging/ShareIn`, `MainActivity.receiveShare` |
| Image paste (IMAGES.md §4c) | the field pastes, then the composer reads the change back: an inserted span that is one URL, an image item on the pasteboard → the URL comes back out and the item's image attaches | the paste is decided BEFORE anything goes in: the field's `contentReceiver` sees the clip's items (URI and text each), the image items go to the composer and the whole clip is consumed, so no string reaches the field (the maintainer 2026-11-09, like Messages; iOS still keeps a text-only item's URL until its 1.1.0 change). A clip naming no image type and holding no text is read too, its bytes deciding (an image or the note, never a silent paste). The same cases hold; typing, autocorrect, suggestions and dictation never reach the receiver, so they can't read the clipboard. An image item is a URI that is not `http(s):` or `data:` (a ClipData item has no type of its own; the clip's types name image) | `ComposerPaste`, `DesignKit.Composer` |
| Keyboard stickers (IMAGES.md §4d) | a Genmoji, memoji or sticker from the keyboard becomes its own text description, as plain text where it was typed; no glyph or attachment reaches the draft (spec 2be015a2) | a keyboard's sticker, Emoji Kitchen, Bitmoji or GIF arrives through `commitContent` as a content URI, the same route as Gboard's copied-photo chip, so it attaches as an image (a GIF as its first frame) through the paste rule above; on a model that can't see images it takes the can't-see route. Android hands no description with it (only a label the keyboard chooses), and the route can't tell a sticker from a photo, so text in its place would drop real photos too. The gap is accepted (the maintainer 2026-11-11, via review); Gboard is checked on the Pixel at the end | `DesignKit.Composer` |
| Thumbnail motion (IMAGES.md §4d) | a new composer thumbnail grows from 0.6 with a spring while it fades in; a removed one fades and its slot closes; Reduce Motion: fade only | the same motion (a keyed `LazyRow`'s item animation plus the grow), but Android has no "reduce motion" with a fade left: "remove animations" (animator scale 0) makes Compose's animations instant, the fade included | `DesignKit.Composer` |
| Typography | SF, rounded / width variants | Roboto; the scale is matched. "rounded" falls back to the sans; width is drawn on the system's Roboto Flex (`/system/fonts`, its `wdth` axis), standard design only as on iOS; where the system has no Roboto Flex it reads as standard. Its files are read off the main thread (`FlexCuts`, 1.3.0): a saved width's load starts with the process and the first frame waits for what is left of it, a picked one replaces the old in one step once loaded | `Theme.kt`, `FontCuts.kt` |
| Analytics / crash reporting | none | none — no Firebase, no Play Services beyond In-App Review (`CONTRIBUTING.md`) | build files |

## Decided differently, or not ported

- **Material You dynamic color.** The app carries its own tint (the
  appearance setting, orange by default) so the two platforms match. A
  "system" tint option would be a new appearance value on both sides.
- **Notifications**, from 2026-09-21 — teemoon's first, and its first permission
  prompt. This entry used to read "notifications of any kind; none exist on iOS
  either", and the reason it changed is that iOS *cannot* have this one.

  A cloud turn can take minutes, and a suspended iOS app cannot hold a streaming
  connection, so keeping the app open is the only option there. On Android a
  foreground service can. Measured on a Pixel 10 Pro: a backgrounded app reaches
  `oom_score_adj` **900** within a minute — the top of the kill list, surviving
  only because nothing else wanted the memory — and **50** with the service up (a steady **200** once the recent-foreground boost expires).
  The notification is not the price of the feature, it is the mechanism; the
  OS requires one for a foreground service.

  Denying the permission does not break it: the service still runs, the turn
  still completes, only the telling is lost. So it is asked for at the first
  send rather than at launch, and never re-asked.

  **The notification carries nothing of the chat** (2026-10-13). It says "your
  answer is ready", or that the turn didn't finish, and nothing else: no reply,
  no thread title (the title is the user's first message), and the lock screen
  gets the same words. From 2026-09-21 it carried up to 380 characters of the
  reply under the thread's title, decided knowing the exposure: notification
  history (a log the app cannot purge), the lock screen, paired devices, and any
  app holding `BIND_NOTIFICATION_LISTENER_SERVICE` — a watch companion, a desktop
  bridge, an automation app granted access years ago. Reversed after the local
  audit rated it a medium risk: those listener apps are not "the user's own
  devices". The tap still opens the thread; its id rides in the PendingIntent.
  `TurnNotification.kt`.

  **Two channels, from 2026-10-13.** `working` (the ongoing one: DEFAULT with
  sound and vibration off, so a status-bar icon and no noise, since it starts at
  every send) and `replies`, shown as "answers" (the result: HIGH with the
  default sound, so a heads-up banner). The status-bar icon is the launcher's
  monochrome moon (`ic_stat_moon`), with a dot for an answer
  (`ic_stat_moon_reply`) so the bar changes when it lands, and a "!" for a
  failure (`ic_stat_moon_failed`). They replaced one LOW channel, `turns`, that
  filed a finished answer under Silent with no icon; a DEFAULT `answers` lasted
  an hour, chiming with nothing on screen. New ids because Android never raises
  an installed channel's importance; `turns` and `answers` are deleted.
  `TurnChannels` in `TurnNotification.kt`.

  Not WorkManager: a cloud turn cannot survive process death at all — the answer
  IS the response stream, from a server teemoon does not own — so the need is to
  keep THIS process alive, which is a plain foreground service. `androidx.work`
  stays off the dependency list.
- **`DesignTour`, `OnboardingStyle`, `PlatformAssets`** (decided 2026-09-08,
  re-measured 2026-09-21). The tour is a debug launch route that exists because
  Xcode Previews under-style a capture; Paparazzi has no such gap, so the
  snapshot suites are the Android form. The onboarding style's one live token
  (`ML.accent`) is in `Theme.kt` and the rest — all of `Timing`, most of `ML` —
  is referenced by nothing in the iOS tree either. The asset lookup serves vendor
  logos, and **iOS cannot show them either**: the tile asks for
  `provider-logo-<name>` while the catalogue ships `logo-brave` and three
  siblings, so both platforms render the monogram. Reported upstream.

- **No frame pacer for streaming text.** iOS runs `DisplayLinkPacer`, a
  `CADisplayLink` that samples the growing reply once a frame so the renderer
  does not re-layout per token. Compose's recomposition is already frame-clocked
  — state written between frames coalesces into one recomposition on the next
  `MonotonicFrameClock` tick — so a pacer on top would buy a frame of latency
  and nothing else. **Carry the measured warning, though**: iOS's first version
  capped at 15–24 fps and *that ceiling*, not the markdown renderer, was what
  made streaming look chunky (p95 of 87 ms between updates). Do not add a
  throttle to the transcript tail. The expensive half — not re-rendering settled
  blocks — is `MarkdownStreamSplitter.kt`, and that one IS ported.

- **`OkHttpClient` is the HTTP seam.** iOS has an `HTTPClient` protocol so tests
  can plant bytes. Here the client is already passed as a parameter with a lazy
  default (`EndpointDirectory`, `LMStudioAdapter`, `OllamaAdapter`,
  `ProviderKeyValidation`, `EndpointModelCatalog`) and tests hand it a
  MockWebServer-backed one. A Kotlin interface wrapping it would be a second
  seam over the first.

- **No background-task bracketing.** `BackgroundWork` brackets an in-flight
  request against iOS suspending the app. A coroutine keeps running when an
  Android activity stops, so there is nothing to bracket at this scale. A model
  download that outlives the app runs under `DownloadService`, a foreground service.

- **`LiveCatalogStore` is owned, not shared** (2026-09-22). iOS reaches
  `LiveCatalogStore.shared`, an `@Observable` singleton under Application
  Support/ModelLists excluded from backup. Here `AppState.catalogStore` is the
  one instance, in `noBackupFilesDir/ModelLists` (Android's name for the same
  promise), and is passed to whatever reads it, so a test drives a real store
  over a temp folder. The redraw `@Observable` gives for free is a `revision`
  StateFlow that the Where sheet reads. The near.ai `/endpoints` copy that iOS
  keeps in UserDefaults is `files/endpoint-directory.json`, read lazily on first
  use as iOS does.

- **Intel's and AMD's documents on disk** (iOS the same: `NearKept.swift`). `KeptDocuments`
  keeps them, in `noBackupFilesDir/nearai-kept-documents`: an hour without asking again, and while Intel or AMD
  can't be reached, to the end of the document's own validity. NVIDIA's keys stay in memory. 1.2.1's files, and the SDK's own store of the builds before 2026-12-24,
  (iOS `PublicAttestationCache.swift`) are deleted at the first start and read by nothing (`UpgradeFrom121Test`).

- **The key check on save warns on a 402, and says when it didn't check** (onboarding map 2026-12-14, Android-first;
  `AddEditProviderModel.saveChecked`, `KeySaveCheckTest`). iOS counts a 402 (no credit) as an accepted key, silently; Android
  saves it and warns that messages will fail until credit is added (`KeySaveCopy.NO_CREDIT_TITLE` "key saved, no
  credit" / `NO_CREDIT` "this account is out of credit, so messages will fail until you add credit with the provider.",
  both draft wording) on every check that sees one:
  `/models`, OpenRouter's `/auth/key`, near.ai's attestation report. NVIDIA (whose `/models` passes any key) and Brave
  Answers (whose only check is a paid search) still make no call at save, but now show the "key saved, not checked"
  alert instead of saving silently, unless the user's own "test connection" just passed that Brave key.

- **No on-device download starts without room for it** (Android-first; `LocalModelDownloader.spaceShortfall`,
  `LocalModelSpaceCheckTest`). Before a model download starts, the bytes still to fetch (size less any `.part`) plus
  500 MB of headroom are checked against `File.usableSpace`; too little records the refusal on the Where row
  (`LocalDownloadCopy.notEnoughSpace`, draft wording), moves no bytes, and `AppState.startAndSelect` neither selects
  the model nor closes the sheet. iOS has no such gate.

- **Importing chats** (1.1.0, IMPORT_NEAR.md §5). The picker is the system document picker
  (`ActivityResultContracts.OpenDocument`) asked for `application/json` and `application/octet-stream`: some file
  managers label a downloaded `.json` as octet-stream, and a file that is not an export is refused by its first element
  anyway. The bytes are read through the content resolver, one top-level element at a time (`TopLevelArrayScanner`),
  where iOS memory-maps the file. Row ids are the key strings themselves (`near:conv_x`, `near:conv_x:msg_y`); iOS
  derives v5 UUIDs from the same strings. The summary is an alert on the chats page, not a sheet. A chat with no title of
  its own takes its first user message's first line, where iOS stores none and derives the row.

## How to check it

`./gradlew :app:assembleDebug`, install on an emulator or a phone, then: back from the chat shows the list; back again
leaves; the keyboard's action key sends; a swipe on a chat row offers delete; toggle dark mode in the system settings
and the app stays where it was.

## The device catalog: on an NPU phone, the E2B row is the chip's bundle

iOS has no NPU bundle to choose (nothing of the kind exists for Apple silicon), so `LocalModelCatalog` is one list
there. Android's is resolved per device: `LocalModelCatalog.forDevice(Build.SOC_MODEL)` maps each model through
`LocalModel.forDevice`, and on a chip Google publishes a Gemma 4 E2B bundle for (Tensor G5, Tensor G6, Snapdragon 8
Elite) the E2B entry keeps its id and row but becomes that chip's file — its size, checksum, revision, and a name that
says which file it is ("Gemma 4 E2B · Tensor", "· Snapdragon"). No extra row, no badge. E4B is unchanged (Google
publishes no NPU build of it). The storage runs the chip's file when it is on disk and falls back to the general one;
the get policy keeps offering the device file until it lands (`WhereGetPolicy.deviceFileMissing`), and the finished
download renames the place. An NPU file that refuses to start is marked (`.npu-unusable` beside it) and never run
again on this phone: the general file runs instead, or the get row offers its download; a delete of the weights
clears the mark.

## Data Saver constrains only a metered path

iOS's Low Data Mode is a per-network setting, so `isConstrained` there is a fact about the current path. Android's
Data Saver is one system switch that the platform applies only on metered networks. `NetworkPathObserver` therefore
calls the path constrained when Data Saver is on AND the path is metered (`dataSaverConstrains`): on unmetered home
wi-fi a download starts without the low-data prompt, as Android itself restricts nothing there. Reading the switch
alone put the prompt in front of every download on unmetered home wi-fi.

## No engine is loaded behind the user's back

iOS warms the on-device engine on every selection and checks nothing, because iOS suspends a backgrounded app and
it cannot reach the GPU there. Android keeps the process running, and a download holds it up with a foreground
service, so a phone model that finished downloading in the background selected itself and loaded about 4 GB onto
the GPU while the user was in another app. It stayed resident: the UI_HIDDEN trim that evicts engines had fired
before the load (Pixel 10 Pro, 2026-10-05). `BackgroundWarmUp` skips the warm-up while the app is not in the
foreground (MainActivity.onStart warms up on every return), and evicts an engine whose build finished after the
app left, unless a turn is using it.


## Debug builds run StrictMode and JankStats

iOS has no StrictMode, and its frame-drop tooling lives in Instruments rather than the app. A DEBUG build of this one
installs both at launch (`DebugDiagnostics`, from `TeemoonApplication.onCreate`): a thread policy for disk reads and
writes, network and custom slow calls, a VM policy for leaked closeables, and JankStats on every activity window, with
the current route as its `screen` state. penaltyLog only (`adb logcat -s StrictMode JankStats`). Everything is behind
`BuildConfig.DEBUG`, so release and benchmark builds carry none of it.

Tests are stricter than the debug app (1.3.0): a main-thread disk read or write FAILS them (`MainThreadDiskGuard` in
`src/sharedTest`: `MainThreadDiskRule` for Robolectric, `TeemoonTestRunner` for instrumented runs, whose policy replaces
the debug one after the app's onCreate; `-e mainThreadDisk log` only logs, for triage). Known, unavoidable accesses are
on its `ALLOWED` list, each with a reason. The debug app itself stays penaltyLog, so a dev phone never crashes on one.

On the JVM the guard sees more than SQLite since 1.3.0 (the device run of 2026-12-17: every device test died at app start
on a preferences file opened in `TeemoonApplication.onCreate`, and no cloud test started the real application under the
guard). `MainThreadDiskRunner` (`app/src/test/.../RobolectricMainThreadDisk.kt`) instruments the app's own packages so
their calls to java.io.File's disk methods, kotlin.io's file helpers and java.nio.file.Files report to StrictMode as
libcore does on a phone, and `DiskAwareContextImpl` reports the framework's own directory check
(`ContextImpl.ensurePrivateDirExists`, behind every directory getter and the first `getSharedPreferences` of a name).
`ProcessStartDiskTest` starts `TeemoonApplication` under it the way the instrumented runner does (the application's
onCreate first, then the guard's policy, then the looper drained), and `MainThreadDiskSitesTest` calls each store from
the main thread as the app does. It still cannot see a stream opened by its constructor (FileInputStream,
FileOutputStream, RandomAccessFile) or file work inside a library; a device run sees those.

## The stores' file work runs on a lane, off the main thread (1.3.0)

iOS reads UserDefaults and writes its Application Support files where it stands. Here every such call from the main
thread is a StrictMode violation, and under the device tests' guard a failed run. `DiskLane` (providers) is where a store
does its file work: the app gives each store one ordered thread (`AppState`: config, model lists, model files, keys,
launch), and the default lane is inline (the caller's thread, as before), which is what tests and in-memory stores use.

- A write changes memory first, then its file work is queued in order: `ConfigStore.write`, `LiveCatalogStore`'s record,
  forget and prune, `LocalModelStorage.delete` / `markNpuUnusable` and the saved download failure. `MainActivity.onStop`
  waits for the config and list lanes (`AppState.flushStores`), so a save made just before the app is left is on disk
  before the process can be reclaimed; `ConfigStore.load` waits for its own queued writes first.
- A read a store needs is started early and a caller that arrives first waits for that same read: the lists' salt, sweep
  and directory scan, the model tree's listing (kept in memory and moved by the downloader's `landed`), the saved endpoint
  directory, the known-mismatch file, the launch's read of `providers.json`, and the launch's open of its two preference
  files and its framework directories.
- The held-send state (`HeldSendDisk`: the `heldSends` key, its marker and the write-failed latch) is read once, started with
  `AppState`, and drawn from memory. A chat, a send, a delete or the launch sweep that comes first waits for that read:
  "not loaded yet" is never "nothing held", and never "unreadable". Its writes are awaited (the arm, the key, the arm
  down), as they were on the main thread (`HeldSendOffMainTest`).
- A question's photos are written, and read again for a retry or a history, on `AttachmentFiles`' own dispatcher; a phone
  turn's remembered accelerator (`BackendMemo`) is read on the launch lane. Storing them (`ChatRepository.replaceQuestion`:
  the files, then the question's row and theirs in one transaction, then the move into place) is one step the chat closing
  never cuts off, a kill never leaves the question without them, and rows that could not be written leave no file
  (`AttachmentFilesTest`, `QuestionStoredWholeTest`).
- Keys: `Keystore.load`, `save` and `delete` run on the one key thread in the order asked, and the caller waits for its
  own answer. That wait is the ordering guarantee (nothing that needs a key runs before it has loaded), and no key is
  kept in memory: only the yes/no drawing needs is prefetched (`ProviderCredentials.facts`, refilled on the key lane
  after any key write and when the provider list changes; `KeyPresence`). A send, the attestation fetch and the edit
  form still wait for the key's read; they no longer do it on the main thread themselves. Making those three
  asynchronous is a larger change to `ChatViewModel.send` and `ConfidentialSession.refreshAttestation`, not done here.
- `Clipboard.onProcessStart` reads its pending flag on a short-lived thread and posts the clear to the main looper;
  something copied in this process before the read lands is left alone. `AttachmentFiles.sweep` walks on IO whatever
  thread awaits it.

## A Tensor phone's images run a second model file

iOS has one Gemma file. Android swaps it for the Tensor NPU bundle on a Tensor G5 (`LocalModel.forDevice`): about
twice the decode of the phone's GPU, but no vision encoder. the maintainer chose on 2026-10-26 to keep text on the NPU and
offer the general file (2.6 GB) as a second download at the first image (`AppState.startImageModelDownload`, through
the usual download flow and mobile-data question; the composer's wording waits on the review page, entry
ondevice-image-download). With both files present, `LocalRef.imageBundleFile` names the general one and
`LiteRTTransport` runs image turns on it with vision, closing the NPU engine first (one engine resident at a time);
text turns go back to the NPU. Behind `LocalModelCatalog.imagesOnDevice`, off on both platforms until the maintainer's yes.

## The Pixel 10's general file runs on the CPU

iOS has one GPU. On the Pixel 10 family (Tensor G5, a PowerVR GPU) LiteRT's cached GPU kernels decode at half speed and
GPU loads are slow (13.7 s cached, 56.5 s cold, measured 2026-10-26), so `BackendLadder.order` puts the general Gemma
file on the CPU rung there, as Google AI Edge Gallery does on the same phone (the maintainer, 2026-10-26). Text on a Pixel 10
runs the Tensor NPU bundle anyway; the general file serves its image turns. Mali Pixels keep the GPU.

## The CPU rung runs a 4096-token window

iOS runs one window per file. On Android the general Gemma file's window depends on the rung it lands on:
`BackendLadder.contextTokens` gives the CPU rung 4096 and leaves the GPU at 8192. That covers the Pixel 10's image
turns and any phone that falls back to the CPU. Measured on a Pixel 10 Pro on 2026-10-26, a long CPU reply took 7.8 s
at 4096 against 10.4 s at 8192, prefill ran 45% faster, and memory fell by 180 MB (the maintainer, "processor only").

The cost is half the history. The search payload follows the window: `AppState.localContextTokens` asks the factory
for the window of the rung it would try first (the backend memo's proven one), and `LiteRTTransport` budgets each turn
by the window the engine was built with. GPU phones keep 8192 until an A/B there is measured.

## The error card's network lines read exception classes, and ask the system whether it is offline

iOS picks the card's line from a URLError code (`NetworkFailure`, conformance/errorcopy.json, kit 0.5.3). The JVM has
no codes, so `NetworkFailure.of` reads the exception classes OkHttp throws along the cause chain: an
`InterruptedIOException` is a timeout (the stall line once text was shown), `UnknownHostException` /
`ConnectException` / `NoRouteToHostException` unreachable, `SSLHandshakeException` / `SSLPeerUnverifiedException` /
a `CertificateException` insecure, a reset socket, EOF or stream reset a dropped connection.
`ConformanceErrorCopyTest` plays every fixture row as the exception Android sees for it.

Offline has no exception of its own on Android: a phone with no network fails DNS exactly like an unknown host. So the
view model asks `NetworkPathObserver.isSatisfied` and an unreachable or dropped send with no network up reads iOS's
offline line ("no connection, so nothing was sent…").

## The photo picker's ceiling is the cloud limit; the composer trims to the one that applies

iOS opens `PhotoPicker(limit:)` with what is left under the limit that applies (10 to a cloud model, 4 on the phone's
model; IMAGES.md draft 3 §4). Android's `PickMultipleVisualMedia(maxItems)` takes its ceiling once, when the launcher is
registered, so it is `ImageCaps.CLOUD_PER_SEND` and the composer passes the remaining count to the pick: the URIs past
it are never read, except one, so `ComposerImages.add` can say "up to 4 images per message" as iOS does.

## "May not fit" reads total RAM; the load gate reads availMem

iOS (review and the maintainer, 2026-10-30): the download-time label and the start-here hero compare the phone's RAM in
marketed GB (total memory rounded up to the next GiB) with the model's floor (E2B 6, E4B 8, provisional). Android reads
`ActivityManager.MemoryInfo.totalMem`. Before, the label compared the download size with free memory at the moment the
sheet drew, and an 8 GB Pixel 8a that runs E2B was told it may not fit (Test Lab, 2026-10-30).

The load gate (LiteRTTransport's memoryCheck: peak, or file size until measured, plus 512 MB) has no per-process budget
to read on Android — iOS reads `os_proc_available_memory`. It reads `availMem`, not `availMem − threshold`: the
threshold is where lmkd starts killing cached background apps, and a load that crosses it makes the system free memory
that way. Measured on Test Lab (2026-10-30, matrix 9000657022189770859) the threshold is small — 216 MB on a Pixel 8a
and a Pixel 6a — so the choice matters little; what tripped the 8a was the old LABEL (download size against free
memory at launch, 2468 > 2645 − 216).

What a load costs is NOT its PSS. E2B's vision load and three image turns took availMem down by about 2.49 GB on both
phones (8a 3399 → 917 MB, 6a 3103 → 612 MB) — about the file size — while PSS read 3.0–3.3 GB (it counts mapped file
pages and the GPU's share). A peak measured as PSS + 512 would refuse both phones, which run the model; Android's
"peak" for the gate is the availMem drop, and E2B's (≈ 2490 MB) matches its file size within 1%, so the peak stays
null.

Android's headroom (2026-10-30, within the maintainer's "Yes" to fixing the false warnings): at or above the model's floor
the gate asks the FILE SIZE alone (`LocalMemory.androidHeadroomMB` is 0); below it, file size + 512. With 512, availMem
at launch (2645 MB on the 8a, 2539 on the 6a) was under the 2980 MB need, so a warm-up in the first seconds declined on
phones that run the model; at 2468 both pass. And the gate looks twice (`LoadMemoryGate`): still short, it waits ~2 s
for the system to trim caches and reads again before declining with the second figure. iOS keeps + 512 against its
per-process budget, which has no launch-time dip. The peak's plumbing into the gate
(LocalRef) lands with the first measured Android peak; until then every model's peak is null on both platforms and the
gate asks file size + 512, as iOS does.

## near.ai's verifier modules run in the phone's web engine (the maintainer's call 2026-12-20)

Android runs near.ai's two pinned wasm modules in Jetpack JavaScriptEngine: V8 in the WebView provider's isolated sandbox process,
through a pinned JavaScript glue that hosts the same six WASI functions
(`vendor/nearai-inference-sdk-mobile/kotlin/src/main/resources/.../verifier-glue.js`). iOS runs the modules in WasmKit (in-process); Lockdown Mode
doesn't affect it. The glue is platform-neutral so a later iOS engine could use it (the maintainer's call, 2026-12-20: iOS stays on
WasmKit for 1.3.0). So the engine is Android's own, and so is where it runs: the verifier's answer is computed outside teemoon's process, by engine code that is not in the APK and updates through Play; every new
isolate must answer four pinned self-test requests byte for byte before it sees a real one (`SECURITY.md`, `docs/REPRODUCIBLE.md`).
It replaced Chicory and its build-time translator and method splitter (2026-12-19 to 12-20), which this section described until
then. `CouldntCheck.ENGINE_UNAVAILABLE` and the draft line `ListedEnclaveReason.ENGINE_UNAVAILABLE` ("this phone's web engine can't
run the check.", for the maintainer's wording) are reached on Android only, and every cause is Android's: V8's JIT turned off, or a
WebView that is missing, disabled, below the floor, or lacks a sandbox feature. Either way it blocks with no send-anyway and no fallback engine. Design and the measurements still owed: `docs/JSENGINE_VERIFIER_DESIGN.md`.

## Two Docker Hub hosts, for near.ai verification only

`auth.docker.io` and `registry-1.docker.io` joined the host list on 2026-10-30 (the maintainer, via review; the same hosts as
iOS). The measured compose names the compose-manager launcher by its linux/amd64 CHILD digest, and near.ai's GitHub
attestation exists only for the multi-platform INDEX; OCI has no child → parent lookup. `ProvenanceService.resolveIndex`
takes an anonymous pull token, lists the tags newest first, HEADs each for its index digest and fetches only new
candidates, stopping at the first index whose bytes hash to its digest and list the child as linux/amd64
(`ImageIndexResolution`). The tag list is followed page by page (Link rel="next") up to 200 tags; past that it is the
ordinary provenance failure, remembered for 24 hours like "no index". The answer is cached by child digest, so a warm cache asks Docker Hub nothing; "no
index" is cached for 24 hours (a new launcher build is a new child, so it never hides one). No
credentials and nothing of the user's go to either host; they are called only while verifying a near.ai image. Only the
launcher's repository is looked up (`INDEX_REPOS`, pull scope `repository:nearaidev/compose-manager-launcher:pull`):
the maintainer's approval, recorded by audit on 2026-10-31, covers that index alone, so any other image without its own
attestation never reaches Docker Hub.

## Sigstore's server, for near.ai's build proofs only

`tuf-repo-cdn.sigstore.dev` joined the host list on 2026-12-24 (the maintainer; the same host as iOS). GitHub's build attestations are checked against
the keys Sigstore publishes; the app carries a set, and `CurrentSigstoreKeys` keeps a newer one. It is asked only with a build proof of a near.ai image in
hand: about once a week, once a day while it can't be reached, and at most once a day more when a proof names a key teemoon doesn't have. Each request is a plain
GET of a public file (about five, two when nothing changed) with four fixed headers, no credential and no cookie, over the app's own client, with no redirect followed.
It can see the phone's IP address, the time and which root version the phone has (it is asked for the next one by its number), not what is checked, which app asks or who. What it answers is checked against keys in the app and kept in one file,
`sigstore-keys` in `noBackupFilesDir`, which goes with the app's data or the last near.ai setup. When to ask, how long a proof waits (eight seconds at most) and which
keys count is the SDK's to say (`TrustedRootKeeper`). `HostAllowListTest.onlyOneFileMayAskSigstore` holds it to one file and one host.

## Opening an export

A near.ai export opened from Files ("open with") or shared to teemoon reaches the app as an `ACTION_VIEW` or
`ACTION_SEND` intent (2026-10-30, import redesign (f)); iOS gets the same file through its document types. The
filters take `application/json` over `content:` only: no octet-stream (the picker's fallback, not an intent's), no
`file:`, no `BROWSABLE`, so no web link opens teemoon. `MainActivity.receiveExport` copies the file into
`cache/import-incoming/` on arrival, because a content URI's read grant ends with the activity that received it, and a
copy that fails reaches the import as a read that throws, so the "can't open" alert says so. An arrival opens the import
page (iOS NearImportView, cdea210c) at its confirm: the dry run reads the file and writes nothing, and nothing is
imported until "import" is tapped (2026-11-01). One import at a time, as iOS's `onOpenURL` (`guard !isBusy`): a file
arriving while one is checked or imported is dropped (`IncomingExport.receive`), and each arrival has its own copy, so
the dropped one never deletes the file the running import reads again to write. The copy stops at half the free space
less a 256 MiB reserve (1.1.1 audit B10; `IncomingExport.stagingCap`): the spec sets no cap on the file, so the disk is
the cap, and an over-cap stream is deleted and reaches the import as a read that throws.
`IncomingExportTest` (JVM) and `IncomingExportColdStartTest` (device: view, share, and what resolves) hold it.

The import page's file card (Safari style, 2026-11-01) names the file, its size and its date as the file's provider
reports them: `ImportFileInfo.of` asks `OpenableColumns` for the name and size and `DocumentsContract`'s
`COLUMN_LAST_MODIFIED` for the date, which only a documents provider (the picker's) gives. An arrival is asked on
receipt, while the grant holds, since the cached copy's own name is teemoon's. A part the provider doesn't give is left
off the card; a provider that refuses the query never fails the import. iOS reads the same from the URL's resource values.

After an import that wrote chats, closing the page ("done", "show chats" or back) asks whether to delete the export, never over "import finished" (iOS, 2026-11-01; v9). iOS asks the
file's `isWritable` and deletes it through `NSFileCoordinator`; Android offers it only for a file the user picked, whose
provider sets `FLAG_SUPPORTS_DELETE` and on which the picker gave a write grant (`ImportFileInfo.deleter`), and deletes
it with `DocumentsContract.deleteDocument`. An export that arrived by share or open-with is never offered: its grant is
the sender's, and teemoon's own cached copy goes anyway. A delete that doesn't happen says so in an alert.

The store review prompt (iOS ChatsListView.requestReviewIfAppropriate, StoreKit) is Play In-App Review on Android, on
the same "+" tap and the same rule: five visits since the last ask, the ask counted whatever the store shows. the maintainer
(2026-11-01) wants it in the Play build and the GitHub APK free of Google Play libraries, so it is a build property,
not a runtime check: `-Pteemoon.store=play` compiles `src/store-play` and `src/play-review` with
`com.google.android.play:review` (which brings Play's task library with it); the default build compiles
`src/store-github`, a no-op, with no Google Play library on the classpath. A property rather than product flavours
keeps every task name, output path and the REPRODUCIBLE.md recipe as they were. `tools/check_store.py` reads the
built bytes: the release workflows fail a GitHub APK that names `com.google.android.play`, and the Play upload step
refuses a bundle without In-App Review. Play shows the card only to a copy it installed, within its own quota.

The paperclip's "find a model that reads images" (iOS) opens the model browser as a route,
`Route.Browse(id, imagesOnly = true)`, with "reads images" on. iOS presents its browser as a second sheet over the
where sheet. Cancel goes back to the where sheet, as closing iOS's browser sheet does. On a phone model iOS opens the
where sheet onto "get"; Android's where sheet has no open-to-get mode, so it opens the where sheet, whose "get"
section is the same list. At 150% text and up, a browser row puts its price and context under the name: beside the
name they left it as "ki…" at 200% (2026-11-04 found the same squeeze on iOS at AX5).

**Trust scope's guest-OS suffix on its own line** (near-trust-scope, 2026-11-06). iOS appends " · reported in the quote" to the
guest OS's os_image value pill; Android's ValuePill is one line and ellipsizes a long value, which cut the suffix off, so
the words ("reported in the quote") are drawn as a line under the pill. Same words, same condition (BootLogReplay.Matches).

**Image turns on the Snapdragon 8 Elite's NPU** (the maintainer 2026-11-12, "i say we just use snapdragon npu for
images"). iOS has no NPU path. Google's sm8750 Gemma 4 E2B bundle carries the vision encoder, so a Galaxy S25-class
phone's image turns run on the NPU bundle with the encoder on the GPU beside it, and need no second download
(NpuBundle.seesImages, BackendLadder.visionLadder). Galaxy S25 Ultra, 2026-11-12: 1 and 4 pictures named right, 10 in
0.32 s to the first token but 6 of 10 named right in one run (the GPU: 10 of 10 in 1.35 s) — the device pass keeps
measuring it. The Tensor G5's bundle reads images too (Firebase's Pixel 10, 2026-11-12: 10 of 10, 1.50 s to the first token; its GPU 6.17 s), so a G5 phone's image turns stay on it with no second download; so does the Tensor G6's (Pixel 11 and 11 Pro, 2026-11-12: 10 of 10, 0.85 / 0.97 s). A bundle not yet measured reading images would run its image turns on the general file beside it.

**An image's copy and save** (review items android-viewer-copy, android-viewer-save-zoom, the maintainer 2026-11-07;
android-viewer-bar and the long press, 2026-11-12). iOS's viewer has done and a share icon, and its share sheet already
offers copy and save to photos. Android's has neither for an image — the maintainer's Pixel, Android 17, 2026-11-12:
Edit, Quick Share and apps, no Copy, nothing that saves to the gallery; GrapheneOS has no Play services. A long press on
an image — in the chat or the viewer — opens Material 3's own menu on the photo, on every Android: "copy" (an image
ClipData of the FileProvider URI, `ImageClip`), "save" (MediaStore to Pictures/teemoon, no storage permission (API
29+), `ImageSave`; a brief "saved to photos" toast when the gallery took it) and "share", each with its Material icon
leading (content_copy, download, share), with the platform's long-press haptic (`ImageMenu`, `ImageContextMenu`). Share
is the plain system sheet, nothing added (`ImageShare`): the maintainer 2026-11-12, "copy and share dont belong in the
share view", which replaced e0735cfb's copy and save inside the sheet. The viewer's bar is iOS's: done, and one share icon (`ViewerBar`). The double tap (1× ↔ 2.5×)
and the 1×–6× pinch are iOS's own (`ViewerZoom`). Opening differs, a known gap owed in 1.1.1: iOS's viewer zooms out of the tapped thumbnail, Android's opens as a plain dialog over the chat; the shared-element open (motion-pass item 7 part 2) touches the back gesture, the system bars, TalkBack, the long-press menu and the viewer's goldens, and the maintainer put it in 1.1.1 on 2026-11-14 ("Yes yes", answering that recommendation). 1.1.0 ships the animated double tap only.

**The import page's bottom button over the navigation bar** (teemoon-ios a919ff53, S26). iOS stands the button's bottom
34pt above the screen's edge — its home-indicator inset. Android keeps the 34 dp where the gesture bar is shorter, and
over a taller three-button bar the button stands on the bar instead (`ImportLayout.bottomGap`); the 30 dp sides, the
54 dp pill and the 1.5 dp tile outlines are iOS's.

**The one-panel composer** (teemoon-ios docs/COMPOSER_PANEL.md (iOS, not in its public tree); the maintainer 2026-11-12, "One panel, in
1.1.0"; review card composer-one-panel). Android follows the spec's panel — photos strip, note, text, then "+" · where
chip · web chip … send/stop — with these differences:
- **Targets:** the "+", send and stop are 32dp glyphs in 48dp targets (Android's minimum; iOS 44 pt). The targets' own
  margins make the row's ends and most of its gaps (`ComposerSpacing.ROW_GAP` 4dp).
- **Where chip in the row:** the glyph, the model's name and the chevrons — no place text (the spec's
  "[▣ gemma 4 e2b ⌃]"); the locality glyph says where and the content description carries the place. Its ends are
  10dp and its gaps 4dp so "gemma 4 e2b" stays whole at 360dp, Android's smallest common width (the spec's budget is
  iOS's 375 pt). While a download reports the name keeps its width and the progress gives way; a model that needs a
  download keeps "not downloaded" whole (it blocks the send) and its name gives way.
- **Accessibility sizes:** chips go icon-only from font scale 1.5 (`ComposerPanel.ACCESSIBILITY_SCALE`) and the text
  stops at 4 lines. Android has no Large Content Viewer: the icon-only chips carry their full label as the content
  description, and the where chip's long press keeps its menu (model info, copy model id).
- **TalkBack order** is set with `traversalIndex` inside a traversal group: the strip, the text, "+", where, web, send.

- **The GitHub fetch budget** (iOS) is one `FetchBudget` of 200 per action log, as on iOS, but Android's (c) fetch is one session job
  over the read scope and every listed one, with one fetched-files map between them (iOS runs `TrustScope.run` per log with its own
  cache). Each log's budget is kept by its place in that list; a file a spent log could not fetch is left for another log that names it,
  and one no log could read ends as `ComposeFileFetch.Failed` (couldn't-check), never kept on disk.

## The appearance mode, and the launch frame

Settings → appearance → mode is automatic / dark / light (the maintainer 2026-10-30, "Your rec"), stored under iOS's key and values (`appColorScheme`; iOS, reverted there for 1.1.0). Android leads it in 1.1.2 and iOS ports from this commit. Automatic follows the phone; dark and light override it for everything Compose draws and the system bars (`resolvesDark`).

Upgrades keep dark: an install that ran teemoon before keeps dark after the update until the mode is changed; a new install takes automatic. The history is `numberOfVisits` (written on every launch since 1.0.0), read once before this launch counts (`AppSettings.recordLaunch` → `settleAppearanceDefault`), and the answer is written so it never flips; a stored mode is never touched. iOS asks `systemPromptVersion` the same question; Android cannot, because `AppSettings`' init writes that key before any launch code runs.

The launch frame: before Compose draws, only the theme does. Automatic reads `values` / `values-night` (`@color/window`: Lift's #F1F2F4, or black). A picked mode is handed to the system with `SplashScreen.setSplashScreenTheme` (`Theme.Teemoon.Dark` / `.Light`), which styles the NEXT start's splash and window ground; iOS has no such step because its window override applies before the first frame.

What the framework draws itself (the text selection toolbar, Toast, autofill) follows the system theme, not the mode: the mode overrides Compose and the bars only. iOS sets the override on its windows, so its UIKit parts follow the mode. Android's equivalent (`UiModeManager.setApplicationNightMode`, API 31+) reconfigures the activity and is not used yet.

**The gateway pin** (teemoon-ios dad52376; Android's own way since 1.3.0). iOS pins the chat connection in a URLSession challenge
delegate (system trust first, then leaf SPKI ∈ pin). On Android a near.ai message and its signature fetch go out on near.ai's shared
SDK's transport (`NearWire` over `OkHttpTransport`): the pin is checked in the TLS handshake after the system's trust and the host name,
each pin has its own connection pool, no TLS session is resumed, no redirect is followed and no request is replayed. teemoon reads the
connection's key by `GatewayPin.decide` once more in a network interceptor, before the first byte (`NearWire.Departures`), and there also
asks whether the gate still stands: a hard failure that landed while the connection was being made stops the request, and nothing was sent.
The gateway leg's own capture is the same transport's: the leaf SPKI of the connection that answered.

**What the gateway pin does not cover** (1.2.0 whole review, area 1, the seal and send path; relayed 2026-12-09; the list as of 2026-12-23). The pin covers the chat request, its tool rounds, the effort-refusal resend, the title request and the reply-signature fetch, and only when the attestation record's gateway binding is `Bound` (`inference/OpenAiTransport.kt:169`, `:170`, `:589`, `:619`; `confidential/GatewayTLS.kt:129-133`). Five other requests carry the near.ai API key (`Authorization: Bearer <key>`, or `x-api-key` on the Messages path) to a near.ai host under the system's certificate and hostname checks alone, with no pin. All are sends or follow one, and moving them is a product decision:

1. The chat request after "send anyway" on the no-gateway-evidence ask, to the setup's base (`OpenAiTransport.kt:589`). The title request goes out only under policy ALLOW, so after that ask only the chat request does (the ALLOW guard, `app/ChatViewModel.kt:1899`).
2. The reply-signature fetch of that chat, whose record has no bound gateway, to the setup's base (`OpenAiTransport.kt:610-615`, on the same transport with no pin, `:170`).
3. The chat request and its tool rounds to a near.ai model outside its enclaves (`OpenAiTransport.kt:328`, sent at `:596`). Such a place attests nothing, so no gateway is ever verified for it, and the conversation itself goes over the same plain TLS.
4. The same on near.ai's `/v1/messages`, with the key as `x-api-key` (`OpenAiTransport.kt:324`, sent at `:596`).
5. The title request of a chat on 3 or 4 (`app/ChatViewModel.kt:1937`).

3 to 5 were in 1.2.0 too and were missing from this list.

Since 1.3.0 (the maintainer's rule, 2026-12-22: the key never goes to a near.ai server this app hasn't verified yet) every request that only asks goes without the key, or to a verified gateway:

- the gateway's own report, without a key (`confidential/NearReports.kt:151`);
- the list (`x-no-aliasing`, 4 MB cap), without one, or with it on a connection pinned to a gateway verified in this check or under an hour ago (`NearReports.kt:254-270`);
- the direct model host's report (GPU evidence, action log), without one (`confidential/AttestationService.kt:475`, in `:466`), and the TLS probe, which never had one;
- the check of a key when it is saved, from the form, the fix-it card and "autodetect keys" (`providers/AddEditProviderModel.kt`, URL built at `:1082`): pinned to a gateway verified under an hour ago, else the gateway is verified first (`NearReports.kt:183-190`); one that can't be verified gets no key and the save ends as "not checked";
- the model list, without one (`providers/NearAIModelCatalog.kt:361`, via `providers/ModelCatalog.kt:407`).

The clients that can't check who answers (the forms', the model lists', the direct host's) refuse to take a key to a near.ai host at all, before they connect (`providers/NearKeyWire.kt:33`). `NearKeyOnTheWireTest` and `TitleKeyOnTheWireTest` read it off real TLS connections.

Every one of these goes to a near.ai host: the endpoint directory accepts only an https near.ai host with no port, path or query (`providers/EndpointDirectory.kt:187-203`), and a request that carries a key follows no redirect to another scheme, host or port (`providers/TeemoonHttp.kt:77-80`, `:115`). So the key does not reach an unintended host. The limit is that the pin's protection of the key is partial: an interceptor holding a system-trusted certificate, which the pin would stop on a sealed chat, receives the same key on the five requests above. The expert trust screen's limit row still names the requests of 1.2.1 (`app/TrustPresentation.kt:237`). iOS keeps the same rule: its attestation requests go without the key, and a key is checked over a connection pinned to a verified gateway (`NearReports.swift`, `KeyCheckHTTP.swift`).

## Themes (1.2.0): bundled fonts, Latin subsets, the animator scale

- Theme fonts are res/font files (OFL, from github.com/google/fonts; licences and sha256s in
  app/src/main/assets/licenses/fonts). Mochiy Pop One and M PLUS Rounded 1c are subset to Latin; other scripts fall back
  to the system font through Android's font fallback chain. iOS bundles its own copies.
- The transcript chips draw their label in the theme's body face; iOS's `GenerationActivityChipView` sets `.font(.caption)`,
  the system face. Both bundled faces centre U+2026 the Japanese way (three dots at mid-height), so in them the chip draws
  "…" as three of the face's own periods, on the baseline as iOS's are, while its semantics keep "…"
  (`ThemeFonts.drawnEllipsis`, the maintainer 2026-12-09 "not at period height"; `ChipEllipsisBaselineTest` measures the ink).
- The themes kept for later (the maintainer 2026-12-02, the planning notes:504: blue, mono, the coconut can with its hidden theme art,
  little bao, momo, onigiri, boba; and cloud sheep, 2026-12-03) were left out of the store build by a build property
  (`-Pteemoon.laterThemes`) until 2026-12-09, when they were deleted (the maintainer: "Delete them"; the tag `archive/hidden-themes`
  holds them). A saved one still reads through `ThemeMigration.hidden` (Themes.kt; iOS `ThemeMigration.hidden`), which
  keeps their stored ids as strings (HiddenThemeMigrationTest).
- The mascot is a VectorDrawable (res/drawable/mascot_mochi.xml); its bob stops when the system animator duration scale
  is 0 (Android's "remove animations"), iOS's Reduce Motion counterpart.

## Generated chat titles (1.2.0): where Android does it its own way

iOS ChatViewModel owns the title request and the write; iOS is the behaviour, and these are the places Android's shape differs (the behaviour does not). An on-device chat gets no title in 1.2.0 on either app (the maintainer, in review and ios, 2026-12-10: "No on-device titles in 1.2.0 … Both apps, for parity"): `requestTitleIfDue` returns for a local place before anything is built. A title run on the shared engine cost the chat's next turn (+26% turn end on a return, Pixel 10 Pro), and the aside conversation that avoided it leaked on the iPhone; that design is parked for 1.2.1 on fix/121-ondevice-title-queue (d2549824).

- **One title per chat, from the chat's own place.** `ChatViewModel.requestTitleIfDue` runs after the reply is saved. It re-reads the send policy (`ownsTurn`, `sendPolicy == ALLOW`, `!sendPending`), takes a fresh `currentTeeContext()` for an attested place (no peer, no title; never unsealed) and builds the transport for the place that took the turn, never the one selected now. It never calls the session's `prepareTurn`, `finishTurn` or `abandonTurn`: a title is not a message.
- **The write is a compare-and-set** (`ChatDao.setTitleIf`): `ChatTitleWrite.apply` reads the row, and the update names the title and source it read, so a rename between the read and the write wins as well as one before the read.
- **The send stores no title.** Until 1.2.0 `ChatViewModel.send` wrote the first line (60 characters) through `titleFromFirstMessage`; iOS derives it at display (`ThreadListTitle`, 1ba8d236), and a stored title with no source reads as imported to the generated-title rules, so no new chat could have been titled. `titleFromFirstMessage` stays for the UI-test seeds only. Chats written before keep their stored title and source: they read as imported and are never retitled (no backfill, no migration).
- **Search matches the title the row shows.** iOS 1.1.2's `ChatListTitleSearch` is given the stored title only, so a never-renamed chat's first words are found there by the message index, not as a title. Android's approved search (chat-search-titles, 2026-11-06) found them as a title, in bold and first, so `ChatListTitleSearch.searchTitle` stands the first line (60 characters, what the send used to store) in for a missing stored title and what a search finds does not change (the maintainer, 2026-11-30).
- **How Android would measure iOS's `LiteRTReuseLiveTests.secondTurnAfterATitleRun`** (d4dec68c; not built, not paid): on the Pixel, from the screen, the first-token time of a chat's second turn with a title run between the first reply and the second turn, against the same with none (`ondevice` engine timings on the card, alternating runs, medians within ±5%, as `release-gate-no-slower`). The rule that makes the number moot is the hold in `PendingLocalTitle`.


## The status-bar strip above a chat (1.2.0)

- **The transcript stops below the status bar** (`ChatScreen.kt`, `statusBarsPadding()`; TitleEdge.kt documents it). iOS lets blurred transcript text scroll under its status bar; Android keeps the strip padded and empty, the usual Material look. The maintainer's decision, 2026-12-07 in review: keep it as is. The title-edge blur below the strip still matches iOS (line 1 under the pills within ±0.1 of iOS's sharpness, fix/120-title-edge-match-ios).

## Corners on scrolling surfaces: Android's circular round rect (1.2.0)

- **Sheets, cards, grouped rows, menus, alerts and list rows use Android's native circular rounded corner (`RoundedCornerShape`, `Path.addRoundRect`), not iOS's continuous corner (`ContinuousCornerShape`), at the same radii.** HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; an arbitrary path clip, fill or shadow is drawn the slow way, and on the Pixel the continuous corners cost about 4–5 ms of COMMAND_ISSUE a frame while a sheet or list scrolls (the planning notes). The maintainer's decision, 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown".
- Surfaces on the circle: the IosSheet clip and ground (and so every sheet's theme pattern), the chat receding under an open sheet (MainActivity), `themeCorners` (cards, grouped rows, menus, alerts, InsetGroup and the model browser's rows through it), the chats-list rows (clip, Lift shadow, hairline, theme outline), and the trust ladder's card borders that sit on a `themeCorners` clip.
- Surfaces still continuous (not in a scrolling list, or not measured to cost): the composer panel and its edge blur, message bubbles, images, the title pill, tiles, code blocks, panels and small chips. SheetCornerProfileTest and ElementCornerProfileTest record the sheet and card cases as this exception.

## A stream draws once per network read (1.2.0)

- **`OpenAiTransport` hands the transcript one text write per network read, not one per delta.** The write waits until the socket's buffer holds no further complete line, the moment the next read would wait on the network. Every exit flushes it: the end, a stop, or a failure.
- Why: on Android each write is a `StateFlow` update collected on the main thread, and a recomposition. The plain path wrote a burst's deltas microseconds apart, so the collector conflated them. The sealed near.ai path opens each frame first (hex, HKDF, XChaCha20-Poly1305, two JSON parses), so the same burst reached the main thread once per delta. The maintainer: "when using near on teemoon, the scrolling isn't smooth ... it doesn't seem to happen with other providers".
- iOS draws on the main actor from the stream's own task and has no conflating collector, so it has nothing to change. The text, its order, the stream's end and every trust and send path are unchanged. Pinned by `SealedStreamCadenceTest` (`:inference`).

## The re-verify values ( part 2, iOS): where Android does it its own way

The typed verifier outcomes and the values the re-verify card shows are display only on both apps: no gate, ask, policy, summary or
re-check reads them (`VerifyValuesGateGuardTest`, `VerifyValuesAskGuardTest`). These are the places Android's shape differs; the values
and the verdicts do not.

- **The leg log rides the coroutine context.** iOS binds `FetchLegLog` as a TaskLocal; Android binds it as a coroutine context element
  (`withContext(legLog)` around the session's fetch), and `LegRecordingHttp.wrap` returns the client itself when none is bound.
- **The answering address comes from an OkHttp `EventListener`** (`LegConnectionTap`: `connectEnd`, `connectionAcquired`), attached by
  `OkHttpAttestation` only while a recorded leg is on the wire, on a `newBuilder()` of the same client (pool, dispatcher and trust are
  the base's). iOS reads `URLSessionTaskMetrics`. The model-node TLS probe's address is not recorded on Android: its request is left
  exactly as it was.
- **`TransportStatus` names java.net's exceptions** (timedOut, cannotFindHost, cannotConnect, offline, tlsFailed, tooLarge, cancelled,
  noResponse, other) where iOS names `URLError` codes; the enclave list's 15 s cap reads `timedOut`. A non-2xx from NRAS or NVIDIA's key
  set is an `HttpStatusException`, an `IOException` with the message and the `toString` the plain one had, so no log line changed.
- **"Every check passed" is read, not a new verdict field.** iOS writes the last passing record when `TrustVerdict.isOk`; Android's
  `TrustVerdict` has no such field, so `LastPassingRule.isOk` reads the same condition (green chip, allow, chain not halted,
  `AttestationSummary.everyCheckPassed`, every everyday step origin/ok/info) from what `trustSnapshot` already built, and hands it to
  `ConfidentialSession.rememberIfPassing`. No trust type changed.
- **The file**: `nearai-last-passing.json` in `noBackupFilesDir`, written atomically (tmp + rename, the `LiveCatalogStore` /
  `EndpointDirectory` path), where iOS uses a `ProtectedFile` under Application Support out of backups. Not Room.
- **The typed seams sit beside the legacy ones** (`Services.checkDcap` / `checkNras` / `checkTls`): the session reads each one's
  `verification` (the verdict `verify*` gives) and keeps the outcome. A verifier that throws still reads as teemoon's fault and records no
  row (iOS's verifiers don't throw).

## A chat path not traced yet (fix/121-chatpath-pending, iOS)

iOS publishes the near.ai scope before it sets `chatPath`, so while the running revisions' bodies are fetched the path is nil, and the
audit rollup reads a path-scoped LEAKS/COMPROMISABLE page as a gap (grey). Android derives the scope and its path in one pass
(`ConfidentialSession.nearScope`), so the same window used to read `Ambiguous("a running revision's file is unread")`: orange, with the
ambiguous-path copy. `NearTrustScope.runningSection` now says null while none of the scope's running bodies has landed; once any has, a
missing one is ambiguous as before.

That null is pending only while something is in flight (1.2.1 audit FIX 2 / F2, iOS `PathTrace`). iOS's walk always answers, so
its `TrustScope.pathTrace(host:)` needs only the binding and the host. Android's takes one more input, `walking`
(`ConfidentialSession.chatPathWalking`: Intel's verdict that (a) binds on is pending, or the compose pass is running; the pass clears its
token before its last publish, since nothing is touched after it). A body stage that lands nothing at all (GitHub failed every fetch) is
then `Untraceable`, not pending: a path-scoped finding counts, orange, with the ambiguous-path line. It used to stay grey for good ("a
trace that never lands stays grey"), which hid the finding.

An unbound log's running rows (fix/121-unbound-running, iOS round 3, audit of record M1). iOS walks the action log whatever (a)
said (`TrustScope.running(actions:bound:…)`), so `TrustScope.running` is filled on an unbound log and one array serves the sheet, the hash
checks (`runningMismatch`, so `hardBreak`) and the audit rollup. Android keeps `NearTrustScope.runningServices` behind the bind, as before,
and names an unbound log's rows in a second field, `unboundRunning`, that only the rollup reads (`rollupRunning`, `runningSources`): an
untraceable path then counts every running revision's page, as iOS does. Until 1.2.1 no file was fetched for an unbound log and a running
file that didn't hash to an unbound log's pin was not a hard break here. That difference is gone in 1.3.0 (the, review
2026-12-16, one rule on both platforms; kit sendgate 0.9.9): the same whole files and pairs are fetched and compared for an unbound log
(`comparedRunning`, `composeFiles`), and a mismatch blocks with the unconfirmed line and ask (TLA_MAPPING, "An unbound log's running
mismatch"). Still different from iOS, on purpose: the rows stay in their own field and the sheet lists no running row for an unbound log.
Round 3 (kit sendgate 0.9.10; TLA_MAPPING, "An unbound log's running mismatch, round 3") adds four Android-only choices, listed there: the
known mismatch is held in memory by the session; logs that name nothing and a list that failed end no known mismatch; the 512 KB cap and
its range also cover the model recipe and the chat-path bodies, and a 206 is hashed only when it is the whole file; the kept outcome is
ProvenanceService's digest entry with its time. The unconfirmed mismatch row is the recipe card's.

Round 4 (kit sendgate 0.9.11; TLA_MAPPING, "An unbound log's running mismatch, round 4") replaces the first of those: the known mismatch is
stored (`known-mismatches.json` in the no-backup files folder, per provider id and model, 200 contexts; not Room) and read before the first
gate read, and it blocks with no record too. Android-only, listed there: a mismatch is known from the moment it is fetched, not from the
batch's publish; the known set is settled in `adopt` before the record changes; ending (a) for a bound log's finding needs the same pin or
a bound log; the recipe's known mismatch keeps its binding; an unreadable store file is moved aside and logged; the real OkHttp client is
asked for at most cap+1 bytes and cancels past it. The recipe card's mismatch row reads `blockFraming` now, not the log's binding.
While Intel's verdict on the manager quote is awaited (`NotBound(CHECKING)`, something in flight) the trace reads `Pending`, where iOS says
untraceable at once; it is transient and ends with the DCAP pass (TLA_MAPPING, "Chat path and the audit row").

 (1.3.0): a re-verified record takes a failed reply off the lock and the hero, as on iOS
(`ConfidentialSession.adopt`, kit sendgate 0.9.13 pair `reply-mismatch`). The expert view's trace of it, which Android alone had
at the port ("one reply didn't check out under an earlier record" / "N replies …" on the reply-signature row's detail and the
expert chain's signed row, `AttestationSummary.earlierMismatchTrace`), is REMOVED for parity (the maintainer's call, 2026-12-17): it is
out of 1.3.0, and the expert rows read the current record's count alone, as on iOS. The earlier failure stays where iOS keeps it, in the
shared report's count (`ConfidentialSession.sessionMismatchTotal` = the lock's count + `clearedMismatchCount`, into
`AttestationSummary.shareText`); a switch drops it with the counts. `ReplyMismatchReverifyTest` and `LockScopeKitTest` hold both.

**teemoon play (step 5): a property and a source set, where iOS has a build configuration.** iOS
makes the empty app for trying first run a `Play` configuration that alone defines `PLAY`, with its own bundle id, display name
and icon set, and keeps start over behind `#if PLAY`. Android has no build configurations outside product flavours, which this
repo avoids so every task name and the REPRODUCIBLE.md recipe stay as they are (the store and dev ids are properties too). So
teemoon play is `-Pteemoon.playId=true` on debug or release (`./gradlew assembleDebug -Pteemoon.playId=true`): the variant's
id becomes `ai.teemoon.app.play` (the brief's id, given whole; the store app is `ai.teemoon`, so it is not a `.play` suffix
of it), its label "teemoon play", and it compiles `src/playOnly` (start over, its page, the launch wipe, and `res/` with the
launcher icon's teal "play" ribbon) behind the seam in `src/playOn`. Every other build compiles `src/playOff`, the same
`PlayBuild` API doing nothing, so the store's dex holds none of it: `PlayBuildGuardTest` scans `src/main` and the build
script, `tools/check_play_build.py --expect store` reads a packaged APK. A separate application id is all the separation
Android needs: its own data directory, keystore entries and FileProvider authority (`${applicationId}.files`); the app
declares no other authority, account type or shared user id. Combining the property with `teemoon.devId` or
`teemoon.e2eId` fails the build. Start over itself follows iOS: the row writes a marker (`teemoon-start-over.json` in the
data directory) and closes the app (`finishAndRemoveTask`, then the process ends, where iOS calls `exit(0)`), and the next
launch wipes in `TeemoonApplication.onCreate` before any store or preference file opens, on its own thread with the launch
waiting for it (the launch does no file work on the main thread, 1.3.0). Where iOS deletes its containers' contents, the
UserDefaults domains and the keychain, Android deletes the data directory's contents (Room's files, `shared_prefs`,
`files`, `no_backup`, the caches) and the external cache and files directories, then every Android Keystore entry;
`code_cache` and `lib` stay (the runtime's), and so does `files/LocalModels` while "keep downloaded gemma" is on. iOS
cancels phone downloads when the weights are not kept, since a background URLSession outlives the app; on Android the
download ends with the process and its service is not sticky. Not reset, as an uninstall would: the system's notification
channels and the notification permission, which the system keeps per app.

## onboarding (1.3): where Android does it its own way

These are the places where the Android is not a line-for-line copy of iOS's.

- **The held send is one state machine** (`chat/HeldSend.kt`, `HeldSendMachine`): hold, turnCompleted, asking, release, unrelease,
  settled, turnEnded, downloadsChanged, dropGone, forget. iOS spreads the same state over `HeldSendStore` and
  `ChatViewModel`'s fields. HELD (and ENDED, and the phone-only set) is the settings key `heldSends`, where iOS keeps a file (`HeldSends/state/state.json`); RELEASING is memory
  only, as on iOS. The six rules of the maintainer's formal check (2026-12-18) are on the class and in app `HeldSendRulesTest`.
- **A stopped download ends its holds from the downloader's jobs** (AppState: no running job and no file on the phone).
  Android's downloads do not outlive the process (DownloadService is NOT_STICKY and nothing restarts one), so a relaunch
  mid-download ENDS the hold — the question shows as not sent ("the download stopped.", FirstRunCopy.STOPPED, with the
  ordinary retry) — where iOS's background URLSession can keep it running. A delete of landed weights starts and stops no
  job, so `deleteWeights` re-checks the holds itself, and the chat re-checks before it takes a release (security review,
  2026-12-18). The hold, the release and the stopped check ask ONE "installed": the model runs on the phone
  (`AppState.heldModelRunnable`), so the image model's second download (same id, NPU bundle there) never holds.
- **A release is per chat.** iOS's `takeHeldRelease` scans every chat; Android's chat view model is bound to one thread, so
  a hold is released when its own chat is shown (on opening it, when the file lands while it is up, or when another chat's
  turn or release ends — the machine's revision is app-wide). One release at a time, never beside a live turn in any chat. The release goes
  through `SendPrep` (requirePrompt false) and the ordinary retry, as iOS's `retry(from:)`. A download gate or no place
  between puts the hold back (`unrelease`); a trust gate ENDS it (gated: never sent by itself) and raises the ordinary retry
  alert, whose "send anyway" retries the same newest question. Rule 1 strict (the maintainer's call,
  2026-12-18): the released turn carries no tools, a turn to any other place leaves the held question out of its wire
  history, and the waiting line shows only while the held model is the active place (iOS has the first two; its line also
  shows while another place is active, `ChatViewModel.heldLine`).
- **A held question is phone-only until a phone turn answers it** (security review of 40f6c16; the maintainer's call,
  2026-12-18; iOS the same: `HeldSendStore.PhoneOnly`). The hold is the wait; the machine's PHONE-ONLY set is the promise, and outlives
  it: kept in the same `heldSends` settings key (an object `{held, phoneOnly}`; the older bare list still reads), so no
  Room column. No wire to a place that is not the phone carries those ids, whatever the hold's state — turn history, a
  retry, re-verify-and-send, and the title request's first question. A phone turn with one in its history carries no
  tools. Each id keeps the phone model it was asked of: the user's own retry of it goes only to that model (its place,
  whatever place is active), with no tools, or holds it again when that model is missing or still downloading; the retry
  control reads "retry on <model>" (`HeldSendMachine.Copy.retryOn`). An id leaves the set only when a phone turn that
  completes (not cut off, not failed) answers it — that turn's own question, and for a release every question of the
  released hold (its context; the maintainer's call, 2026-12-18), never other phone-only questions in its history — or
  when it is deleted (the store or the transcript no longer has it, or its chat's delete commits). A retry of a not-sent
  question that is not the chat's last moves it to the end, restamped, and replaces nothing after it (`laterQuestion`).
  A question left out of a wire takes its own replies with it, up to the next question (no orphan assistant turn), and
  the reply of a phone turn whose history carried an unanswered phone-only question is phone-only too, clearing with that
  question (`HeldSendMachine.markPhoneOnlyReply`; send-path review of ac47eb7, 2026-12-18). Each reply a cloud request
  leaves out says "kept on this phone" under it (`ChatViewModel.keptOnPhone`, the wire's own rule; PENDING wording). The phone route of a release
  or a phone-only retry is read as the send starts and carried through the stop window (`ChatViewModel.HeldRoute`). An
  unreadable `heldSends` key fails closed: it is never overwritten, and while it is unreadable every question with no
  completed reply is phone-only (`HeldSendMachine.unreadable`, `ChatViewModel.phoneOnlyIds`). While it is unreadable
  (review, matching iOS round 10, 2026-12-18): every request, cloud or phone, carries only the question asked now (no history,
  no title request), a phone turn carries no tools, nothing is held or released, no control that would act on a held
  question is drawn (row retry, a cut-off reply's retry, the error card's, send anyway, re-verify resend, Think Harder,
  remove), and ONE neutral line shows, under the composer only (`Copy.UNREADABLE`, PENDING). "delete all chats"
  clears the raw value. The key is written with `commit()`, the mark before the question's Room row, and an object of
  no shape it ever held reads as unreadable. A reset prefs file reads as an empty key — no state, not a damaged one —
  so a question whose mark it held is no longer phone-only: the one case this can't catch without a schema change. A release a trust gate ends raises no alert (its "send anyway" would ask the newest question);
  the not-sent row keeps its own retry.
  A phone turn with an unanswered phone-only question in its history keeps running with no tools until that question is
  answered on the phone, retried (which goes there), or deleted. A retry of a phone-only question takes the phone model's
  checks, not the active place's (`ChatViewModel.retryPrep`): a model missing or still downloading re-holds it.
- **Rule 2 as iOS has it** (the maintainer's call, 2026-12-18): a turn ends only the holds for
  the phone model it ran on, and only when it completes (`HeldSendMachine.turnCompleted`). A cloud turn, a turn on another
  phone model, or one that failed or was cut off leaves the holds waiting. Replaces "any turn ends every hold".
- **Not sent is derived** (M1, the maintainer's parity check, 2026-12-18): every phone-only
  question that is not held and not running shows a "not sent" note under it with its own "retry on <model>"
  (`ChatViewModel.notSent`, `retryQuestion`) — a stopped or gated hold, a phone turn cut off or failed (a cloud send after
  it included), and a release killed before its request. iOS marks the last kind ended at launch; Android reads it from
  the phone-only set and the holds, which needs no launch-time write. A completed turn clears only the question it asked
  (M2), never an adjacent not-sent question of another model. The error card's retry asks the chat's last question
  (`retryTarget`); a not-sent row keeps its own retry, and "remove" (confirmed) takes the question and its own replies.
  A question whose model can never run on this phone (not in its catalogue) shows a neutral line in place of "the
  download stopped." and "remove" with no retry (`HeldSendMachine.Copy.CANNOT_RUN`, PENDING the maintainer's wording).
  A release that a trust gate ends, or that is refused before its turn (photos the model can't see), shows the neutral
  "not sent" line (`HeldSendMachine.Copy.NOT_SENT`, PENDING the maintainer's wording) with the ordinary retry. The
  release's gate routing is `ChatViewModel.routeHeldRelease`.
- **A still-checking ask lives only while its chat is open** (Fable review of 0ed218c, F1; the maintainer's call,
  2026-12-18, both apps): leaving the chat, opening another or deleting it declines the ask as cancel does
  (`ChatViewModel.chatClosed`). Only a tapped cancel returns the question to the composer: a decline nobody tapped (the
  chat left, an ask that came up in a closed chat) keeps it in its chat as "not sent" with the ordinary retry, never
  shown sealed; a deleted chat's ask returns nothing, and a send after a confirmed ask re-checks the chat still exists. Every
  refusal (busy, a gate or would-go-plain after an ask) keeps the question in its chat too; its reply row is saved
  FAILED, so a relaunch reads it back as "didn't finish" with retry (review of bad8c7b).
  An ask that can't be seen — the chat's own sheet, dialog or menu over it, or the app below RESUMED — is declined the
  same way (`chatCovered`), and a refusal that lands while the chat is closed or covered keeps the row unsent. A delete
  that is tapped and has not landed stops every send guard (`AppState.deletingThreads`). The question is created
  unmarked; a sealed send's gate save marks it sealed and creates the send's own reply row, sealed and timed then. A
  question not yet sealed takes the gate's time; a sealed question's time never moves and it is never unmarked (the
  incident filter: over-counting is safe, under-counting is not). The marks come back off only when the turn provably
  sent nothing — the gate refused, the last gate refused (1.3.0: read again after the gate save, with nothing suspended
  from there to the request, `ChatViewModel.send`'s `lastGate`), or the pin refused its first request (counted at the
  transport) before any byte.
  "Before any byte" is OkHttp's own signal (an EventListener on the call: no request headers started), carried on
  `GatewayPinRefused.requestBytesWritten`. The gate save is awaited and fails closed (nothing sent, the question unmarked
  with retry), and since 1.3.0 so is the question's own write, for a plain send too: no request leaves before its question
  is stored. A take-back is written straight to the store. A sealed Think Harder's reply keeps its gate time, and one
  that fails or is stopped keeps its gate row, visible: "didn't finish", or "stopped" after text. On a store that failed to open (the in-memory stand-in) no
  held-send cleanup or release runs (`HeldSendMachine.standIn`). A marker file beside the `heldSends` key turns a reset
  prefs file into an unreadable key, not an empty one. A failed write of the key reads as unreadable too, until a
  write succeeds (the app fails closed the same way). Every menu over the chat (a bubble's, a reply's, an image's, the
  chip's) counts as covering it (`ReportMenu`, `ChatCovered.of`); "send anyway" clears covered at once.
  A confirmed "send anyway" never waits: with another chat's turn running it refuses with
  the busy card, nothing sent and the session untouched. A turn to a place that is not the active one (a phone-only
  question's retry while near.ai is active) never reads or writes the attestation session (F2).
- **One hold per chat and phone model** (F5; the maintainer's call, 2026-12-18; iOS the same: `HeldSendStore.Held`). A question
  held for model A and a later one for model B each wait for, and are released to, the model they were asked of; a
  release leaves the other model's questions out of its history, and a released question that is not the chat's last
  moves to the end (only its own row is re-saved) so the later question is not deleted. The waiting line is the active
  model's hold and names that model.
- **Held questions take strictly increasing times.** A question's id is its millisecond (`MessageIds.question`); two holds
  in one millisecond would have shared an id and a row, so a held question takes a time after the chat's last message.
- **A 402 in "add several keys" says the out-of-credit line and saves.** iOS reads a 402 as "key works"; Android's key
  form already saves a 402 with that warning (`KeySaveCopy.NO_CREDIT`), and the row says the same.
- **F1's card sits above the composer**, not in the transcript under the unsent message: the transcript's error card is
  unchanged and the fix-it card is the same composable as F2's panel. "save and send" retries the failed question.
- **On a phone under 360 dp the web chip steps aside** while the where chip reads "choose where", a download's name and percent, or the
  check it ends in (under 400 dp for a parked download's reason): `ComposerPanel.whereNeeds` (1.3.0). Nothing can be sent then.
- **A form title that doesn't fit between "cancel" and "save" opens the page instead** (`titleFitsBar`: 320 dp, or large text).
- **"get an anthropic key" is not offered**: the console's host is not on the destination list (tools/behavior_ledger.py), and adding
  one is a product decision.
- **The key form's save check is one function** (`SaveKeyProbe`), shared with "add several keys" and the fix-it card, as
  iOS's `SaveKeyProbe`; the key form's own checks and their measured comments are unchanged.
- **The keys fly to their rows** is drawn as the rows arriving in paste order on the same stagger
  (`KeyDetectionTimeline.arrivalDelay`, after the drawn paste has left); no shared-element transition (docs/flows/65-onboarding-android/MOTION.md).
- **TalkBack announcements** go through a polite live region (`Announcer`): `View.announceForAccessibility` is deprecated.
- **The download card's name drops the bundle suffix** ("gemma 4 e2b", not "gemma 4 e2b · tensor"), as the design asks.

## Expanded width: the sidebar, the where popover, the trust dialog (A2)

The maintainer accepted design A2 on 2026-12-15 ("Accept a2"). Android leads; iOS builds the same spec as a `NavigationSplitView`. At
expanded width (≥ 840 dp: the Surface Duo unfolded at 951×669 dp, tablets, other foldables) the root draws
`ListDetailPaneScaffold` (`material3-adaptive` 1.3.0); compact and medium width are the phone layout, unchanged (every
phone golden is). The pure half is `DuoLayout.kt`, the composables `DuoScaffold.kt`, the wiring `MainActivity.Root`.

| Behavior | iOS (as specified) | Android (this app) | Where |
|---|---|---|---|
| The list beside the chat | `NavigationSplitView`, two columns, at regular width | `ListDetailPaneScaffold`, the list pane 375 dp from a 900 dp window, 320 dp below (`DuoLayout.listWidth`; review call 3, 2026-12-18, Messages' 375) — or, when `WindowInfoTracker` reports a vertical `FoldingFeature` that separates the window (the Duo's gap, a half-opened book foldable), the screen left of it, the scaffold's partition spacer spanning the hinge. A flat crease does not split the window (it is not separating), so a flat book foldable gets 320 dp | `DuoLayout.split`, `DuoPanes`, `Root` (`hinge`) |
| Hiding the list | `columnVisibility`, the system's own toggle (in the sidebar's toolbar while shown) | the scaffold has no hide-the-list control: `SidebarFold`, our own state saved with `rememberSaveable` (rotation, process death), drives a one-partition directive and the list's `Hidden` value. The toggle (Material Symbols' `left_panel_close` / `left_panel_open`, drawn as the chrome's 1.5 dp hairline: they are in the extended set, not core) sits at the top band's leading edge: the sidebar header's while the list shows, the chat bar's leading group while it is folded, with compose beside it (review call 6, 2026-12-18). Back never reopens a folded list: at expanded width back from the chat is the activity's | `SidebarFold`, `SidebarGlyphs`, `DuoLayout.backEnabled` |
| The folded chat | `frame(maxWidth:)` on the transcript | the transcript and composer in a 720 dp column centred in the window (`readingGutter` each side); the title bar spans the window | `ChatScreen(readingGutter)` |
| New chat | a sidebar `ToolbarItem` (compose) | **iOS-shaped, kept on purpose (the maintainer accepted A2):** a compose button (`square.and.pencil` as a hairline) in the sidebar's header. Material's primary "new" action would be a FAB in the list pane | `ThreadsScreen(sidebar = true)` |
| Search | `.searchable(placement: .sidebar)` (at the sidebar's foot, h 28 pt) | **at the sidebar's FOOT on both platforms** (review call 5, 2026-12-18: one placement; it was Material's 56 dp `DockedSearchBar` at the top): a slim 32 dp field in the rows' inset, its 48 dp row the touch target; the list above it is the result, an active filter its token | `ThreadsScreen(sidebar = true)`, `SidebarSearchField` |
| The open chat | `List(selection)`, the system highlight | **20 dp in from each side, on the rows' one leading edge** (review call 4, revised for every theme 2026-12-18; replacing A2's 20 % wash). Where white reads at 4.5:1 on the theme's accent: the accent as a fill, white title and meta text (Messages' look; every light theme today). Elsewhere (dark orange #FF7A1A is ~2.9:1; every dark theme today): the accent at 18 % over the sidebar's ground, the theme's normal ink, a 3 dp accent bar at the leading edge. `SidebarSelection.of` | `ThreadsScreen(sidebar = true)`, `SidebarSelection` (DuoLayout.kt) |
| The model picker | `.popover` from the where chip (with an arrow) | **iOS-shaped, kept on purpose (the maintainer accepted A2):** a popover rising from the chip, 400 × ≤ 460 dp, no arrow, no scrim, the list still usable — a tap outside closes it and still lands where it fell. Material at this width would use a side sheet or a dialog; a `DropdownMenu` is for short menus. It is drawn in the root's window, as every sheet here is (`IosSheet`), not in a `Popup` window: the root's back handler, its accessibility rule and the goldens reach it there. No X (`WhereSheet(showClose = false)`); add / edit a place, the key form, the browser and a download leave it as their own sheets instead of pushing inside it | `WherePopover`, `DuoLayout.presentation` |
| Trust | `.sheet` at regular width (a form sheet), full height via `.presentationSizing(.page)` | a centred dialog 540 dp wide, the window's height less 24 dp top and bottom, scrolling inside, centred on the window (it covers part of the sidebar); scrim tap and back close it. Drawn in the root's window like the popover | `TrustDialog` |
| The top band (polish, review call 2, 2026-12-18) | the navigation bars: 58 pt in both columns, every item on one line (measured unfolded on the iPhone Duo simulator) | ONE 58 dp band (`DuoLayout.BAR`) across both panes: the sidebar's header and the chat's bar are each that tall and centre their items, so every item — toggle, title, filter, compose, the chat's title block, settings — sits on one line (±0.5 dp, `DuoBandAlignmentTest`). Settings is the chat bar's trailing item, never a lone button. A phone's bar is unchanged | `ThreadsScreen(sidebar = true)`, `ChatScreen` (`chat.band`) |
| Section headers in the sidebar | the list's section headers | one style on both platforms (review call 7): bold system sans at the body size, tracking 0, never the theme's label face (Lift's letter-spaced monospace) | `ThreadsScreen(sidebar = true)` |
| The composer at expanded width | the phone's panel at the chat's width, the list shown or hidden | **the same: the phone's card at the chat's width** (the one-row composer is gone, 2026-12-27). Only its width slides with the list. The field grows to six lines, never under three, and leaves the chat 120 dp. The composer, the message column and the character share the column's edges in the wide layout (call 8: the gutter plus the transcript's side margin) | `Composer`, `ChatScreen`; `WideComposerTest` |
