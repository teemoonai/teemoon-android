# Changelog

Every public release of teemoon for Android, newest first. Each GitHub release is the source of the Google Play build with the same number, rebuilt from its tag on a clean GitHub Actions runner; the reproducibility line says whether that rebuild matched the published APK. Full detail for 1.1.1 is in [docs/releases/1.1.1.md](docs/releases/1.1.1.md), and for 1.1.0 in [docs/releases/1.1.0.md](docs/releases/1.1.0.md).

## 1.3.3 (3925) — 2027-01-02

teemoon 1.3.3 builds its Kotlin SDK for near.ai from our public fork of near.ai's, [github.com/teemoonai/inference-sdk](https://github.com/teemoonai/inference-sdk). the app works the same as 1.3.2.

### Changed

- near.ai's SDK now comes from our public fork of near.ai's repository, [teemoonai/inference-sdk](https://github.com/teemoonai/inference-sdk), at one fixed commit, instead of a copy in this repository. Its code is the same as in 1.3.2.

## 1.3.2 (3924) — 2027-01-01

teemoon 1.3.2 runs on the newest version of our Kotlin SDK for near.ai, now with post-quantum encryption. It strengthens blocks on failed near.ai signature checks.

### Changed

- The near.ai checks and encryption run on the newest version of our Kotlin SDK, now with post-quantum encryption. If near.ai offers no post-quantum key for a model, teemoon uses the earlier end-to-end encryption and the trust page says so. The SDK also adds image generation and embeddings for other developers; teemoon doesn't use them.
- A failed signature check on a near.ai reply now blocks that model until near.ai passes a new check and you choose to send. Before, only the lock turned red. This covers messages, retries and chat titles.
- If a second reply fails before one checks out, the model stays blocked until the app is restarted.
- Privacy: teemoon uses sigstore's keys to check who built near.ai's images. If sigstore withdraws those keys, teemoon may ask its server once a minute until new ones arrive.

### Fixed

- A sound reply could be marked as failing its signature check, for example when near.ai had just added an enclave. A signature teemoon can't read or can't check now counts as missing: not verified, and not failed.
- When the connection closes before a reply's signature has arrived, teemoon asks for the signature once more. Before, the reply stayed unverified.
- The list of places shows a home server's new state as soon as its check ends. Before, it could show an old one.
- When the phone slept during a near.ai check, the check could count as new for up to an hour after it ended. Its age now counts from its start.
- A chat opened from a search result could show another part of the chat instead of the passage you searched for.
- The trust page could name a different model from the one you picked, when near.ai runs several models on one machine.

### Known limits

- A reply's signature arrives after the reply. If you send again before it is checked, that message still goes out, and the block starts with the one after it.
- The block isn't saved. It ends when the app is restarted.
- A reply that was cut off has no signature to check, so it doesn't block anything.
- If near.ai sends an out-of-date startup log for an enclave, teemoon can block sending to that model even though nothing is wrong with the enclave.

## 1.3.1 (3923) — 2026-12-29

teemoon 1.3.1 fixes one thing.

fixed

- near.ai's GLM 5.3 flash was blocked though nothing was wrong: teemoon read an outdated second copy of the enclave's log. teemoon now reads the copy that replays exactly to the value the enclave's hardware signed, takes every fact from it, and blocks sending if no copy does, or if the two copies say something different where both have an entry. The other copy may be shorter or longer, and nothing is read from it.

known limits

- near.ai sends the log twice, and only one of the two may be outdated for teemoon to go on. if the outdated one is the report's own `event_log`, the check in near.ai's sdk, which reads that one, still refuses the enclave and sending stays blocked.
- near.ai may still answer that GLM 5.3 flash is busy. teemoon no longer blocks it, but only near.ai can fix that. DeepSeek V4.1 Flash 1214 on near.ai works.

## 1.3.0 (3922) — 2026-12-28

teemoon 1.3.0 adds Claude and AMD enclave checks.

- verify and use near.ai models on AMD hardware, e.g. DeepSeek V4.1 Flash 1214 and Kimi K3.1 Pro
- supports Anthropic Messages API
- autodetect API keys and providers from pasted text for easier key import
- alpha: a layout for foldables. it works, but expect rough edges.

before you update

- needs Android 14. older phones stay on 1.2.1.

fixed

- in 1.2.1, several keys pasted on one line into one provider's form were saved as one key and sent to that provider. if you did that, replace those keys.
- a finished reply could stay on "thinking…".

known limits

- a reply with a wrong signature turns the lock red but doesn't block the next message yet.
- on Android tablets and unfolded phones, TalkBack can't read the chat yet. phones are fine.

### Added

- near.ai models on AMD hardware. DeepSeek V4.1 Flash 1214, Kimi K3.1 Pro and their abliterated variants run in AMD SEV-SNP enclaves, which earlier versions could not check, so sending was blocked. teemoon now checks each of these enclaves: its hardware report against AMD's certificate chain and revocation list, a minimum firmware level, the key your chat is sealed to, the request's nonce, and the launch record for the code it runs. When every check passes, the chat reads verified. Intel TDX models are checked as before.
- One limit, stated in the trust screen's expert view on a "key service" row: "near.ai's amd hardware report doesn't name the key service, so teemoon can't confirm which one gave this enclave its key." If near.ai's enclaves for one model name different key services, or only some name one, sending is blocked.
- If AMD's key server can't be reached and no valid certificate for the chip is kept on the phone, sending is blocked and the trust screen says so; there is no "send anyway". Certificates are kept on the phone after a report verifies with them, and AMD's revocation list until its own end date, so an outage does not block a chip already checked.
- Privacy: to check a model running on AMD hardware, teemoon asks AMD's key server (kdsintf.amd.com) for that chip's certificate. the request names the chip, not you or your chat. A model on Intel hardware causes no request to AMD.
- Anthropic's Messages API as a place. Add a custom server at api.anthropic.com, or any address ending /messages (near.ai's Claude, OpenRouter), and teemoon talks to it in Anthropic's own format: your key goes as x-api-key, the model list is the provider's live list, and web search works as it does on every place. It is plain TLS: the place is never labelled end-to-end encrypted, attested or verified, near.ai's /v1/messages included (near.ai serves it outside its enclaves). A key the provider rejects is not saved.
- A custom server needs only an address and a key: teemoon finds out whether it speaks chat completions or Messages, and in which header it takes the key. "advanced" shows what was found and lets you choose. Paste an Anthropic key and its address is filled in. Like every Messages place it is encrypted in transit only, never end-to-end. On a near.ai setup that uses /v1/messages, teemoon never offers end-to-end encrypted models or near.ai's "end-to-end encrypted" badges, checks a key the way that address reads it (x-api-key), and never follows a redirect to another server with the key. If you once sent to a model end-to-end encrypted, teemoon asks before it sends to that model without end-to-end encryption on any near.ai setup, including one that uses /v1/messages, and deleting one near.ai setup no longer forgets what another one sealed.
- Alpha: a layout for foldables. On an unfolded phone with a wide enough screen, the chats list sits beside the open chat. It works, but expect rough edges.

