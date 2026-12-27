# near.ai's verifier modules in Jetpack JavaScriptEngine (for 1.2.2)

**Since the move onto the shared SDK (docs/SDK_ADOPTION.md, step 1, 2026-12-22)** the engine below lives in
`vendor/nearai-inference-sdk-mobile/kotlin/verifier`, reviewed there, and the modules are newer: `snp-tdx-verifier.wasm`
`8530ddab…` (was `a0625d53…`; `fbf7b94a…` until 2026-12-24) and `dcap.wasm` `754c9508…` (was `b562e68d…`; `4299183b…` until 2026-12-24, the same replies byte for byte). What changed for the app: `WasmEngine` is internal
and the app holds an opaque `VerifierEngine`; `Unavailable(reason)` is split into `EngineUnavailable(reason)` (this phone cannot
run it) and `Unavailable` (a fault that clears); a call that would start the engine on the main thread is refused
(`CalledOnMainThread`); `prepare` returns the report instead of AMD's paths, `snp_collateral_paths` names those, and
`verify_snp_report` takes the report, so the app holds that report to the attestation itself (`NearSdkSnp.report`); six self-test
requests and 38 cross-check requests (were four and 28). Since steps 4 and 5 the app calls no module itself: near.ai's SDK asks the
engine for a report's own checks (`AttestationVerifier`, `IntelCpuVerifier`, `AmdCpuVerifier`), through `NearReports.kt` and `NearSdk.kt`.

Design only. An implementer follows this top to bottom; section 10 is the order of work.

