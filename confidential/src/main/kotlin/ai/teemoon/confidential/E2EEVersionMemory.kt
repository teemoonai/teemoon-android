// ports: teemoon/Confidential/E2EEVersionMemory.swift (iOS v1.2.0; iOS release/1.1.2, merge d26d1b8a: no v4-to-v3 fallback,
//        The maintainer 2026-12-08 "Remove the fallback (Recommended)"; was 35ee06f2, merge b4ada7f6)
//
// Which near.ai E2EE version a sealed send uses (teemoon-ios docs/E2EE_V3.md (iOS, not yet public), "v4 on the send path").
package ai.teemoon.confidential

/**
 * v4 for every sealed send. Never add a downgrade to v3 on a server answer: every error answer is unauthenticated. Until
 * 2026-12-08 HTTP 400 `unsupported_encryption_version` moved a model to v3 for the run; anyone on the path could forge it, so
 * it now fails the turn like any other 400 (TLA+ E2EEVersion `NoV3OnWire`, `UnsupportedIsTerminal`, iOS).
 */
class E2EEVersionMemory private constructor(private val pinnedToV3: Boolean) {
    constructor() : this(false)

    val version: String get() = if (pinnedToV3) E2EEV3.VERSION else E2EEV4.VERSION

    companion object {
        val shared = E2EEVersionMemory()

        /** TEST SEAM: sends v3. For suites that pin v3's field-level wire. */
        fun v3Only(): E2EEVersionMemory = E2EEVersionMemory(true)
    }
}
