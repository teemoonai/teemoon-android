# teemoon-android — the map

One page per module: what it owns, the spine a change travels along, the
names that mislead, and what guards it. Read this before `grep`. Each file
names the teemoon-ios source it ports in a `// ports:` header, and `ports.json`
is the same map as data.

The app module is tested by user flows (`app/src/sharedTest`, `*JourneysTest`) plus the tests of trust, saved data and
what is sent. The screen and layout tests were removed on 2026-12-31: a test named below that is not in the tree is in the
git history, and the behaviour it describes is held by a flow or by nothing.

## Modules

```
app ──────────┬── chat          Room store, FTS search, title rules (ai.teemoon.chat, .chat.search; uses inference's ThinkingContentParser)
              ├── providers     places, keys, catalogues, config  (ai.teemoon.providers)
              ├── inference ─┬─ confidential  attestation, E2EE, trust verdicts
              │             └─ providers      (TeemoonHttp: every client carries the cleartext gate)
              └── ondevice ─── inference      the LiteRT-LM binding
conformance                     vendored byte fixtures from iOS; test-only, not editable here
```

Every module is one flat package. File names are keys in `ports.json`, so
renaming or moving a file costs a map edit; prefer moving a body between
existing files. The reason for a behavior lives in a name, a type or a test,
not in a comment: a port brings the test that holds it.

Conventions that hold everywhere: Kotlin warnings are errors (root
`build.gradle.kts`); user-visible strings are lowercase; trust copy is data
(the UI renders `TrustVerdict` / `AttestationSummary`, never composes a trust
sentence); `fallbackToDestructiveMigration()` is forbidden.

## app — the wiring layer

Layering rule: a **pure object** (testable on the JVM: `TrustPresentation`,
`ChatCards.ErrorCardText`, `WhereGetPolicy` …) feeds a **composable**, and
`MainActivity.Root` is the one place that **wires** state holders to screens.
A new value goes in the pure object first, with a test; the composable lays
it out; `Root` passes it. Historically the bugs lived in `Root`, not in the
policy it wires, so the behavior ledger (`tools/behavior_ledger.py`) pins
call sites there.

Routes (`MainActivity.kt`, `sealed interface Route`) and how they present:

| level | routes | presented as |
|---|---|---|
| 0 | `Chat` | the ground |
| 1 | `Threads`, `Where`, `Settings`, `Trust` | sheet A over the chat |
| 2 | `Browse`, `Download`, settings sub-pages, `PlacesHub` | sheet B over sheet A (`Browse`, `Download`, `NearImport`), or a push inside the sheet |
| 3, 4, 5 | `PlacesManage`, `CloudKeyPicker`, `AddKeys` | pushes; the level decides the slide direction |
| 6 | `AddPlace`, `EditPlace` | a push inside whatever sheet is up; the sheet itself when the chat asked |

