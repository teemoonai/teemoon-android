package ai.near.inference.examples.utils

import ai.near.inference.SigningAlgorithm

fun Terminal.apiKey(): String = variable("NEARAI_API_KEY") ?: error("NEARAI_API_KEY is required")

fun Terminal.baseUrl(default: String): String = variable("NEARAI_BASE_URL") ?: default

fun Terminal.model(default: String): String = variable("NEARAI_MODEL") ?: default

/** One algorithm selects attestation, E2EE, model routing, and response signatures. */
fun Terminal.signingAlgorithm(): SigningAlgorithm {
    val name = variable("NEARAI_SIGNING_ALGO") ?: return SigningAlgorithm.ED25519
    return listOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA).firstOrNull { it.wireName == name }
        ?: error("NEARAI_SIGNING_ALGO must be ed25519 or ecdsa")
}

fun Terminal.ohttp(): Boolean = variable("NEARAI_OHTTP") == "true"
