// ports: teemoon/Inference/ProviderWait.swift (iOS v1.3.0)
package ai.teemoon.inference

/**
 * The words for a request that has gone out and whose model has written nothing yet, reasoning included. Says only that: no "queue" or
 * "busy" unless the provider tells us so. Fireworks held requests 2–69 s before headers and NVIDIA's free tier 4–5 min (2026-10-19), and
 * some servers open the response first and queue then, with "thinking..." on screen the whole time. Until 2026-12-26 it showed only from
 * 5 s without headers; android leads (the maintainer: "thinking…" only once the model has really started).
 */
object ProviderWait {
    /** [seconds]: the whole turn's; none under one second. */
    fun label(providerName: String, seconds: Int) = "waiting for $providerName\u2026" + if (seconds >= 1) " ${seconds}s" else ""
}
