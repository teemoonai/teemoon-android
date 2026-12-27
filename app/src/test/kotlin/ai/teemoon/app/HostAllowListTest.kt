package ai.teemoon.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * EVERY HOST THE APP CAN NAME IS ON ONE LIST (1.2.1 audit I5). "No new network destinations" is a product claim: the port
 * spec's §4 is the complete list of hosts the app may talk to, and adding one is a product decision. Nothing enforced it,
 * so a new host could land in a provider preset, a verifier or a fetcher and pass every test.
 *
 * The hosts are READ FROM THE CODE: every URL written in a string in the shipped sources of every module, the vendored near.ai SDK's among them (comments are
 * not read — a comment cannot open a connection) and in the app's resources. Each must be on [CONTACTED] (hosts the app
 * sends requests to) or [BROWSER_ONLY] (pages handed to the system browser — the user's tap, the browser's request). A
 * host on neither list fails here, by name and file; so does a listed host no code names any more, so the list cannot
 * drift into a wider allowance than the code uses.
 *
 * A user's own setups (a home server, a custom endpoint) are typed, not written here: they are the user's destinations,
 * not the app's. Hosts built at runtime from parts (no literal URL) are outside a source scan; keep them literal.
 */
class HostAllowListTest {
    private val url = Regex("""\bhttps?://([A-Za-z0-9.-]+)""")

    /** The hosts the app itself sends requests to. Adding one is a product decision (port spec §4), not a code change. */
    private val CONTACTED = setOf(
        // providers (presets) and their catalogs
        "cloud-api.near.ai", "completions.near.ai", "api.fireworks.ai", "openrouter.ai", "integrate.api.nvidia.com",
        "api.x.ai", "api.anthropic.com",
        // web search
        "api.search.brave.com",
        // verification: Intel DCAP collateral, NVIDIA NRAS, AMD KDS, sigstore search, Sigstore's keys, the model registry and the source
        // the attested build is traced to (Intel's pinned root is compiled in, not fetched)
        // Intel's root revocation list is at the address in Intel's own root certificate: no code named its host until near.ai's SDK did
        "api.trustedservices.intel.com", "certificates.trustedservices.intel.com", "nras.attestation.nvidia.com", "kdsintf.amd.com", "search.sigstore.dev",
        // Sigstore's current keys, for near.ai's build proofs (the maintainer's call, 2026-12-24): [onlyOneFileMayAskSigstore]
        "tuf-repo-cdn.sigstore.dev",
        "registry-1.docker.io", "auth.docker.io", "api.github.com", "raw.githubusercontent.com", "github.com",
        // on-device model weights
        "huggingface.co",
    ) + autodetected

    /**
     * The providers "autodetect keys" knows beside the presets (the maintainer's call, 2026-12-22): asked only with a key the user pasted
     * for that provider. Read from iOS's fixture, whose bytes KeyProviderTableTest pins, so the code can't add one by itself.
     */
    private val autodetected: Set<String>
        get() = url.findAll(File("../conformance/vendor/keyproviders.json").readText().substringAfter("\"providers\"").substringBefore("\"presetSpoken\"").lines()
            .filter { "\"base\"" in it }.joinToString("\n")).map { it.groupValues[1] }.toSet()

    /** Pages opened in the system browser only (sign-up, docs, licences): the app sends them nothing. */
    private val BROWSER_ONLY = setOf(
        "brave.com", "api-dashboard.search.brave.com", "docs.near.ai", "cloud.near.ai", "fireworks.ai", "app.fireworks.ai",
        "build.nvidia.com", "console.x.ai", "platform.claude.com", "docs.x.ai", "developer.android.com", "www.bouncycastle.org",
        // Intel's page for a notice on a machine's hardware, tapped on the trust page (the maintainer, 2026-12-25)
        "www.intel.com",
    )

