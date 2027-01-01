// android-only: the guard the stale-host tests run under (testFixtures NoNetwork). Its probe host is RFC 2606 `.test`, so a broken guard still
// cannot reach anything: the name never resolves.
package ai.teemoon.confidential

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NoNetworkTest {
    @Test fun aClientBuiltUnderTheGuardIsRefusedAndTheTestFails() {
        NoNetwork.install()
        val refused = runCatching { OkHttpClient().newCall(Request.Builder().url("https://guard.test/v1/attestation/report").build()).execute().close() }
        assertTrue("the call went ahead under the guard", refused.isFailure)
        try { NoNetwork.check(); fail("the guard let a reach for a host through unreported") }
        catch (e: AssertionError) { assertTrue(e.message!!, e.message!!.contains("guard.test")) }
    }

    @Test fun loopbackAndInvalidHostsAreLeftToFail() {
        NoNetwork.install()
        runCatching { OkHttpClient().newCall(Request.Builder().url("https://gateway.invalid/v1").build()).execute().close() }
        NoNetwork.check()
    }
}
