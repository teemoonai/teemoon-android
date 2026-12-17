# teemoon-android — the map

One page per module: what it owns, the spine a change travels along, the
names that mislead, and what guards it. Read this before `grep`. Each file
names the teemoon-ios source it ports in a `// ports:` header, and `ports.json`
is the same map as data.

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
existing files. Rationale comments (the ones that cite an iOS commit, a
measurement or a bug) are load-bearing: a port that drops them re-buys the
bug.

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
| 2 | `AddPlace`, `EditPlace`, `Browse`, `Download`, settings sub-pages, `PlacesHub` | sheet B over sheet A (forms), or a push inside the sheet |
| 3, 4 | `PlacesManage`, `CloudKeyPicker` | pushes; the level decides the slide direction |

`sheetA` / `sheetB` are derived from the route in `Root`; the chat under a
sheet is hidden from accessibility, as UIKit's presentation does.

File → screen (the names that mislead):

| file | holds |
|---|---|
| `SettingsScreen.kt` | the **Where** sheet (`WhereSheet` composable, `WhereRowView`). Not settings. |
| `AppSettingsScreens.kt` | the real settings pages (appearance, chats, search, credits); the root's foot is the version line (`VersionLine.kt`, backlog #64: "teemoon 1.2.1 (47)", " · dev <sha>" on debug and dev builds from `BuildConfig.DEV_SHA`, null in release; long press copies) |
| `PlacesKeysScreens.kt` | places hub, manage, cloud-key picker |
| `TrustScreen.kt`, `TrustLadderViews.kt`, `TrustPresentation.kt` | the trust sheet: presentation (pure) → screen |
| `ExpertPresentation.kt`, `ExpertViews.kt` | 1.1.2 (android leads): the expert rung after pm's mock (2A: near.ai's checks, who can read your message, incidents, details), the incident card (3A), the chats list's exposure capsule (4A), the transcript's exposure divider (D1); `TrustUi112Layout` holds the picked gaps |
| `ChatFilterBar.kt` | 1.2.0 (android leads, the maintainer's pick B 2026-12-01): the chats list's filters over `ChatFilter` (chat module): the top bar's filter button, its menu, the active filter as a token in search (it replaced 4A's chips); `ChatsListEntry` is how the incident sheet and the expert row open the list filtered |
| `IncidentCardDismissal.kt` | backlog #60 (iOS): the X on the trust sheet's incident card. A prefs key `incidentCardDismissed.<page>|<revision>` (revision: `updated`, else status, window end, FNV-1a-64 of the summary); the root (`MainActivity`) hands `TrustScreen` the strongest everyday notice not dismissed. The snapshot, locks, tint, verdicts, the one-time sheet and the send gate never read it (`IncidentCardDismissalTest`'s scan) |
| `IncidentSheet.kt` | 1.1.2 (android leads, the maintainer's pick "B + lock tweak" 2026-11-27): the near.ai incident's one-time half sheet over a near.ai chat (no band under the title any more). `IncidentSheetSeen` keeps "seen" per incident record (page, status, window) in a settings key; `IncidentSheetRule` reads every everyday record for `TrustSnapshot.incidentSheet` (first unseen, open first); the incident no longer colours the title lock, the hero or the stamp (backlog #8, the maintainer 2026-12-12: informational); the root (`MainActivity`) presents it and every way out counts as seen; its triangle, every orange MARK (the trust hero's shield, the title lock, the other warning triangles) is `Palette.warningMark` (systemOrange, one token; `TrustTone.markColor`), orange text keeps #A84D08 (backlog #9), its link the theme's link colour |
| `ChatScreen.kt`, `ChatCards.kt`, `MessageViews.kt`, `ChatViewModel.kt`, `ChatGeneration.kt` | the chat |
| `SearchKeyRetry.kt` | 1.2.1 (android leads, #67): the web-search offer's question, re-asked once when a key Brave accepted arrives from settings › search (the card re-asks on its own); AppState holds the one instance, MainActivity calls `returnedToChat` when a settings page closes. Only a key added or changed during the settings visit is saved, checked and re-asked for (`SearchKeyVisit` in `AppSettingsScreens.kt`, pm 2026-12-16): an unchanged stored key with search off stays off |
| `AppState.kt` | the process's one state holder: providers, keys, session, catalogues, downloads, engines |
| `DesignKit.kt`, `Theme.kt`, `IosSheet.kt` | the iOS design system in Compose; sheets that track the finger |
| `ThemeEngine.kt`, `Themes.kt`, `ThemeDecor.kt`, `ThemeCards.kt`, `JumpCharacter.kt`, `ThemeRow.kt` | 1.2.0 themes (android leads): `ThemeSpec` is values on seven independent axes — palette (light/dark → `TeemoonPalette`), typography (display, body), shape (radii, outline, bubble, send), background (pattern + art layer), title (plain / sticker), character, motion — as data in `Themes.kt` (the poster layout, banner title, reply treatments, hero art, block face and square / flat shapes were the hidden coconut can's alone and were deleted with the hidden themes, the maintainer 2026-12-09: "Delete them"; tag `archive/hidden-themes`; a saved hidden id still reads through `ThemeMigration.hidden`); the engine reads fields only and names no theme (`ThemeAxesTest`). `ThemeDecor.kt`: the title, background and placement drawing; `ThemeCards.kt`: the theme page's words. The trust rules are the engine's (`drawnTitle`/`drawnShape`, `themeDecorAllowed`): trust screens mark themselves (`TrustSurface`). `JumpCharacter.kt`: the theme's jump character (`ThemeSpec.character`, data) at the composer's corner — the jump to latest when it would show (badge cue, a reaction from `JumpReactions`), the quick theme switch on a long press (`ThemeSwitcher`, provided by `MainActivity`, saving through `AppSettings.appTheme` as the theme cards do; the long press opens `ThemeRow.kt`'s row: every theme's character pops up from behind the composer in equal slots along its top edge, the slot nearest the finger re-themes live through a colour crossfade, the lift keeps it; drawn over the whole app by `ThemeRowHost` at the root, clipped to what the opaque panel leaves, from the panel and seat `ThemeRowAnchor` holds; #13: at the end (no jump) a TAP opens the same row sticky — up after the lift until a pick, a tap on the character again or a tap outside, which `ThemeRowHost`'s catcher swallows so nothing under it fires; with the jump available a tap still jumps); a character with mascot slots is the mascot; never hidden by the keyboard (`JumpCharacterGeometry.fit`) |
| `UiTestSeeding.kt`, `LaunchSeeding.kt` (src/seeding; a no-op `LaunchSeeding` in src/seedingOff for release) | what an armed debuggable launch may plant (journeys only); not compiled into the store build (tools/check_release_seeds.py) |

CompositionLocals: `LocalTeemoonPalette` (DesignKit), `LocalTheme`, `LocalOnTrustSurface`, `LocalTrustPresence` (ThemeEngine), `LocalSheetBottomInset`,
`LocalOnGroupedGround`, `LocalSubtitleShrinksToFit` (IosSheet),
`LocalRenderRecorder`, `LocalSourcesPresenter` (ChatCards).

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
 → *Adapter (OpenRouter, xAI, Fireworks, NVIDIA, Ollama, LMStudio), NearAIModelCatalog
 → LiveCatalogStore                             THE ONE cache of fetched lists
 → WhereProviderPresentation / WhereGetPolicy / WhereReadyRows / ModelBrowserDoor   what the Where sheet shows
 → AddEditProviderModel / EndpointProbe         the add/edit form's state and probes
```

The seam rule: every network call sits behind an injected
`fetch(url, headers, timeoutMs) → (status, body)`; `EndpointModelCatalog.liveFetch`
is the live one and `ModelCatalog.liveCatalog` passes it. Tests never open a
socket.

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

Guards: `GenerationEngineTest`, `TurnTextBeforeVerifyTest` and
`TruncatedPromptWarningTest` together pin the loop — run all three when
`run()` changes. `SseStreamParserTest` pins framing, `[DONE]`, the reasoning
keys and first-token timing; `OpenAiTransportE2EETest` pins that a decrypt
failure kills the stream and never renders ciphertext. Under near.ai E2EE v3
(iOS design notes (not published), E2EE v3) a sealed reply is opened line by line by
`E2EEReplyOpener` before the parser sees it, and no answer sends a request again
under v2: `OpenAiTransportE2EEV3Test` and the kit test `E2EEV3ConformanceTest`
(`conformance/vendor/e2ee-v3.json`) pin both.
Since E2EE v4 slice 2 a sealed near.ai send goes out as v4 (`E2EEV4.sealChat`, the model named by
`AttestationRecord.attestedModelName`); no answer sends it again as v3: HTTP 400 `unsupported_encryption_version` fails the
turn like any 400 (iOS, the maintainer 2026-12-08); replies open only through the v4 openers.
`OpenAiTransportE2EEV4SendTest` pins it; the v3 suites pin `E2EEVersionMemory.v3Only()`.

## confidential — attestation, E2EE, the verdict

The pipeline a near.ai session runs, and where each step lives:

```
AttestationService      fetch the record (gateway, model, GPU legs; independent retries)
 → TdxQuote             parse the TDX quote
 → DcapService          dcap-qvl over Intel PCS collateral (Collateral.kt)      — the native engine runs only on device
 → NrasService          NVIDIA remote attestation
 → TlsAttestationVerifier   the TLS probe against the attested leaf
 → ProvenanceService → ProvenanceVerifier   GitHub attestation → Sigstore / Rekor
 → ConfidentialSession.attestationState      the one verdict the UI reads
 → TrustVerdict / AttestationSummary / VerificationRun   every trust sentence the app may show
 → E2EE / E2EEStreamCodec / E2EEV3          sealing under the v3 field AAD, and the strict reply opener (E2EEReplyOpener)
```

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
`AttestationServiceTest`, `AttestationLegIndependenceTest`, the kit classes
(`CryptoKitVectorsTest`, quotes, collateral, sigstore, NRAS).
`DcapQvlDeviceTest` in `:app` is the only run of the real engine.

Re-verify values (backlog #10 part 2, iOS; display only): `VerifyOutcome.kt` types each verifier's answer by catalogue row
(iOS design notes (not published), rows 31-39 `DcapOutcome`, 47-56 `NrasOutcome`, 57-69 `TlsProbeOutcome` in `TlsProbeCheck`);
`verification` is the verdict the gates read, byte for byte what the verifier returned before (`VerifyOutcomeTest` freezes the strings).
Match on the case or on `row`, never on a reason string. `VerifyValues.kt` holds what one context recorded (`ConfidentialSession.verifyValues`,
cleared with the context): the fetch legs' host, address and status (`FetchLegLog`, `LegRecordingHttp`, `LegConnectionTap`), the list's
failure, the probe's two keys, the recipe digests. `LastPassing.kt` is `nearai-last-passing.json`, written once per passing record from
`trustSnapshot` and dropped with a provider's host. Nothing in the verdict sections reads any of it (`VerifyValuesGateGuardTest`'s scan).

Intel's per-FMSPC collateral and NVIDIA's key set are kept across launches in
`PublicAttestationCache.kt` (two files in `noBackupFilesDir`, public signed data
only; backlog #52 part 2). A hit only skips a fetch: dcap-qvl and the NRAS token
check still verify every use. The collateral's window is read from the signed
bytes on every load, never from a stored date; a dcap-qvl rejection removes the
disk copy; `AppState.remove` clears both files with the last near.ai setup.
Guards: `CollateralDiskCacheTest`, `CollateralDiskPcsStatusTest`,
`NrasKeysDiskCacheTest`, `:app` `AppStateClearsAttestationCacheTest`.

Backlog #52's head starts on top of the re-verify values: the enclave list is asked the moment the model key arrives and rides
`listHttp`, so a bound `FetchLegLog` still records it; the TLS head start runs through `ConfidentialSession.tlsSeam()` (the typed
`checkTls` the app wires, else `verifyTls`) and hands `verifyTls` a `TlsProbeRun`, so the probe values land as they would at adopt.
Guard: `AttestLegLogParallelTest`.

`IncidentWarning.kt` is the provider-incident warning (1.1.2): which published incidents match this chat by the
narrowest scope (image on the path, else model, else provider), and whether they warn everyday (open, or closed until the widened window end
plus 30 days) or in the expert view only, with `unplaced` per record on an unresolved path. `ConfidentialSession.incidentWarning(audit)` is an
extension in `ConfidentialSessionIncidentWarning.kt` so the session itself never reads the audits index (the send gate's tripwire). Kit
`conformance/vendor/incidentwarning.json` (`IncidentWarningKitTest`); the widened window is `IncidentWindow.kt`, shared with the exposure filter.

1.1.2 trust UI (android leads; iOS ports from the commit): `IncidentNotice.kt` is what the screens may show of an incident (the
summary verbatim, its audits page, the level). An OPEN incident (no `window.to`, or not closed) warns on every view with its own
"since <day>" phrase and marks chats up to now (the maintainer's rule; audit corrected 459e5e12's hold, 2026-11-26); every view reads
`ConfidentialSession.incidentNotices`, never the warning itself.
`IncidentDates` is the one window formatter (the exposure copy delegates). The expert rung is 1.1.1's (restored 2026-11-28,
private notes: 2A's "near.ai's checks" and NearChecks.kt are gone); its one 1.1.2 addition is the incidents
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

`IncidentExposure.kt` is the incident exposure filter (1.1.2): which messages of a chat may have
been seen in a published provider:nearai incident, from `isE2EE` rows and the audits index's `incidents` (decoded in
`confidential` `AuditIndex.Incidents`, no new host). Kit `conformance/vendor/exposure.json` (`ExposureKitTest`). An imported row
is told by its id's import-key shape (`wasImported`). `IncidentExposureCopy.kt` is the maintainer's approved copy, under a string guard;
`ExposureFilter.kt` (android leads) is where it is drawn: the chats list's chip and capsules while an incident warns everyday (the chip only with a marked chat), the
filter reached from the expert view after (Q1), the transcript divider's message, and "delete these chats" behind a confirm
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
