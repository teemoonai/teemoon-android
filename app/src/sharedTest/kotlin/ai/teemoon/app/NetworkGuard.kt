// Android-only, test-only (1.2.2, 's Android half): an instrumented run reaches no live host unless it is the live suite.
package ai.teemoon.app

import ai.teemoon.providers.Provider

/**
 * What TeemoonTestRunner installs as [ai.teemoon.providers.TeemoonHttp.hostGuard] in the app's process. The journeys are
 * offline by design: their servers are the fake SSE server and the Mac's Ollama, on loopback or the emulator's 10.0.2.2,
 * and a test that reached near.ai's real /models (the where sheet's refreshCatalogues) drew whatever near.ai served
 * that day. So every host that is not private ([Provider.isPrivateHost]: loopback, 10.0.2.2, the LAN, Tailscale) is
 * refused, with the host named, unless the run is the live suite (`-e teemoon_live true`, which only
 * tools/live_cloud_suite.sh passes). `-e liveHosts log` lets the request through and only logs it, for triage.
 */
object NetworkGuard {
    fun refusal(host: String, live: Boolean): String? = when {
        live -> null
        Provider.isPrivateHost(host) -> null
        else -> "a live host in an offline test; serve a fixture (UiTestSeeding) or move the test to the live suite (tools/live_cloud_suite.sh)"
    }

    /** The guard for a run: [live] lets everything through; [logOnly] reports and lets it through. */
    fun forRun(live: Boolean, logOnly: Boolean, log: (String) -> Unit): (String) -> String? = { host ->
        refusal(host, live)?.let { why -> log("[network guard] $host: $why"); if (logOnly) null else why }
    }
}