### Changed

- 1.3.0 needs Android 14. Phones on Android 10 to 13 stay on 1.2.1.
- When near.ai is busy, teemoon waits and tries your message again: up to four times, waiting no more than 20 seconds in all, checking everything again and encrypting it afresh each time. If near.ai is still busy, one card says so, with one retry button and the technical detail folded away. Other providers get the same card, without the automatic tries.
- Adding or editing a place, a key or a server opens inside the sheet that is already up, as a page with a back button, not as a second sheet over it.
- When a check can't be done because AMD's or Intel's service is busy or out of reach, teemoon says that, not that verification failed. Sending stays blocked, and the check runs again by itself when the service's wait is over or the network is back. The exception: when Intel can't be reached for the model host's own quote only, teemoon asks first, with "send anyway".
- A reply you stopped before its first word has a retry.
- "Nothing was sent" is said only when nothing left the phone.
- A reply you sent with "send anyway" while a check hadn't finished says so under it. "Failed its check" is said only when a check really failed; if one fails later, the line changes to that. The line is kept when the app is closed while the reply is still being written.
- When a check ends without an answer while your message waits for it, teemoon asks at once with the message held, instead of ending in an error card.
- The published proof of an image that verified is kept on the phone and verified again at each launch, so GitHub is asked far less.
- Privacy: to check who built near.ai's images, teemoon asks sigstore's server (tuf-repo-cdn.sigstore.dev) for the keys it uses now. it can see your IP address, the time and which version of the keys your phone has, not you, your chat or the image. It is asked about once a week, only when a near.ai image's signature is about to be checked, and no message waits for it. When the keys teemoon last fetched have expired and it has had no newer ones for a week, the expert view says so on the image's row.
- Re-verify you can see. On a near.ai chat's trust screen, "re-run verification" now shows "checking again…" while its check runs, and the button is off until it ends. When a check still fails, the line reads "tried again <time> · same result", or names the new reason when a different check failed.
- One reason, said once. When a check fails, the trust screen's header and the step under "your message" name the same check in the same plain sentence; before, the two could name different causes. Eight failures have their own sentence (for example "this model's enclave failed its hardware check.") and the rest show the send alert's own line; where the error behind a failure says more, that sentence is shown instead. The expert view shows each error under the check that raised it, with its code and a button that copies it whole.
- A re-verify waits for its own fresh check before it shows a verdict, however long that takes, and each check uses a new connection and reloads near.ai's list of endpoints. The open lock on a chat's title stays open while a re-verify runs.
- The chats list sorts by last activity: a chat moves to the top when a reply in it completes or is cut off. A reply you stopped, one that failed or one that couldn't be decrypted doesn't move it, and neither does sending a question, opening, reading or renaming a chat. On the first launch after the update, each existing chat takes its newest message's time, once; no message is changed.
- near.ai's gateway gets your API key only once its attestation has verified. The reports are asked for without it. So is the enclave list, unless this phone verified the gateway in the last hour or near.ai wants the key for the list, and then the key goes on a connection pinned to the gateway that verified.
- Five requests carry the near.ai API key to near.ai over ordinary TLS, outside the gateway pin: the chat request after "send anyway" on the ask for a gateway with no attestation, and its reply-signature fetch; a chat to a near.ai model outside its enclaves; a chat on near.ai's /v1/messages; and those two chats' title requests. The last three were in 1.2.0 too, and its list of nine left them out.
- The script you can copy from the trust screen, to check near.ai on your own computer, asks for near.ai's attestation reports without your API key; only `--full`'s chat checks use it, and not after a check has failed. It names a start script near.ai runs beside its containers and says that it doesn't check it, says when it can't read a Compose file safely, and its last line claims only the checks that ran. It finds the build attestation of near.ai's launcher through the published index that lists it, as the app does.
- The small status chip in a chat grows to fit its words: a label that wraps to two or three lines keeps its corners instead of cutting the corner words (seen at 320 dp with the largest text). A one-line chip is unchanged.

