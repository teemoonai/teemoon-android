package ai.teemoon.nearai.testing

import ai.teemoon.nearai.verifier.EngineSelfTestApi
import ai.teemoon.nearai.verifier.EngineSelfTestResult
import ai.teemoon.nearai.verifier.VerifierEngine
import ai.teemoon.nearai.verifier.VerifierLimits

/** Shows on a device that the engine gives the pinned replies. */
public object EngineSelfTest {
    /** Blocking. A debug build takes seconds for each vector. */
    @OptIn(EngineSelfTestApi::class)
    @JvmStatic
    @JvmOverloads
    public fun run(engine: VerifierEngine, limits: VerifierLimits = VerifierLimits()): List<EngineSelfTestResult> = engine.runSelfTest(limits)

    @JvmStatic
    @JvmOverloads
    public fun assertReproduced(engine: VerifierEngine, limits: VerifierLimits = VerifierLimits()): List<EngineSelfTestResult> {
        val results = run(engine, limits)
        if (results.isEmpty()) throw AssertionError("the engine has no self-test vectors")
        val wrong = results.filterNot { it.reproduced }
        if (wrong.isNotEmpty()) throw AssertionError("the engine did not reproduce: ${wrong.joinToString("; ")}")
        return results
    }
}
