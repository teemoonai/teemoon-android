package ai.teemoon.confidential

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun ModelCandidates.sealedKey(list: List<JsonObject>, model: String): ByteArray? =
    sealedKey(list, model, NearEncryption.TODAY)?.id?.hexToBytesOrNull()

internal fun ModelCandidates.enclaves(list: List<JsonObject>, nonce: String, sealedKey: ByteArray, snp: Map<String, SnpAuth>?, checks: List<ReportCheck>?): ModelCandidates.Listed? =
    enclaves(list, nonce, NearSealedKey.today(sealedKey), (list.firstOrNull()?.get("model_name") as? JsonPrimitive)?.content.orEmpty(), snp, checks)
