package ai.teemoon.confidential

import ai.teemoon.nearai.verifier.TestEngines

/**
 * The verifier engine for the JVM tests: the SDK's engine over node (NodeEngine, one per JVM), with the shipped glue and modules, as
 * AppState installs the Jetpack JavaScriptEngine one on the phone. node 22 or newer is required; without it the tests that verify fail
 * with NodeEngine's message, they never skip.
 */
object TestEngine {
    fun install() {
        NearSdkVerifiers.engine = TestEngines.node()
    }
}
