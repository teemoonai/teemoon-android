# NEAR AI Inference SDK for Kotlin

`ai.teemoon.nearai` provides Chat Completions, Responses, Messages, and System One on Android
with deployment attestation, response signature verification, and optional encryption.

## Install

Android 8.0+ (API 26), with Android System WebView 120+ on the device. The verifier runs in
the WebView's JavaScript sandbox. Without one, verification fails and no prompt or API key is sent. Your app needs
Kotlin 2.5+ and the `INTERNET` permission.

No version is published yet. Clone this repository and build the Android library:

```sh
(cd kotlin && ./gradlew :android:assembleRelease)
```

Copy `kotlin/android/build/outputs/aar/android-release.aar` to your app's `libs` folder and
add it with the libraries it needs:

```kotlin
dependencies {
    implementation(files("libs/android-release.aar"))
    implementation("androidx.javascriptengine:javascriptengine:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.snakeyaml:snakeyaml-engine:3.2")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
}
```

## Send and verify a Chat completion

Pass your NEAR AI Cloud API key, then send a request with E2EE enabled:

```kotlin
import ai.teemoon.nearai.ChatMessage
import ai.teemoon.nearai.android.InferenceClient

InferenceClient(context, apiKey, e2ee = true).use { client ->
    val completion = client.chat.completions.create(
        model = "z-ai/glm-5.3-flash",
        messages = listOf(ChatMessage.user("Hello!")),
    )

    // Verify the completion signature before using the answer.
    val verified = client.verifyResponse(completion)
    println("Verified ${verified.signatureKind} response")
    println(completion.choices.firstOrNull()?.message?.content)
}
```

The client uses the NEAR AI Cloud Gateway by default. It verifies the Gateway and
every returned model report before inference. Call `verifyResponse(response)` to verify
the response signature. For streams, verify once `collect` has returned.

Keep one client for the life of the app. It reuses each verification for an hour; a new
client for every message verifies again every time.

## Configuration

| Feature | Default |
| --- | --- |
| Gateway and supported model attestation | Enabled |
| Gateway TLS pinning | Enabled |
| Signing algorithm | Ed25519; ECDSA also supported |
| E2EE for supported Chat models | Disabled; enable with `e2ee = true` |
| OHTTP for Chat, Responses, and Messages | Disabled; enable with `ohttp = true`; requires Ed25519 |
| Hardware verifiers | The SDK's own; pass `cpu`, `gpu` or `gatewayCpu` to stand in front of them |

Call `client.verify(model)` to verify a deployment before sending a prompt.
Use deployment and image provenance policies to restrict accepted deployments.
For models without model attestation, use Gateway-only verification with E2EE
disabled and no model attestation policy or deployment checks configured.

## Documentation

- [Verification guide](./docs/verification-guide.md): the verifier engine, streaming, OkHttp,
  encryption, deployment policies, and standalone verification.
- [API reference](./docs/api-reference.md): options, methods, and result fields.
- [Runnable examples](../examples/README.md#kotlin-setup): Gateway workflows.
- [Engineering notes](../workbench/docs/engineering-notes.md): what has been tested, and what has not.
