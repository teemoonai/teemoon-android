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
| Pages inside a sheet | the system push: the page slides the whole width over a parallaxed parent | Material's shared axis X: the page moves 30 dp and fades through (the old one out in the first 35% of 300 ms); a back swipe from either edge takes it the finger's way. The maintainer's "do all for 1.1.0" on pm's recommendation (motion-pass item 10, 2026-11-14) | `PredictiveBack.SheetPages`, `Motion.axis*` |
| Process death | rare; SwiftUI restores | the route and the current thread are saved state (`rememberSaveable` + `RouteCodec`); the app comes back where it was | `MainActivity` |
| Theme change | pinned dark (`UIUserInterfaceStyle: Dark`), so none; iOS has no appearance setting | settings → appearance → mode since 1.2.0: automatic follows the system's light/dark setting, dark and light override it (`AppAppearanceMode`, `resolvesDark`, `isSystemInDarkTheme()`); a new install starts on automatic, an upgrade from a dark-only build keeps dark until changed (`settleAppearanceDefault`). Android leads this visible change (the maintainer 2026-11-20, trial): light is "Lift", picked 2026-11-25 ("Lift is good"). Dark draws exactly as through 1.1.1 — every light-only drawing hangs off `LocalLightStyle`, which is null in dark, and every dark golden is unchanged. `configChanges="uiMode"` keeps a system switch in place (no recreate): the theme recomposes and the bars are re-styled | `Theme.kt`, `MainActivity`, manifest |
| Light appearance (Lift) | none (pinned dark) | a cool grey ground (#F1F2F4) under white floating objects: header capsules and the composer at 10dp elevation, cards 3dp, the user bubble 2dp, every edge a 0.5dp hairline (#1B2433 at 14%); composer chips are transparent hairline pills (selected = a faint fill and the strong hairline); the chat chrome draws 1.5dp hairline glyphs (`LightGlyphs.kt`: menu, settings, +, close, chevron) (dark too since pm 2026-11-29, q13: one glyph per action); the header is one two-line capsule (the title, then the existing trust caption); the where chip reads `model · place` in monospace 12.5sp beside iOS's web button, the magnifier and "web" as a hairline pill (the maintainer 2026-11-25: not round 2b's globe alone), which drops its word only where dark's does (`ComposerPanel.webIconOnly`); short of room the place shortens and goes before the model, which keeps a 4-character floor, and at accessibility sizes the where chip is its glyph (`fitNameAndPlace`); section labels and list times are mono 11sp / 14sp at 0.12em, lowercase; replies 17 / 26sp at 22dp margins with 24dp between turns; the send is a quiet disc idle (the ink at 8% over the composer), #C2410C (the text orange, 5.18:1; #E25B0B until the 1.1.2 light polish) with a white arrow when ready, an ink disc with a light square while it can stop (no "sending" look: the app has no such state). The title band stays solid (round 2b's mock faded its foot, which let reply text show under the header). Also light (design review of 1.1.2 light): alerts are a white card with the hairline, their actions in the light accent and red (`AlertColors`, held at AA by `PaletteContrastTest`); the title capsule's sides shrink from 18 to 6 dp before its caption is cut, so light never cuts a caption dark shows whole; the chats list is one floating card (`liftCardSegment`: shadow and hairline on the outer edges of each row), and a row's red delete layer is laid only while the row is moved; the empty chat's moon has a white lit side, a faint-ink unlit side and a hairline ring; the image viewer is the same black room as in dark, its dialog edge to edge with light bar icons; the window and splash ground is #F1F2F4 under a light framework theme (`values/`), black under the dark one (`values-night/`), so framework UI (text selection, Toast, autofill) follows; the where chip draws a place whole or from its first 4 characters and an ellipsis, never fewer, and a status beside the name is in the name's mono. A sheet page's scrolling viewport ends above the gesture bar in light (`GroupedPage`), so no white card sits under the bar's handle at rest; dark keeps the viewport to the sheet's edge and the safe area at the content's end. Also light (1.1.2 light polish, the maintainer 2026-11-28, "Park themes, fix light"): the composer's placeholder is the secondary ink (#5D6470, was the tertiary at 4.08:1 on the ground); the settings tints are a light set of their own (`TeemoonPalette.tintColor`; the maintainer 2026-11-28, "If you need to revise tints or redesign tints then do so"): each near OKLCH L 0.54, at 4.5:1 on the ground and on white, no two closer than ΔE00 10 (red leans crimson away from the orange, yellow is an ochre, mint a deeper sea green), as orange takes `Palette.accentText`; iOS's light tints are its system colours, several under 4.5:1 as text. The developer request card is a white card with a 1dp #D5DAE1 edge, its row labels sans and only its data mono, the url wrapping whole (dark keeps the grey panel, mono labels and the one-line scrolling url); the sources chip is one capsule with the count, without dark's stack of peeks (iOS draws the stack by design, `SourceStackChipView`). Unchanged on purpose: the chats list's date buckets stay uppercase (TODAY, EARLIER) as dark draws them; the appearance page's row glyphs are ink like the settings root's; "choose where" keeps its orange pill — it is the screen's one action when nothing is equipped; the code card stays dark in light, a terminal on the page. Compose `Modifier.shadow` is Android's elevation; iOS would draw this with materials. Since the design-system draft (pm 2026-11-29, branch design/120-ds-draft), in both appearances: the title has no capsule; chrome glyphs and text pills are ink; the ready send is the user's tint (not the fixed #C2410C) with the palette's on-tint arrow; links are one fixed blue (#1A5FD0 / #0099FF); row icons and selected checks are ink; the dark verified green is #5CC78C; the first-run pill is #C2410C | `Theme.LightStyle`, `DesignKit` (`floatingSurface`, `lightChip`, `Composer`, `WhereChip`), `LightGlyphs.kt`; `PaletteContrastTest`, `LiftMeasureTest`, `ComposerPanelTest`, the `*LightSnapshotTest` goldens |
| Keyboard appearance | the keyboard takes the appearance of the app it types into, so the pinned-dark app gets a dark keyboard | the keyboard (IME) is a separate app that follows the system theme and its own theme setting; Android has no API for an app to ask for a dark keyboard. On a light-mode phone the keyboard stays light under the dark app — the user sets the keyboard's own theme to dark (or runs the phone dark). Captures force the AVD's AOSP keyboard dark (`tools/parity_capture_compose.sh`) | none (platform) |
| Edge-to-edge | free | `enableEdgeToEdge()`; every screen consumes status, navigation and keyboard insets itself (`imePadding`). Light and dark take the same path (`SystemBarStyle.auto`). The "light header under the status bar" of the 1.1.2 light mocks was the AVD's, not the app's: once, right after a fresh `avd.sh` boot, the system reported a 74 px status bar while drawing the 136 px cutout bar, and the app padded what it was told; any configuration change (the dark captures' `cmd uimode night yes`) re-lays the bar out. Not reproduced since (2026-11-25) | `DesignKit.GroupedPage`, `ChatScreen` |
| Keyboard | rises with the field; scroll/tap dismisses | same: the composer rises with the keyboard; a tap outside a field or a scroll of the transcript dismisses. `adjustResize` alone does nothing under edge-to-edge on API 35+ | `ChatScreen`, `GroupedPage` |
| Keyboard action key | return = newline | the soft keyboard's action key is **send** (Android chat convention) with sentence capitalization; a hardware return inserts a newline on a multi-line field (Compose behavior, not exercised on the AVD) | `DesignKit.Composer` |
| Sheets | UIKit sheet: floating at rest (8pt side insets, corners concentric with the screen's, ~53pt on the iPhone), edge to edge at the large detent, a 57 x 3.5pt grabber 6pt under the top, medium / large detents, elevated ground (iOS, the where sheet's reference) | the same geometry, the side inset easing to 0 as the sheet rises and the corner the display's own radius less the inset (`RoundedCorner`, Android 12+; 52dp below that, so 44dp at rest — the gap: no display radius to be concentric with on Android 10–11), drawn by `IosSheet` (an anchored-draggable of our own): Material 3's modal bottom sheet has only a fixed 50% half detent and no custom detents, which is why "browse near.ai" fell off the half sheet; the Material look (edge-to-edge, 28dp top corners) is deliberately not used. The header's round buttons nest in that corner (backlog #63, pm 2026-12-14, after the maintainer's "it doesnt look right next to the circle buttons"): `SheetButtons.inset` = the sheet's current corner less 22, from the top and the side alike, so a 44dp disc's centre is the corner arc's centre — worked out per device from the display's radius (22dp below Android 12) and re-laid, not recomposed, as a drag changes the corner; the corner is the same native round rect as before (`SheetButtonInsetTest`). The theme pattern rides with the sheet: UIKit draws a sheet page's `ThemePattern` in the page's own coordinates, so its dots move with a drag; here `IosSheet` provides its frame (`LocalSheetPatternFrame`) and `themePattern` anchors the grid to the sheet's top-left instead of the root, filling the 16dp strip above the page as iOS's safe-area-ignoring ground does (the maintainer via pm 2026-12-09: "Ios actually looks like a sheet is pulled but android doesnt"; `SheetGroundTest`) | `IosSheet`, `ThemeDecor.themePattern` |
| Sheet toolbar | pinned above the sheet's scrolling list | the same: `GroupedPage(header = …)` keeps the bar fixed; only the content scrolls | `GroupedPage` |
| Alert | `.alert` with stacked actions | `AlertFor` — a card with stacked pill actions; Material's dialog wraps three text buttons onto two lines | `AlertFor` |
| UI-test seeding | `--uitesting` + UITEST_SEED_* env, keys from staged host files | the `uitesting` launch extra + `seed_*` extras on a debuggable build armed by the instrumentation runner or a run-as token file (`UiTestSeeding.consumeArm`), keys from files in the app's private dir, including `seed_attestation=degraded` | `UiTestSeeding`, `tools/parity_seed_android.sh` |
| Parity captures | XCUITest `ParityCaptureUITests` drives the simulator by accessibility labels and saves attachments | `ParityCaptureTest` (androidTest) — a Compose UI test in the app process: launches `MainActivity` with the seeding extras per state, drives by semantics (`onNodeWithTag` / text), and saves `UiAutomation.takeScreenshot()` PNGs to the external files dir; `tools/parity_capture_compose.sh` clears, stages keys, runs the class, pulls. | in-process semantics beat a uiautomator tree dump per action: every state in ~4 min, and the harness cannot mis-tap a key into the composer |
| Transcript edges (composer edge v3) | `GlassEdgeFadeView` (the maintainer 2026-12-04, via pm): the transcript runs to the screen's bottom, fully sharp to the panel's top with no band, tint or ground above it; from the panel's middle down (its ramp hidden under the panel) a blur through the margin to the screen's bottom, faint and heavily blurred since the maintainer's "Match" (2026-12-05, via pm, Claude iOS's strip: at most 0.12 of the text's contrast, links included, a 6-8 pt blur, no tint beyond the ground's wash; was a plain 2 pt gaussian keeping at least 0.45); the panel glass (85% fill); the top blurred behind the title bar only, under the ground at 0.8; Reduce Transparency keeps the solid ground, from the panel's top down, the margin hidden | Android 12+ (API 31): a `RenderEffect` blur of the transcript's own graphics layer (`ComposerEdgeHost`), masked by `ChatGlassFade`'s blur weights, at the bottom a 7 dp BlurEffect radius (`MARGIN_BLUR_RADIUS`; HWUI's sigma is 0.57735 x radius + 0.5 px, ~4.2 dp, Claude iOS's measured ~3-4 pt) under the ground's wash at 0.86 rising with the blur weight (`MARGIN_WASH`, a plain gradient: no offscreen pass added; 0.82 until fix/120-composer-bleed, the maintainer 2026-12-09: read as iOS's stills are, `ComposerBleedTest`, the strip kept 0.051-0.056 of the text's contrast against iOS's 0.051), 10 dp at the top (the mock's CSS), the list run on through the navigation bar so text reaches the screen's bottom (its end rule unchanged: the content padding grows by the same). The blur's ramp starts at the middle of a 44 dp panel (`PANEL_RAMP`, iOS's measured band ramp): the Compose host knows the panel's top, not its height, and every panel is taller. The default dark panel is iOS's glass as drawn (`ComposerGlass`, the maintainer 2026-12-04 "the composer is too transparent"): iOS draws Liquid Glass over the system's #1C1C1E at 85%, which blurs its whole backdrop, the ground's dots included; Compose has neither, so the host lays the plain ground under the panel's shape (the dots are the screen's background, under the host) and the panel takes `ComposerGlass.fill` at 85%, the colour that lands on iOS's glass as the maintainer's iPhone renders it over each ground (`ComposerPanelFillTest`: iOS's simulator `iosDarkGlass` moved by `ComposerGlass.DEVICE`, the simulator-to-iPhone step read on sloth dark, within 2/255, no dot through; `ComposerBleedTest` on the AVD: dE76 <= 3 to the iPhone). Until fix/120-composer-fill (the maintainer 2026-12-09, "Composer still shows alot though") the transcript lay under it blurred 18 dp, and a bright line half under the panel's top drew light streaks through the fill's 15%; his iPhone's glass shows none, so no transcript is drawn under the panel. A peeker's part below the panel's top is not drawn (`peekAboveEdge`; the maintainer 2026-12-09, "I can clearly see the moon in the composer blurred but visible"): the panel hides it as iOS's does; the Lift light panel and the poster's composer keep their own surfaces. Android 10-11 (API 29-30) has no `RenderEffect`: the page's ground, whole from the panel's top down and across the panel's rows, easing over the last 12 dp above the panel's bottom to 0.9 in the margin under it, so the margin's text shows faint (0.10 of its contrast, the blurred strip's read since 2026-12-05; it was half, pm 2026-12-04) instead of hidden ( `ChatGlassFade.solidBottomStops`; iOS has no such state, its Reduce Transparency hides the margin), the title bar solid (Material's default bar, the maintainer 2026-11-14, with its ground 8 dp below the round buttons). Reduce Transparency: Android has no such setting; the nearest is High contrast text (`Settings.Secure` `high_text_contrast_enabled`), which draws the same solid ground at every API level with the margin hidden, as iOS's Reduce Transparency (`systemReducesTransparency`; chosen with the port, the maintainer may pick another). Layoutlib (Paparazzi) draws no `RenderEffect`, so its snapshots show the solid ground, at 0.9 in the margin | Compose has no backdrop blur an overlay can sample, so the blurred copy is the transcript's own layer, not what is behind it; the cross-fade of the two over the ramp is iOS's mask alpha. `ChatEdgesTest` (the solid ground, 412/360 dp, light, font 2.0, keyboard up) fails on any transcript pixel inside the title band or beside or under the panel's rows down to where the margin's ease starts; `ChatFadeBandTest`, `ComposerEdgeBandsTest`, `ComposerEdgeBlurTest` (every theme, light and dark, both font scales, keyboard down and up: the band starts at the panel's top, the last line above it), `ComposerEdgeMarginTest` (a rendered model, the JVM draws no blur: text and an underlined link through HWUI's blur and the wash keep at most 0.12 of their contrast, light and dark, and the radius read back off the line is 6-8 dp) and the smoke tour's `composerEdgeSharp` hold the blur |
| Chat title pill (the maintainer 2026-12-05 "Good"; iOS, pm 2026-12-04 variant C "Just copy [Claude iOS]") | The title and its caption in ONE pill (min 44, sides 16, vertical 3, corner 22) of the round buttons' Liquid Glass with the theme's ground at 85% on top; the sticker's edge off inside it (it reads as a halo); Reduce Transparency: the solid ground | `TitlePill` (`NavBar(titlePill = …)`): the glass is the round buttons' own fill (`chromeBackground`: dark's secondary background, Lift's surface), opaque, the ground at 85% over it; the SOLID edge mode (API 29-30, the high-contrast stand-in) takes the solid ground. 2 dp above and below, not 3: Android's two lines are 40 dp (iOS 30 pt), 3 dp would make the pill 46 dp and the title block 2 dp taller than the round buttons it sits between (and its measured height is what the list's padding and the edge bands read) | Compose has no backdrop glass, so the transcript never shows through the pill; the contrast iOS measures in pixels over the chat is here the colour arithmetic (`TitlePillTest`: title, word-art colours and caption at 4.5:1 on the pill in every theme, light and dark, glass and solid). Light titles of nap cat, pond and slow sloth are designtokens 0.2.6's (3B5C0E, 046132, 01604E). `TitlePillSnapshotTest` holds it per theme |
| Chat title edge (the maintainer 2026-12-05 "Good"; iOS, replacing the earlier "top blur behind the bar only") | iOS 26's soft scroll-edge effect (`topEdgeEffect = .soft`): a progressive blur that is strongest at the top and runs out to nothing ~46-50 pt below the pills, under a faint dim; no smeared row and no cut line; matches Claude iOS's top row by row (behind the pills ink 0.11 / sharpness 0.24, line 1 0.35 / 0.34, line 2 0.50 / 0.87, line 3 0.44 / 0.99). Below iOS 26 and under Reduce Transparency: the older band, kept | `TitleEdgeBands` (TitleEdge.kt): a BLENDED blur (fix/120-title-edge-rect, the maintainer 2026-12-06: the stepped bands cut the line under the pills in half and, with `TileMode.Clamp`, drew a hard-edged rectangle): copies of the transcript blurred at 4.5, 1.1 and 0.5 dp and the sharp picture, every row a mix of two neighbours with weights adding to 1 over 12-14 dp ramps, added up (`BlendMode.Plus`) in one group layer; every bound of it a whole row (fix/120-title-blur-image, the maintainer 2026-12-08: a mask starting a fraction into a row left that row unmasked, a one-row line across a photo under the pills); each copy takes its weights before its blur (`TileMode.Decal`), and the transcript fades in over 16 dp (quadratic) from the host's top (the status bar's foot, where Android's text ends). Sharp by 30 dp below the pills (the maintainer via pm 2026-12-06: "like [Claude iOS]'s", sharp by 45), the ground's dim 10-30% gone at 28 dp. SOLID (API 29-30, high-contrast): no blur, the title bar's ground runs out over 10 dp (`titleRunOut`) | Compose has no variable-radius blur and no backdrop blur. The render thread's cost scales with the NUMBER of offscreen passes, not their pixels (the composer edge's 6 passes cost ~4 ms a frame; half- and quarter-resolution blurs gave nothing), so the edge is 4 passes: 3 blurred copies and the group. `TitleEdgeProfileTest` ports iOS's `profile.py` / `lines.py` and holds a model of the bands (the JVM draws no `RenderEffect`) to iOS's `profile.csv` within 0.08 ink / 0.12 sharpness; `tools/title_edge_profile.py` is the same script for a screenshot of the device |
| Jump to the latest message | not yet (1.1.2: iOS ports it from this commit; it owns its motion, sizes in pt and its own material) | Android leads this visible change (the maintainer 2026-11-20, trial; picked variant B 2026-11-26): a round chevron button 8dp above the composer panel, its right edge on the send button's (the maintainer picked right-aligned 2026-11-28), shown past one screen from the end and hidden back within 50dp of it (the follow's own re-attach threshold). The Android parts: the disc is 44dp growing 12dp per font-scale step to 56dp at 2.0 inside a touch target of at least 48dp (Android's minimum; iOS's is 44pt); light draws it on the composer's `floatingSurface` (Compose elevation, no material), dark on a raised #3A3A3C fill with a 1dp #636366 edge; it floats over the transcript with no band behind it (the maintainer 2026-11-28: the text runs on around it), legible by its own solid surface, as Compose has no backdrop blur an overlay can sample (iOS draws glass over a plate); the tap is `animateScrollToItem` onto the slack spacer, which for a far target moves most of the way at once and animates the last stretch (M3 fade and scale, 200/150 ms, for the button) | `JumpToLatest.kt`, `ChatScreen`; `JumpToLatestTest`, `JumpToLatestScreenTest`, the `JumpToLatest*SnapshotTest` goldens |
| Jump characters and the quick theme switch (1.2.0) | not yet (iOS ports from this commit and settles its own motion) | Android leads (via pm 2026-11-30): every theme's character (`ThemeSpec.jump`) stands at the composer's top corner and is the jump to latest when it would show (variant A's badge cue); a tap jumps and plays the theme's reaction (≤600 ms, `MotionSpecs.reaction`; none under Reduce Motion); a long press (260 ms) opens the theme row (the maintainer's pick, the row picker v3, 2026-12-03: `ThemeRow.kt`; every theme's character pops up from behind the composer in seven equal slots along its top edge at its seat depth, a wave from the finger; the slot nearest the finger hops with its name, the neighbours lean, past a 10dp slop the chat re-themes live through a 0.2 s ease-in-out crossfade of ONE picture of the app taken at each re-theme (iOS snapshots the transcript; Compose has no per-view snapshot, so the app under the row is pictured, and the app is drawn into the picture's layer only for that frame), the end of a chat at its end kept in place as a theme's face reflows the rows, a `SegmentTick` haptic per change and no other (none on the open or the lift, as iOS); the lift keeps it with a drawn pop, a double hop, sparkles (the glyphs ✦ ♥ ✦ ✧ ♥ in the pick's accent) and a hop home; a lift on the start cancels); Reduce Motion fades only; TalkBack has "next theme" / "previous theme" (DRAFT words). Android's parts: the 48dp touch target round a character that may draw smaller; Compose haptics; the live region that announces a switch | `JumpCharacter.kt`, `ThemeRow.kt`, `ThemeEngine.kt`; `JumpCharacterLogicTest`, `JumpCharacterTest`, `ThemeRowGeometryTest`, `ThemeRowTest`, `ThemeRowFitTest`, `ThemeRowSweepTest`, `ThemeRowSnapshotTest` |
| The end grows after the turn (the developer card) | the card is a trailing subview counted in `contentSize`; the same bug is open there ("second send stops short at the debug card") | a lazy list has no content size to watch, and the follow's pin runs on the reply's text and the turn's flags, resting ~1 s after the turn. So a reader at the end stays there when the last row (the reply with the card under it) grows under an unchanged room after that, back on the true end for a reader within the follow's 50 dp band (iOS); never while a reply streams, against a glide, a finger or a fling, for an interrupted or held reader, or for one scrolled up (the maintainer on the Pixel, line/112 c3b860db: on near.ai the title request's row lands on the card seconds after the reply). It shrinks too: developer mode turned off after the turn takes the card out of the row and the list clamps to its own end, past the row by its item gap and the slack, so the reader at the end is put back on the row's bottom, never further back than that trailing room (backlog #59, iOS's "big gap where the card used to be", the maintainer 2026-12-13) | `TranscriptEndGrowth` (TranscriptFollow.kt), `ChatScreen`; `TranscriptEndGrowthTest`, `FollowDebugCardTest`, `DeveloperCardToggleTest`, `ProofClipsTest#followDebugCard` |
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
| Launcher icon | the moon on black, light/dark/tinted variants | the same moon as an adaptive icon (foreground disc in the safe zone, black background) with a **monochrome** layer for Android 13+ themed icons; legacy 48dp PNGs for API < 26 | `res/mipmap-*` |
| Splash | LaunchScreen | the Android 12+ system splash: the launcher icon on the window ground, which is black in every system theme since the app is pinned dark (no `values-night`) | `res/values*/themes.xml`, `res/values/colors.xml` |
| Share / clipboard | share sheet; pasteboard | the attestation report goes through Android's chooser; sensitive copies clear after 120 s, as on iOS | `MainActivity`, `Clipboard.kt` |
| Share to teemoon | a share extension writes the items to the App Group; teemoon opens a new chat with them as a draft when it next becomes active (iOS cannot open its app from a share extension) | the share sheet opens teemoon itself (`ACTION_SEND` / `SEND_MULTIPLE`, cold start and `onNewIntent`): a new chat on the last-used place, the photos in the strip through the picker's intake (the isolated decoder, metadata stripped, 20 MB and 10 photos), text or a link in the field with the caret after it and the keyboard up; never sent. The maintainer 2026-11-14, as other chat apps do it, in 1.1.0 on both apps. A single near.ai `.json` is still the import. A photo stream is read only from another app's `content:` provider: a `file:` URI or teemoon's own authority is the couldn't-read tile, never opened (1.1.1 audit B9, `PickedImages.sharedStream`) | `imaging/ShareIn`, `MainActivity.receiveShare` |
| Image paste (IMAGES.md §4c) | the field pastes, then the composer reads the change back: an inserted span that is one URL, an image item on the pasteboard → the URL comes back out and the item's image attaches | the paste is decided BEFORE anything goes in: the field's `contentReceiver` sees the clip's items (URI and text each), the image items go to the composer and the whole clip is consumed, so no string reaches the field (the maintainer 2026-11-09, like Messages; iOS still keeps a text-only item's URL until its 1.1.0 change). A clip naming no image type and holding no text is read too, its bytes deciding (an image or the note, never a silent paste). The same cases hold; typing, autocorrect, suggestions and dictation never reach the receiver, so they can't read the clipboard. An image item is a URI that is not `http(s):` or `data:` (a ClipData item has no type of its own; the clip's types name image) | `ComposerPaste`, `DesignKit.Composer` |
| Keyboard stickers (IMAGES.md §4d) | a Genmoji, memoji or sticker from the keyboard becomes its own text description, as plain text where it was typed; no glyph or attachment reaches the draft (spec 2be015a2) | a keyboard's sticker, Emoji Kitchen, Bitmoji or GIF arrives through `commitContent` as a content URI, the same route as Gboard's copied-photo chip, so it attaches as an image (a GIF as its first frame) through the paste rule above; on a model that can't see images it takes the can't-see route. Android hands no description with it (only a label the keyboard chooses), and the route can't tell a sticker from a photo, so text in its place would drop real photos too. The gap is accepted (the maintainer 2026-11-11, via pm); Gboard is checked on the Pixel at the end | `DesignKit.Composer` |
| Thumbnail motion (IMAGES.md §4d) | a new composer thumbnail grows from 0.6 with a spring while it fades in; a removed one fades and its slot closes; Reduce Motion: fade only | the same motion (a keyed `LazyRow`'s item animation plus the grow), but Android has no "reduce motion" with a fade left: "remove animations" (animator scale 0) makes Compose's animations instant, the fade included | `DesignKit.Composer` |
| Typography | SF, rounded / width variants | Roboto; the scale is matched. "rounded" falls back to the sans; width is drawn on the system's Roboto Flex (`/system/fonts`, its `wdth` axis), standard design only as on iOS; on API < 33, which has no Roboto Flex, it reads as standard | `Theme.kt` |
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

- **Intel collateral and NVIDIA's key set on disk** (backlog #52 part 2, iOS `PublicAttestationCache.swift` (iOS v1.2.1)).
  The same two JSON files with the same fields, digest and version 1, in `noBackupFilesDir` (iOS: Application Support,
  excluded from backup), written tmp + rename as `LiveCatalogStore` writes (iOS: `ProtectedFile`, `.atomic`). The
  monotonic clock is `SystemClock.elapsedRealtime()`, which counts deep sleep (iOS: `CLOCK_MONOTONIC`); the boot is
  `Settings.Global.BOOT_COUNT`, else `/proc/sys/kernel/random/boot_id` (iOS: `kern.bootsessionuuid`, else
  `kern.boottime`). Doubles are written by kotlinx.serialization, so the bytes differ from iOS's; the files never leave
  the device, so nothing reads both. `AppState` owns the instance (iOS: `.app` statics).

- **The key check on save warns on a 402, and says when it didn't check** (#66, onboarding map 2026-12-14, Android-first;
  `AddEditProviderModel.saveChecked`, `KeySaveCheckTest`). Through 1.2.0 a 402 (no credit) counted as an accepted key, silently; 1.2.1
  saves it and warns that messages will fail until credit is added (`KeySaveCopy.NO_CREDIT_TITLE` "key saved, no
  credit" / `NO_CREDIT` "this account is out of credit, so messages will fail until you add credit with the provider.",
  both final wording) on every check that sees one:
  `/models`, OpenRouter's `/auth/key`, near.ai's attestation report. NVIDIA (whose `/models` passes any key) and Brave
  Answers (whose only check is a paid search) still make no call at save, but now show the "key saved, not checked"
  alert instead of saving silently, unless the user's own "test connection" just passed that Brave key.

- **No on-device download starts without room for it** (#68, Android-first; `LocalModelDownloader.spaceShortfall`,
  `LocalModelSpaceCheckTest`). Before a model download starts, the bytes still to fetch (size less any `.part`) plus
  500 MB of headroom are checked against `File.usableSpace`; too little records the refusal on the Where row
  (`LocalDownloadCopy.notEnoughSpace`, final wording), moves no bytes, and `AppState.startAndSelect` neither selects
  the model nor closes the sheet. iOS followed with its own check (`DownloadSpaceCheck`); the sentence is the same on both.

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

iOS (pm and the maintainer, 2026-10-30): the download-time label and the start-here hero compare the phone's RAM in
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

Android's headroom (pm 2026-10-30, within the maintainer's "Yes" to fixing the false warnings): at or above the model's floor
the gate asks the FILE SIZE alone (`LocalMemory.androidHeadroomMB` is 0); below it, file size + 512. With 512, availMem
at launch (2645 MB on the 8a, 2539 on the 6a) was under the 2980 MB need, so a warm-up in the first seconds declined on
phones that run the model; at 2468 both pass. And the gate looks twice (`LoadMemoryGate`): still short, it waits ~2 s
for the system to trim caches and reads again before declining with the second figure. iOS keeps + 512 against its
per-process budget, which has no launch-time dip. The peak's plumbing into the gate
(LocalRef) lands with the first measured Android peak; until then every model's peak is null on both platforms and the
gate asks file size + 512, as iOS does.

## Two Docker Hub hosts, for near.ai verification only

`auth.docker.io` and `registry-1.docker.io` joined the host list on 2026-10-30 (the maintainer, via pm; the same hosts as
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

## Opening an export

A near.ai export opened from Files ("open with") or shared to teemoon reaches the app as an `ACTION_VIEW` or
`ACTION_SEND` intent (pm 2026-10-30, import redesign (f)); iOS gets the same file through its document types. The
filters take `application/json` over `content:` only: no octet-stream (the picker's fallback, not an intent's), no
`file:`, no `BROWSABLE`, so no web link opens teemoon. `MainActivity.receiveExport` copies the file into
`cache/import-incoming/` on arrival, because a content URI's read grant ends with the activity that received it, and a
copy that fails reaches the import as a read that throws, so the "can't open" alert says so. An arrival opens the import
page (iOS NearImportView, cdea210c) at its confirm: the dry run reads the file and writes nothing, and nothing is
imported until "import" is tapped (pm 2026-11-01). One import at a time, as iOS's `onOpenURL` (`guard !isBusy`): a file
arriving while one is checked or imported is dropped (`IncomingExport.receive`), and each arrival has its own copy, so
the dropped one never deletes the file the running import reads again to write. The copy stops at half the free space
less a 256 MiB reserve (1.1.1 audit B10; `IncomingExport.stagingCap`): the spec sets no cap on the file, so the disk is
the cap, and an over-cap stream is deleted and reaches the import as a read that throws.
`IncomingExportTest` (JVM) and `IncomingExportColdStartTest` (device: view, share, and what resolves) hold it.

The import page's file card (Safari style, pm 2026-11-01) names the file, its size and its date as the file's provider
reports them: `ImportFileInfo.of` asks `OpenableColumns` for the name and size and `DocumentsContract`'s
`COLUMN_LAST_MODIFIED` for the date, which only a documents provider (the picker's) gives. An arrival is asked on
receipt, while the grant holds, since the cached copy's own name is teemoon's. A part the provider doesn't give is left
off the card; a provider that refuses the query never fails the import. iOS reads the same from the URL's resource values.

After an import that wrote chats, closing the page ("done", "show chats" or back) asks whether to delete the export, never over "import finished" (iOS, pm 2026-11-01; v9). iOS asks the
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
name they left it as "ki…" at 200% (pm 2026-11-04 found the same squeeze on iOS at AX5).

**Trust scope's guest-OS suffix on its own line** (near-trust-scope, 2026-11-06). iOS appends " · in the quote ✓" to the
guest OS's os_image value pill; Android's ValuePill is one line and ellipsizes a long value, which cut the suffix off, so
the words ("in the quote ✓") are drawn as a line under the pill. Same words, same condition (BootLogReplay.Matches).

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
ClipData of the FileProvider URI, `ImageClip`), "save" (MediaStore to Pictures/teemoon, no storage permission at minSdk
29, `ImageSave`; a brief "saved to photos" toast when the gallery took it) and "share", each with its Material icon
leading (content_copy, download, share), with the platform's long-press haptic (`ImageMenu`, `ImageContextMenu`). Share
is the plain system sheet, nothing added (`ImageShare`): the maintainer 2026-11-12, "copy and share dont belong in the
share view", which replaced e0735cfb's copy and save inside the sheet. The viewer's bar is iOS's: done, and one share icon (`ViewerBar`). The double tap (1× ↔ 2.5×)
and the 1×–6× pinch are iOS's own (`ViewerZoom`). Opening differs, a known gap owed in 1.1.1: iOS's viewer zooms out of the tapped thumbnail, Android's opens as a plain dialog over the chat; the shared-element open (motion-pass item 7 part 2) touches the back gesture, the system bars, TalkBack, the long-press menu and the viewer's goldens, and the maintainer put it in 1.1.1 on 2026-11-14 ("Yes yes", answering that recommendation). 1.1.0 ships the animated double tap only.

**The import page's bottom button over the navigation bar** (teemoon-ios a919ff53, S26). iOS stands the button's bottom
34pt above the screen's edge — its home-indicator inset. Android keeps the 34 dp where the gesture bar is shorter, and
over a taller three-button bar the button stands on the bar instead (`ImportLayout.bottomGap`); the 30 dp sides, the
54 dp pill and the 1.5 dp tile outlines are iOS's.

**The one-panel composer** (iOS design notes (not published), composer panel; the maintainer 2026-11-12, "One panel, in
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

## The appearance mode, and the launch frame below API 33

Settings → appearance → mode is automatic / dark / light (the maintainer 2026-10-30, "Your rec"), stored under iOS's key and values (`appColorScheme`; iOS, reverted there for 1.1.0). Android leads it in 1.1.2 and iOS ports from this commit. Automatic follows the phone; dark and light override it for everything Compose draws and the system bars (`resolvesDark`).

Upgrades keep dark: an install that ran teemoon before keeps dark after the update until the mode is changed; a new install takes automatic. The history is `numberOfVisits` (written on every launch since 1.0.0), read once before this launch counts (`AppSettings.recordLaunch` → `settleAppearanceDefault`), and the answer is written so it never flips; a stored mode is never touched. iOS asks `systemPromptVersion` the same question; Android cannot, because `AppSettings`' init writes that key before any launch code runs.

The launch frame: before Compose draws, only the theme does. Automatic reads `values` / `values-night` (`@color/window`: Lift's #F1F2F4, or black). A picked mode is handed to the system with `SplashScreen.setSplashScreenTheme` (API 33+, `Theme.Teemoon.Dark` / `.Light`), which styles the NEXT start's splash and window ground; iOS has no such step because its window override applies before the first frame. On API 29–32 the system theme decides the first frame, so a phone set to light with teemoon set to dark shows a light launch frame for a moment there, and the reverse.

What the framework draws itself (the text selection toolbar, Toast, autofill) follows the system theme, not the mode: the mode overrides Compose and the bars only. iOS sets the override on its windows, so its UIKit parts follow the mode. Android's equivalent (`UiModeManager.setApplicationNightMode`, API 31+) reconfigures the activity and is not used yet.

**The gateway pin** (teemoon-ios dad52376, on iOS release/1.1.1 only; on Android from 549e6415, brought to 1.2.0). iOS pinned the chat connection in a URLSession challenge
delegate (system trust first, then leaf SPKI ∈ pin). OkHttp's `CertificatePinner` cannot say "the key the attestation just
named, after the system's trust, counting refusals", so Android applies the same `GatewayPin.decide` in a NETWORK
interceptor (`GatewayPin.Session.guard`): OkHttp's own CA and hostname validation has already passed when it runs
(a chain the system refuses never reaches it), and it runs before a byte of the request is written. The pinned client has
its own connection pool (a refused connection is evicted), follows no redirect, and does not retry a failed connection (a
retry would knock again and count the refusal twice). No trust manager is replaced; CA validation stays on. The gateway
leg's own capture (`OkHttpAttestation.getCapturingPeer`, the `CapturingHttp` capability) reads the leaf SPKI in a network
interceptor on a fresh pool the same way, and is cancelled with its caller like every other attestation GET. From 1.2.0 (iOS) `/signature/{id}` rides the pinned client too, and the pin is layered over whatever base
client the transport was given (a test's included): the pinned client is rebuilt per base, keeps the pin's own pool, and counts
the requests handed to it (`requestsOnPin`, Android-only, the tests' observable).

**What the gateway pin does not cover** (1.2.0 whole review, area 1, the seal and send path; relayed 2026-12-09). The pin covers the chat request, its tool rounds, the effort-refusal resend, the title request and the reply-signature fetch, and only when the attestation record's gateway binding is `Bound` (`inference/OpenAiTransport.kt:114`, `:149`, `:302`, `:482`; `confidential/GatewayTLS.kt:188-194`). Nine other requests carry the near.ai API key (`Authorization: Bearer <key>`) to a near.ai host under the system's certificate and hostname checks alone, with no pin:

1. The gateway attestation leg, the request the pin is learned from, to the setup's base (`confidential/AttestationService.kt:446`, on its own capturing client, `:117-123`).
2. The model attestation leg through the gateway, to the setup's base (`AttestationService.kt:487` → `:507`).
3. The model attestation leg on the model's direct host: `<slug>.completions.near.ai` from the endpoint directory, or up to three slugs derived from the model id when the directory has none (`AttestationService.kt:486` → `:507`; hosts `:494-495`, `:617-626`).
4. The direct host's report (GPU evidence, action log), to that same direct host (`AttestationService.kt:567`).
5. The enclave list (`x-no-aliasing`, 4 MB cap), to the setup's base (`AttestationService.kt:410`).
6. The reply-signature fetch when the record has no bound gateway, to the setup's base (`OpenAiTransport.kt:476-482`, on the unpinned `sendClient`, `:149`).
7. The chat request after "send anyway" on the no-gateway-evidence ask, to the setup's base (`OpenAiTransport.kt:302`). The title request goes out only under policy ALLOW, so after that ask only the chat request does (`app/ChatTitleRequest.kt:45`).
8. The save-time key check, to the near.ai base typed in the add/edit form (`providers/AddEditProviderModel.kt:463`, URL built at `:534-538`).
9. The model list when a key is held, to `cloud-api.near.ai` (`providers/NearAIModelCatalog.kt:374`, via `providers/ModelCatalog.kt:386-387`).

Every one of these goes to a near.ai host: the endpoint directory accepts only an https near.ai host with no port, path or query (`providers/EndpointDirectory.kt:149-158`), and a redirect to another host drops the key headers (`providers/TeemoonHttp.kt:41-49`, `:63-64`). So the key does not reach an unintended host. The limit is that the pin's protection of the key is partial: an interceptor holding a system-trusted certificate, which the pin would stop on the chat request, receives the same key on the attestation requests that come before it. The expert trust screen's limit row says so (`app/TrustPresentation.kt:180`, `:215`). iOS lists eight such requests; this list counts row 7 separately, and row 3 includes the derived hosts.

## Themes (1.2.0): bundled fonts, Latin subsets, the animator scale

- Theme fonts are res/font files (OFL, from github.com/google/fonts; licences and sha256s in
  app/src/main/assets/licenses/fonts). Mochiy Pop One and M PLUS Rounded 1c are subset to Latin; other scripts fall back
  to the system font through Android's font fallback chain. iOS bundles its own copies.
- The transcript chips draw their label in the theme's body face; iOS's `GenerationActivityChipView` sets `.font(.caption)`,
  the system face. Both bundled faces centre U+2026 the Japanese way (three dots at mid-height), so in them the chip draws
  "…" as three of the face's own periods, on the baseline as iOS's are, while its semantics keep "…"
  (`ThemeFonts.drawnEllipsis`, the maintainer 2026-12-09 "not at period height"; `ChipEllipsisBaselineTest` measures the ink).
- The themes kept for later (the maintainer 2026-12-02, private notes: blue, mono, the coconut can with its hidden theme art,
  little bao, momo, onigiri, boba; and cloud sheep, 2026-12-03) were left out of the store build by a build property
  (`-Pteemoon.laterThemes`) until 2026-12-09, when they were deleted (the maintainer: "Delete them"; the tag `archive/hidden-themes`
  holds them). A saved one still reads through `ThemeMigration.hidden` (Themes.kt; iOS `ThemeMigration.hidden`), which
  keeps their stored ids as strings (HiddenThemeMigrationTest).
- The mascot is a VectorDrawable (res/drawable/mascot_mochi.xml); its bob stops when the system animator duration scale
  is 0 (Android's "remove animations"), iOS's Reduce Motion counterpart.

## Generated chat titles (1.2.0): where Android does it its own way

iOS ChatViewModel owns the title request and the write; iOS is the behaviour, and these are the places Android's shape differs (the behaviour does not). An on-device chat gets no title in 1.2.0 on either app (the maintainer, in pm and ios, 2026-12-10: "No on-device titles in 1.2.0 … Both apps, for parity"): `requestTitleIfDue` returns for a local place before anything is built. A title run on the shared engine cost the chat's next turn (+26% turn end on a return, Pixel 10 Pro), and the aside conversation that avoided it leaked on the iPhone; that design is parked for 1.2.1 on fix/121-ondevice-title-queue (d2549824).

- **One title per chat, from the chat's own place.** `ChatViewModel.requestTitleIfDue` runs after the reply is saved. It re-reads the send policy (`ownsTurn`, `sendPolicy == ALLOW`, `!sendPending`), takes a fresh `currentTeeContext()` for an attested place (no peer, no title; never unsealed) and builds the transport for the place that took the turn, never the one selected now. It never calls the session's `prepareTurn`, `finishTurn` or `abandonTurn`: a title is not a message.
- **The write is a compare-and-set** (`ChatDao.setTitleIf`): `ChatTitleWrite.apply` reads the row, and the update names the title and source it read, so a rename between the read and the write wins as well as one before the read.
- **The send stores no title.** Until 1.2.0 `ChatViewModel.send` wrote the first line (60 characters) through `titleFromFirstMessage`; iOS derives it at display (`ThreadListTitle`, 1ba8d236), and a stored title with no source reads as imported to the generated-title rules, so no new chat could have been titled. `titleFromFirstMessage` stays for the UI-test seeds only. Chats written before keep their stored title and source: they read as imported and are never retitled (no backfill, no migration).
- **Search matches the title the row shows.** iOS 1.1.2's `ChatListTitleSearch` is given the stored title only, so a never-renamed chat's first words are found there by the message index, not as a title. Android's approved search (chat-search-titles, 2026-11-06) found them as a title, in bold and first, so `ChatListTitleSearch.searchTitle` stands the first line (60 characters, what the send used to store) in for a missing stored title and what a search finds does not change (the maintainer via pm, 2026-11-30).
- **How Android would measure iOS's `LiteRTReuseLiveTests.secondTurnAfterATitleRun`** (d4dec68c; not built, not paid): on the Pixel, from the screen, the first-token time of a chat's second turn with a title run between the first reply and the second turn, against the same with none (`ondevice` engine timings on the card, alternating runs, medians within ±5%, as `release-gate-no-slower`). The rule that makes the number moot is the hold in `PendingLocalTitle`.


## The status-bar strip above a chat (1.2.0)

- **The transcript stops below the status bar** (`ChatScreen.kt`, `statusBarsPadding()`; TitleEdge.kt documents it). iOS lets blurred transcript text scroll under its status bar; Android keeps the strip padded and empty, the usual Material look. The maintainer's decision, 2026-12-07 in pm: keep it as is. The title-edge blur below the strip still matches iOS (line 1 under the pills within ±0.1 of iOS's sharpness, fix/120-title-edge-match-ios).

## Corners on scrolling surfaces: Android's circular round rect (1.2.0)

- **Sheets, cards, grouped rows, menus, alerts and list rows use Android's native circular rounded corner (`RoundedCornerShape`, `Path.addRoundRect`), not iOS's continuous corner (`ContinuousCornerShape`), at the same radii.** HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; an arbitrary path clip, fill or shadow is drawn the slow way, and on the Pixel the continuous corners cost about 4–5 ms of COMMAND_ISSUE a frame while a sheet or list scrolls (private notes). The maintainer's decision, 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown".
- Surfaces on the circle: the IosSheet clip and ground (and so every sheet's theme pattern), the chat receding under an open sheet (MainActivity), `themeCorners` (cards, grouped rows, menus, alerts, InsetGroup and the model browser's rows through it), the chats-list rows (clip, Lift shadow, hairline, theme outline), and the trust ladder's card borders that sit on a `themeCorners` clip.
- Surfaces still continuous (not in a scrolling list, or not measured to cost): the composer panel and its edge blur, message bubbles, images, the title pill, tiles, code blocks, panels and small chips. SheetCornerProfileTest and ElementCornerProfileTest record the sheet and card cases as this exception.

## A stream draws once per network read (1.2.1, backlog #51)

- **`OpenAiTransport` hands the transcript one text write per network read, not one per delta.** The write waits until the socket's buffer holds no further complete line, the moment the next read would wait on the network. Every exit flushes it: the end, a stop, or a failure.
- Why: on Android each write is a `StateFlow` update collected on the main thread, and a recomposition. The plain path wrote a burst's deltas microseconds apart, so the collector conflated them. The sealed near.ai path opens each frame first (hex, HKDF, XChaCha20-Poly1305, two JSON parses), so the same burst reached the main thread once per delta. The maintainer: "when using near on teemoon, the scrolling isn't smooth ... it doesn't seem to happen with other providers".
- iOS draws on the main actor from the stream's own task and has no conflating collector, so it has nothing to change. The text, its order, the stream's end and every trust and send path are unchanged. Pinned by `SealedStreamCadenceTest` (`:inference`).

## The re-verify values (backlog #10 part 2, iOS): where Android does it its own way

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
untraceable path then counts every running revision's page, as iOS does. No file is fetched for an unbound log, so a whole file is one
row with service "" and Android's sources are iOS's or a superset. Still different from iOS, on purpose: the sheet lists no running row
for an unbound log, and a running file that doesn't hash to an unbound log's pin is not a hard break here (the gate reads `composeFiles`).
While Intel's verdict on the manager quote is awaited (`NotBound(CHECKING)`, something in flight) the trace reads `Pending`, where iOS says
untraceable at once; it is transient and ends with the DCAP pass (TLA_MAPPING, "Chat path and the audit row").