    /**
     * Names, not destinations: near.ai's SDK compares certificates and signed statements with these addresses in its own provenance check
     * (the logs and authorities of the pinned Sigstore root, GitHub's issuer, the statement and predicate types). It opens no connection to
     * them, and teemoon doesn't run that check. Its Sigstore module, which teemoon does run, carries that root and knows GitHub's issuer the same way.
     * Allowed in these files only: the same host anywhere else fails.
     */
    private val SDK_NAMES = "vendor/nearai-inference-sdk-mobile/kotlin/"
        .let { sdk -> setOf("fulcio.sigstore.dev", "ctfe.sigstore.dev", "rekor.sigstore.dev", "timestamp.sigstore.dev", "log2025-1.rekor.sigstore.dev",
            "token.actions.githubusercontent.com", "in-toto.io", "slsa.dev") to { file: String ->
            file.startsWith(sdk) && listOf("/sigstore/BuiltInRoot.kt", "/Provenance.kt", "/sigstore/VerificationPolicy.kt").any(file::endsWith) } }

    /** The app's modules, and near.ai's shared SDK as vendored, the parts that ship: it makes requests of its own (docs/SDK_ADOPTION.md step 4). */
    private val modules = listOf("app", "chat", "confidential", "inference", "providers", "ondevice")
        .plus(listOf("sdk", "okhttp", "verifier", "android", "sigstore").map { "vendor/nearai-inference-sdk-mobile/kotlin/$it" })

    @Test fun everyHostTheCodeNamesIsOnTheList() {
        val found = hostsInCode()
        assertTrue("no hosts read: the scan is broken (run from the app module)", found.size > 10)
        val unlisted = found.filterKeys { it !in CONTACTED && it !in BROWSER_ONLY }.filterNot { (host, files) -> host in SDK_NAMES.first && files.all(SDK_NAMES.second) }
        assertTrue("hosts no list allows (a new network destination is a product decision, port spec §4):\n" +
            unlisted.entries.joinToString("\n") { (h, files) -> "  $h  ← ${files.sorted().joinToString()}" }, unlisted.isEmpty())
        val stale = (CONTACTED + BROWSER_ONLY + SDK_NAMES.first) - found.keys
        assertTrue("listed hosts no code names any more (take them off): $stale", stale.isEmpty())
        assertTrue("a host is on both lists: ${CONTACTED intersect BROWSER_ONLY}", (CONTACTED intersect BROWSER_ONLY).isEmpty())
    }