### Fixed

- Which services handle a near.ai chat is read from near.ai's attested nginx configuration by nginx's own rules. Before, text made to look like configuration, or a second rule teemoon passed over, could make the trust screen judge the chat by the wrong service and leave out a review that applies. No recorded near.ai configuration does this. When teemoon isn't sure of the configuration, it says that it couldn't trace the path.

### Faster

- Deleting a chat: the row leaves the list at the tap and the delete finishes in the background. Measured in the JVM test on the shipped store with the store's delete held for 1 s: tap to row gone was 1,055 ms before and 2.7 ms after. If a delete fails, the row comes back and the list says "couldn't delete this chat".
- "Delete all chats", "new chat" and opening a search result no longer wait on the database. Measured in the JVM test on the shipped store with the store held for 1 s: each call took 1,005–1,027 ms before and 1.2–4.4 ms after. If "delete all" fails, the chats still on the device come back and an alert says how many are left.

[`v1.3.0-3922`](https://github.com/teemoonai/teemoon-android/tree/v1.3.0-3922) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.3.0-3922) · [audit](https://github.com/teemoonai/audits/tree/main/client/teemoon-android) · reproducible: the verdict is on the [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.3.0-3922).

## 1.2.1 (3921) — 2026-12-17

### Added

- Settings ends with a version line, "teemoon 1.2.1 (3921)". A long press copies it.
- The near.ai incident card on the trust screen has an X. It hides the card for that incident on this device; the card comes back when the incident's published record changes (its status, its end or its summary). The X is display only: the one-time sheet, the expert view's incidents list, the locks and the send checks never read it.
- A tap on the theme's character, when the chat is at its end, opens the row of themes and leaves it open: a tap on a theme applies it; a tap on the character again, a tap anywhere else, or Back closes it and changes nothing. Scrolled back, a tap is still the jump to the latest message. In 1.2.0 a tap at the end only played the character's reaction.
- Saving a key says more. A key the provider accepts for an account with no credit (HTTP 402) is saved with "key saved, no credit" (near.ai, OpenRouter, Fireworks, xAI and custom servers; in 1.2.0 it was saved with no word, and the first message failed). NVIDIA and Brave Answers have no free request that can tell a wrong key from a right one, so the key is saved with "key saved, not checked"; a Brave Answers key that just passed your own "test connection" is saved without it. A key the provider rejects is still not saved, with one exception: a Brave Search key typed in Settings → search is stored before Brave answers, and stays stored if Brave rejects it.
- A Brave key added or changed in Settings → search re-asks the question that was waiting for web search, once, when Brave accepts the key and you are back on the chat. In 1.2.0 only the setup card under the reply re-asked.
- Before an on-device model download starts (2.4 to 3.4 GB), teemoon checks the phone's free space: what is left to fetch plus 500 MB. With too little, nothing is downloaded, the Where sheet stays open and the model's row says "not enough free space", with both figures.

### Security

- A question waiting for web search, re-asked after a key is accepted in Settings → search, goes only to the place it was asked of: the same provider, model and server address, path included. If any of them changed, the waiting question is dropped and sent nowhere. The setup card's re-ask is your own tap in the chat, and asks the place selected at that moment.
- Web search you turned off stays off. In 1.2.0, leaving the key field in Settings → search with the stored key unchanged saved it again, which turned search back on, and sent one fixed test search ("teemoon key check") to Brave with the key. Now only a key added or changed on that visit is saved, checked and re-asked for.
- Review findings and the chat's path through a near.ai enclave:
  - a finding whose reach depends on which services handle the chat is held as "not reviewed" (it doesn't turn the lock orange) only while teemoon is still tracing the path. In 1.2.0 it counted before any trace had run;
  - when the path can't be traced (the action log isn't bound to the hardware proof or couldn't be checked, it lists no actions, no host is named, a listed enclave has no report, or the files didn't load), a finding of the "leaks" class counts: the trust screen and the lock are orange, with "couldn't trace which services handle this chat on this node; a finding elsewhere on it may apply". A lesser finding is counted the same way, but the result stays "not reviewed" while anything there is uncovered, such as a listed enclave with no report. Every revision the log names as running is counted there too, which 1.2.0 did not do for a log that isn't bound;
  - on a traced path, a review page scoped to a service or image the chat doesn't pass through no longer colours the lock, whatever its class. In 1.2.0 only pages of the "leaks" class dropped out;
  - the trace follows a router to the engines its command line names, reads nginx's `server_name` the way nginx does (only the first `server_name` line of a server block is read), and is "ambiguous" when another location in the same server block proxies elsewhere or an engine has no revision in the log.
- A near.ai enclave whose own report never arrived, beside a list that loaded, is no longer reported as "not on near.ai's list". Nothing is sent either way; the ask is now "retry verification" or "don't send", and the trust screen says it couldn't finish the check, not that one failed. A report that names no listed enclave still blocks as before.
- After a message that went out without end-to-end encryption, a re-verification that brings back a new attestation record clears that message's block, whether or not the record then passes: the new record's own checks decide the next send. One that brings back no record leaves it.
- When Intel's collateral fails verification, the cached copy is dropped, so "retry verification" asks Intel again. In 1.2.0 the cached copy was reused and the failure repeated until the app was relaunched.
- Three new files in the app's no-backup storage: Intel's collateral (public, signed data; verified again on every use and never used past its validity), NVIDIA's key set (public; it comes over TLS with no signature of its own to check, and is used for at most an hour), both deleted when the last near.ai setup is removed, and the last passing near.ai check per host and model (the gateway's attested and served TLS keys, the model's signing key, the model server's TLS key, both enclaves' measurements, the compose hash, the model's file hash with its recipe's commit and path, Intel's TCB status and a time; no message, API key, nonce or IP address; an entry older than 30 days is ignored, and leaves the file at the next write; nothing reads it yet).

