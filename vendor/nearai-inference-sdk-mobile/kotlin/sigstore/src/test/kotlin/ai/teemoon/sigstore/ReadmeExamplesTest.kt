package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Hex
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.time.Instant
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ReadmeAndJavaTest {
    @Test fun theReadmesExampleIsTheOneThatCompiles() {
        val blocks = File("README.md").readText().split("```kotlin\n").drop(1).map { it.substringBefore("```").trimEnd() }
        assertEquals(3, blocks.size)
        val source = File("src/test/kotlin/ai/teemoon/sigstore/ReadmeExamplesTest.kt").readText()
        for (block in blocks) assertTrue(block.lines().joinToString("\n") { if (it.isEmpty()) it else "    $it" } in source, "README.md and readmeExample differ")
        val printed = ArrayList<String>()
        readmeExample(Fixtures.bytes(Fixtures.MADE + "trusted-root.json"), Fixtures.good, Fixtures.digest, Fixtures.good, ByteArray(0)) { printed.add(it) }
        assertEquals(listOf("refused: identity_mismatch"), printed)
        val empty = object : TrustedRootStore {
            override val name = "empty"
            override suspend fun load(): ByteArray? = null
            override suspend fun save(state: ByteArray) = Unit
        }
        val attested = Fixtures.bytes(Fixtures.RECORDED + "compose-manager-launcher.bundle.json")
        val digest = "91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
        val compose = VerificationPolicy.gitHubWorkflow("nearai/compose-manager", ".github/workflows/build.yml")
        runBlocking { readmeKeeperExample({ _, _ -> null }, empty, SigstoreBundle.fromJson(attested), Hex.decodePlain(digest)!!, compose) { printed.add(it) } }
        assertTrue(printed.last().startsWith("built by https://github.com/nearai/compose-manager/"), printed.last())
        val inTheApp = TrustedRoot.fromJson(Fixtures.bytes(Fixtures.RECORDED + "trusted-root.json"))
        assertEquals(inTheApp, runBlocking { readmeUpdateExample({ _, _ -> null }, empty, inTheApp) { printed.add(it) } })
        assertTrue(printed.last() in listOf("file_missing at timestamp.json", "metadata_expired at root.json"), printed.last())
    }

    private fun compiles(body: String): Pair<Boolean, String> {
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler(), "tests need a JDK, not a JRE")
        val dir = Files.createTempDirectory("java-client").toFile()
        try {
            val file = File(dir, "client/Client.java").apply { parentFile.mkdirs() }
            file.writeText("package client;\nimport ai.teemoon.sigstore.*;\nclass Client { Object run(byte[] json, byte[] file, Verifier verifier, SigstoreBundle bundle, VerificationPolicy policy) $body }")
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            compiler.getStandardFileManager(diagnostics, null, null).use { files ->
                val options = listOf("-classpath", System.getProperty("java.class.path"), "-d", File(dir, "out").path, "-proc:none")
                val ok = compiler.getTask(null, files, diagnostics, options, null, files.getJavaFileObjects(file)).call()
                return ok to diagnostics.diagnostics.joinToString("\n")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun javaCanVerifyBothKinds() {
        val (ok, log) = compiles(
            """{
            try {
                Verifier own = new Verifier(TrustedRoot.fromJson(json));
                VerifiedBundle built = own.verifyDigest(SigstoreBundle.fromJson(json), new byte[32], VerificationPolicy.gitHubWorkflow("owner/name", "build.yml"));
                if (built.getContent() instanceof VerifiedBundle.Content.Statement) return ((VerifiedBundle.Content.Statement) built.getContent()).getJson();
                if (built.getContent() == VerifiedBundle.Content.ArtifactSignature.INSTANCE) return built.getSource().getCommit();
                return own.verifyArtifact(bundle, file, new VerificationPolicy("https://signer.test/x", VerificationPolicy.GITHUB_ACTIONS_ISSUER)).getIssuer();
            } catch (BundleRefusedException e) {
                return e.getRefusal() == BundleRefusal.LOG_UNKNOWN ? null : e.getRefusal().getCode();
            }
            }""",
        )
        assertTrue(ok, log)
        val unhandled = compiles("{ return verifier.verifyArtifact(bundle, file, policy); }")
        assertTrue(!unhandled.first && "BundleRefusedException" in unhandled.second, unhandled.second)
    }

    @Test fun javaCannotMakeAVerifiedBundleOrReadAnUnverifiedOne() {
        for (type in listOf(VerifiedBundle::class.java, VerifiedBundle.Source::class.java, VerifiedBundle.Content.Statement::class.java, SigstoreBundle::class.java, TrustedRoot::class.java, UpdatedTrustedRoot::class.java)) {
            assertFalse(type.declaredConstructors.any { Modifier.isPublic(it.modifiers) && !it.isSynthetic }, "${type.name} has a public constructor")
        }
        for (type in listOf(SigstoreBundle::class.java, TrustedRoot::class.java, VerificationPolicy::class.java, VerifiedBundle::class.java)) {
            for (method in type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && '$' in it.name }) assertTrue(method.isSynthetic, "${type.name}.${method.name}")
        }
        for (type in listOf(VerifiedBundle::class.java, VerifiedBundle.Source::class.java, VerifiedBundle.Content.Statement::class.java)) {
            val makers = type.declaredClasses.single { it.simpleName == "Companion" }.declaredMethods.filter { it.name.startsWith("of") }
            assertTrue(makers.isNotEmpty() && makers.all { it.isSynthetic }, type.name)
        }
        for (body in listOf("bundle.getParsed()", "new VerifiedBundle.Content.Statement(\"{}\")", "new SigstoreBundle(null)")) assertFalse(compiles("{ return $body; }").first, body)
    }
}

internal fun readmeExample(
    trustedRootJson: ByteArray, attestationJson: ByteArray, digest: ByteArray, signatureJson: ByteArray, file: ByteArray, println: (String) -> Unit,
) {
    val verifier = Verifier(TrustedRoot.fromJson(trustedRootJson))
    try {
        // The digest of an artifact, and the GitHub workflow that must have built it.
        val build = VerificationPolicy.gitHubWorkflow(repository = "owner/name", workflow = ".github/workflows/release.yml")
        val attested = verifier.verifyDigest(SigstoreBundle.fromJson(attestationJson), digest, build)
        when (val content = attested.content) {
            is VerifiedBundle.Content.Statement -> println("${attested.certificateIdentity} says ${content.json}")
            VerifiedBundle.Content.ArtifactSignature -> println("signed itself, no statement")
        }

        // A file, and the exact signer.
        val signer = VerificationPolicy(
            identity = "https://github.com/owner/name/.github/workflows/publish.yml@refs/heads/main",
            issuer = VerificationPolicy.GITHUB_ACTIONS_ISSUER,
        )
        val signed = verifier.verifyArtifact(SigstoreBundle.fromJson(signatureJson), file, signer)
        println("signed by ${signed.certificateIdentity}")
    } catch (e: BundleRefusedException) {
        println("refused: ${e.refusal.code}")
    }
}

internal suspend fun readmeKeeperExample(
    transport: TrustedRootTransport, store: TrustedRootStore, bundle: SigstoreBundle, digest: ByteArray, policy: VerificationPolicy, println: (String) -> Unit,
) {
    val keeper = TrustedRootKeeper(transport, store) // one, for as long as the process lives
    val (verified, isStale) = keeper.withRoot(Instant.now()) { root ->
        Verifier(root.trustedRoot).verifyDigest(bundle, digest, policy) to root.isStale
    }
    println("built by ${verified.certificateIdentity}" + if (isStale) ", as far as the last keys Sigstore gave say" else "")
}

internal suspend fun readmeUpdateExample(transport: TrustedRootTransport, store: TrustedRootStore, rootInTheApp: TrustedRoot, println: (String) -> Unit): TrustedRoot? {
    val updater = TrustedRootUpdater(transport, store)
    val root = try {
        updater.update(Instant.now()).trustedRoot
    } catch (e: TrustedRootUpdateException) {
        println("${e.reason.code} at ${e.file}")
        val last = updater.lastGood(Instant.now())
        when {
            last != null -> last.trustedRoot.takeUnless { last.isExpired }
            updater.isLastGoodWithdrawn() -> null
            else -> rootInTheApp // there never was a newer one
        }
    }
    return root
}
