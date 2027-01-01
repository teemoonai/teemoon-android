package ai.teemoon.confidential

val AttestationRecord.modelEd25519PubKey: ByteArray?
    get() = sealedKey?.takeIf { it.encryption == NearEncryption.TODAY }?.id?.hexToBytesOrNull()

val E2EEPeer.modelPubKeyHex: String get() = sealedKey.id