One sheet at a time (both platforms): adding or editing a place, a key or a server never opens a
second sheet. `Root.openForm(form, from)` is the one way to a form and records who asked; `FormOpener` holds the rest: back goes to that
page, `afterAdding` says where a new setup's save ends, `surface` gives the form its opener's presentation at expanded width. The form
raises the sheet to full height and the page under it finds the sheet where it left it (`IosSheet`, `RaisedFrom`; from the settings
sheet as from the where sheet, and a form the chat opened rises as the sheet itself). Let go, a sheet ends at a resting height or closed: only a
finger moves it (`SheetGrip`; Compose marks a focused field's own scroll as user input), its position is a share of the screen, so a turn keeps it, and
a sheet sent to a height is not `SheetLeaving`: `motion/SheetReleaseTest`, on a device `LeaveFormMidSlideTest`. Guards:
`FormOpenerTest` (every entry point), `motion/FormInOneSheetTest`, `motion/EditedServerKeyCopyTest` (a saved server's key is copied from its form).

`sheetA` / `sheetB` are derived from the route in `Root`; the chat under a
sheet is hidden from accessibility, as UIKit's presentation does.

At expanded width (≥ 840 dp; A2) `DuoLayout.presentation` changes how level 1
presents: the chats list is a sidebar beside the chat (`DuoPanes`, ListDetailPaneScaffold;
`Route.Threads` redirects to the chat with the sidebar unfolded), V2: `Where` and `Trust`
share the trailing inspector beside the chat (`DuoSurfaces.kt`; forms stay sheets over it), browse models is a popover off
the chip (`WherePopover`), settings and its pages two columns, attach a card above "+"; the rest stay sheets. The fold is `SidebarFold`, saved; back from the chat is the activity's.
Below 840 dp every function answers today's value (`DuoLayoutTest`).

File → screen (the names that mislead):

| file | holds |
|---|---|
| `SettingsScreen.kt` | the **Where** sheet (`WhereSheet` composable, `WhereRowView`). Not settings. |
| `AppSettingsScreens.kt` | the real settings pages (appearance, chats, search, credits); the root's foot is the version line (`VersionLine.kt`, "teemoon 1.3.0" and the build number in a store build; "teemoon 1.3.0 beta", the date and the commit on debug and dev builds, the sha from `BuildConfig.DEV_SHA` (null in release) and the date, in the phone's zone and 12/24 h, from `DevBuildStamp` (the dev app's `DEV_BUILD_TIME`; src/buildStampOff elsewhere, so a debug build on the AVD reads no date); long press copies the same string) |
| `PlacesKeysScreens.kt` | places hub, manage, cloud-key picker |
| `TrustScreen.kt`, `TrustLadderViews.kt`, `TrustPresentation.kt` | the trust sheet: presentation (pure) → screen |
| `ExpertPresentation.kt`, `ExpertViews.kt` | 1.1.2 (Android leads): the expert rung after the mock (near.ai's checks, who can read your message, incidents, details), the incident card (3A), the chats list's exposure capsule, the transcript's exposure divider; `TrustUi112Layout` holds the picked gaps |
| `ChatFilterBar.kt` | 1.2.0 (Android leads): the chats list's filters over `ChatFilter` (chat module): the top bar's filter button, its menu, the active filter as a token in search (it replaced 4A's chips); `ChatsListEntry` is how the incident sheet and the expert row open the list filtered |
| `ChatDeletion.kt` | 1.3.0 (android leads): the chats list's single delete. The row leaves on the tap (`hidden`, drawn through `shown`); the store delete runs on IO; a failed delete brings the row back with an alert (`failed`). App-level in `AppState.chatDeletion`. Guarded by `ChatDeleteLatencyTest` (Robolectric, the shipped Room store) |
| `IncidentCardDismissal.kt` | (iOS): the X on the trust sheet's incident card. A prefs key `incidentCardDismissed.<page>|<revision>` (revision: `updated`, else status, window end, FNV-1a-64 of the summary); the root (`MainActivity`) hands `TrustScreen` the strongest everyday notice not dismissed. The snapshot, locks, tint, verdicts, the one-time sheet and the send gate never read it (`IncidentCardDismissalTest`'s scan) |
| `IncidentSheet.kt` | 1.1.2 (Android leads): the near.ai incident's one-time half sheet over a near.ai chat (no band under the title any more). `IncidentSheetSeen` keeps "seen" per incident record (page, status, window) in a settings key; `IncidentSheetRule` reads every everyday record for `TrustSnapshot.incidentSheet` (first unseen, open first); the incident no longer colours the title lock, the hero or the stamp (it is informational); the root (`MainActivity`) presents it and every way out counts as seen; its triangle, every orange MARK (the trust hero's shield, the title lock, the other warning triangles) is `Palette.warningMark` (systemOrange, one token; `TrustTone.markColor`), orange text keeps #A84D08, its link the theme's link colour |
| `ChatScreen.kt`, `ChatCards.kt`, `MessageViews.kt`, `ChatViewModel.kt`, `ChatGeneration.kt` | the chat |
| `BusyCopy.kt` | 1.3.0 (android leads): near.ai is busy (429, 503). `CountingTransport` in `ChatViewModel.kt` waits and tries again (`BusyRetry`, inference), `SendClearance.beforeRetry` reads everything a first send reads; the words are here. TLA+ busy-retry; guards `BusyRetryTest`, `BusyRetryWireTest`, `OneFailureBlockTest` |
| `DuoLayout.kt`, `DuoScaffold.kt` | A2 (Android leads): expanded width — the pure rules (width class, hinge split, the 375/320 dp sidebar, the 58 dp band, reading gutter, presentation, back), `SidebarFold` and `SidebarSelection` (the open chat's accent fill, white at 4.5:1); the scaffold, the sidebar toggle and compose glyphs, the where popover (V2's inspector, columns and attach card: `DuoSurfaces.kt`); the composer is the phone's card at the chat's width. The sidebar list itself is `ThreadsScreen(sidebar = true)`. Guarded by `DuoBandAlignmentTest` (every bar item on the band's line), `SidebarSelectionContrastTest`, `WideComposerTest`, `VqaUnfoldedLayoutTest` (the chip's middle cut, peekers behind the field), `SidebarListFootTest`, `SidebarComposeShadowTest`, `DuoPolishSnapshotTest` |
| `DuoSurfaces.kt` | V2 (the chosen one of the unfolded variants, 2026-12-19; design/35-variants/, built stills in final/): `DuoChatFrame` (the chat is composed once, outside the split, and laid over the place its pane leaves, so a fold or a turn keeps its state and its running effects; `ComposerTurn` gives the field its focus, selection and keyboard back: `motion/TurnKeepsTheComposerTest`; every phone's chat is hosted this way, and what a key, a scroll step and a streamed partial cost through it is held by `motion/ChatFrameCostTest`), `ChatWithInspector`/`InspectorColumn` (the trailing 390 dp inspector where and trust share; `UnfoldedMotion` in Motion.kt), `TwoColumnSettings` (`LocalSettingsColumnRoot` drops a page's "‹"), `AttachCard` (above "+" via `LocalPlusAnchor`). The rules are DuoLayout's (`presentation`, `presentationB`, `inspectorFoldsSidebar`, `keepsFocus`, `chatIsScenery`, `settingsCategory`/`settingsPage`/`settingsColumnRoot`). Guarded by `DuoV2RulesTest`, `DuoV2StateTest`, `DuoV2SnapshotTest` |
| `PaneTone.kt` | sidebar tone (Android leads; the design call): at expanded width the list pane — the chats sidebar (`ThreadsScreen(sidebar = true)`) and the settings list column (`TwoColumnSettings`) — draws `palette.pane()`: the detail's ground with CIELAB L\* −4 in light, +6 in dark (Material's surface → surfaceContainer step), a\* b\* kept so each theme keeps its hue; in dark the rungs on the pane step too. The hairline between the panes only under `PaneTone.VISIBLE_STEP` (never, under this rule). The inspector keeps the chat's tone; compact width is untouched. Guarded by `PaneToneTest` (every theme, light and dark: the step, the hue, 4.5:1), `SidebarToneSnapshotTest` (951 dp and a phone, the phone stills byte-identical) |
| `SendRefusalCopy.kt` | the words of every refused send, by the gate's reason and moment (`SendGate.kt`, confidential). A `when` with no `else`: a new reason does not compile until it has words. |
| `SendTap.kt`, `SendRefetchGate.kt`, `ReverifyGate.kt`, `GatedSend.kt` | what a tap chose (place, model, address, key revision, message) and every wait on the chat screen that compares it when it ends: the refetch before the ask, a re-verify, the home model's image recheck, the key card's save. A tap that no longer stands sends nothing (1.3.0, android leads); a turn of the phone is no change, and the wait goes on through it (`motion/DelayedSendScreenTest`, in the real `DuoChatFrame`). The key card stores its key only while its setup is at the address the card names, and closes when it isn't (`KeyFixModel.Store.stands`). In the turn itself the counterpart is `ChatViewModel.send`: `TappedPlace` across the stop window, `SendClearance.beforeFirst` just before the request, the word it leaves for the thread that seals (`TeeContext.refusalAtSeal`), and `SendClearance.running` before each follow-up request of a tool round (a hard failure stops the turn; iOS: `TurnGates.beforeNext`). A send follows no redirect off its own scheme, host and port (`TeemoonHttp.sendStaysOnOrigin`; iOS: `KeyedRedirectGuard.sendDelegate`) |
| `ChatStoreWork.kt` | 1.3.0 (android leads): settings › chats' delete all, new chat and a search hit's landing, off the main thread (each ran under `runBlocking` in `MainActivity`). One ordered queue on IO: the wipe hides every row at the tap (`wiping`, drawn through `shown`), a failed one says how many chats are left (`wipeFailed`); new chat returns its id at once and `ChatViewModel` writes wait on `ready`. App-level in `AppState.chatStoreWork`. Guarded by `ChatStoreWorkTest` under `MainThreadDiskGuard` (StrictMode fails a test that touches the disk on the main thread) |
| `SearchKeyRetry.kt` | 1.2.1 (Android leads): the web-search offer's question, re-asked once when a key Brave accepted arrives from settings › search (the card re-asks on its own); AppState holds the one instance, MainActivity calls `returnedToChat` when a settings page closes. Only a key added or changed during the settings visit is saved, checked and re-asked for (`SearchKeyVisit` in `AppSettingsScreens.kt`): an unchanged stored key with search off stays off |
| `AppState.kt` | the process's one state holder: providers, keys, session, catalogues, downloads, engines |
| `DesignKit.kt`, `Theme.kt`, `IosSheet.kt` | the iOS design system in Compose; sheets that track the finger |
| `ThemeEngine.kt`, `Themes.kt`, `ThemeDecor.kt`, `ThemeCards.kt`, `JumpCharacter.kt`, `ThemeRow.kt` | 1.2.0 themes (android leads): `ThemeSpec` is values on seven independent axes — palette (light/dark → `TeemoonPalette`), typography (display, body), shape (radii, outline, bubble, send), background (pattern + art layer), title (plain / sticker), character, motion — as data in `Themes.kt` (the poster layout, banner title, reply treatments, hero art, block face and square / flat shapes were the hidden coconut can's alone and were deleted with the hidden themes; tag `archive/hidden-themes`; a saved hidden id still reads through `ThemeMigration.hidden`); the engine reads fields only and names no theme (`ThemeAxesTest`). `ThemeDecor.kt`: the title, background and placement drawing; `ThemeCards.kt`: the theme page's words. The trust rules are the engine's (`drawnTitle`/`drawnShape`, `themeDecorAllowed`): trust screens mark themselves (`TrustSurface`). `JumpCharacter.kt`: the theme's jump character (`ThemeSpec.character`, data) at the composer's corner — the jump to latest on every tap (the beckon only while the jump button would show; a reaction from `JumpReactions`), the quick theme switch on a long press (`ThemeSwitcher`, provided by `MainActivity`, saving through `AppSettings.appTheme` as the theme cards do; the long press opens `ThemeRow.kt`'s row: every theme's character pops up from behind the composer in equal slots along its top edge, the slot nearest the finger re-themes live through a colour crossfade, the lift keeps it; drawn over the whole app by `ThemeRowHost` at the root, clipped to what the opaque panel leaves, from the panel and seat `ThemeRowAnchor` holds; a TAP always jumps, at the end too (undoing the earlier tap-opens-the-row there; `ThemeRowTapTest`); the sticky row added earlier is TalkBack's: activating the character at the end opens it, up until a pick, the character again, Back or a tap outside, which `ThemeRowHost`'s catcher swallows so nothing under it fires); a character with mascot slots is the mascot; never hidden by the keyboard (`JumpCharacterGeometry.fit`) |
| `DevPage.kt` (main), `DevPages.kt` (src/devToolsOff: an empty list) | the seam for a dev build's own settings pages; a store build has none (tools/check_release_devtools.py, run inside the build on its artifacts) |
| `UiTestSeeding.kt`, `LaunchSeeding.kt` (src/seeding; a no-op `LaunchSeeding` in src/seedingOff for release) | what an armed debuggable launch may plant (journeys only); not compiled into the store build (tools/check_release_seeds.py) |
| `PlayBuild.kt` (src/playOn; a no-op one in src/playOff), `StartOver.kt`, `StartOverLaunch.kt`, `StartOverScreen.kt` (src/playOnly) | teemoon play: `-Pteemoon.playId=true` builds `ai.teemoon.app.play`, labelled "teemoon play", with settings › start over (a "teemoon play" section at the root's foot; its page opens in place of the root). The row writes a marker and closes the app; `TeemoonApplication.onCreate` → `PlayBuild.beforeStores` wipes before any store opens. Main reaches it only through `PlayBuild`; the store build compiles none of it (`PlayBuildGuardTest`, `tools/check_play_build.py`; docs/ANDROID_NATIVE.md) |

First run (1.3.0, iOS: `AddSetupForm.swift`): the 1.2.1 flow with better screens. `AddPlaceForms.kt` holds the
three add forms (a provider's key, a computer, a custom server; `AddEditProviderModel.form` picks) and their small pieces;
`AddEditProviderScreen.kt` is the full form, a saved setup's edit (a custom server's is the custom server form), and hosts them. Words: `FirstRunScreensCopy` (DRAFT). Guards:
`AddFormsTest`, `ComputerPortTest`, `KeySaveCheckTest`, `FirstRunScreensSnapshotTest`, `motion/FirstRunMotionScreensTest`. The two
security reviews of these forms (2026-12-22): `AddFormsKeyReviewTest`, then `AddFormsParityReviewTest`, `motion/AddFormsParityScreensTest`,
`MovedSetupKeyTest` and `KeyCheckWireTest` — a form that was left saves nothing (`AddEditProviderModel.leave`, told by `MainActivity` on the
route), an edit offers no saved addresses and its moved setup leaves no key under the old address (`ProviderCredentials.setupMoved`), and
every screen that checks a key takes its wire from `AppState.probeCatalog()`, which a seeded launch answers itself (`UiTestKeyWire`, src/seeding). The larger redesign
(the setup and download cards, holding a message until a download ends) is off behind `FirstRunRedesign.ON` in
`FirstRunCard.kt`; `HeldSendMachine.mayHold` ends what an earlier beta held (`HeldSendOffTest`, `HeldSendOffChatTest`).

onboarding (1.3.0): `FirstRunCard.kt` (the empty chat's setup / download card, pure) and
`OnboardingViews.kt` (that card, the fix-it card `KeyFixCard`, the held line, the paste chip, the B3 checklist (edit form),
the star); `AddKeysScreen.kt` is "autodetect keys", paste only: `KeyPasteCard`, on places & keys (`PlacesKeysScreen`, one page) and on "add cloud key", and what a
paste held (Route.AddKeys), handed over in memory; `RevealedKey.kt` masks a shown key when the app is left; `OnboardingMotion.kt` holds every
duration, Reduce Motion path, haptic and TalkBack line. The held send's state is chat's `HeldSendMachine` alone
(AppState.heldSends); `ChatScreen` holds on SendPrep.HOLD_UNTIL_DOWNLOADED and releases through the ordinary retry.
Providers: `KeyPaste` / `KeyPrefix` (kit `keypaste`), `SaveKeyProbe`, `AddKeysModel`, `AddKeyEntry` + `CloudProviderSearch`,
`KeyFixModel` + `ModelStars`, `ComputerEngine`, copy in `KeyAddCopy`. Guards: `KeyPasteKitTest`, `AddKeysModelTest`,
`AddServerKeysTest`, inference `AutodetectWireTest`,
`KeyAddScreensTest`, `KeyFixModelTest`, `ComputerSetupTest`, chat `HeldSendTest`, app `HeldSendChatTest` + `HeldSendRulesTest`, `FirstRunCardTest`,
`OnboardingMotionTest`, `OnboardingSnapshotTest`.

CompositionLocals: `LocalTeemoonPalette` (DesignKit), `LocalTheme`, `LocalOnTrustSurface`, `LocalTrustPresence` (ThemeEngine), `LocalSheetBottomInset`,
`LocalOnGroupedGround`, `LocalSheetLeaving` (IosSheet), `LocalChipLanded` (snapshots),
`LocalRenderRecorder`, `LocalSourcesPresenter` (ChatCards), `LocalSidebarToggle`, `LocalReadingGutter`, `LocalWhereAnchor` (DuoScaffold, the sidebar layout), `LocalPlusAnchor`, `LocalSettingsColumnRoot`, `LocalUnfoldedProbe` (DuoSurfaces, V2).

`TeemoonApplication.onCreate` and `AppState`'s construction do no file work on the main thread (1.3.0): each store takes
a `DiskLane` (providers) from `AppState`, and `ProcessStartDiskTest` / `MainThreadDiskSitesTest` hold the start and each
store under `MainThreadDiskGuard` on the JVM (`MainThreadDiskRunner`; docs/ANDROID_NATIVE.md).

Guards: unit tests per pure object; Paparazzi snapshots for every screen
(`./gradlew :app:verifyPaparazziDebug`); the device journeys
(`app/src/androidTest`, `tools/device.sh`) with step goldens per screen
profile. Anything that moves a sheet or changes a wait is a device change.

## providers — places, keys, catalogues

The spine, in the order a change travels:

```
Provider (a place)                              Provider.kt, ProviderPresets.kt, EndpointScheme.kt
 → ConfigStore / ProviderConfigProjection       persistence; servers, equipped rows, recents
 → ProviderCredentials / Keystore               secrets (AES-GCM under the Android keystore)
 → EndpointModelCatalog.Source                  which upstream a host is
 → ModelCatalog.liveCatalog                     THE ONE routing table source → adapter
 → *Adapter (OpenRouter, xAI, Fireworks, NVIDIA, Anthropic, Ollama, LMStudio), NearAIModelCatalog
 → LiveCatalogStore                             THE ONE cache of fetched lists
 → WhereProviderPresentation / WhereGetPolicy / WhereReadyRows / ModelBrowserDoor   what the Where sheet shows
 → AddEditProviderModel / EndpointProbe         the add/edit form's state and probes
```

The seam rule: every network call sits behind an injected
`fetch(url, headers, timeoutMs) → (status, body)`; `EndpointModelCatalog.liveFetch`
is the live one and `ModelCatalog.liveCatalog` passes it. Tests never open a
socket.

Which API a custom server speaks (iOS: `ServerAPI.swift`): `ServerApi.kt` alone decides, and the form's
"connect", its save check and the saved address read it. The choice under "advanced", then the address, then the shape of the model
list, then chat completions. The saved address's path is the record (`Provider.wireFormat`); `Provider.apiChoice` only remembers that it was
chosen. A key refused in one header is tried once in the other, on the same address, never after a redirect; a list that answers the
other header counts only if the same list, asked with no key, is not shown (one open to anyone never read the key: the form and
"autodetect keys" both ask through `ServerApi.ask`, so the guard is there once). `Provider.presets` is what is
offered; `Provider.known` adds Anthropic's address, recognised and never listed ("autodetect keys" saves it with the model its
rule picks from the key's own list, `AddKeysModel.learnStartingModel`; `AnthropicKeyDetectTest`). A provider with no rule is never saved with a
guess (no guess is made): its row says "choose a model" and save waits; one whose list couldn't be read is saved without a model, and
the first send opens its list and keeps the message (`SendPrep.BLOCKED_NO_MODEL`, and `ChatViewModel.send` for itself; `NoModelSendTest`). An answer counts only for the whole address, key and
choice it was asked with, and for the visit of the form that asked (`AddEditProviderModel.saveChecked`, `leave`). "Connected" means the key
was right (the send-path security review, 2026-12-23; on iOS the save asks this, "connect" doesn't yet: iOS port pending (1.3.0)): on every server that is no known provider, a home server
and one that is ollama or LM Studio included, a typed key is tried once at the address messages go to, by "connect" and by the save
(`SaveKeyProbe.wireKeyCheck`): a 401, or a 400, 403 or 422 whose body names the key, refuses it; any other 403 is "couldn't check"; the
rest leaves the list's answer. A key refused there stays refused until the address takes it (`KeyCheckAtTheSendAddressTest`). Guards:
`CustomServerFormTest` (stored shapes included), inference `CustomServerApiWireTest` (loopback servers).

"autodetect keys" beyond the presets (both platforms): `KeyProviderTable` (kit `keyproviders`) says
which provider a key is for by its prefix, then its variable's name; `PastedAddress` and `KeyPairing` read an address pasted with it, which
wins; `PasteLine` makes a line of any language readable; `KeyHint` only orders a question's answers, and a suggested region gives a reason only when the text says that region in words (`KeyPaste.Found.regionSaid`). `AddKeysModel.Row` is what the screen
draws: `notice`, `question`, `choices`, `preselected`, `places`. A provider that is no preset is saved as a custom server
(`KeyDestination.provider`) and asked by `ServerApi`; "key works" is said only where the same list refuses a request with no key (a 404 there, google's, is
"couldn't check"); a paste is at most 100 rows, 8 checked at a time, none started after the page is left. An
address out of the text is asked on the save tap (`AddKeysModel.checkAndSave`), and its row and setup are named by the host. A key for
a server the user already set up replaces the key only (`ProviderHealing.rekeyed`, wired in `AppState.addKeysStore`; app
`motion/AutodetectKeepsMySetupTest`). Long and hostile pastes: `KeyPasteHostileTest`.

Vocabulary: `*Adapter` = one vendor's list fetcher; `NearAIModelCatalog` is
near.ai's; `ModelCatalog` is the shared shaping + routing; `LocalModelCatalog`
is the static on-device table; `EndpointModelCatalog` is the generic probe and
the HTTP seam. Three near-synonyms answer "is there a key": `hasCredential`
(by record), `browseCredential` (record, then endpoint), `WhereGetPolicy.hasKey`
(the policy's view of the same). Two server-kind detectors exist
(`LocalServerKind.detect`, `AddEditProviderModel.liveCatalog().detectKind`);
`HomeServerProbe.Info` and `WhereGetPolicy.HomeInfo` carry the same three
fields.

Guards: `ConfigStoreTest`, `WhereSheetLogicTest` (presentation + policy +
probe), the kit-driven `CatalogsKitTest`, one test per adapter.

## inference — the generation loop

Type → file (the file names do not say):

| type | file |
|---|---|
| `PromptBudget`, `ToolCallRecord`, `TurnReport`, `RequestResult` | `GenerationReport.kt` |
| `WireMessage`, `ToolCallState`, `RecoveryToolSpec` | `ToolCallState.kt` |
| `LocalEngineCache`, `LocalEngineResidency`, then the transport | `LiteRTTransport.kt` |
| `LocalDefaults`, `LocalEngineFactory`, `LocalInferenceError` | `LocalRuntime.kt` |
| `StreamCallbacks`, `GenerationTransport`, the loop | `GenerationEngine.kt` |

The loop (`GenerationEngine.run`) owns tool rounds for every hosted provider;
`ToolRoundPolicy` is its budget. The one exception is on device:
`LiteRTToolBridge` lets LiteRT-LM run the loop itself, and its error
semantics differ (a rejected key comes back as result text, not a thrown
`LlmError`) — the header of that file says what is lost.

Messages on the wire are `List<Map<String, Any>>` in three shapes:
`{role, content}`, `{role: assistant, content, tool_calls}`, and
`{role: tool, tool_call_id, content}`. `OpenAiTransport.makeBody` and
`LiteRTTransport.turn` are the only places that read or write them.

Two wire formats, one transport (1.3.0; both platforms; teemoon-ios docs/ANTHROPIC_MESSAGES.md).
`Provider.wireFormat` is read from the saved endpoint alone (a path ending `/messages`: near.ai's non-TEE Claude, OpenRouter, a custom
server; or Anthropic's host, unless the path says `/chat/completions`); `Provider.chatCompletionsUrl` is the wire's request URL (`<base>/messages`
on that wire), and `OpenAiTransport` reads the wire back from it. On the Messages wire each format-specific step switches: the
body is `AnthropicMessagesRequest.body` (the same OpenAI-shape history mapped, then the allowlist checker, which throws before
the wire; extra parameters and effort never merge), headers `x-api-key` + `anthropic-version`, `SseStreamParser(wire:)` hands
every data object to `AnthropicStreamDecoder`, and `TurnResult.assistantBlocks` carries the response's blocks, which the
engine puts on the assistant message under `teemoon.anthropicContent` so the next request of the turn echoes thinking
signatures unchanged (`makeBody` drops the key). Spent rounds keep `tools` and add `tool_choice: none` (the prefix check).
The wire is plain TLS on every host: no ATTESTATION capability (so no lock, no TEE context, no tier tags), a TEE context
handed to it sends nothing, and no reply-signature check is offered even where near.ai's gateway would sign. Models come from
the live `/v1/models` (`AnthropicAdapter`, paged). Guards: `AnthropicMessagesKitTest` (kit `anthropicmessages.json`),
`AnthropicMessagesTransportTest`, providers `AnthropicMessagesProviderTest`, confidential `MessagesWireNoLockTest`.
The 1.3.0 security review added: the allowlist is checked against the built request's own headers; a request carrying `x-api-key`
never follows a redirect (`TeemoonHttp.forHeaders` at the chat, the model list and the save check), and no
request that carries any key follows one to another scheme, host or port (`TeemoonHttp.keyStaysOnOrigin`, on every client built
there; `KeyedRequestsStayOnOriginTest` also scans the sources for a client or a key header the rule would miss); the save check on any Messages host uses x-api-key; near.ai tier badges and notes
follow one rule, `WhereProviderPresentation.showsConfidentialityTags(endpoint)`, in the Where sheet and the provider editor; the
encrypted-model call to action and picker take only near.ai on the chat wire (`EncryptedModelCTA.acceptsEncryptedPick`); the
downgrade ask on a near.ai Messages setup needs a seal through that setup (`SealedModels` setup marks); no retirement heal moves a
Messages setup; and Anthropic's own address (`Provider.anthropic`; a preset until 2026-12-22, in no list since). Guards: providers `AnthropicMessagesSecurityTest`, inference
`AnthropicMessagesAllowlistTest`, confidential `MessagesWireSecurityTest`.

A later round of that review changed four rules. First: the seal rule is keyed by
model, not by setup — any near.ai setup that sends plain (the /v1/messages route, or a chat-wire model that left the enclaves)
owes the downgrade ask for a model in `nearai.sealedModels`, whether or not that setup sealed it; the setup marks are extra data
that can add an ask, never turn one off (`TierDowngrade.owed`). D2: deleting a setup drops only its own marks; the record is
cleared with the last near.ai setup (`SealedModels.setupRemoved`, from `AppState.remove`). D3: a near.ai Messages key is checked
by `POST {}` to the setup's own `/v1/messages` (401/403 reject, 400 accept, else unchecked, no redirects:
`EndpointProbe.Catalog.checkMessagesKey`); an OpenRouter Messages key by Bearer on `/api/v1/auth/key`; api.anthropic.com and
other Messages hosts keep x-api-key on `/v1/models`. D4: on a Messages setup the ask names the route, not an enclave move
(`TierDowngrade.messagesRouteMessage`, pending wording). Also: the wire is read from OkHttp's parsed `encodedPath`
(`Provider.messagesPath`), and a Messages turn follows no redirect even without a key (`OpenAiTransport`). Guards as above, plus
app motion `AppStateKeepsOtherSetupsSealRecordTest`.

Guards: `GenerationEngineTest`, `TurnTextBeforeVerifyTest` and
`TruncatedPromptWarningTest` together pin the loop — run all three when
`run()` changes. `SseStreamParserTest` pins framing, `[DONE]`, the reasoning
keys and first-token timing; `OpenAiTransportE2EETest` pins that a decrypt
failure kills the stream and never renders ciphertext. A sealed near.ai send is v4, sealed and opened by near.ai's
shared SDK (`E2EEPeer.seal`, `SealedChat.open` in `E2EESeal.kt`; the model named by `AttestationRecord.attestedModelName`):
one network read at a time is opened, handed to the parser and drawn. No answer sends a request again; HTTP 400
`unsupported_encryption_version` fails the turn like any 400 (iOS).
`OpenAiTransportE2EEV4SendTest` pins it.

## confidential — attestation, E2EE, the verdict

**`SendGate.kt` is the only way out for a message.** `SendGate.decide` (a chat) and `decideNow` (a title) answer send, ask or refuse. A send is a
`SendClearance`; its reads just before each request (`beforeFirst`, `beforeNext`, `beforeRetry`) give the `SendPermit`, the only thing
`OpenAiTransport` can be built with. A permit is `Sealed`, `Plain` or `OnDevice`, and only the gate makes one: a place that promises
encryption never gets `Plain`. Tests make theirs with `permitForTests` (testFixtures).

The pipeline a near.ai session runs, and where each step lives:

```
AttestationService      fetch the record; NearReports asks near.ai's SDK for the gateway's report and the list, and checks each
 → TdxQuote             parse the TDX quote
 → ComposeTree → ComposeFile   a Compose file as Docker reads it, by a YAML library, or a refusal: every reader below asks it (ComposeHiddenServiceTest)
 → NginxText            which program near.ai's nginx passes a chat to, for ChatPath, or a refusal (same section; NginxPathTest)
 → DcapService          teemoon's own quote checks around near.ai's shared SDK (NearSdkTdx in NearSdk.kt: Intel's collateral, dcap.wasm)
 → SnpEvidence / SnpHardware / NearSdkAmd   an AMD SEV-SNP guest's report, under AMD's root, by the same SDK (AMD's key server, snp-tdx-verifier.wasm)
 → NearSdkNvidia (NearSdk.kt)   NVIDIA remote attestation
 → TlsAttestationVerifier   the TLS probe against the attested leaf
 → ProvenanceService → ProvenanceVerifier   GitHub attestation → :sigstore (Sigstore / Rekor), under Sigstore's current keys (SigstoreKeys)
 → ConfidentialSession.attestationState      the one verdict the UI reads
 → TrustVerdict / AttestationSummary / VerificationRun   every trust sentence the app may show
 → E2EEPeer / SealedChat (E2EESeal.kt)   the seal: only to a verified report's own key; tests open it with teemoon's earlier code (testFixtures, ReferenceE2EE.kt)
 → TeeSignature.kt   a reply's signature, checked by the SDK against a verified report's identity (`ReceiptSigners`); a gateway's is at most "gateway trust only"
 → NearWire.kt   the way out: the SDK's transport, pinned to the gateway's attested key; the last look at the gate is on the connection
NearKeyCheck.kt         a near.ai key's check on save: a verified gateway only (planted into providers' `NearKeyWire`, whose guard keeps a near.ai key off every client that can't verify)
```

AMD SEV-SNP (1.3.0, android leads): a listed entry or a read leg with no TDX quote and an SNP report goes through
`ModelCandidates.checkSnp`; a read leg's result is an `SnpLeg` on the record, and the gates read it as a quote
(`SnpLeg.verification`) plus `AttestationRecord.snpLegBroken`.
Key service: rule A; the stated limit is `AttestationSummary.keyServiceLimit`, drawn by `TrustChain.expert`.
Guards: `SnpVerifierTest`, `SnpListedEnclaveTest`, `SnpReadNodeCaptureTest`, `SnpReadLegTest`, `SnpSwitchedOnTest`,
`TrustChainKeyServiceLimitTest`. The modules run in Jetpack JavaScriptEngine (V8 in WebView's sandbox process; the
design `docs/JSENGINE_VERIFIER_DESIGN.md`): the SDK's `JsSandboxEngine` (in `:nearai-verifier`, pure
Kotlin over a sandbox seam) runs the pinned glue, probe and self-test, and `:nearai-verifier-android` implements the seam with
androidx.javascriptengine; `AppState` installs it as `NearSdkVerifiers.engine`. The JVM suites run the same engine, glue and modules
under `node` (`NodeEngine`, the SDK's test fixtures; `TestEngine` in `:confidential`'s tests), so `node` 22+ is a build tool. An engine
that cannot run on the phone (no WebView, no sandbox, an old WebView, WebAssembly off) is `CouldntCheck.ENGINE_UNAVAILABLE`, its own
draft line, `CHECK_UNFINISHED`. `checkVerifierAssets<Variant>Apk` / `...Bundle` (`tools/check_verifier_assets.py`) reads the packaged
APK/AAB of every variant, after every `package<Variant>` and before every install, and fails unless both modules, the glue and the four
self-test requests are there at their pins. `NearSdkVerifiers.warmUp` asks the engine to connect and prepare its isolates when a
near.ai setup's refresh starts its fetch (`ConfidentialSession.Services.warmVerifiers`); it verifies nothing (`NearSdkWarmUpTest`).
Writes that belong together (an adopted record, Intel's answer) are made in one `oneStep` with the trust scopes that go with them: no read
derives one (`ScopesAtAdoptionTest`). `CheckTimes.kt` logs where a check's seconds go, in debug builds.
Device proof and timing: `JsEngineVerifierDeviceTest` (the engine, as the app gets it) and `VerifierTiming`; the glue on the real
sandbox through the seam: `SandboxSeamDeviceTest` (`:nearai-verifier-android`'s own instrumented test, `connectedDebugAndroidTest`);
drift after warm-up, per WebView version: `JsEngineDriftDeviceTest`. The engine is the verifier's alone: only
`ai.near.inference.verifier.android` may reference androidx.javascriptengine, the seam and `AndroidSandboxConnector` are internal
(the adapter compiles as the core's friend), and only `AppState` calls `AndroidVerifierEngine.create` (`JsEngineConfinementTest`,
`SECURITY.md`). `NearSdkVerifiers.engine` is set once. A heap-limit hit, or any sandbox death while the real request runs, ends the
check as a local fault, not retried in it, reconnected by the next (`JsSandboxEngineTest`, `MemoryDeathBlocksTest`); a deadline or
cancel drops the whole sandbox, and a synchronous seam call is bounded by the deadline; a connect is never cancelled, a connect a call
gave up on is kept for the next call, and `AndroidVerifierEngine.create` returns the process's one engine (the library allows one
connection per process). The glue is platform-neutral; iOS runs
the modules in WasmKit (design §1).
Couldn't-check verdicts (from a security review): `DcapVerification.Failed.couldntCheck` (the verifier failing
here, a revocation list outside its window, AMD's collateral unusable) blocks but reads as a flag and names what couldn't be
checked (`RecordDcapVerification.couldntCheckLine`); guard `CouldntCheckParityTest`. A compose-manager quote that
couldn't be checked is `DeployLogBinding.CouldntCheck`: a hard block with no send-anyway and the same lines, read and listed
(`ConfidentialSessionTest.a*ComposeManagerQuoteThatCouldntBeChecked*`). The failed check's kind is chosen beside its line
(`ConfidentialSession.e2eeDegradedBlock`, which `checkFailure()` returns); `FailedCheck.ofLine` is the kit vectors' map only.

Unattributed services (1.3.0; iOS: `ActionLogReading.unattributedServices`): near.ai prunes its signed action log, so a node can run services
no retained entry attributes to a revision (2026-12-22: 14 of 19 on the DeepSeek-V4.1-Flash-1017 machines). `DeployLog.unattributedServices`
names them, `NearTrustScope.unattributedServices` carries them, and only the audit rollup reads them (`modelNodeAudit`, `listedAuditState`):
such a node is "fable miniaudit incomplete", never a finding and never a block. Guards: app `UnattributedServicesRollupTest`,
`LiveFleet20261222Test` (the fleet as recorded that day, replayed; fixtures in `confidential/src/testFixtures/resources`).

Invariant to keep by hand: `ConfidentialSession` has four mirrored gate
ladders (`attestationState`, `e2eeDegradedReason`, `e2eeBindingIntact`,
`degradeIsHardFailure`) plus `AttestationSummary.e2eePassed`. A new verifier
is an edit to all of them, to `TrustVerdict.Input`, to `AppState` wiring and
to a `VerificationRun` section. They mirror the Swift, so do not merge them;
add to each.

Vocabulary: eleven status-like enums exist (`AttestationState`, `StepState`,
`RunStepStatus`, `SectionResult`, `PillarState`, `HeaderSeverity`,
`TrustChipMode`, `TrustClaim.Status`, `EverydayAuditState`,
`AuditVerdictClass`, `MeasuredConfig.Line.State`); `StepState`,
`RunStepStatus` and `SectionResult` encode the same moods for different
surfaces (`VerificationRun.kt` converts). "Verdict" names three things:
`TrustVerdict` (sentences), `AuditVerdictClass` (a reviewer's class) and the
NRAS verdict string. An unparseable quote reads as "not checked" (null), not
as a failure; the hard failure comes from `DcapService`.

Guards: `ConfidentialSessionTest` (three Swift suites in one file),
`AttestationServiceTest`, `NearFetchTest`, `NearCheckTest`, the kit classes
(`CryptoKitVectorsTest`, quotes, collateral, sigstore, NRAS).
The real engine runs in the JVM suite (`NearSdkDcapKitTest`, `CollateralTest`, `DcapServiceTest`) and on the device (`DcapQvlDeviceTest` in `:app`).

Re-verify values (iOS; display only): `VerifyOutcome.kt` types each verifier's answer by catalogue row
(docs/VERIFY_FAILURES.md in teemoon-ios, rows 31-39 `DcapOutcome`, 47-56 `NrasOutcome`, 57-69 `TlsProbeOutcome` in `TlsProbeCheck`);
`verification` is the verdict the gates read, byte for byte what the verifier returned before (`VerifyOutcomeTest` freezes the strings).
Match on the case or on `row`, never on a reason string. `VerifyValues.kt` holds what one context recorded (`ConfidentialSession.verifyValues`,
cleared with the context): the fetch legs' host, address and status (`FetchLegLog`, `LegRecordingHttp`, `LegConnectionTap`), the list's
failure, the probe's two keys, the recipe digests. `LastPassing.kt` is `nearai-last-passing.json`, written once per passing record from
`trustSnapshot` and dropped with a provider's host. Nothing in the verdict sections reads any of it (`VerifyValuesGateGuardTest`'s scan).

Intel's and AMD's documents are kept across launches by `KeptDocuments.kt` (the folder `nearai-kept-documents`), a layer under the
SDK's requests: an hour without asking, then to the end of their own validity while the service can't be reached; every use verifies
them again, and what did not verify is not kept. Every check of a quote or report runs in `SdkEnvironment.keptDocuments`. `AskedOnce` makes one set of requests of however many reports ask at once.
NVIDIA's keys stay in memory. `AppState.remove` clears all of it with the last near.ai setup.
Guards: `KeptDocumentsRuleTest`, `KeptDocumentsTest`, `:app` `AppStateClearsAttestationCacheTest`, `UpgradeFrom121Test`.

The head starts on top of the re-verify values: since step 5 the enclave list is
asked at the start, beside the gateway's report, and a bound `FetchLegLog` still records it; the TLS head start runs through `ConfidentialSession.tlsSeam()` (the typed
`checkTls` the app wires, else `verifyTls`) and hands `verifyTls` a `TlsProbeRun`, so the probe values land as they would at adopt.
Guard: `AttestLegLogParallelTest`.

Both platforms, the stuck "couldn't reach the attestation server": each record fetch opens its own client
(`AttestationService.openFetchHttp`, a fresh connection pool evicted when the fetch ends; the chat client is not touched); a user
re-verify, or a refetch replacing a record with no GPU-node report, reloads near.ai's directory first (`EndpointDirectory.reload`, the
60 s failure floor kept; `Services.reloadDirectory`); the alert's re-verify waits for its fetch with no cap of its own (`reverifyOutcome`; Android
had 10 s; the fetch's timeouts bound it) and `reverifying` drives the title lock's breath and the trust page's re-verify
progress, a retry that joins a fetch in flight included; a return refetches after any failed fetch (`returnRefetches`); the GPU
leg's failure kind is kept on the record (`gpuNodeFailure`), and the gate still reads only `readReportUnreached` (the stale-host vectors of iOS's own kit cut, carried in the merged sendgate kit, `conformance/VENDOR.md`). The stale-host tests run under
`NoNetwork` (confidential testFixtures): a fallback to a live client fails the test.
(1.3.0, android-only, threading only): that per-fetch client is opened, used and closed on `Dispatchers.IO` (`recordFetcher`):
closing it evicts its pool, socket work Android refuses on the main thread, and the refusal used to replace a verified record with
"can't verify". Guard: `AttestMainThreadTest` under `MainThreadNetwork` (confidential testFixtures: a main thread shaped as AppState's
`Main.immediate` that throws on a route or socket work, as the platform does).

(1.3.0; both platforms), a failed reply's red lock: `mismatchedResponseCount` belongs to the record the reply was
checked under. `adopt` (a re-verify or a stale refetch whose fetch succeeded) moves it into `clearedMismatchCount`, so the lock and the
hero read the new record's own verdicts, verifying first; only that and a switch end it. The send gate never read it. The shared report
counts `sessionMismatchTotal`.
Guard: `ReplyMismatchReverifyTest`, and the two `reverified` rows of the sendgate kit through `LockScopeKitTest`.

(1.3.0; both platforms), re-verify you can see. Display only: no gate reads any of it. `FailedCheck.kt` is
iOS's reason table (`teemoon/Confidential/VerifyFailure.swift`): nineteen kinds, eight with an everyday
sentence (approved wording); every other kind shows the ask's own line. `ConfidentialSession.checkFailure()` is the only place a failure is chosen: the kind
follows the gate's reason line (`FailedCheck.ofLine`), and the two lines that stand for more than one kind are read off the record (the
unreached line by the GPU-node leg's kept kind, `ofGpuLeg`; the listed-enclave line by a failed DCAP quote, else the first failing listed
entry, `ofCandidates`). It is read once per snapshot (`TrustSnapshot.failure`) and passed to the verdict (`TrustVerdict.Input.failure`), so
the held header ("sending is blocked. <sentence>") and the step under "your message" (the same sentence) cannot name
two checks. A paused header starts "nothing is sent without your confirmation." (`TrustVerdict.PAUSED_LEAD`), except where the question
drawn under it offers no send (`E2EEAsk.offersSend` → `TrustVerdict.Input.sendOffered`), whatever the check: then "nothing is sent
yet." (`UNFINISHED_LEAD`), as over a block with nothing found against near.ai — key rejected, the list not
loaded, near.ai or the read node unreached, no confidential host, no model key. Held over every kind of check by `TrustVerdictTest` and per
state through the snapshot by `PausedHeaderFollowsTheAskTest`. The alert keeps the ask's line, which the sendgate kit pins, and the expert rung shows every error once, in the
section whose check raised it, in place of that section's general text (`TrustPageErrors.sections`; the shared table `conformance/vendor/sdkerrors.json`, `homes`). A step that only
depends on another check names that one, with a link to it. The everyday code step, stuck, says `FailedCheck.CODE_NOT_TRACED`; the header never does. A user
re-verify whose fetch ends leaves `ConfidentialSession.lastReverify` (when it ended, what had failed before; cleared on a switch), and
`ReverifyStatus` turns it into the hero's status line. Layout, for iOS to match: the status line is the same small secondary line left of the
re-verify control. At rest it is the stamp ("could not verify · nonce …"). While a re-verify runs it reads "checking again…", the control shows
its small spinner in place of the arrow, is grey and disabled. After a re-verify that still fails it reads "tried again 09:12 · same result", or
"tried again 09:12 · <the new sentence, without its full stop>" when the kind changed (the nonce is dropped from this line; the time is the device's 12/24-hour format); it may wrap under
itself (three rows at most), the control stays at its end. A re-verify that passes shows the ordinary stamp. Guards: `ReverifyAttemptTest`, `FailedCheckTest`,
app `ReverifyStatusLineTest`.

`IncidentWarning.kt` is the provider-incident warning (1.1.2): which published incidents match this chat by the
narrowest scope (image on the path, else model, else provider), and whether they warn everyday (open, or closed until the widened window end
plus 30 days) or in the expert view only, with `unplaced` per record on an unresolved path. `ConfidentialSession.incidentWarning(audit)` is an
extension in `ConfidentialSessionIncidentWarning.kt` so the session itself never reads the audits index (the send gate's tripwire). Kit
`conformance/vendor/incidentwarning.json` (`IncidentWarningKitTest`); the widened window is `IncidentWindow.kt`, shared with the exposure filter.

1.1.2 trust UI (android leads; iOS ports from the commit): `IncidentNotice.kt` is what the screens may show of an incident (the
summary verbatim, its audits page, the level). An OPEN incident (no `window.to`, or not closed) warns on every view with its own
"since <day>" phrase and marks chats up to now (a deliberate rule; 459e5e12's hold was corrected); every view reads
`ConfidentialSession.incidentNotices`, never the warning itself.
`IncidentDates` is the one window formatter (the exposure copy delegates). The expert rung is 1.1.1's (restored 2026-11-28,
"near.ai's checks" and NearChecks.kt are gone); its one 1.1.2 addition is the incidents
card (`app` `ExpertViews.kt` `ExpertIncidentsCard`). `TrustVerdict.everydayLadder` / `everydayFoot` are the 1B everyday rung: the chain without the running-code comparison (a
failed code check stays), and the one slot under it (a warning review, else the pointer; an incident is the card above the proof, shown once).
In a chat the incident is a one-time sheet, not a band (`app` `IncidentSheet.kt`); its title uses `IncidentSheetCopy` with
`IncidentDates.format(…, short = true)` ("6–8 nov"), the same formatter.

## chat — the store

Room entities and DAO (`ChatModels.kt`, `ChatDao.kt`, `ChatDatabase.kt`),
`ChatRepository`, and FTS search under `chat.search` (`ChatSearchIndex`,
`SearchSql` with the bundled SQLite driver), and importing other apps' chats under `chat.imports` (a top-level-array
scanner, one source per app — `NearChatImport` — and the source-neutral `ChatImportWriter`; the corpus is
`conformance/vendor/import/<source>/`). `ChatListSession.kt` holds
`ChatListSearchMemory` and `TranscriptDeepLink`. `ChatTitle.kt` is the generated-title rules (1.2.0, iOS; plain objects:
`ChatTitlePrompt`, `ChatTitleSanitiser`, `ChatTitleTrigger`, `ChatTitleWrite`, `ChatTitleSource`; kit `conformance/vendor/chattitles.json`,
`ChatTitleKitTest`; the request, the hold and the write are the `app` module's: `ChatTitleRequest.kt`, `ChatTitleWiring.kt`, `ChatTitleRename.kt`, `ChatViewModel.requestTitleIfDue`) over `threads.titleSource` (schema 4, `MIGRATION_3_4`, nullable, no backfill; a title with no source reads as imported);
the request goes out from `app` (the chat's own place, no new destination). Migration failure crashes;
any other open failure quarantines to an in-memory store and surfaces
(`ChatDatabase.open`). Exported schemas under `chat/schemas` are the paper
trail.

`threads.timestamp` is a chat's LAST ACTIVITY, not when it was made (1.3.0, `ThreadActivity.kt`; iOS
`ThreadActivity.swift`, where sending a question moves the chat too): `ChatRepository.addMessage` bumps it for a reply that ended (never a question, never the `interrupted`
start placeholder, never backwards), `supersede` for Think Harder's reply; opening, reading and renaming never touch it. A store
from before 1.3.0 is put in that order once, at launch (`AppState` → `ThreadActivity.backfillOnce`, flagged by the settings
key `threadActivityBackfilled`). Same column: no schema change. The list's `ORDER BY timestamp DESC` and its date sections
read it; no reader needs the creation time. Guarded by `ThreadActivityTest` (the real SQL on schema 4) and `ChatSortsByActivityTest`.

`IncidentExposure.kt` is the incident exposure filter (1.1.2): which messages of a chat may have
been seen in a published provider:nearai incident, from `isE2EE` rows and the audits index's `incidents` (decoded in
`confidential` `AuditIndex.Incidents`, no new host). Kit `conformance/vendor/exposure.json` (`ExposureKitTest`). An imported row
is told by its id's import-key shape (`wasImported`). `IncidentExposureCopy.kt` is approved copy, under a string guard;
`ExposureFilter.kt` (android leads) is where it is drawn: the chats list's chip and capsules while an incident warns everyday (the chip only with a marked chat), the
filter reached from the expert view after, the transcript divider's message, and "delete these chats" behind a confirm
(`ChatRepository.exposureCandidates` reads only the chats with a sealed message inside a window; no schema change).

## ondevice — the LiteRT-LM binding

`LiteRtLmEngineFactory` builds engines behind `inference`'s
`LocalEngineFactory` seam; `BackendLadder` orders CPU/GPU/NPU per SoC and
decides where speculative decoding is used. LiteRT finds an NPU dispatcher by
listing a directory, so the APK keeps legacy packaging; `NpuDispatch` hands a
Snapdragon 8 Elite a directory of links to the renamed Qualcomm dispatcher and
the QNN runtime. Measured only on hardware (`OnDeviceDecodeBenchTest`).

## How to verify a change

| what | command |
|---|---|
| everything JVM, offline | `./gradlew test` (runs `behaviorLedger` first) |
| every screen's pixels | `./gradlew :app:verifyPaparazziDebug` (`recordPaparazziDebug` to accept) |
| the ports map still resolves, drift against iOS | `python3 tools/parity_closure.py` |
| wiring parity in `app/` | `python3 tools/behavior_ledger.py` |
| copy still says what the Swift said | `python3 tools/copy_audit.py --ios ../teemoon-ios` |
| use-case coverage | `python3 tools/use_case_coverage.py` |
| a journey on a device | `tools/device.sh` (one class per call; `--record` keeps video) |
| move a file's citation after porting an iOS commit | `python3 tools/bump_port_sha.py` |
