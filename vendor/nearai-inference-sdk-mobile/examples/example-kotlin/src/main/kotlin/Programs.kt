package ai.teemoon.nearai.examples

import ai.teemoon.nearai.examples.gateway.chatCompletions
import ai.teemoon.nearai.examples.gateway.chatCompletionsBare
import ai.teemoon.nearai.examples.gateway.messages
import ai.teemoon.nearai.examples.gateway.responses
import ai.teemoon.nearai.examples.gateway.systemOne
import ai.teemoon.nearai.examples.gateway.verifyModelAttestation
import ai.teemoon.nearai.examples.utils.Terminal

/** Every example by its name, which is the same in NEAR AI's Rust set. */
val programs: Map<String, suspend Terminal.() -> Unit> = mapOf(
    "gateway-verify-model-attestation" to { verifyModelAttestation() },
    "gateway-chat-completions" to { chatCompletions() },
    "gateway-chat-completions-bare" to { chatCompletionsBare() },
    "responses" to { responses() },
    "messages" to { messages() },
    "systemone" to { systemOne() },
)
