# NEAR AI Inference SDK examples in Swift and Kotlin

NEAR AI's own [example set](https://github.com/nearai/inference-sdk/tree/main/examples), in Swift and Kotlin:
the same small programs, with the same names, environment variables, defaults and order of steps.

These examples verify deployment evidence before inference and verify the exact
request/response bytes against the response receipt. JSON answers are printed
after verification. SSE text is printed as it arrives, then the receipt is verified
after the stream finishes; verification failures exit with an error.

All of them completed runs against NEAR AI's service on 2026-12-23, Swift on macOS and Kotlin on an Android
emulator (API 35), but for System One's picture question, which needs a model that supports it. CI builds
them all and runs the helpers' offline tests.

## Configuration

The model attestation example fetches public reports for `z-ai/glm-5.3-flash`,
downloads the collateral, then passes both to the SDK for verification.
Set `NEARAI_MODEL` to verify another model. No API key is needed.

The Gateway bare Chat example uses `deepseek-ai/DeepSeek-V4.1-Flash-1017`.

For Gateway inference examples, use your NEAR AI Cloud API key.

```sh
export NEARAI_API_KEY="your-api-key"
```

| Variable | Meaning |
| --- | --- |
| `NEARAI_API_KEY` | Required by every example but the model attestation one |
| `NEARAI_MODEL` | Overrides an example's default model. System One has no default |
| `NEARAI_BASE_URL` | Overrides the Gateway's URL |
| `NEARAI_SIGNING_ALGO` | `ed25519` (the default) or `ecdsa` |
| `NEARAI_OHTTP` | `true` sends requests through OHTTP, in the native Chat, Responses and Messages examples. Requires Ed25519 |
| `NEARAI_IMAGE_PATH` | A PNG for the System One example |

## Entry points

Each Chat, Responses, and Messages entry point runs JSON and SSE. Commands below
run from `examples/example-swift` or `examples/example-kotlin`, respectively, after the setup
further down. Entry points are under `gateway/`, in
`Sources/` in Swift and in `src/main/kotlin/` in Kotlin. Standalone verification adds `-bare`.

| Capability | Swift | Kotlin |
| --- | --- | --- |
| Fetch and verify model attestations | `swift run -c release gateway-verify-model-attestation` | `./run.sh gateway-verify-model-attestation` |
| Gateway Chat, native client | `swift run -c release gateway-chat-completions` | `./run.sh gateway-chat-completions` |
| Gateway Chat, standalone verification | `swift run -c release gateway-chat-completions-bare` | `./run.sh gateway-chat-completions-bare` |
| Gateway Chat, official OpenAI SDK | — | — |
| Responses, native client | `swift run -c release responses` | `./run.sh responses` |
| Responses, official OpenAI SDK | — | — |
| Messages, native client | `swift run -c release messages` | `./run.sh messages` |
| Messages, official Anthropic SDK | — | — |
| System One, native client | `swift run -c release systemone` | `./run.sh systemone` |
| System One, official TypeSafe SDK | — | — |

As in NEAR AI's Rust set, there are no
examples with another vendor's SDK.

**What the Gateway Chat `-bare` example shows** is genuine hardware and what that hardware measured, not
that NEAR AI published that release.

For System One, set `NEARAI_MODEL` to your System One model ID.

### System One images

To locate the main object in a PNG, choose a model that supports Box questions
and set the image path before running the System One example.

```sh
export NEARAI_MODEL=typesafe/jev-1.14
export NEARAI_IMAGE_PATH=/absolute/path/to/photo.png
```

Unset `NEARAI_IMAGE_PATH` to run the text example again.

### Swift setup

Requires macOS 15+ and Swift 6.4+. The example package depends on the Swift package at the root of
this repository through its path.

```sh
cd examples/example-swift
swift run -c release gateway-chat-completions
```

The release configuration is needed: in a debug build one hardware verification takes about as long as
the SDK lets it (14 of 15 seconds on a Linux machine, against a tenth of a second in release).

The examples also build on Linux, but the Gateway ones can't finish there: the SDK's default
transport can pin a TLS key only on Apple platforms, and refuses to send without the pin.

### Kotlin setup

The verifier engine runs only on Android, so these examples are programs inside a small app:
each is one `suspend` function in its own file, and one plain screen runs them. It requires
JDK 17+, an Android SDK with platform 36, and a device or emulator with a current
[WebView](../kotlin/docs/verification-guide.md#the-verifier-engine). The app is a module of the Gradle build in `kotlin/`.

```sh
(cd kotlin && ./gradlew :example-kotlin:installDebug)
cd examples/example-kotlin
./run.sh gateway-chat-completions
```

`run.sh` needs `adb` on the `PATH`. It starts the program in the app, prints what the program prints,
and exits with its status. To use the app by hand instead, open it, type the key, and tap a program.

How the key reaches the app:

- **From the terminal**, `run.sh` writes the `NEARAI_` variables through standard input to a file in the
  app's private storage. The app reads the file once and deletes it. The intent that starts the program
  carries only the program's name, because other programs can read arguments, extras and logs.
  This works only in a debug build.
- **On the screen**, the key stays in memory and is gone when the app closes.

A debug build also writes the output to logcat, under the tag `nearai-example`, and never the key.

Replace the local path dependencies with released packages when copying an example
out of this repository.

## Shared helpers and tests

Keep reusable example code in each language's helper directory:

| Language | Helpers | Offline tests |
| --- | --- | --- |
| Swift | `example-swift/Sources/Utils/` | `example-swift/Tests/`; run `swift test` from `examples/example-swift` |
| Kotlin | `example-kotlin/src/main/kotlin/utils/` | `example-kotlin/src/test/`; run `./gradlew :example-kotlin:testDebugUnitTest` from `kotlin` |