### Changed

- near.ai's incident notice is information only. It no longer turns the title lock or the trust screen's verdict orange, whether or not the sheet was read and whether or not the incident is open; a plain near.ai chat shows no lock for it. The lock takes the colour of the trust screen's verdict. The one-time sheet, the card and the chats filter are unchanged.
- Orange warning marks (the incident sheet's triangle, the orange lock, the trust screen's shield and triangles, the chats filter) are one orange in every theme, #FF9500 in light and #FF9F0A in dark. Orange text is unchanged.
- near.ai's checks start earlier. Coming back to the app, or sharing into it, starts the re-check a send would start when the last check is over 10 minutes old or has no key. The check of the model server's TLS key starts beside the attestation fetch, the list of enclaves is asked for as soon as the model's key arrives, and Intel's collateral files are fetched side by side. Intel's collateral and NVIDIA's key set are kept across launches (above). What a send requires is unchanged.
- Themes that were never offered, and unreferenced code, are deleted. Nothing visible changes.
- List prices are refreshed (2026-12-16); one new Fireworks model is priced.

### Fixed

- Retrying a question that has photos keeps the photos and sends them again. In 1.2.0 the retry sent the text alone and the photos were deleted from the chat and the phone. If the model can't read images, the retry is refused before anything is deleted: the question, its photos and the old reply stay. (Android only: on iOS the photos were never at risk)
- Markdown: a "$" in a reply is always text and never swallows bold text. (Android only)
- The model chip shows the model's name as the provider's model list gives it, not its raw id. (Android only)
- The title capsule is one line high when a chat has no trust caption; "browse models" opened from the trust screen closes with an X, not "cancel", and opened from the Where sheet it leads with a back arrow; a sheet's header buttons sit concentric with the sheet's corner. (Android only)
- An on-device model with no network and no Brave key no longer shows the Brave key setup card in the middle of an answer.
- Turning the developer card off after a reply no longer leaves an empty gap under it.
- A chat whose first reply went out on "send anyway" gets its generated title with the first later reply whose send needs no ask. In 1.2.0 it never got one. The owed title is remembered in memory only: if the app is restarted first, the chat gets no generated title.
- A streamed reply is drawn once per network read. A sealed near.ai reply used to redraw once per piece of text, which made scrolling stutter while it streamed. (Android only)
- A photo's thumbnail in the chat is an average of the photo's pixels; fine patterns no longer turn into streaks. (Android only)
- The Where sheet's phone tab no longer shows an empty "get" section, or its memory line, when both on-device models are downloaded. (Android only)
- With the keyboard down, a press on the theme's character wakes it at once, so a long press opens the row of themes. (Android only)