    /**
     * protects: one file asks Sigstore, SigstoreKeys.kt, for near.ai's build proofs; at one host, which one line of the module and one constant of the SDK name; and what it
     * makes reaches the build proofs' check alone. Any other hand on the client, the connection or the host is a new use of a network destination, a product decision.
     */
    @Test fun onlyOneFileMayAskSigstore() {
        fun sources(module: String) = File("../$module/src/main").walkTopDown().filter { it.extension == "kt" }
        val app = modules.filterNot { it.startsWith("vendor/") }.flatMap(::sources)
        fun naming(vararg words: String) = app.filter { f -> words.any { it in f.readText() } }.map { it.name }.toSet()
        assertTrue(naming("TrustedRootKeeper", "TrustedRootUpdater", "TrustedRootRepository", "SigstoreRootDownload") == setOf("SigstoreKeys.kt"))
        assertTrue("${naming("CurrentSigstoreKeys(")}", naming("CurrentSigstoreKeys(") == setOf("SigstoreKeys.kt", "NearSdk.kt"))
        assertTrue("${naming(".sigstoreKeys")}", naming(".sigstoreKeys") == setOf("AppState.kt"))
        assertTrue("${naming("ImageProvenanceVerifier")}", naming("ImageProvenanceVerifier").isEmpty())
        val hosts = hostsInCode().filterKeys { it.endsWith("sigstore.dev") && it != "search.sigstore.dev" }
        assertTrue("$hosts", hosts.getValue("tuf-repo-cdn.sigstore.dev").map { it.substringAfterLast('/') } == listOf("TrustedRootUpdater.kt"))
        val said = File("../vendor/nearai-inference-sdk-mobile/kotlin/sdk/src/main/kotlin/ai/teemoon/nearai/SigstoreRootUpdates.kt").readText()
        for (name in listOf("SECURITY.md", "docs/ANDROID_NATIVE.md")) assertTrue("$name doesn't name the server", "tuf-repo-cdn.sigstore.dev" in File("../$name").readText())
        assertTrue("\"tuf-repo-cdn.sigstore.dev\"" in said && "startsWith(\"https://\$HOST/\")" in said)
    }

    /** The scan itself: a URL in a string is read, one in a comment is not, a URL with "//" inside a string is not cut. */
    @Test fun theScanReadsStringsAndSkipsComments() {
        val src = """
            // https://in-a-line-comment.example
            /* https://in-a-block-comment.example */
            /** kdoc https://in-kdoc.example */
            val a = "https://in-a-string.example/v1" // https://trailing-comment.example
            val b = ${"\"\"\""}https://in-a-raw-string.example${"\"\"\""}
            val c = "x" + 'c' + "http://10.0.2.2:8765"
        """.trimIndent()
        val hosts = stringsOf(src).flatMap { s -> url.findAll(s).map { it.groupValues[1].lowercase() } }.toSet()
        assertTrue(hosts.toString(), hosts == setOf("in-a-string.example", "in-a-raw-string.example", "10.0.2.2"))
    }

    private fun hostsInCode(): Map<String, Set<String>> {
        val root = File("..").takeIf { File("src/main").isDirectory } ?: error("run from the app module")
        val found = HashMap<String, MutableSet<String>>()
        for (module in modules) {
            val main = File(root, "$module/src/main")
            if (!main.isDirectory) { assertTrue("$module moved", !module.startsWith("vendor/")); continue }
            main.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java" || it.extension == "xml") }.forEach { f ->
                val text = f.readText()
                val strings = if (f.extension == "xml") listOf(text.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""xmlns(:\w+)?="[^"]*""""), "")) else stringsOf(text)   // xmlns: a namespace is a name, not a request
                for (s in strings) for (m in url.findAll(s)) found.getOrPut(m.groupValues[1].lowercase().trimEnd('.')) { HashSet() } += "$module/${f.relativeTo(main).path}"
            }
            // XML resources name hosts without a scheme too (network_security_config's <domain>)
            main.walkTopDown().filter { it.isFile && it.extension == "xml" }.forEach { f ->
                Regex("""<domain[^>]*>\s*([^<\s]+)\s*</domain>""").findAll(f.readText()).forEach { m ->
                    found.getOrPut(m.groupValues[1].lowercase()) { HashSet() } += "$module/${f.relativeTo(main).path}"
                }
            }
        }
        return found
    }

    /** The string literals of a Kotlin/Java source, comments skipped: a small lexer, so "https://" in a string is not a comment. */
    private fun stringsOf(src: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val n = src.length
        while (i < n) {
            when {
                src.startsWith("//", i) -> { i = src.indexOf('\n', i).let { if (it < 0) n else it } }
                src.startsWith("/*", i) -> { i = src.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 } }
                src.startsWith("\"\"\"", i) -> {
                    val end = src.indexOf("\"\"\"", i + 3).let { if (it < 0) n else it }
                    out += src.substring(i + 3, end); i = end + 3
                }
                src[i] == '"' -> {
                    val sb = StringBuilder(); i++
                    while (i < n && src[i] != '"' && src[i] != '\n') { if (src[i] == '\\' && i + 1 < n) { sb.append(src[i + 1]); i += 2 } else sb.append(src[i++]) }
                    out += sb.toString(); i++
                }
                src[i] == '\'' -> {
                    // a char literal: '"' must not open a string
                    val end = src.indexOf('\'', i + if (i + 1 < n && src[i + 1] == '\\') 3 else 2)
                    i = if (end in (i + 1)..(i + 8)) end + 1 else i + 1
                }
                else -> i++
            }
        }
        return out
    }
}