**The maintainer's call, 2026-12-20:** Android runs near.ai's two pinned modules (`snp-tdx-verifier.wasm`
`a0625d53…`, `dcap.wasm` `b562e68d…`; the hashes in `vendor/nearai-inference-sdk-mobile/wasm/SHA256SUMS`, unchanged) in
`androidx.javascriptengine:javascriptengine:1.0.0` (V8, in WebView's isolated sandbox process) instead of Chicory.

Measured on a Pixel 10 Pro (Android 17, WebView 159), by the probe that led to the call: warm median 20 to 24 ms (SNP) and
23 to 29 ms (DCAP); first call 100 to 190 ms; 40 to 80 ms per isolate; 484 ms to connect the sandbox, once per process;
replies byte-identical to Node's; a runaway loop stopped by `isolate.close()` from another thread in 5 ms with the sandbox
still usable.

## 0. Shape

```
SnpTdxVerifier / DcapVerifier        SDK, public API unchanged; JSON, binding rules, typed results stay as they are
        │  request bytes → reply bytes
   WasmEngine (interface, pure JVM)
        ├── JsSandboxEngine          Android: JavaScriptEngine. The only engine in the app.
        └── NodeEngine               test fixture: the same glue and modules under `node` (JVM tests, CI)
```

```kotlin
/** Runs a pinned module once. Blocking; a thread interrupt cancels it (VerifierException.Cancelled). */
interface WasmEngine {
    /** The module's reply bytes, or a VerifierException. Never a partial or guessed reply. */
    fun call(module: VerifierModule, request: ByteArray, limits: VerifierLimits): ByteArray
    /** Makes the next call cheap. Decides nothing, returns nothing, keeps no failure. */
    fun warmUp() {}
}
```

- `VerifierModule` gains `shape` (`ALLOC_RUN` for SNP/TDX, `WASI_COMMAND` for DCAP) and `selfTest` (section 5).
- `SnpTdxVerifier(engine, limits)` and `DcapVerifier(engine, limits)` replace the `Engine` enum and `WasmProgram`.
- `NearSdkVerifiers.engine: WasmEngine?` is set once in `AppState` beside `warmVerifiers`. Unset means
  `VerifierException.Unavailable("no engine")`: a test or a wiring mistake fails closed.
- **No new `VerifierException` subclass.** Every engine failure is one of the existing ones (`Unavailable` gains a typed
  `reason`, section 11), so `NearSdkVerifiers.classify` (exhaustive, reviewed) does not change, and every engine failure is already `SdkFailure.LOCAL_FAULT` →
  `DcapVerification.CouldntCheck.INTEL_LOCAL_FAULT` / `AMD_LOCAL_FAULT` → `FailedCheck.CHECK_UNFINISHED`, severity HARD, no
  send-anyway (the couldn't-check binding,, 2026-12-19). No new trust copy.

| What happened | Exception (existing) |
| --- | --- |
| No sandbox, no WebView, WebView below the floor, a feature missing, sandbox dead after one reconnect, self-test mismatch, glue or a self-test asset off its pin | `Unavailable(detail)` |
| Module bytes off their pin | `ModuleHashMismatch` |
| Deadline | `DeadlineExceeded` |
| Isolate heap limit, or guest memory above `maxMemoryPages` | `MemoryLimitExceeded` |
| Nonzero `proc_exit`, wasm trap, entropy pool exhausted, unexpected imports/exports, any JS exception | `Trap(detail)` / `UnexpectedImports` |
| Reply above `maxOutputBytes` | `OutputTooLarge` |
| The glue's envelope is not what section 1 describes | `InvalidOutput` |
| Caller's thread interrupted | `Cancelled` |

## 1. The JS glue and the WASI shim

One fixed file, `verifier-glue.js`, a Java resource beside the two `.wasm` files (so the JVM tests and the app read the
same bytes), about 340 lines, no dependencies, strict mode. The isolate has no web APIs: no `crypto`, `TextEncoder`,
timers or console are assumed.

**A platform-neutral glue** (security review of this plan, 2026-12-20): iOS runs the modules in WasmKit (in-process); Lockdown Mode doesn't affect it. The glue is platform-neutral so a later iOS engine could use it (the maintainer's call, 2026-12-20: iOS
stays on WasmKit for 1.2.2). So the glue names no platform: every byte input is an argument (an `ArrayBuffer`, a typed
array, a base64 string, or a promise of one), and how a host produces it is the host's.

The interface, on a frozen, non-writable `globalThis.__verifier` (evaluating the file returns `"verifier-glue-ready"`):

| Export | Arguments, in order | Returns |
| --- | --- | --- |
| `probe()` | none | `"ok"`, `"no_webassembly"`, `"compile_failed"` or `"wrong_answer"`; synchronous, promise-free |
| `load(kind, module)` | `"snp"` or `"dcap"`; the module's bytes | a promise of an envelope; once per kind per isolate |
| `call(kind, request, entropy, maxOutputBytes, maxMemoryPages)` | kind; the request's bytes; the entropy's bytes for `"dcap"`, `null` for `"snp"`; two non-negative integers | a promise of an envelope; a fresh `Instance` per call |
| `toBase64(bytes)` | a `Uint8Array` | canonical padded RFC 4648 base64 |
| `fromBase64(text)` | a string | a `Uint8Array`; throws on anything but canonical padded base64 |
| `faults` | | the ten codes, a frozen array |

What the Android host evaluates in an isolate, and nothing else:
1. the glue source, once;
2. `__verifier.probe()`;
3. once per isolate, `__verifier.load("<kind>", android.consumeNamedDataAsArrayBuffer("module:<kind>"))`;
4. per call, `__verifier.call("<kind>", android.consumeNamedDataAsArrayBuffer("request:<n>"), <entropy>, <maxOutputBytes>,
   <maxMemoryPages>)`, where `<entropy>` is `android.consumeNamedDataAsArrayBuffer("entropy:<n>")` or `null`: built from an
   enum and three ints. **Request data never appears in evaluated source**; it travels as named data.

Named data (`isolate.provideNamedData`; a name is used once per isolate, so each carries the call's sequence number `n`):
`module:<kind>` (once per isolate), `request:<n>`, `entropy:<n>` (64 bytes from `SecureRandom`). A host that passes
arguments to a function call instead (a web view's async call API, say) passes base64 strings; the glue treats both alike.

```js
// load and call resolve to a JSON string, always; never reject.
//   {"ok":"<canonical padded base64 of the reply bytes>"}
//   {"fail":"<code>","detail":"<text, at most 200 chars>"}
// The ten fault codes (faults), seven from load and call, three from probe:
//   exit | output_too_large | memory_limit | entropy_exhausted | unexpected_imports | bad_exports | trap
//   no_webassembly | compile_failed | wrong_answer
// A bad kind, a byte input that is not bytes or base64, a limit that is not a non-negative integer, entropy for snp or none
// for dcap: trap.

function callAllocRun(module, request, maxOut, maxPages)        // snp: alloc(len)->ptr, run(ptr,len)->i64 (a BigInt)
function runCommand(module, request, entropy, maxOut, maxPages) // dcap: _start, stdin=request, stdout=reply
function wasi(state)   // the six functions below, closed over this call's state
```

Rules for both shapes:
- `new WebAssembly.Module(bytes)` once per isolate; **`new WebAssembly.Instance` per call**. No guest memory, global or
  table survives a call (upstream's rule: "each invocation owns a fresh Wasm instance and its linear memory").
- Before instantiating, every entry of `WebAssembly.Module.imports(module)` must be on the expected list (SNP: no import at
  all; DCAP: one of the six below, each `wasi_snapshot_preview1`, kind `function`); a module may import fewer of the six
  (the test modules do), never another. The exports must be `memory` plus `alloc`,`run` or `_start`. Otherwise
  `unexpected_imports` / `bad_exports`. **This is the deny list:** the import object holds exactly those six names, so any
  other import cannot link. (Round 3 of the security review: this said "must equal the expected list exactly", which the
  glue never checked; the rule above is what it does.)
- Every pointer, length and count from the guest is read as unsigned (`>>> 0`) and bounds-checked against
  `memory.buffer.byteLength` before use. `memory.buffer` is re-read on every use: it is detached when the guest grows.
- The reply returns as base64 (the glue's own encoder: an isolate has no `TextDecoder`, `btoa` or `Buffer`), which keeps
  the bytes exact across the string return. The host accepts canonical padded base64 only, so one reply has one spelling.
- After the guest returns, `memory.buffer.byteLength > maxMemoryPages * 65536` is `memory_limit`, even with a reply in hand.
  (`dcap.wasm` declares no maximum; `snp-tdx-verifier.wasm` declares 2048 pages.)

The six WASI calls (errno: 0 success, 8 `EBADF`, 21 `EFAULT`, 28 `EINVAL`; same behaviour as the Chicory host they replace):

| Call | Behaviour |
| --- | --- |
| `fd_read(fd, iovs, n, nread)` | `fd != 0` → 8. `n > 1024` → 28. Any iovec or `nread` out of bounds → 21. Copies from **the request bytes only**, advancing a cursor; at the end it reads 0 bytes. |
| `fd_write(fd, iovs, n, nwritten)` | `fd` not 1 or 2 → 8. `n > 1024` → 28. Out of bounds → 21. A zero-length iovec adds nothing. fd 1 appends to the reply buffer; passing `maxOutputBytes` aborts the call with `output_too_large` (not an errno: the guest must not carry on). fd 2 is counted and dropped, never stored. |
| `environ_sizes_get(count, size)` | Out of bounds → 21. Writes 0 and 0. |
| `environ_get(environ, buf)` | Returns 0, writes nothing. |
| `random_get(buf, len)` | Out of bounds → 21. Copies the next `len` bytes of this call's entropy; fewer than `len` left aborts with `entropy_exhausted`. Never `Math.random`, never zeros. |
| `proc_exit(code)` | Unwinds the guest. 0 is a normal end (the reply is what fd 1 holds). **Nonzero is `exit`: no reply is returned**, whatever fd 1 holds. The first call's code stands: a guest that catches the unwind and exits 0 afterwards still failed. `_start` returning without `proc_exit` is a normal end (the usual path). |

**Does `dcap.wasm` use randomness on the verify path?** Not for its answer. Read and measured at upstream's pinned commit
`af2a79bf` (`tools/dcap-wasm`):
- `src/main.rs` and `src/serialization.rs` call no random source. In `Cargo.lock`, `getrandom` is reached only through
  `ring` (under `dcap-qvl-webpki`), and `rand_core` only as a trait crate of the RustCrypto stack. Verifying an ECDSA
  signature draws nothing.
- Run under Node with a counting shim on all 11 DCAP cross-check requests (`cross-check/make-requests.py`: parse, pck,
  verify, and every refusal): **exactly one `random_get` of 16 bytes per run**, on every path, and the reply is
  byte-identical whether those bytes are zeros, `0xFF` or real. One 16-byte draw at first use is the shape of Rust's
  standard `HashMap` seed.
- It still gets real entropy (a predictable seed is a hash-flooding lever on attacker-shaped collateral): 64 bytes of
  Kotlin `SecureRandom` per call. **One path, not two:** `crypto.getRandomValues` is not probed for, because a branch that
  exists only on the device cannot be tested off it; the Node fixture feeds the same pool.

## 2. Fail-closed feature check

Run on the engine's worker thread at every sandbox connect (a WebView update can change the answer), before any isolate:

1. `JavaScriptSandbox.isSupported()`.
2. `WebView.getCurrentWebViewPackage()` is not null, and its major version parses and is at least `MIN_WEBVIEW_MAJOR`.
   The floor is the oldest major the instrumented suite (section 8) has passed on; it starts as the lower of the AVD image's
   and the Pixel's. Package name and version go into the log line and the `Unavailable` detail; they are sent nowhere.
3. `sandbox.isFeatureSupported` for all of: `JS_FEATURE_WASM_COMPILATION`, `JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER`,
   `JS_FEATURE_PROMISE_RETURN`, `JS_FEATURE_ISOLATE_MAX_HEAP_SIZE`, `JS_FEATURE_ISOLATE_TERMINATION`,
   `JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT`.
4. The wasm probe (section 11), per isolate: the feature flag is not trusted to mean wasm runs.
5. The self-test (section 5), per isolate.

Any miss is `VerifierException.Unavailable("<what is missing>")`: the typed couldn't-check of section 0. There is no second
engine to fall back to, no pass, no send-anyway. The check is a pure function `EngineSupport.check(facts): String?` over a
small `SandboxFacts` value (supported, package, version, feature set), so every row is a JVM test.

## 3. Deadline, heap, isolates

- **Deadline:** one wall-clock timer per `call()`, `limits.deadline` (15 s in the app, unchanged), started on entry, so it
  covers connect, isolate creation and the run. Every synchronous seam call (`createIsolate`, `provide`, `evaluate`'s hand-over:
  binder calls into the sandbox process) runs on the engine's own thread and is waited for only until the deadline (round 4). A
  synchronous seam call that fails with what the seam cannot classify drops the sandbox (`FAULT`), so the next call reconnects
  instead of failing on a dead one until a restart (round 4). At the deadline the engine forgets the isolate and the whole
  sandbox under its lock, closes them (the sandbox, then the isolates: `JavaScriptSandbox.close()` ends its process) on a seam
  thread outside the lock, and the call throws `DeadlineExceeded` without waiting for those closes. A caller interrupt does the
  same and throws `Cancelled`. (Corrected after round 3 of the security review, 2026-12-20: this said the sandbox was closed only
  if the evaluation had not failed 1 s after `isolate.close()`. That guard could not fire: `JavaScriptIsolate.close()` fails
  pending futures on the client side at once, whether or not the guest stopped, so a runaway guest could keep the process busy.)
- **What a kill costs past the deadline:** nothing. The caller does not wait for the closes, so it returns at its deadline
  (plus scheduling), and no close runs under the engine lock. (Corrected after the round 4 re-review, F1, 2026-12-20: the
  closes ran on the caller's thread under the lock, said to add up to about 1 s. In JavaScriptEngine 1.0.0,
  `JavaScriptSandbox.createIsolate` holds the sandbox's `mLock` across its binder call and `close()` takes it;
  `provideNamedData` and `evaluateJavaScriptAsync` hold the isolate's `mLock`, which `JavaScriptIsolate.close()` takes. A
  sandbox hung in `createIsolate` or `provide` held the caller in `close()` past its deadline, with the engine lock, and every
  later call waited out its own deadline on the lock as `DeadlineExceeded` until the binder call returned.)
- **What a stuck close still holds:** its seam thread always. The library's one connection only when the stuck call is a
  `createIsolate`: `JavaScriptSandbox.close()` takes the sandbox's `mLock` (which a `createIsolate` holds across its binder
  call), unbinds and resets the one-connection flag, lets the lock go, and only then tells each isolate under that isolate's
  `mLock` (`notifyIsolatesAboutClosure`, `maybeSetIsolateDead`). So the engine closes the sandbox before its isolates, and a
  stuck `provide` or `evaluate` hand-over blocks the close only after the connection is free. (Corrected after round 5 of the
  security review, N1, 2026-12-20: the isolates were closed first, on the same thread, so an isolate's close waiting on a
  stuck `provide` kept the sandbox's close from starting, and every check was "already bound" until the binder call returned.)
  A later call waits on the engine lock at most for the call in front of it, which is itself bounded by its own deadline.
- **The connect after a close:** the engine keeps every sandbox close still running, and a connect waits for them first
  (round 5, N2: a kill does not wait for its close, so the next queued call connected while the close still held the
  connection, and was refused "already bound", a `FAULT` after every kill instead of a reconnect). A close held by a stuck
  `createIsolate` is waited for until the call's deadline, then `Unavailable(FAULT)` without a connect asked of the platform.
  That fault clears when the stuck call returns or the sandbox process dies; otherwise at app restart. Every check in that time
  is couldn't-check and blocks; none is a pass. Any other close is given 1 s to let the connection go (an unbind), and then the
  connect is asked for, since `close()` may by then be blocked on an isolate, with the connection already free; a connect still
  refused is `FAULT`.
- **The other drops** (a sandbox death, a heap-limit hit, an unclassified seam failure, an isolate retired) also forget under
  the lock and close outside it, but wait for the closes until the call's deadline at most, so a reconnect in the same call
  (one after a death while an isolate is made ready) finds the connection free.
- **After a kill:** that isolate and its sandbox are never used again. The next call reconnects, with the feature check, and
  builds a new isolate, which must pass the self-test before it sees a request.
- **Heap:** `IsolateStartupParameters.setMaxHeapSizeBytes(128 MiB)` (the 32 MiB guest limit, plus compiled code, the
  request and the base64 reply) and `setMaxEvaluationReturnSizeBytes(2 * maxOutputBytes + 64)`.
  Whether guest linear memory counts toward the isolate cap is not known (Pixel item P2), so the glue's own page check
  (section 1) and the deadline do not rely on it. That page check runs after the guest returns (and after a trap), not
  while it runs: a guest can grow past `maxMemoryPages` for the length of one call, bounded by the module's own maximum
  (2048 pages for `snp-tdx-verifier.wasm`; none declared by `dcap.wasm`), the isolate heap and the deadline, and the call then
  fails `memory_limit` even with a reply in hand.
- **A heap-limit hit kills the whole sandbox process, not the isolate** (corrected after the security review of this plan,
  2026-12-20; this section said "the isolate is retired"). V8's out-of-memory ends the one `JavaScriptSandbox` process the
  app has, and every isolate in it. So `MemoryLimitExceededException` (`SandboxFailure.MEMORY_LIMIT`) is handled as:
  - **a local fault:** `MemoryLimitExceeded`, which `NearSdkVerifiers.classify` reads as `LOCAL_FAULT`: the check ends and
    blocks hard, with no "send anyway" and no sealed-unconfirmed send (`MemoryDeathBlocksTest`);
  - **no retry in that check:** unlike a sandbox death (section 4: reconnected once in the same call), the request is not
    run again; it would only kill the new process too. A heap hit in the self-test is the same memory fault, not drift;
  - **dropped at once, reconnected lazily:** the engine lets the sandbox and every isolate go as it classifies the failure,
    so nothing is tried on the dead process (a later real death still gets its one reconnect), and the next call, which is
    the next check, connects afresh with the feature check and the self-test (`JsSandboxEngineTest`
    `aHeapLimitHit…`). The glue's own `memory_limit` (guest pages over the limit, sandbox alive) only retires the isolate.
- **One isolate per check, or reuse? Pick: reuse, narrowly.** One isolate per module, a fresh `Instance` per call,
  retired on any outcome other than `ok` or a module's own refusal (deadline, any `fail` code, any exception, sandbox death).
  - Why not one per check: a verification is several module calls (`prepare`, `verify_snp_report`, `verify_deployment`, a
    DCAP verify per quote). A new isolate per call costs 40 to 80 ms plus a first-call 100 to 190 ms each, against 20 to
    29 ms reused: roughly ten times, on every near.ai setup.
  - What a new isolate would buy: nothing against a V8 bug (every isolate shares the one sandbox process), so only
    protection against state left in the glue. That is closed instead by construction: the guest's state dies with its
    `Instance`; the only code is the pinned module and the pinned glue; `__verifier` and its closures are frozen and
    keep no per-call variable outside `call`'s scope; request and entropy names are single-use.
  - What would change the pick: a module that is not pinned, or request data reaching evaluated source.
- **Serial:** one mutex around the engine. The app has one verification worker already; the lock makes a kill hit exactly
  one call.

## 4. Warm-up and lifecycle

- **When:** through the existing `ConfidentialSession.Services.warmVerifiers` hook (a near.ai setup becomes active,
  beside the attestation fetch). Not at launch: users who never pick a near.ai model do not pay 484 ms or hold a sandbox
  process.
- **What:** on the engine's own daemon thread (never main; `createConnectedInstanceAsync` is awaited there): connect,
  feature check, then per module: isolate, glue, module bytes, compile, self-test. It decides nothing and stores no
  failure; a verify that follows a failed warm-up does the same steps itself and fails closed there.
- **Sandbox death** (WebView update, low-memory kill, crash): seen as `SandboxDeadException`, or an isolate terminated
  when no deadline fired. Inside one `call()`: drop the sandbox and every isolate, **reconnect once** with the full
  feature check and self-test (the WebView may be a different one now), and run the request again. A second death in the
  same call is `Unavailable("sandbox died twice")`. Only infrastructure death is retried, and only when no reply was
  produced: never a deadline, a memory limit, a trap or a refusal. The retry is safe because a call is a pure function
  of its request.
- The next `call()` after a failure always starts from "not connected" and tries again: nothing negative is cached.

## 5. Engine-drift guard

V8 is not pinned; it changes with WebView through Play. So **every new isolate answers known questions before it sees a
real one** (at warm-up, after any retire, after any reconnect). Cost: two calls per isolate, off the send path when the
warm-up ran.

| Isolate | Request (built by `cross-check/make-requests.py` from upstream's vendored fixtures) | Must reply |
| --- | --- | --- |
| SNP/TDX | `verify-turin-embedded` | the verified claims (P-384, RSA-PSS chain, CRL all exercised) |
| SNP/TDX | `verify-turin-tampered` (one bit flipped) | the refusal `invalid SNP report signature…` |
| DCAP | `verify` | `UpToDate` and the report |
| DCAP | `verify-tampered` | the refusal `ISV enclave report signature is invalid` |

- The four request files ship as resources with pinned SHA-256; the four expected replies are pinned as SHA-256 of the
  exact reply bytes, taken from the Node reference and equal to what the cross-check's other engines produce. Kotlin
  compares; the glue is not told it is a self-test.
- One accept and one refusal per module: an engine that answers "verified" to everything fails the refusal vector, and one
  that refuses everything fails the accept vector.
- **Mismatch:** the isolate is closed and the call is `Unavailable("engine self-test mismatch: <vector>")`: couldn't-check,
  never a pass. The next call builds a new isolate and tests again.
- The conformance kit's quotes keep running through the real modules in the JVM suite (via `NodeEngine`) and in the
  instrumented suite; they are not the startup vectors because the kit is not shipped in the APK.

## 6. Integrity of inputs

- **Modules:** `VerifierModule.checkPin(bytes)` on the very `ByteArray` handed to `provideNamedData`; no second read
  between the hash and the hand-over.
- **Glue:** `GLUE_SHA256` in Kotlin; the resource is read, hashed, and that same `String` is evaluated. Off its pin:
  `Unavailable`, nothing is evaluated.
- **Self-test requests and replies:** pinned as above.
- **Build:** `tools/check_verifier_assets.py` (replaces `check_verifier_classes.py`) reads the packaged APK/AAB and fails
  the build unless the two modules, the glue and the four requests are present at their pins: a build that would be
  couldn't-check on every phone does not ship.
- **What the isolate can reach:** its own heap. JavaScriptEngine gives it no network, no files and no call back into the
  app; console messaging is not enabled.
- **What changes in the trust base, to say in `SECURITY.md` and `docs/ANDROID_NATIVE.md`:** the answer is now computed
  in the WebView provider's sandbox process, by code that is not in teemoon's APK and updates through Play. The provider
  is a system-verified package, so this is the platform's trust level, but it is outside the reproducible build
  (`docs/REPRODUCIBLE.md` must say so). The request (attestation and collateral, public data) and the reply cross a
  process boundary; the self-test is what ties an updated engine to known answers.

## 7. Subtraction

No Chicory fork is in the tree at this branch's base; if one exists elsewhere it goes with the runtime.

| Delete | What held it | What replaces the check |
| --- | --- | --- |
| Chicory runtime and build-time compiler (`gradle/libs.versions.toml`, `:nearai-verifier` dependencies, their entries and the javaparser/ASM pins in `gradle/verification-metadata.xml`, `THIRD_PARTY_NOTICES.md`) | checksum pins | pins for `androidx.javascriptengine` and what it pulls (list them from `:app:dependencies` in the PR; expected: `androidx.concurrent:concurrent-futures`, guava's `listenablefuture` stub) |
| The translator: `nearai-verifier/src/translator/**` (`TranslateWasm`, `MethodSplitter`, `SplitStructure`), tasks `translateWasm`, `verifyTranslatorAsm`, `verifyTranslatorRefuses`, the strict ASM 9.9.1 constraint, `generated-classes.sha256`, the classes-directory wiring | `GeneratedClassesPinTest`, `GeneratedMethodSizeTest`, `MethodSplitterTest`, the translator's own refusals | nothing to replace: no code is generated. The module pin and `ShippedModulesTest` stay |
| `SplitEquivalenceTest` (split vs unsplit) | itself | moot. The engines-agree property moves to the cross-check: Node + glue (CI) and JavaScriptEngine (instrumented) against pinned reply hashes for all 28 requests |
| `WasmProgram.kt`'s Chicory host: `Engine`, `LimitedMemory`, `HeapCheck`, `WasiStreams`, the worker thread | SDK loader tests on `test-modules/*.wasm` | the same test modules through `NodeEngine` and on the device (section 8) |
| `ci/android-api-scan.py` over Chicory's jars (the `VarHandle` trap) | CI | the scan stays for the SDK's own classes only |
| `tools/check_verifier_classes.py` (+ test), `CheckVerifierClasses` tasks, `merge_on_green.sh` step 5c | packaged dex | `tools/check_verifier_assets.py` (section 6) |
| `tools/check_verifier_profile.py` (+ test), `CheckVerifierProfile` tasks; in `app/src/main/baselineProfiles/verifier-baseline-prof.txt` the `generated/**`, `com/dylibso/chicory/runtime/**` and `com/dylibso/chicory/wasm/**` rules | packaged profile | none needed: the hot code is V8's. Keep the `ai/teemoon/nearai/verifier/*`, `NearSdk*` and `kotlinx/serialization/json/**` rules; the Pixel timing (P1) is the proof |
| `NearSdkVerifiers.MACHINE_CLASSES`, the class loading in `loadModules`, their half of `NearSdkWarmUpTest` | JVM test | `warmUp()` delegates to `engine.warmUp()`; `NearSdkWarmUpTest` keeps "once per process, decides nothing, failure not kept" against a fake engine |
| `consumer-rules.pro` keep rule for `generated.**` | R8 | drop it; add nothing unless the minified instrumented run shows JavaScriptEngine needs a rule |
| Docs: the Chicory and split paragraphs in `docs/ARCHITECTURE.md` and the development repo's CI, status and release-plan notes; the dependency policy line; the SDK's `UPSTREAM.md` decision log | | one paragraph each, pointing here; `docs/ANDROID_NATIVE.md` gains the entry: Android runs the modules in the system web engine (WebView's sandbox, updated through Play) through `verifier-glue.js`, with that engine's failure modes; iOS runs them in WasmKit (in-process) and Lockdown Mode doesn't affect it; the glue is platform-neutral so a later iOS engine could use it |

Kept as they are: `DcapQvlDeviceTest`, `NearSdkSnpDeviceTest` (re-pointed at the new engine), `VerifierTiming` (it becomes
the timing proof), `CouldntCheckParityTest`, `NearSdkLocalFaultTest`, every binding-rule and public-surface test of the SDK.

## 8. Tests

**Off the device.** Paparazzi and JVM tests cannot run JavaScriptEngine, so the logic is split so that only the thin
sandbox adapter needs a phone:

- `verifier-glue.js` runs unchanged under Node. `NodeEngine` (test source set) implements `WasmEngine` by starting
  `node` on a 30-line runner that feeds the glue the same named data. Node is V8, so this is the real glue, the real shim
  and the real modules. `node` (22 or newer) is **required**: the test task fails with a clear message when it is
  missing; it never skips. It is a tool on the build machine, not a dependency.
- `JsSandboxEngine`'s decisions sit in pure Kotlin over a small `Sandbox`/`Isolate` seam (`connect`, `createIsolate`,
  `provide`, `evaluate`, `close`), faked in JVM tests: the feature check, envelope decoding, deadline scheduling, retire and
  reconnect rules, self-test comparison. The adapter that implements the seam with `androidx.javascriptengine` has no branches.

**Red first** (each fails before its code exists; all end in `classify(e) == LOCAL_FAULT`, and one session-level test per
row class shows `FailedCheck.CHECK_UNFINISHED`, HARD, no send-anyway):

| # | Test | Where |
| --- | --- | --- |
| 1 | each missing feature, no WebView, unsupported sandbox, version below the floor, unparseable version → `Unavailable` | JVM (fake seam) |
| 2 | deadline: evaluation never completes → `close()` called, `DeadlineExceeded`, isolate not reused, next call self-tests a new one | JVM (fake); `loop.wasm` and `wasi-loop.wasm` on device |
| 3 | drift: any of the four self-test replies differs by one byte → `Unavailable`, the request is never sent | JVM (fake) and Node (a glue copy patched in the test) |
| 4 | nonzero `proc_exit` with a complete-looking reply already on fd 1 → `Trap`, no reply | Node (`wasi-probe.wasm` or a new `.wat`) |
| 5 | oversized output on fd 1, and from `run`'s packed length → `OutputTooLarge` | Node |
| 6 | WASI deny list: `wasi-extra-import.wasm` → `UnexpectedImports`; a seventh import never links | Node |
| 7 | WASI bounds: `wasi-bounds.wasm`: bad iovec, bad `nread`, fd 3, 1025 iovecs → 21 / 21 / 8 / 28 | Node |
| 8 | entropy: pool exhausted → `Trap`; the glue source contains no `Math.random` (text test); the reply is identical under two different pools | Node, JVM |
| 9 | memory: `grow.wasm` past `maxMemoryPages` → `MemoryLimitExceeded` | Node; device (P2) |
| 10 | pins: one byte changed in a module, the glue, or a self-test request → `ModuleHashMismatch` / `Unavailable`, nothing evaluated | JVM |
| 11 | sandbox dies once → reconnect, full re-check, same reply; dies twice → `Unavailable`; a deadline is not retried | JVM (fake) |
| 12 | fresh instance per call: `counter.wasm` returns the same value twice | Node, device |
| 13 | envelope: not JSON, both keys, base64 that is not canonical and padded, unknown `fail` code → `InvalidOutput` / `Trap` | JVM |
| 14 | the 28 cross-check requests reply with the pinned hashes | Node (CI); device |
| 16 | wasm unavailable (section 11): no `WebAssembly` global, compile throws, wrong answer → `Unavailable` with its reason, and no module bytes are handed over; each permanent reason reaches the session as `ENGINE_UNAVAILABLE` and its line | Node under `--jitless` (the real glue); JVM (fake seam); session test |
| 15 | session level: engine unavailable on the model quote, on the compose-manager quote, on an SNP leg → BLOCK, the couldn't-check line, `CHECK_UNFINISHED` | JVM (`ConfidentialSessionTest`, existing pattern) |

**Needs the Pixel** (instrumented, `tools/device.sh`, one class): rows 2, 9, 12, 14 on the real sandbox; the feature list as
reported; kill then reuse of the sandbox; and the measurements:
- **P1** warm and first-call time per module through `VerifierTiming`, with the self-test included in the cold number;
- **P2** `grow.wasm`: does guest memory count toward `setMaxHeapSizeBytes`, and does exceeding it kill the isolate or the
  sandbox;
- **P3** sandbox memory with both isolates idle;
- **P4** the merged manifest diff from adding the library (it should add no permission; report any `<queries>` entry);
- **P5** and **P6**: the JIT-off runs of section 11.

The AVD runs the same class to set `MIN_WEBVIEW_MAJOR`.

## 9. TLA

**No trust-model transition changes**, on one condition this design keeps: every engine outcome that is not a reply enters
the model exactly where a Chicory failure did, as a local fault that blocks. The model does not know which engine ran.
Two things are new in kind, and neither needs a new transition:
- a local fault can now be process-wide and can clear on its own (WebView updated, sandbox reconnected). The next
  verification simply runs; a stored verdict is never upgraded without a new verification;
- "engine not supported on this phone" is permanent for that phone. It is the same blocked state, entered every time.

If the iOS-side model has no variant pinning "verifier could not run is neither a pass nor a send-anyway", add two
must-fail variants there (Android carries no `formal/` copy of that model): `lf_engineUnavailablePasses` (an unavailable
engine reads as verified) and `lf_engineUnavailableAsks` (it reads as an outage and offers send-anyway). Each must violate
the property that a local fault blocks. Row 15 above is the Android guard for both.

## 10. Order of work, and the SDK

1. SDK core (pure JVM): `WasmEngine`, `VerifierModule.shape`/`selfTest`, the glue, `NodeEngine`, rows 3 to 10, 12 to 14 red
   then green; delete the Chicory host and translator in the same change.
2. SDK Android (`kotlin/android`): the seam, `JsSandboxEngine`, `EngineSupport`, rows 1, 2, 11.
3. App: `:nearai-verifier` stays JVM for core and tests; a small Android library module compiles the SDK's Android
   sources and carries the dependency. `AppState` installs the engine; `NearSdkVerifiers.warmUp` delegates; row 15.
4. Section 7's deletions; `check_verifier_assets.py`; docs.
5. Pixel: the instrumented class and P1 to P4. The release note's speed claim comes from P1 only.

**Fit with the open-source Kotlin SDK (`nearai-inference-sdk-mobile`):** the SDK owns `WasmEngine`, the glue, the pins,
the self-test vectors and `JsSandboxEngine`; an app supplies a `Context` and nothing else. Another engine (a desktop JVM
one, say) is a second implementation of the same interface and must pass the same cross-check hashes. teemoon keeps what
it keeps today: the protocol, the policy after the SDK's answer, and `classify`.

`vendor/` is not edited in place by rule, so steps 1 and 2 land in the SDK's own repository and are re-vendored. If the
implementer cannot reach that repository, the maintainer decides whether the change is made under `vendor/` on the feature
branch and carried back; the implementer does not decide that alone.

**Product effect to confirm before 1.2.2:** a phone whose WebView is disabled, missing or below the floor can no longer
verify near.ai at all (blocked under the couldn't-check line), where Chicory ran everywhere. Section 11 gives the cases, the pick and the proposed line.

## 11. When wasm is unavailable

The probe phone runs GrapheneOS (WebView is Vanadium 159) at default per-app settings, and wasm ran. Not measured: the
same phone with the app's WebView JIT turned off (GrapheneOS's per-app exploit-protection toggle). V8 without a JIT has
no WebAssembly: under Node (V8 12.4) with `--jitless`, the `WebAssembly` global does not exist and `--expose-wasm` is
refused. Whether WebView 159's V8 behaves the same, whether the toggle reaches the JavaScriptEngine sandbox process at
all, and whether `JS_FEATURE_WASM_COMPILATION` is still reported then, are not known (P5). So detection does not infer
anything from flags or settings: it runs wasm.

**(a) Every way it can be missing, and (b) how each is detected.** `Unavailable` gains
`reason: UnavailableReason` (an enum on the existing exception; `classify` is unchanged).

| Case | Detected by | `reason` | Clears by itself? |
| --- | --- | --- | --- |
| No WebView package, or it is disabled | `getCurrentWebViewPackage()` is null | `WEBVIEW_MISSING` | no |
| The sandbox service is missing (a provider without it, a stripped ROM, a work profile that blocks the bind) | `JavaScriptSandbox.isSupported()` false, or the bind is refused at its start, which the library delivers through the connect future: `RuntimeException("bindService() returned false …")` or the `SecurityException` bindService threw | `SANDBOX_MISSING` | no |
| The sandbox dies after the bind started, while a connect (a call's own, or one kept for the next call) is in flight | the connect future fails `RuntimeException("JavaScriptSandbox internal error: onBindingDied()")`, `onServiceDisconnected()` or `onNullBinding()`, or with anything else. That connect is over; the next call asks for a new one. (Round 4 re-review, F2: this was labelled `SANDBOX_MISSING`.) | `FAULT` | yes |
| The connect is slow | the connect passes the call's deadline: `DeadlineExceeded`, never `SANDBOX_MISSING`. The connect is never cancelled (a cancel unbinds without resetting the library's flag, which made every later connect fail until restart); the engine keeps it, and the next call waits on that same connect instead of asking for a second one, which the library refuses while the first is in flight (round 4 of the security review, 2026-12-20) | — (`DeadlineExceeded`) | yes |
| The library's one connection is still held | a close of a sandbox the engine dropped has not let it go by the call's deadline (section 3: a close held by a `createIsolate` stuck in its binder call; the engine then asks for no connect), or the connect fails `IllegalStateException` ("Binding to already bound service"): a close still letting go after its 1 s grace, or something outside the engine connected. The latter cannot happen in the app: `AndroidVerifierEngine.create` returns the process's one engine, which holds the one connection and serves every caller | `FAULT` | when the stuck call returns or the sandbox process dies; otherwise at app restart |
| WebView too old | version below `MIN_WEBVIEW_MAJOR`, or a required feature not reported | `WEBVIEW_OLD` | no (an update fixes it) |
| V8 without a JIT: GrapheneOS's per-app toggle, an enterprise or OEM policy, any future WebView hardening mode | **the wasm probe** below | `WASM_OFF` | no (the user's or admin's setting) |
| Engine drift | the self-test (section 5) | `SELF_TEST` | maybe, with the next WebView |
| Sandbox died twice, out of memory, anything else | section 4 | `FAULT` | usually |

**The wasm probe.** First thing in every new isolate, after the glue is evaluated and before any module bytes are provided:
`__verifier.probe()` returns `"ok"` or one of three codes.

```js
// (module (func (export "f") (result i32) i32.const 42)): 34 bytes, a constant in the pinned glue
function probe() {
  if (typeof WebAssembly !== "object") return "no_webassembly";          // what a jitless V8 looks like
  try { return new WebAssembly.Instance(new WebAssembly.Module(TINY), {}).exports.f() === 42 ? "ok" : "wrong_answer"; }
  catch (e) { return "compile_failed"; }                                 // e.g. code generation refused by the embedder
}
```

Any code but `"ok"` is `Unavailable(WASM_OFF)`. The probe exists to name the cause; it is not the gate. The gate is the
self-test, which runs the real modules to known answers, so a V8 that passes the probe and then cannot compile an 800 KB
module still fails closed (as `SELF_TEST`). The probe is synchronous and promise-free on purpose: it must work in the most
restricted V8 there is.

**(c) The user outcome. Pick: fail closed, no fallback engine.**

- Couldn't-check is the floor and stays the whole answer: near.ai is blocked on that phone, hard, with no send-anyway,
  until the setting changes. Nothing is sent to a model that was not verified.
- Against keeping Chicory for this case:
  - it keeps everything the maintainer's call removes (the runtime, the translator, the splitter, the ASM pins, the dex
    and profile checks), because the translated classes are what made Chicory fast enough;
  - it makes two engines on the trust path, and the second runs only on phones nobody on the team uses daily: the
    least-exercised path would serve the most security-minded users;
  - a fallback picked by "the first engine failed" is a path an attacker who can break the first engine gets to choose.
- For keeping it: the people who turn WebView JIT off are close to teemoon's own audience, and for them near.ai stops
  working with a one-line explanation. That is a real cost, and it cannot be sized (no analytics).
- The cheapest fallback, if the maintainer wants one after P5: Chicory's **interpreter** only (one runtime jar; no
  translator, splitter or ASM). It needs a measured time under the 15 s deadline first (P6), and the same cross-check
  hashes. Not proposed for 1.2.2.

**The reason, so the copy can say why.** Trust copy is data, so this is a field first:

- `DcapVerification.CouldntCheck` gains `ENGINE_UNAVAILABLE`, chosen when the failure is `Unavailable` with reason
  `WEBVIEW_MISSING`, `SANDBOX_MISSING`, `WEBVIEW_OLD` or `WASM_OFF` (the permanent ones; it is about the phone, not about
  Intel or AMD, so it is one kind for both). `SELF_TEST` and `FAULT` stay `INTEL_LOCAL_FAULT` / `AMD_LOCAL_FAULT` with
  today's lines.
- `NearTrustScope.couldntCheckFailure` maps it to `FailedCheck.CHECK_UNFINISHED` with the proposed line
  **"this phone's web engine can't run the check."** (the maintainer approves the words; one line for all four, because
  the fix differs by phone and the app does not guess it). The typed reason is in the log line and on the developer-mode
  surface, where "wasm off" and "webview old" can be told apart.
- It takes precedence over the per-vendor local-fault lines and never over evidence, as the existing couldn't-check kinds do.
- **iOS does not reach this state** (the maintainer's call, 2026-12-20: iOS stays on WasmKit for 1.2.2; a draft of this
  section said iOS would move to WKWebView and fail closed in Lockdown Mode). iOS runs the modules in WasmKit (in-process); Lockdown Mode doesn't affect it. The glue is platform-neutral so a later iOS engine could use it.
  So every cause in the table above is Android's, and `docs/ANDROID_NATIVE.md` lists them.

**Measure, GrapheneOS (Pixel):**
- **P5** with WebView JIT off for the app: which features are reported, what `probe()` returns, the `reason` reached, and
  whether the toggle affects the sandbox process at all. Also record the toggle's state on the probe run already made.
- **P6** only if a fallback is wanted: Chicory's interpreter on the SNP and DCAP verify vectors, cold and warm.

**Measure, stock Android (later, Mac and emulator; a stock phone if one is at hand).** GrapheneOS compiles apps ahead
of time and stock does not, and the two ship different WebViews, so the probe's numbers are not stock's:
- sandbox connect, isolate creation, glue evaluation, module compile, self-test, each on its own;
- call number 1, 2, 10 and 100 per module (stock V8 tiers wasm up; the curve shows when);
- the Kotlin side on a store-style install (`speed-profile` with the packaged Baseline Profile) against a debug
  install: the first verify after process start, warm-up done and not done;
- the WebView package and version, and V8's version if the isolate reports one, beside every number;
- an x86_64 emulator's times say nothing about a phone's; use them only to compare runs with each other.
