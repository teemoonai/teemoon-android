// written beside iOS's teemoonTests/ComposeAnswer.swift (1.2.2)
package ai.teemoon.confidential

/*
 * What the reader of Compose files makes of one, as JSON: for [ComposeFileTest], and for the trial whose judge writes the same fields
 * (tools/compose-trial of teemoon-ios). The iPhone writes the same text for the same file.
 */

private fun quoted(text: String) = buildString {
    append('"')
    for (c in text) if (c < ' ' || c > '~' || c == '"' || c == '\\') append("\\u%04x".format(c.code)) else append(c)
    append('"')
}
private fun list(items: List<String>) = items.joinToString(",", "[", "]")
private fun objectOf(pairs: List<Pair<String, String>>) = pairs.joinToString(",", "{", "}") { quoted(it.first) + ":" + it.second }
private fun json(said: Said?) = if (said == null) "null" else said.text?.let(::quoted) ?: "{\"unknown\":1}"
private fun json(said: List<Said>?) = said?.let { all -> list(all.map { json(it) }) } ?: "null"
private fun mounts(mounts: List<ComposeFile.Mount>) = list(mounts.map { list(listOf(json(it.source), json(it.target))) })
private fun json(variables: Map<String, Said?>) = objectOf(variables.map { it.key to json(it.value) })

private fun json(s: ComposeFile.Service) = objectOf(listOf(
    "raw_image" to (s.image?.let { quoted(it.raw) } ?: "null"), "image" to json(s.image), "build" to "${s.isBuilt}", "dockerfile" to json(s.dockerfile),
    "pull_policy" to json(s.pullPolicy), "container_name" to json(s.containerName), "network_mode" to json(s.networkMode),
    "pid" to json(s.pid), "runtime" to json(s.runtime), "privileged" to "${s.isPrivileged}", "devices" to "${s.hasDevices}", "cap_add" to json(s.capabilities),
    "command" to json(s.command), "entrypoint" to json(s.entrypoint), "environment" to json(s.environment), "labels" to json(s.labels),
    "ports" to "${s.hasPorts}", "env_file" to "${s.hasEnvFile}", "volumes" to mounts(s.volumes), "tmpfs" to json(s.tmpfs),
    "configs" to mounts(s.configs), "secrets" to mounts(s.secrets), "links" to json(s.links),
    "extra_hosts" to objectOf(s.hosts.groupBy { it.name }.map { (name, all) -> name to list(all.map { json(it.address) }) }),
    "networks" to objectOf(s.networks.map { it.key to json(it.value) }),
).filter { it.second !in setOf("null", "false", "[]", "{}") })

/**
 * `{"refused": why}`, or the file's services, configs and networks, each without what it doesn't say. `app` is why the app doesn't take a
 * file the reader reads.
 */
internal fun composeAnswer(text: String): String = try {
    val file = ComposeFile.parse(text)
    objectOf(listOfNotNull(
        "services" to objectOf(file.services.map { it.name to json(it) }),
        ("configs" to objectOf(file.configs.map { it.key to json(it.value) })).takeIf { file.configs.isNotEmpty() },
        ("internal" to list(file.internalNetworks.map(::quoted))).takeIf { file.internalNetworks.isNotEmpty() },
        ComposeFile.refusal(text)?.let { "app" to quoted(it) },
    ))
} catch (e: Unread) {
    objectOf(listOf("refused" to quoted(e.why)))
}
