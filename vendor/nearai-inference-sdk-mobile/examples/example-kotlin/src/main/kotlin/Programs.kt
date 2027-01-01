package ai.near.inference.examples

import ai.near.inference.examples.gateway.chatCompletions
import ai.near.inference.examples.gateway.chatCompletionsBare
import ai.near.inference.examples.gateway.embeddings
import ai.near.inference.examples.gateway.imageGeneration
import ai.near.inference.examples.gateway.messages
import ai.near.inference.examples.gateway.responses
import ai.near.inference.examples.gateway.systemOne
import ai.near.inference.examples.gateway.verifyModelAttestation
import ai.near.inference.examples.utils.Terminal

/** Every example by its name, which is the same in the Rust examples. */
val programs: Map<String, suspend Terminal.() -> Unit> = mapOf(
    "gateway-verify-model-attestation" to { verifyModelAttestation() },
    "gateway-chat-completions" to { chatCompletions() },
    "gateway-chat-completions-bare" to { chatCompletionsBare() },
    "embeddings" to { embeddings() },
    "image-generation" to { imageGeneration() },
    "responses" to { responses() },
    "messages" to { messages() },
    "systemone" to { systemOne() },
)
