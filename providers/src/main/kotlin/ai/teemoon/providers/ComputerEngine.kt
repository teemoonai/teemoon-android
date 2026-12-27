// ports: teemoon/Providers/ComputerEngine.swift @ iOS port pending (1.3)
package ai.teemoon.providers

/**
 * "what's running on it?" for connect a computer (#65 2a): the pick fills the port. Never probe other ports or hosts
 * from this — teemoon only asks the address typed (2b's port probing is not picked: it is new network behaviour worth
 * its own review, the design notes say). See ComputerSetupTest.
 */
enum class ComputerEngine(val label: String, /** The engine's default port; null for other. */ val port: Int?) {
    OLLAMA("ollama", 11434),
    LM_STUDIO("lm studio", 1234),
    LLAMA_CPP("llama.cpp", 8080),
    OTHER("other", null);

    /** `host[:port][/path]` with this engine's port. Nothing typed, or other: unchanged. */
    fun withPort(hostPath: String): String {
        val port = port ?: return hostPath
        if (hostPath.isBlank()) return hostPath
        val slash = hostPath.indexOf('/').let { if (it < 0) hostPath.length else it }
        var authority = hostPath.substring(0, slash)
        val path = hostPath.substring(slash)
        val colon = authority.lastIndexOf(':')
        if (colon >= 0 && authority.substring(colon + 1).all { it.isDigit() }) authority = authority.substring(0, colon)
        return "$authority:$port$path"
    }
}

/** `host[:port][/path]`, as typed. */
internal object TypedAddress {
    private fun authority(hostPath: String) = hostPath.trim().takeWhile { it != '/' && it != '?' && it != '#' }
    fun hasPath(hostPath: String) = authority(hostPath).length < hostPath.trim().length
    /**
     * A colon after the host (or after an IPv6 host's bracket): a port typed, or being typed. Never the colon of a
     * `name:password@` before the host: read as a port, no engine port was added (port 80 was asked) and a pick cut the
     * address back to `name` (security review, 2026-12-22).
     */
    fun hasPort(hostPath: String) = hostPort(authority(hostPath)).substringAfterLast(']').contains(':')
    fun withoutPort(hostPath: String): String = authority(hostPath).let { a ->
        val host = hostPort(a); val tail = host.substringAfterLast(']')
        if (tail.contains(':')) a.dropLast(tail.length - tail.lastIndexOf(':')) else a
    }
    private fun hostPort(authority: String) = authority.substringAfterLast('@')
}

/** What to check when nothing answered at the address asked: said under the title, each on its own line. */
data class NothingAnswered(val title: String, val steps: List<String>)

/** Copy for the computer form. DRAFT; the words 1.2.2 changed are [FirstRunScreensCopy]'s. */
object ComputerSetupCopy {
    const val ENGINE_QUESTION = "what's running on it?"
    /** An example on a home network, never a cloud address. */
    fun hostPlaceholder(port: Int) = "192.168.1.20:$port"

    /** [engine]: what the user said is running; null on a form that doesn't ask. */
    fun nothingAnswered(address: String, engine: ComputerEngine?) = NothingAnswered(
        title = "no reply from $address",
        steps = listOfNotNull(
            FirstRunScreensCopy.isRunning(when (engine) { ComputerEngine.OLLAMA -> "Ollama"; ComputerEngine.LM_STUDIO -> "LM Studio"; ComputerEngine.LLAMA_CPP -> engine.label; else -> "the server" }),
            FirstRunScreensCopy.SAME_WIFI,
            when (engine) { ComputerEngine.OLLAMA, null -> FirstRunScreensCopy.OLLAMA_HOST; ComputerEngine.LM_STUDIO -> FirstRunScreensCopy.LM_STUDIO_NETWORK; else -> null },
        ),
    )

    fun connected(kind: LocalServerKind) = when (kind) {
        LocalServerKind.OLLAMA -> "connected to ollama."
        LocalServerKind.LM_STUDIO -> "connected to lm studio."
        LocalServerKind.UNKNOWN -> "connected."
    }
    fun connectedEmpty(kind: LocalServerKind) = connected(kind) + " no models found yet."
    const val DOWNLOAD_TO_COMPUTER = "download a model to this computer"
}
