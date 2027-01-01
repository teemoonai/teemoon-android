package ai.teemoon.confidential

import ai.near.inference.E2eeModelKey
import ai.near.inference.SigningAlgorithm

/**
 * A peer for a model key a test holds the other half of. The app has no such call: there an [E2EEPeer] comes from a report that verified
 * ([E2EEPeer.of]), and the SDK's key type has no public constructor. This source set is compiled as the SDK module's friend, for tests only.
 */
fun E2EEPeer(modelEd25519PubKey: ByteArray): E2EEPeer = E2EEPeer.of(E2eeModelKey.of(SigningAlgorithm.ED25519, modelEd25519PubKey.toHex()))!!

/** This context with a peer a test holds the other half of: a preview record has no verified report, so nothing can be sealed to its own key. */
fun TeeContext.withPeer(peer: E2EEPeer): TeeContext = TeeContext(baseUrl, model, apiKey, attestation, gpuNodeUrl, peer).also { it.sealedModels = sealedModels; it.setupID = setupID }

fun postQuantumPeer(): E2EEPeer {
    val xwing = org.bouncycastle.pqc.crypto.xwing.XWingKeyPairGenerator().apply { init(org.bouncycastle.pqc.crypto.xwing.XWingKeyGenerationParameters(java.security.SecureRandom())) }
        .generateKeyPair().public as org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters
    return E2EEPeer.of(E2eeModelKey.of(SigningAlgorithm.ML_DSA_65, ByteArray(1952) { (it * 7).toByte() }.toHex(), xwing.encoded.toHex()))!!
}
