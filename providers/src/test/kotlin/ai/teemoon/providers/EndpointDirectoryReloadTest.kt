// ports: teemoonTests (iOS port pending (1.2.2); cause 2: the endpoint directory reloads on a user re-verify)
//
// : the model → host directory was cached for an hour, and re-verify read the same cache, so a host near.ai had moved
// kept being asked until a relaunch. [EndpointDirectory.reload] asks near.ai again now; the minute's floor after a failed fetch
// still holds, so a re-verify on a dead network costs one request a minute, not one per tap.
package ai.teemoon.providers

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class EndpointDirectoryReloadTest {
    private fun dir(model: String, host: String) = """{"endpoints":[{"domain":"$host.completions.near.ai","models":["$model"]}]}""".toByteArray()

    @Test fun aReloadAsksAgainWithinTheHour() = runTest {
        var now = 0L
        var body = dir("m/one", "old")
        var requests = 0
        val d = EndpointDirectory(fetch = { requests += 1; 200 to body }, clockMs = { now })
        assertEquals("https://old.completions.near.ai/v1", d.directBase("m/one"))
        now += 5 * 60_000
        body = dir("m/one", "new")
        // inside the hour the cache answers
        assertEquals("https://old.completions.near.ai/v1", d.directBase("m/one"))
        assertEquals(1, requests)
        d.reload()
        assertEquals("the re-verify's reload never asked near.ai", 2, requests)
        assertEquals("https://new.completions.near.ai/v1", d.directBase("m/one"))
        assertEquals(2, requests)
    }

    @Test fun aReloadKeepsTheMinuteFloorAfterAFailure() = runTest {
        var now = 0L
        var requests = 0
        val d = EndpointDirectory(fetch = { requests += 1; 503 to ByteArray(0) }, clockMs = { now })
        d.directBase("m/one")
        assertEquals(1, requests)
        now += 30_000
        d.reload()
        assertEquals("a reload inside the failure's minute asked again", 1, requests)
        now += 31_000
        d.reload()
        assertEquals(2, requests)
    }

    @Test fun aFailedReloadKeepsTheLastGoodMap() = runTest {
        var now = 0L
        var ok = true
        val d = EndpointDirectory(fetch = { if (ok) 200 to dir("m/one", "old") else null }, clockMs = { now })
        assertEquals("https://old.completions.near.ai/v1", d.directBase("m/one"))
        ok = false; now += 1_000
        d.reload()
        assertEquals("https://old.completions.near.ai/v1", d.directBase("m/one"))
    }
}