[`v1.2.1-3921`](https://github.com/teemoonai/teemoon-android/tree/v1.2.1-3921) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.2.1-3921) · [audit](https://github.com/teemoonai/audits/tree/main/client/teemoon-android) · reproducible: the verdict is on the [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.2.1-3921).

## 1.2.0 (3920) — 2026-12-09

### Added

- Themes. Settings → appearance → theme opens a grid of 7 themes, each drawn as a small chat; a tap applies one. A theme sets the colours, the background pattern, the fonts and the character: teemoon's moon, mochi's bunny, nap cat, pond's frog, slow sloth, axolotl and shiba. Every screen takes the theme except the trust screens.
- Each theme's character stands on the composer's top edge. A tap plays its reaction; a long press opens a row of the themes, and sliding along it previews each one, with a tick per theme passed. Its idle motion rests after 4 s without a touch, scroll, reply or typing. TalkBack offers "next theme" and "previous theme".
- Light mode. Settings → appearance → mode is automatic (follows the phone), dark or light. Every theme has a light and a dark look.
- Jump to the latest message: scrolled back more than one screen, the theme's character becomes the jump; one tap glides to the end. TalkBack reads "jump to latest".
- Chat titles. After a new chat's first reply, the app asks the chat's own model for a short title, once, through the same send checks as a message: sealed when the chat is sealed, and never sent when that send would ask or block. Chats with an on-device model keep their first message as the title. Settings → chats → "generate chat titles" turns it off (on by default). A chat you renamed is never retitled; existing chats are not retitled.
- Rename a chat with a long press on its row in the chats list, or on its title.
- near.ai's November incident (6–8 November 2026): the first time a near.ai chat opens, it shows a one-time sheet about the incident.
- Until that sheet has been read on this device, the lock on a near.ai chat's title is orange; while an incident is still open, it stays orange whether or not the sheet was read.
- The incident card stays on the trust screen, and "show chats that may have been exposed" stays offered, until 30 days after the later of the incident's end and the day this device first loads the incident; after that the incident stays in the trust screen's expert view. The warning also shows on plain near.ai chats, such as Kimi K3.
- A filter in the chats list, offered to near.ai users while a near.ai incident is published: "may have been exposed" shows only those chats, as a token in the search field; "delete these chats" deletes them from this phone after a confirm (not any copy near.ai kept). The incident sheet's "show chats that may have been exposed" opens the list filtered. The filter marks only end-to-end encrypted messages sent in the window, since teemoon can't tell which unencrypted messages were sent.
- The trust screen's everyday view leads with one ladder and a status line; its sealing step names the encryption version the request used ("…using near.ai's encryption (v4)."). The expert view keeps 1.1.1's layout and adds a card for a near.ai incident on the chat, after the chain.
- The lock on a sealed chat's title follows the trust screen's verdict: green only when the trust screen shows the chat verified; orange when it shows a warning, including a near.ai incident until its notice has been read on this device and always while an incident is open; red when a check failed.

### Security

- Sealed near.ai messages use near.ai's E2EE v4: the whole request body goes in one padded envelope sealed to the model's enclave key and bound to the reply key, the path and the model; each reply is keyed from that request's shared secret and bound to its nonce. A reply that doesn't open, a stream without its authenticated end, or a plaintext chunk fails the turn. The request names the model id the enclave's attestation answered with. No answer from the server makes the app send a request again under an older version or in plaintext: an "unsupported encryption version" answer fails the turn like any other error, and the next send is v4 again.
- near.ai's gateway: its TLS key must be the one its verified quote's `report_data` commits to, and a key that doesn't match blocks the send; a gateway quote that doesn't verify on the phone gives no pin, so a sealed send asks first. Its boot log, when it serves one, must replay to its quote, and a mismatch blocks; a gateway that serves no boot log passes. Sealed near.ai requests (the chat, its tool rounds, its title and the signature fetch) go over a connection pinned to that attested key, on top of the system's certificate and hostname checks; a connection outside the pin sends nothing. When near.ai returns no gateway evidence, a sealed send asks first; "send anyway" then sends it sealed over ordinary TLS, not pinned.
- The send gate follows near.ai's SDK rule: the enclave the app read must be one near.ai lists, else the send is blocked; its own boot log missing blocks, as a listed copy's does; instance ids come from the replayed boot log, never the unsigned `info.instance_id`. A list of enclaves that doesn't load, comes back empty or is over its cap blocks the send, with "retry verification" and "don't send".
- Fewer things block a send than in 1.1.1. Image provenance (tracing the enclave's image digests to published Sigstore signatures) is information only: a digest that doesn't trace, or a lookup that couldn't run or is still running, shows on the trust screen and never blocks, asks or holds a send. An enclave with no compose-manager quote passes; in 1.1.1 a listed one asked first. Still blocking: an action log its compose-manager quote contradicts, a boot log that contradicts the quote or is missing, and a running compose file or model recipe that doesn't hash to the pin in the action log. That file comparison runs after the hardware and key checks and never holds a send; a mismatch it finds after a send blocks the next one, and an attestation refresh of the same identity doesn't forget it.
- A key near.ai rejects: checked once on save, and a rejected key is not stored; rejected during the enclave checks, the ask is "fix key" or "don't send", never "send anyway".
- A near.ai model that is retired moves to its reviewed successor at launch, and the app says so; if you had sent to the old model sealed, the replacement asks once before its first send without encryption, as the old one would have.
- The trust screen's time line reads "checked …" instead of "verified …".
- The 1.1.1 entry's "Moved to 1.1.2" items:
  - a shared or pasted image is read only from another app's `content:` address, never the app's own;
  - the import staging copy stops at half the free space less 256 MiB, and a partial copy is deleted;
  - a sealed request body's top-level keys are an allow-list; the eight sampling keys must be numbers, and `tool_choice` only `auto` or `none`; a field that asks for a reply in plaintext is refused at any depth;
  - an action log's commit and file path are checked (a 40-hex commit, a plain relative path) before any raw GitHub URL is built;
  - a release build logs one fixed word per turn warning, never its text, and chat search logs an error's type, never its text;
  - the credits no longer list Coil, which the app doesn't ship;
  - the screenshot seams read nothing in a release build;
  - every app data domain is excluded by name from cloud backup and device transfer (backup was already off), including the list of models sent to sealed;
  - when that list can't be read, the app asks before a plain send instead of treating it as empty;
  - near.ai's gateway is pinned (above).
- UI-test seeding is compiled out of the store build, and each release artifact is checked for its keys before it is published (`tools/check_release_seeds.py`).
- The API key for a send to a self-hosted server comes from that chat's own setup: switching the selected setup just after a send no longer sends the newly selected setup's key to the self-hosted server (audit LOW, carried from 1.1.1; fixed).
- A setup address is classified by the host the connection actually goes to, so a user name, query or fragment that ends in "near.ai" or looks like a private address no longer makes the app treat it as near.ai or as a machine at home (audit LOW, carried from 1.1.1; fixed).
- The "may have been exposed" filter marks a question by what was actually sent: a question sealed while near.ai's proof was still loading is stored as encrypted, and a plain retry keeps an earlier encrypted mark (audit LOW; fixed).

### Changed

- The 1.1.x accent colours are replaced by the themes; a saved accent colour opens on the nearest theme.
- A chat without a generated or chosen title shows its first message's text, else "image"; never blank. Chat search matches the title a row shows.
- The composer's placeholder reads "ask anything".
- "retry verification" joins a check already running instead of starting a second; a failed fetch never leaves the sealed step spinning.
- Fireworks prices are re-read: five new serverless models are priced.

### Fixed

- The incident sheet's dates never break across lines.
- A single `~` in a reply is text; only `~~` strikes through.
- The launch's tidy-up of retired models no longer crashes on its first notice, and the notice stays until you dismiss it.

### Known issues

- An enclave near.ai's key service admits but near.ai doesn't list is not checked. Which enclaves get the key is decided by near.ai's key service, which the app can't check today. Since image provenance no longer asks, an allowed send says the key is in genuine, current Intel TDX hardware with accepted NVIDIA evidence; it doesn't say that hardware runs near.ai's published software (audit MEDIUM, carried).
- The running-file comparison is not awaited: the first sealed message after a launch, or after a setup or model switch, can leave before a mismatch near.ai serves is found. The next send is blocked (audit LOW).
- Nine requests carry the near.ai API key to near.ai over ordinary TLS, outside the gateway pin: the gateway's attestation (the request the pin is learned from); the model's attestation through the gateway; the model's attestation on its direct host (`<slug>.completions.near.ai`, from near.ai's directory or derived from the model id); that host's report (GPU evidence, action log); the list of enclaves; the reply-signature fetch when no gateway key was attested; the chat request after "send anyway" on the no-gateway-evidence ask; the key check when you save a near.ai key; and near.ai's model list. Each goes only to a near.ai host, and a redirect to another host drops the key; the limit is that an interceptor the pin would stop on the chat request receives the same key on the attestation requests before it. The trust screen's expert limit row says so. (iOS counts eight: it doesn't count the "send anyway" chat request separately.)
- On some near.ai chats whose path a review resolves (GLM), iOS can show the trust screen and lock green where Android shows orange; Android is never greener than iOS there.
- The trust screen's sealed step says the network and near.ai's gateway don't have or hold the key; the app checks that the key is in each listed enclave's hardware proof, not what the gateway holds (audit LOW, accepted 2026-11-20).
- The expert view's "known code" line says the operator "can't swap in a version that logs your chats". It shows only after the running images matched near.ai's published builds and no review warns, but the sentence is still stronger than what was checked (audit LOW).
- The isolated image decoder's reply is bounded in type and size, but its bytes are not checked against that type before the main process opens them (1.1.0 audit INFO, carried).
- The session's and the verifiers' diagnostic lines reach the system log in a release build: setup and model ids, near.ai host names, statuses and hashes, never a key, a body or message text.
- xAI retired `grok-build-0.1`. A Grok place still set to it fails every send; pick another Grok model.
- R8 shrinking is still off, which draws Play's obfuscation notice; to be fixed before February 2027.

[`v1.2.0-3920`](https://github.com/teemoonai/teemoon-android/tree/v1.2.0-3920) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.2.0-3920) · [audit](https://github.com/teemoonai/audits/tree/main/client/teemoon-android) · reproducible: the verdict is on the [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.2.0-3920).

## 1.1.1 (3919) — 2026-11-21

### Changed

- The trust screens say who holds the key: "near.ai's key service decides which secure enclaves get that key". They also say what teemoon found for the enclaves near.ai listed: checked, couldn't load the list, checking, couldn't finish, or one failed.
- Lines that claimed more than the app checks are gone: no trust string says only the model can read the chat, or that near.ai's gateway can't decrypt it.
- "send unencrypted" is now "send without encryption".
- A sent question glides to the top of the chat over 0.4 s (was 0.25 s).
- List prices for your own OpenAI, Google, DeepSeek and Mistral keys are refreshed (snapshot 2026-11-19).
- The release workflows run `tools/check_store.py` from the tag's own tree again, not from `main`.

### Security

- Every model enclave near.ai lists for a model holds the key a sealed message goes to, and each is now checked before a message is sealed to it: its quote with Intel (DCAP: the quote's chain, collateral and TCB status), its GPU evidence with NVIDIA, its compose manager's action log and its boot log. A listed enclave that fails blocks the send; one that couldn't be checked asks first. The trust screen's "reviewed" row now covers what every listed enclave runs. This fixes the 1.1.0 MEDIUM for the enclaves near.ai lists.
- A quote's attestation key must be Intel's TD Quoting Enclave's: the QE report is signed by the PCK leaf, its report_data is sha256 of the key and its auth data, and the TD QE identity matches, MISCSELECT included.
- The "reviewed" row is the worst across every listed enclave, each scoped by everything its host runs.
- A held send names its reason: a listed enclave that failed its check, one that holds a different key, or listed enclaves that name different key services.
- near.ai's list of enclaves is capped at 4 MB and 8 entries, and its request is cancelled at its time limit.
- A near.ai model you've sent to sealed asks once before its first plain send (the 1.1.0 audit's accepted LOW).
- A model key with no readable quote blocks the send; it used to read "still checking" and offer to send anyway.
- Each listed-enclave check is pinned by a test that fails when the check is broken (mutation-tested).

### Moved to 1.1.2

- The 1.1.0 audit's remaining INFO items: the share and paste URI gate, a size cap on the import staging copy, bounds on the isolated decoder's reply, an allow-list for unsealed request fields, validation of action-log strings before they go into a URL, log hygiene, the credits list, and screenshot seams.
- Explicit backup excludes for the list of models sent to sealed (backup is already off for the whole app).
- A fail-safe for that list when the app can't read it: in 1.1.1 an unreadable list counts as empty, so the ask above doesn't come.
- A TLS pin for near.ai's gateway.

### Known issues

- near.ai's key service decides which enclaves get a model's key. teemoon checks the enclaves near.ai lists, not an enclave the key service admits that near.ai doesn't list; near.ai has to fix that (audit MEDIUM, narrowed).
- near.ai's quotes are not bound to the caller.
- The TLS connection to near.ai's gateway is not bound to an attested enclave.
- Re-verifying `v1.1.0-3918` needs the release workflows as they were on `main` at `35766b6`, because that tag's tree has no `tools/check_store.py`; its verified verdict stands.
- xAI retired `grok-build-0.1`. A Grok place still set to it fails every send with "Grok endpoint not found (http 404). check the server address in settings → places & keys."; pick another Grok model. A clearer message is planned for 1.1.2.
- R8 shrinking is still off, which draws Play's obfuscation notice; to be fixed before February 2027.

[`v1.1.1-3919`](https://github.com/teemoonai/teemoon-android/tree/v1.1.1-3919) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.1.1-3919) · [audit](https://github.com/teemoonai/audits/tree/main/client/teemoon-android) · [full notes](docs/releases/1.1.1.md) · reproducible: the verdict is on the [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.1.1-3919).

## 1.1.0 (3918) — 2026-11-18

### Added

- Images in chats: take a photo, choose photos, paste, or share them in; up to 10 per message, resized on the phone with location and other metadata removed.
- Every image is decoded in an isolated process, so the original image bytes never meet a parser in the main process; the main process decodes only the re-encoded copy.
- Phone models (Gemma 4 E2B and E4B) read images when the phone has the memory for it.
- Import from near.ai Private Chat, read on the phone with no network request; chat search also matches titles.
- Reply markers say how each reply ended: didn't finish, stopped, or cut short.

### Changed

- The composer is one panel, with "+", the where chip, the web chip and send in one row.

### Fixed

- Every attached image reaches the phone model, and stopping, retrying or deleting a chat mid-answer no longer writes to the wrong turn.

### Security

- The 1.0.6 audit's MEDIUM and two display LOWs are fixed; nothing leaves while the chip reads verifying.

### Known issues

- Found after release (audit MEDIUM): only the first listed near.ai enclave is verified, but every enclave near.ai's key service admits under the app id holds the same key. Fixed in 1.1.1 for the enclaves near.ai lists; an enclave the key service admits that near.ai doesn't list is still not checked.
- Accepted for this release: a near.ai model used sealed can turn proxied on a changed model list with no alert. Fixed in 1.1.1: it asks once before the first plain send.
- R8 shrinking is off, which draws Play's obfuscation notice; to be fixed before February 2027.

[`v1.1.0-3918`](https://github.com/teemoonai/teemoon-android/tree/v1.1.0-3918) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.1.0-3918) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.1.0-3918-ee2c8b3.md) (QUALIFIED-PASS) · [full notes](docs/releases/1.1.0.md) · reproducible: **verified**, 198 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/44283096289)).

## 1.0.6 (3917) — 2026-10-23

### Changed

- Reasoning defaults to low, for up to 11× faster first token (near.ai GLM 5.3 Flash 14.6 s → 1.3 s, Fireworks 5×); long-press a reply and tap think harder to re-ask at high.
- Prompt caching fixed: Fireworks GLM 5.3 Flash reused about 0% of earlier input, now up to 90% per message.
- NVIDIA's default model is Nemotron 3.5 Lightning; a setup on the retired Nemotron 3 Super moves to it and says so once.

### Security

- near.ai reply signatures are checked against a key bound in a DCAP-verified model quote.
- NVIDIA GPU attestation tokens and the TLS probe's quote are verified too.

### Fixed

- Deleted chats stay deleted.

### Known issues

- MEDIUM (audit addendum 2026-11-06): an unpublished image beside a recipe-hash mismatch sent unasked. Fixed in 1.1.0.
- Two display LOWs (same addendum). Fixed in 1.1.0.
- MEDIUM (audit addendum 2026-11-19): only the first listed near.ai enclave is verified, and the listed enclaves share one key. Open in 1.1.0.
- LOW first recorded by the 1.1.0 audit, present here: a model used sealed can turn proxied with no alert.

[`v1.0.6-3917`](https://github.com/teemoonai/teemoon-android/tree/v1.0.6-3917) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.0.6-3917) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.0.6-3917-63cef55.md) · reproducible: **verified**, 194 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/39933128464)).

## 1.0.5 (3916) — 2026-10-15

### Changed

- A Fireworks setup saved on Kimi K2.6, which Fireworks retired, moves to Kimi K3 at launch and shows the new price once.

[`v1.0.5-3916`](https://github.com/teemoonai/teemoon-android/tree/v1.0.5-3916) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.0.5-3916) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.0.5-3916-34e5566.md) · reproducible: **verified**, 193 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/38820724755)).

## 1.0.5 (3915) — 2026-10-15

### Added

- Developer mode shows on-device speed for every on-device reply: decode, prefill and the backend.

### Changed

- Fireworks starts on Kimi K3; OpenRouter list prices refreshed.

[`v1.0.5-3915`](https://github.com/teemoonai/teemoon-android/tree/v1.0.5-3915) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.0.5-3915) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.0.5-3915-d8e6854.md) · reproducible: **verified**, 193 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/38806489873)).

## 1.0.4 (3913) — 2026-10-15

### Changed

- On-device engine updated to LiteRT-LM 0.18, with LiteRT 2.3 for the Pixel and Snapdragon NPU libraries; no UI, copy, network or data changes.

[`v1.0.4-3913`](https://github.com/teemoonai/teemoon-android/tree/v1.0.4-3913) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.0.4-3913) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.0.4-3913-317b040.md) · reproducible: **verified**, 193 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/38757406278)).

## 1.0.4 (3912) — 2026-10-14

### Added

- Snapdragon 8 Elite NPU support through LiteRT 2.2.0's Qualcomm dispatcher and QNN 2.50.0, with speculative decoding.
- The Pixel 11 (Tensor G6) NPU is used, through the `android.hardware.npu` manifest declaration.
- Notification channels; a notification never shows reply text.

### Security

- Copied keys expire from the clipboard.

[`v1.0.4-3912`](https://github.com/teemoonai/teemoon-android/tree/v1.0.4-3912) · [GitHub release](https://github.com/teemoonai/teemoon-android/releases/tag/v1.0.4-3912) · [audit](https://github.com/teemoonai/audits/blob/main/client/teemoon-android/v1.0.4-3912-7f504ca.md) · reproducible: **verified**, 193 entries matched, signature set aside ([run](https://github.com/teemoonai/teemoon-android/actions/runs/38652795965)).
