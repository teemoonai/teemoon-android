package ai.teemoon.nearai

import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import java.nio.file.Files
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import kotlin.reflect.KVisibility
import kotlin.reflect.full.memberFunctions
import kotlin.test.*

class JavaSurfaceTest {
    private fun compileJava(source: String): Pair<Boolean, String> {
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler(), "tests need a JDK, not a JRE")
        val dir = Files.createTempDirectory("java-client").toFile()
        try {
            val file = File(dir, "client/Client.java").apply { parentFile.mkdirs() }
            file.writeText("package client;\n$source")
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            compiler.getStandardFileManager(diagnostics, null, null).use { files ->
                val options = listOf("-classpath", System.getProperty("java.class.path"), "-d", File(dir, "out").path, "-proc:none")
                val ok = compiler.getTask(null, files, diagnostics, options, null, files.getJavaFileObjects(file)).call()
                return ok to diagnostics.diagnostics.joinToString("\n") { it.toString() }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private val imports = """
        import ai.teemoon.nearai.*;
        import ai.teemoon.nearai.crypto.*;
        import ai.teemoon.nearai.*;
        import ai.teemoon.nearai.*;
        import ai.teemoon.nearai.*;
        import ai.teemoon.nearai.*;
        import ai.teemoon.nearai.verifier.RuntimeMeasurements;
        import ai.teemoon.nearai.verifier.SnpCollateral;
        import ai.teemoon.nearai.verifier.TcbStatus;
        import kotlin.Unit;
        import kotlin.coroutines.EmptyCoroutineContext;
        import kotlinx.coroutines.BuildersKt;
        import java.util.List;
        import java.util.Map;
    """

    private fun client(body: String) = "$imports\nclass Client { Object run(HttpTransport base, TransportRequest request, E2eeModelKey key, Entropy entropy, SdkClock clock) throws Exception { $body } }"

    private fun mangled(type: Class<*>, prefix: String): String =
        assertNotNull(type.declaredMethods.map { it.name }.firstOrNull { it == prefix || it.startsWith("$prefix\$") || it.startsWith("$prefix-") }, "${type.name} has no $prefix: update the snippet")

    @Test fun javaCanUseThePublicApi() {
        val (ok, log) = compileJava(
            client(
                """
                SigningIdentity signer = new SigningIdentity(SigningAlgorithm.ED25519, "00");
                CompletionSignature signature = CompletionSignature.of("gateway", "text", "00", signer);
                PreparedE2eeChatRequest prepared = PreparedE2eeChatRequest.prepare(request, key, E2eeVersion.V4, null, clock);
                PreparedE2eeChatRequest.prepareV4(request, key);
                new OhttpAttestation(SigningAlgorithm.ED25519, "00", "00", "00");
                new OhttpAttestation(null, "00", "00", "00");
                // an error from Java: its code is upstream's string, made through `of` and compared as one
                NearAIException error = NearAIException.of("api.http_status", Map.of("status", 503), true);
                boolean busy = error.getCode().equals("api.http_status") && error.isRetryable();
                VerifierFailure why = NearAIException.verifierFailure(VerifierFailure.TRAP).getVerifierFailure();
                String name = why == VerifierFailure.TRAP ? why.getCode() : "";
                return prepared.decryptJson(new byte[0]);
                """,
            ),
        )
        assertTrue(ok, log)
    }

    @Test fun javaCanFetchVerifyAndUseTheResult() {
        val (ok, log) = compileJava(
            client(
                """
                AttestationClient client = new AttestationClient();
                AttestationVerifier verifier = new AttestationVerifier();
                FetchedGatewayAttestation fetched = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.fetchGatewayAttestation(k));
                VerifiedAttestation gateway = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                    (scope, k) -> verifier.verifyGatewayAttestation(fetched.getAttestation(), fetched.getClientBinding(), k));
                String status = gateway.getTcbStatus();
                List<String> advisories = gateway.getAdvisoryIds();
                String provenance = gateway.getDeploymentProvenance();
                RuntimeMeasurements measured = gateway.getDeployment().getRuntimeMeasurements();
                VerifiedOhttpKeyConfig config = gateway.verifyOhttpKeyConfig(fetched.getOhttpAttestation());
                OhttpTransport transport = new OhttpTransport(config, "https://gateway.test", base, List.of("Idempotency-Key"));
                transport = new OhttpTransport(config, "https://gateway.test", base);

                FetchedModelAttestations models = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.fetchModelAttestations("model", k));
                // a deployment verifier of the app's own: the one method, as Kotlin compiles a suspending function
                DeploymentVerifier own = (deployment, k) -> {
                    if (deployment.getAppCompose().isEmpty()) throw new IllegalStateException("no compose");
                    return Unit.INSTANCE;
                };
                VerifiedAttestation model = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> verifier.verifyModelAttestation(
                    models.getAttestations().get(0), models.getClientBinding(), TcbStatus.listOf("UpToDate"), true, null, own, k));
                model = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> verifier.verifyModelAttestation(
                    models.getAttestations().get(0), models.getClientBinding(), AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES, k));
                String gpu = model.getGpuEvidence();
                VerifiedComposeManagerAttestation manager = model.getDeployment().getComposeManager();
                PreparedE2eeChatRequest prepared = PreparedE2eeChatRequest.prepareV4(request, model.e2eeModelKey());
                CompletionSignature receipt = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.fetchCompletionSignature("id", SigningAlgorithm.ED25519, k));
                List<VerifiedAttestation> signers = receipt.modelAttestations(List.of(model));
                signers.get(0).verifyModelResponse(new byte[0], new byte[0], receipt);
                gateway.verifyGatewayResponse(new byte[0], new byte[0], receipt);
                IntelCollateralParams lookup = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> verifier.intelCollateralParams("00", k));
                // collateral of the caller's own
                IntelPcsResponse reply = new IntelPcsResponse(new byte[0], new HttpHeaders());
                IntelTdxCollateral intel = new IntelTdxCollateral(reply, reply, reply, new byte[0]);
                ModelCollateral collateral = new ModelCollateral(new CpuCollateral.Intel(intel), new GpuCollateral("{}", "a.b.c", new byte[0]), intel);
                collateral = new ModelCollateral(new CpuCollateral.Amd(new SnpCollateral(new byte[0])));
                return List.of(status, advisories, provenance, measured, transport, gpu, manager, prepared, lookup, collateral);
                """,
            ),
        )
        assertTrue(ok, log)
    }

    @Test fun javaCannotMakeAVerifiedAttestationOrFixTheRandomness() {
        val prepareCompanion = PreparedE2eeChatRequest.Companion::class.java
        val transportCompanion = Class.forName("ai.teemoon.nearai.OhttpTransport\$Companion")
        val signer = """new SigningIdentity(SigningAlgorithm.ED25519, "00")"""
        val verifiedArguments = """null, new AttestationReport(), $signer, "UpToDate", List.of(), null, "verified", null, null, null, "", "", false"""
        val attempts = listOf(
            "return new VerifiedAttestation($signer);",
            "return new VerifiedAttestation($verifiedArguments);",
            "return VerifiedAttestation.Companion.verified($verifiedArguments);",
            "return VerifiedAttestation.verified($verifiedArguments);",
            "return new MeasuredDeployment(null, \"verified\", \"\", new RuntimeMeasurements());",
            "return MeasuredDeployment.Companion.of(null, \"verified\", \"\", new RuntimeMeasurements());",
            "return MeasuredDeployment.Companion.${mangled(Class.forName("ai.teemoon.nearai.MeasuredDeployment\$Companion"), "of")}(null, \"verified\", \"\", new RuntimeMeasurements());",
            "return new VerifiedComposeManagerAttestation(List.of(), \"UpToDate\", List.of(), new RuntimeMeasurements());",
            "return VerifiedComposeManagerAttestation.Companion.of(List.of(), \"UpToDate\", List.of(), new RuntimeMeasurements());",
            "return new AttestationClient(null, AttestationClient.DEFAULT_BASE_URL, new HttpHeaders(), SdkEnvironment.getDefault(), entropy);",
            "return AttestationClient.Companion.${mangled(AttestationClient.Companion::class.java, "withEntropy")}(null, AttestationClient.DEFAULT_BASE_URL, new HttpHeaders(), SdkEnvironment.getDefault(), entropy);",
            "return new OhttpTransport(new byte[41], \"https://gateway.test\", base, List.of(), entropy);",
            "return new E2eeModelKey(SigningAlgorithm.ED25519, \"00\");",
            "return E2eeModelKey.Companion.of(SigningAlgorithm.ED25519, \"00\");",
            "return E2eeModelKey.Companion.${mangled(Class.forName("ai.teemoon.nearai.E2eeModelKey\$Companion"), "of")}(SigningAlgorithm.ED25519, \"00\");",
            "return new VerifiedOhttpKeyConfig(new byte[41]);",
            "return VerifiedOhttpKeyConfig.Companion.of(new byte[41]);",
            "return VerifiedOhttpKeyConfig.Companion.${mangled(Class.forName("ai.teemoon.nearai.VerifiedOhttpKeyConfig\$Companion"), "of")}(new byte[41]);",
            "return new OhttpTransport(new byte[41], \"https://gateway.test\", base, List.of());",
            "return new OhttpTransport(new byte[41], \"https://gateway.test\", base);",
            "return new AttestationVerifier(SdkEnvironment.getDefault(), null, null, null, null, null, null);",
            "return AttestationVerifier.Companion.withFixed(SdkEnvironment.getDefault(), null, null, null, null, null, null);",
            "return AttestationVerifier.Companion.${mangled(AttestationVerifier.Companion::class.java, "withFixed")}(SdkEnvironment.getDefault(), null, null, null, null, null, null);",
            "return new AuthenticatedQuote(\"UpToDate\", List.of(), new byte[64], new byte[48], new byte[48], null).getTcbStatus();",
            "return AuthenticatedQuote.Companion.of(\"UpToDate\", List.of(), new byte[64], new byte[48], new byte[48], null);",
            "return new FixedIntelQuote(\"UpToDate\", List.of(), false, new byte[64], new byte[48], new byte[48]);",
            "return FixedIntelQuote.Companion.of(\"UpToDate\", List.of(), false, new byte[64], new byte[48], new byte[48]);",
            "return new VerifiedEnvelope(null, new RuntimeMeasurements());",
            "return VerifiedEnvelope.Companion.of(null, new RuntimeMeasurements());",
            "return LocalCollateral.INSTANCE.crlBytes(new byte[0]);",
            "LocalCollateral.INSTANCE.gpu(\"{}\", \"00\", null, SdkEnvironment.getDefault(), null); return null;",
            "return OhttpKeyConfig.INSTANCE.verify(new OhttpAttestation(SigningAlgorithm.ED25519, \"00\", \"00\", \"00\"), $signer);",
            "return EventLog.Companion.replay(null, new byte[48], new byte[32]);",
            "return EventLog.replay(null, new byte[48], new byte[32]);",
            "return NearAI.class;",
            "return NearAI.verifyOhttpKeyConfig(new OhttpAttestation(SigningAlgorithm.ED25519, \"00\", \"00\", \"00\"), $signer);",
            "return NearAI.verifyGatewayResponse(new byte[0], new byte[0], null, null);",
            "return OhttpTransport.Companion.${mangled(transportCompanion, "withEntropy")}(new byte[41], \"https://gateway.test\", base, List.of(), entropy);",
            "return PreparedE2eeChatRequest.Companion.${mangled(prepareCompanion, "prepare")}(request, key, E2eeVersion.V4, null, clock, entropy);",
            "return PreparedE2eeChatRequest.Companion.${mangled(prepareCompanion, "prepareV4")}(request, key, \"\", null, clock, entropy);",
            "return PreparedE2eeChatRequest.prepare(request, key, E2eeVersion.V4, null, clock, entropy);",
            "return E2eeCipher.INSTANCE.encrypt(new byte[0], key, null, entropy);",
            "return E2eeCipher.INSTANCE.encryptText(\"\", key, null, entropy);",
            "return E2eeKey.Companion.generate(SigningAlgorithm.ED25519, entropy);",
            "return Hpke.INSTANCE.setupBaseSender(new byte[32], new byte[0], entropy);",
            "return Secp256k1.INSTANCE.generateSecret(entropy);",
        )
        for (attempt in attempts) {
            val (ok, log) = compileJava(client(attempt))
            assertFalse(ok, "javac compiled: $attempt")
            assertTrue(log.contains("cannot find symbol") || log.contains("has private access") || log.contains("cannot be applied") || log.contains("no suitable") || log.contains("incompatible types"), "$attempt failed for another reason:\n$log")
        }
    }

    @Test fun noCallablePublicMemberTakesOrReturnsASeamType() {
        val seams = setOf(
            "ai.teemoon.nearai.AuthenticatedQuote", "ai.teemoon.nearai.FixedIntelQuote", "ai.teemoon.nearai.VerifiedEnvelope", "ai.teemoon.nearai.crypto.Entropy",
        )
        val roots = System.getProperty("java.class.path").split(File.pathSeparator).map(::File)
            .filter { it.isDirectory && File(it, "ai/teemoon/nearai/AttestationVerifier.class").exists() }
        assertEquals(1, roots.size, "the SDK's own classes, once: $roots")
        val names = roots.single().walkTopDown().filter { it.extension == "class" }
            .map { it.relativeTo(roots.single()).path.removeSuffix(".class").replace(File.separatorChar, '.') }.toList()
        assertTrue(names.size > 100 && seams.all { it in names }, "${names.size} classes")
        val reachable = mutableListOf<String>()
        for (name in names) {
            val type = Class.forName(name, false, javaClass.classLoader)
            if (name in seams) {
                reachable += type.declaredConstructors.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { "$name: $it" }
                continue
            }
            if (name.substringBefore('$') in seams) {
                reachable += type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.returnType.name in seams }.map { "$name: $it" }
                continue
            }
            if (!Modifier.isPublic(type.modifiers)) continue
            for (method in type.declaredMethods) {
                if (!Modifier.isPublic(method.modifiers) || method.isSynthetic) continue
                if ((method.parameterTypes + method.returnType).any { it.name in seams }) reachable += "$name: $method"
            }
            for (constructor in type.declaredConstructors) {
                if (!Modifier.isPublic(constructor.modifiers) || constructor.isSynthetic) continue
                if (constructor.parameterTypes.any { it.name in seams }) reachable += "$name: $constructor"
            }
            for (field in type.declaredFields) {
                if (Modifier.isPublic(field.modifiers) && !field.isSynthetic && field.type.name in seams) reachable += "$name: $field"
            }
        }
        assertEquals(listOf("ai.teemoon.nearai.crypto.Entropy\$Companion: public final ai.teemoon.nearai.crypto.Entropy ai.teemoon.nearai.crypto.Entropy\$Companion.getSystem()"), reachable)
    }

    @Test fun javaCanMakeTheIntelAndNvidiaVerifiersAndAReport() {
        val (ok, log) = compileJava(
            client(
                """
                SdkEnvironment environment = SdkEnvironment.getDefault();
                IntelCpuVerifier intel = IntelCpuVerifier.createDefault();
                intel = IntelCpuVerifier.createDefault("https://pccs.example", environment);
                NvidiaGpuVerifier gpu = NvidiaGpuVerifier.createDefault();
                gpu = NvidiaGpuVerifier.createDefault(NvidiaGpuVerifier.DEFAULT_NRAS_URL, NvidiaGpuVerifier.DEFAULT_JWKS_URL, environment);
                EventLog log = new EventLog(List.of(new EventLog.Entry(3L, 0L, "", "", "00"), new EventLog.Entry()));
                ComposeManagerAction action = new ComposeManagerAction(Map.of("action", new ComposeManagerAction.Value.Text("deploy"), "services", new ComposeManagerAction.Value.TextList(List.of("a"))));
                AttestationReport report = new AttestationReport("", new ComposeManagerAttestation(List.of(action), "", "", "00", EventLog.fromJson(new byte[0])), "", null, "", "00", log);
                ClientBinding binding = new ClientBinding("00", null, "model", E2eeKeyMode.EPHEMERAL, SigningAlgorithm.ED25519);
                AttestationClient client = new AttestationClient("key", AttestationClient.DEFAULT_BASE_URL, new HttpHeaders(), environment);
                return List.of(intel, gpu, report, new AttestationReport().getIntelQuote(), new ClientBinding("00"), binding, client, new AttestationClient(), action.getServices(), log.getEntries());
                """,
            ),
        )
        assertTrue(ok, log)
    }

    @Test fun lookupResultsHaveNoWayInFromOutside() {
        val types = listOf(IntelCollateralParams::class, AmdSnpCollateralParams::class, CpuCollateralParams.Intel::class, CpuCollateralParams.Amd::class, ModelCollateralParams::class)
        for (type in types) {
            assertTrue(type.constructors.all { it.visibility == KVisibility.PRIVATE }, type.qualifiedName)
            assertTrue(type.java.declaredConstructors.filterNot { it.isSynthetic }.all { Modifier.isPrivate(it.modifiers) }, type.qualifiedName)
            assertEquals(emptyList(), type.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.name }.filter { it.startsWith("copy") || it.startsWith("set") }, type.qualifiedName)
            val factories = Class.forName(type.java.name + "\$Companion").declaredMethods.filter { it.returnType == type.java }
            assertTrue(factories.isNotEmpty() && factories.all { it.isSynthetic }, type.qualifiedName)
        }
        for (attempt in listOf(
            "return new IntelCollateralParams(\"00\", \"platform\");", "return new AmdSnpCollateralParams(\"/crl\", null, null);",
            "return new ModelCollateralParams(null, null);", "return new CpuCollateralParams.Intel(null);", "return new CpuCollateralParams.Amd(null);",
            "return IntelCollateralParams.Companion.of(\"00\", \"platform\");",
        )) {
            val (ok, log) = compileJava(client(attempt))
            assertFalse(ok, "javac compiled: $attempt")
            assertTrue(log.contains("cannot find symbol") || log.contains("has private access") || log.contains("cannot be applied") || log.contains("no suitable"), "$attempt failed for another reason:\n$log")
        }
    }

    @Test fun javaCannotMapAVerifierError() {
        val companion = NearAIException.Companion::class.java
        val attempts = listOf(
            "return NearAIException.verifier(null);",
            "return NearAIException.Companion.verifier(null);",
            "return NearAIException.Companion.${mangled(companion, "verifier")}(null);",
        )
        for (attempt in attempts) {
            val (ok, log) = compileJava(client(attempt))
            assertFalse(ok, "javac compiled: $attempt")
            assertTrue(log.contains("cannot find symbol"), "$attempt failed for another reason:\n$log")
        }
        val public = NearAIException.Companion::class.memberFunctions.filter { it.visibility == KVisibility.PUBLIC }.map { it.name }
        assertFalse("verifier" in public, "$public")
        assertTrue("verifierFailure" in public && "engineUnavailable" in public, "what an app's own transport may raise stays: $public")
    }

    @Test fun typesNothingPublicHandsOutAreInternal() {
        assertEquals(KVisibility.INTERNAL, ai.teemoon.nearai.Download::class.visibility)
    }

    @Test fun thereIsNoNamespaceOfStaticFunctions() {
        assertFailsWith<ClassNotFoundException> { Class.forName("ai.teemoon.nearai.NearAI") }
        val seams = AttestationVerifier.Companion::class.java.declaredMethods.filter { it.name.startsWith("withFixed") }
        assertTrue(seams.isNotEmpty() && seams.all { it.isSynthetic }, seams.toString())
        val constructors = AttestationVerifier::class.java.declaredConstructors.filter { it.parameterCount >= 7 && !it.isSynthetic }
        assertTrue(constructors.isNotEmpty() && constructors.all { Modifier.isPrivate(it.modifiers) }, constructors.toString())
        val raw = OhttpTransport::class.java.declaredConstructors.filter { it.parameterTypes.first() == ByteArray::class.java && !it.isSynthetic }
        assertTrue(raw.isNotEmpty() && raw.all { Modifier.isPrivate(it.modifiers) }, raw.toString())
    }

    @Test fun javaCanWrapAVerifierAndCannotMakeItsResult() {
        val (ok, log) = compileJava(
            client(
                """
                SdkEnvironment environment = SdkEnvironment.getDefault();
                IntelCpuVerifier intel = IntelCpuVerifier.createDefault(null, environment);
                AmdCpuVerifier amd = AmdCpuVerifier.createDefault(null, environment);
                CpuVerifiers cpu = new CpuVerifiers(new IntelCpuVerifier((quote, k) -> intel.invoke(quote, k)), new AmdCpuVerifier((report, k) -> amd.invoke(report, k)));
                GpuVerifiers gpu = new GpuVerifiers(new NvidiaGpuVerifier((payload, k) -> Unit.INSTANCE));
                AttestationVerifier verifier = new AttestationVerifier(environment);
                AttestationReport report = new AttestationReport();
                ClientBinding binding = new ClientBinding("00");
                BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> verifier.verifyModelAttestation(
                    report, binding, AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES, true, null, cpu, gpu, k));
                QuoteVerificationResult result = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> intel.invoke("00", k));
                return result.getDebugEnabled() ? result.getTcbStatus() : result.getBootMeasurements().getMrTd();
                """,
            ),
        )
        assertTrue(ok, log)
        val quote = QuoteVerificationResult.Companion::class.java
        val snp = SnpReportVerificationResult.Companion::class.java
        for (attempt in listOf(
            "return new QuoteVerificationResult();", "return new QuoteVerificationResult(null, null, new byte[64], new byte[48], new byte[48]);",
            "return QuoteVerificationResult.Companion.of(null, null);", "return QuoteVerificationResult.Companion.${mangled(quote, "of")}(null, null);",
            "return new SnpReportVerificationResult(null, null);", "return SnpReportVerificationResult.Companion.of(null, null);",
            "return SnpReportVerificationResult.Companion.${mangled(snp, "of")}(null, null);",
            "return new IntelCpuVerifier(null, null);", "return new NvidiaGpuVerifier(null, null);", "return IntelCpuVerifier.createDefault().getOwn();",
        )) {
            val (compiled, output) = compileJava(client(attempt))
            assertFalse(compiled, "javac compiled: $attempt")
            assertTrue(listOf("cannot find symbol", "has private access", "cannot be applied", "no suitable").any { it in output }, "$attempt failed for another reason:\n$output")
        }
        for (type in listOf(QuoteVerificationResult::class, SnpReportVerificationResult::class, IntelCpuVerifier::class, AmdCpuVerifier::class, NvidiaGpuVerifier::class)) {
            val internals = type.java.declaredMethods.filter { '$' in it.name && Modifier.isPublic(it.modifiers) }
            assertTrue(internals.isNotEmpty() && internals.all { it.isSynthetic }, "${type.simpleName}: ${internals.filterNot { it.isSynthetic }}")
        }
    }

    @Test fun verifiedAttestationHasNoWayInFromOutside() {
        for (kotlinType in listOf(QuoteVerificationResult::class, SnpReportVerificationResult::class, VerifiedAttestation::class, MeasuredDeployment::class, VerifiedComposeManagerAttestation::class, VerifiedOhttpKeyConfig::class, ai.teemoon.nearai.E2eeModelKey::class)) {
            val type = kotlinType.java
            assertTrue(kotlinType.constructors.all { it.visibility == KVisibility.PRIVATE }, type.name)
            assertTrue(type.declaredConstructors.filterNot { it.isSynthetic }.all { Modifier.isPrivate(it.modifiers) }, type.name)
            assertEquals(emptyList(), type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.name }.filter { it.startsWith("copy") || it.startsWith("component") || it.startsWith("set") }, type.name)
            assertFalse(java.io.Serializable::class.java.isAssignableFrom(type), type.name)
            assertEquals(emptyList(), type.declaredFields.filter { !Modifier.isPrivate(it.modifiers) && it.name != "Companion" }.map { it.name }, type.name)
            val factories = Class.forName(type.name + "\$Companion").declaredMethods.filter { it.returnType == type }
            assertTrue(factories.isNotEmpty() && factories.all { it.isSynthetic }, type.name)
        }
        val internals = VerifiedAttestation::class.java.declaredMethods.filter { '$' in it.name && !Modifier.isPrivate(it.modifiers) }
        assertTrue(internals.isNotEmpty() && internals.all { it.isSynthetic }, internals.filterNot { it.isSynthetic }.toString())
        val entropyTakers = (PreparedE2eeChatRequest.Companion::class.java.declaredMethods.toList() + OhttpTransport::class.java.declaredMethods + Class.forName("ai.teemoon.nearai.OhttpTransport\$Companion").declaredMethods + AttestationClient.Companion::class.java.declaredMethods)
            .filter { m -> m.parameterTypes.any { it.name == "ai.teemoon.nearai.crypto.Entropy" } && !Modifier.isPrivate(m.modifiers) }
        assertTrue(entropyTakers.isNotEmpty() && entropyTakers.all { it.isSynthetic }, entropyTakers.filterNot { it.isSynthetic }.toString())
        val constructors = (OhttpTransport::class.java.declaredConstructors + AttestationClient::class.java.declaredConstructors).filter { c -> c.parameterTypes.any { it.name == "ai.teemoon.nearai.crypto.Entropy" } }
        assertTrue(constructors.isNotEmpty() && constructors.all { Modifier.isPrivate(it.modifiers) || it.isSynthetic })
    }

    @Test fun nothingJavaCanCallTakesAnEntropy() {
        val entropy = Class.forName("ai.teemoon.nearai.crypto.Entropy")
        val root = File(PreparedE2eeChatRequest::class.java.protectionDomain.codeSource.location.toURI())
        assertTrue(root.isDirectory, "the tests run against the module's classes directory: $root")
        val classes = root.walkTopDown().filter { it.isFile && it.extension == "class" && !it.name.startsWith("module-info") }
            .map { Class.forName(it.relativeTo(root).path.removeSuffix(".class").replace(File.separatorChar, '.'), false, entropy.classLoader) }
            .toList()
        assertTrue(classes.size > 50 && entropy in classes, "found ${classes.size} classes under $root")
        val callable = classes.flatMap { type ->
            (type.declaredMethods.asList() + type.declaredConstructors.asList())
                .filter { entropy in it.parameterTypes && !Modifier.isPrivate(it.modifiers) && !it.isSynthetic }
                .map { "${type.name}: $it" }
        }
        assertEquals(emptyList(), callable)
    }
}

class InferenceClientFromJavaTest {
    private val imports = """
        import ai.teemoon.nearai.*;
        import kotlin.coroutines.EmptyCoroutineContext;
        import kotlinx.coroutines.BuildersKt;
        import java.util.List;
        import java.util.Map;
    """

    private fun <T> compile(body: String, use: (ok: Boolean, log: String, type: () -> Class<*>) -> T): T {
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler(), "tests need a JDK, not a JRE")
        val dir = Files.createTempDirectory("java-inference-client").toFile()
        try {
            val file = File(dir, "client/Client.java").apply { parentFile.mkdirs() }
            file.writeText("package client;\n$imports\npublic class Client { public static Object run(HttpTransport base) throws Exception { $body } }")
            val out = File(dir, "out")
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            val ok = compiler.getStandardFileManager(diagnostics, null, null).use { files ->
                val options = listOf("-classpath", System.getProperty("java.class.path"), "-d", out.path, "-proc:none")
                compiler.getTask(null, files, diagnostics, options, null, files.getJavaFileObjects(file)).call()
            }
            return use(ok, diagnostics.diagnostics.joinToString("\n") { it.toString() }) {
                URLClassLoader(arrayOf(out.toURI().toURL()), javaClass.classLoader).loadClass("client.Client")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun javaMakesTheClientAndCallsIt() {
        val blocked = object : HttpTransport {
            override suspend fun send(request: TransportRequest): TransportResponse = error("no request may leave: ${request.url}")
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("no request may leave: ${request.url}")
        }
        val result = compile(
            """
            SdkEnvironment environment = new SdkEnvironment(base);
            InferenceClient plain = new InferenceClient("key", false);
            plain.close();
            InferenceClient tuned = new InferenceClient("key", true, "https://gateway.example/v1", HttpHeaders.of(), 2, E2eeVersion.V4, null, false, SigningAlgorithm.ED25519, true);
            tuned.close();
            try (InferenceClient client = new InferenceClient("key", true, environment)) {
                String url = client.getBaseUrl();
                ChatCompletions completions = client.getChat().getCompletions();
                Responses responses = client.getResponses();
                Messages messages = client.getMessages();
                JsonNode extra = JsonNode.obj(Map.of("top_k", JsonNode.of(40L), "stop", JsonNode.arr(List.of(JsonNode.of("x"))), "on", JsonNode.of(true)));
                List<ChatMessage> chat = List.of(ChatMessage.system("Be brief."), ChatMessage.user("Hello"), ChatMessage.of("user", extra));
                InferenceStream<ChatCompletionChunk> stream = completions.stream("model", chat);
                String before = stream.getReceiptId();
                SystemOneDecisionQuestion question = new SystemOneDecisionQuestion.Noul(JsonNode.of("Urgent?"));
                SystemOneImageAsset asset = new SystemOneImageAsset(SystemOneImageAsset.Format.PNG, new byte[] {1, 2, 3});
                client.clearResponseCache();
                String code = "";
                try {
                    BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.verifyResponse("chat-1", k));
                } catch (Exception e) {
                    // Kotlin declares no checked exceptions, so javac does not know this one can be thrown here.
                    if (!(e instanceof NearAIException)) throw e;
                    code = ((NearAIException) e).getCode();
                }
                return url + " " + before + " " + code + " " + new String(extra.toBytes(), "UTF-8") + " " + asset.getDataBase64() + " " + question.getInstructions();
            }
            """,
        ) { ok, log, type ->
            assertTrue(ok, log)
            type().getMethod("run", HttpTransport::class.java).invoke(null, blocked) as String
        }
        assertEquals("""https://gateway.example/v1 null api.completion_not_found {"on":true,"stop":["x"],"top_k":40} AQID "Urgent?"""".replace("gateway.example", "cloud-api.near.ai"), result)
    }

    @Test fun javaCanCallTheTypedApi() {
        compile(
            """
            InferenceClient client = new InferenceClient("key", true, new SdkEnvironment(base));
            ChatCompletion reply = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, k) -> client.getChat().getCompletions().create("model", List.of(ChatMessage.user("Hello")), k));
            String text = reply.getChoices().get(0).getMessage().getContent();
            byte[] raw = reply.getData();
            JsonNode json = reply.getJson();
            VerifiedCompletionResult receipt = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.verifyResponse(reply, k));
            String kind = receipt.getSignatureKind();
            AttestationVerificationResult verified = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.verify("model", k));
            VerifiedAttestation gateway = verified.getGateway();
            ModelResponse response = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, k) -> client.getResponses().create("model", JsonNode.of("Hello"), k));
            AssistantMessage message = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, k) -> client.getMessages().create("model", 64, List.of(MessageParam.user("Hello")), k));
            SystemOneDecision decision = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, k) -> client.systemOne("model", JsonNode.of("state"), Map.of("q", new SystemOneDecisionQuestion.Box(JsonNode.of("Where?"))), k));
            TransportResponse sent = BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                (scope, k) -> client.send(new TransportRequest("POST", client.getBaseUrl() + "/chat/completions", HttpHeaders.of(), new byte[0], RequestPurpose.INFERENCE), 1, k));
            BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (scope, k) -> client.closeAndJoin(k));
            return text + kind + response.getOutputText() + message.getText() + decision.getDecisionId() + decision.getJson() + decision.getData().length + sent.getStatus() + gateway + raw.length + json;
            """,
        ) { ok, log, _ -> assertTrue(ok, log) }
    }

    @Test fun javaCannotMakeWhatOnlyTheClientMakes() {
        val attempts = listOf(
            "return new AttestationVerificationResult(null, List.of(), java.time.Instant.now());",
            "return AttestationVerificationResult.Companion.of(null, List.of(), java.time.Instant.now());",
            "return new VerifiedCompletionResult(\"id\", \"gateway\", null, null, List.of());",
            "return VerifiedCompletionResult.Companion.of(\"id\", \"gateway\", null, null, List.of());",
            "return new ChatCompletion(JsonNode.of(\"x\"), new byte[0]);",
            "return ChatCompletion.Companion.of(JsonNode.of(\"x\"), new byte[0]);",
            "return new ModelResponse(JsonNode.of(\"x\"), new byte[0]);",
            "return new AssistantMessage(JsonNode.of(\"x\"), new byte[0]);",
            "return new SystemOneDecision(\"m\", Map.of(), null, null, \"gen-1\", JsonNode.of(\"x\"), new byte[0]);",
            "return SystemOneDecision.Companion.of(\"m\", Map.of(), null, null, \"gen-1\", JsonNode.of(\"x\"), new byte[0]);",
            "return new InferenceStream<String>(null, null);",
            "return InferenceStream.Companion.of(null, null);",
            "return new InferenceClient((InferenceEngine) null);",
            "return InferenceClient.Companion.of(null);",
            "return new Chat(null);",
            "return new ChatCompletions(null);",
            "return new Responses(null);",
            "return new Messages(null);",
            "return new InferenceEngine(null, null, null, null, null, null);",
            "return InferenceEngine.Companion.create(null, null, null, null, null, null);",
            "return new InferenceClient(\"key\", true, new SdkEnvironment(base)).getEngine();",
        )
        for (attempt in attempts) {
            compile(attempt) { ok, log, _ ->
                assertFalse(ok, "javac compiled: $attempt")
                assertTrue(
                    log.contains("cannot find symbol") || log.contains("has private access") || log.contains("cannot be applied") || log.contains("no suitable"),
                    "$attempt failed for another reason:\n$log",
                )
            }
        }
    }
}

class ReadmeExamplesTest {
    private class Block(val document: String, val section: String, val language: String, val lines: List<String>)
    private val documents = listOf("kotlin/README.md", "kotlin/docs/verification-guide.md", "kotlin/docs/api-reference.md")
    private val compiled = lines(TestFiles.file("examples/example-kotlin/src/test/kotlin/ReadmeExamples.kt").readText().lines())
    private fun lines(text: List<String>) = text.map { it.trim() }.filter { it.isNotEmpty() }

    private fun blocks(document: String): List<Block> {
        val found = mutableListOf<Block>()
        var section = ""
        var language: String? = null
        val block = mutableListOf<String>()
        for (line in TestFiles.file(document).readText().lines()) {
            val open = language
            if (open != null) {
                if (line == "```") {
                    found += Block(document, section, open, lines(block))
                    language = null
                } else {
                    block += line
                }
            } else if (line.trim().startsWith("```")) {
                assertTrue(line == "```kotlin" || line == "```sh", "$document: a code block nothing checks: $line")
                language = line.removePrefix("```")
                block.clear()
            } else if (line.startsWith("## ")) {
                section = line.removePrefix("## ")
            }
        }
        assertEquals(null, language, "$document: a code block is not closed")
        return found
    }

    private fun position(wanted: List<String>, from: Int): Int =
        (from..compiled.size - wanted.size).firstOrNull { compiled.subList(it, it + wanted.size) == wanted } ?: -1

    @Test fun theReadmesKotlinExamplesAreLinesOfTheCompiledExample() {
        var at = 0
        for (document in documents) {
            val blocks = blocks(document).filter { it.language == "kotlin" && it.section != "Install" }
            assertTrue(blocks.isNotEmpty(), "$document has no Kotlin block")
            for (block in blocks) {
                val (imports, body) = block.lines.partition { it.startsWith("import ") }
                for (line in imports) assertTrue(line in compiled, "$document, \"${block.section}\": the compiled example does not import as it does: $line")
                assertTrue(body.isNotEmpty(), "$document, \"${block.section}\": an empty example")
                val found = position(body, at)
                assertTrue(found >= 0, "$document, \"${block.section}\": not in ReadmeExamples.kt line for line, or out of order:\n${body.joinToString("\n")}")
                at = found + body.size
            }
        }
    }

    @Test fun theFirstExampleIsShortAndVerifiesBeforeItPrintsTheAnswer() {
        val first = blocks("kotlin/README.md").single { it.section == "Send and verify a Chat completion" }.lines.filterNot { it.startsWith("import ") }
        assertTrue(first.size <= 11, "the first example is about ten lines; it has ${first.size}")
        assertTrue(first.any { "InferenceClient(context, apiKey, e2ee = true)" in it })
        val verified = first.indexOfFirst { "verifyResponse(completion)" in it }
        assertTrue(verified >= 0 && verified < first.indexOfFirst { "completion.choices" in it }, "the example uses the answer before its receipt was checked")
    }

    @Test fun theGuideShowsStreamingAndTheManualFlow() {
        val guide = blocks("kotlin/docs/verification-guide.md")
        assertTrue(guide.filter { it.section == "Streaming" }.any { block -> block.lines.any { "verifyResponse(stream)" in it } })
        val manual = guide.filter { it.section == "Manual verification" }.flatMap { it.lines }.joinToString("\n")
        for (call in listOf("fetchGatewayAttestation", "verifyGatewayAttestation", "PinnedTransport(", "fetchModelAttestations", "verifyModelAttestation", "e2eeModelKey()", "verifyModelResponse", "verifyGatewayResponse")) {
            assertTrue(call in manual, "the manual flow does not show $call")
        }
    }

    @Test fun theInstallLinesNameTheLibrariesTheAarNeeds() {
        val install = blocks("kotlin/README.md").single { it.section == "Install" && it.language == "kotlin" }.lines
        val dependency = Regex("""^(?:api|implementation)\("([^":]+:[^":]+:[^":]+)"\)$""")
        val named = install.mapNotNull { dependency.find(it)?.groupValues?.get(1) }.toSet()
        fun ofBuild(path: String): Set<String> =
            lines(TestFiles.file(path).readText().lines()).mapNotNull { dependency.find(it)?.groupValues?.get(1) }.toSet()
        assertEquals(ofBuild("kotlin/sdk/build.gradle.kts") + ofBuild("kotlin/android/build.gradle.kts"), named)
        assertEquals(named.size + 3, install.size, "only the AAR and those libraries: $install")
        val kotlin = checkNotNull(Regex("""kotlin\("jvm"\) version "(\d+\.\d+)\.\d+"""").find(TestFiles.file("kotlin/build.gradle.kts").readText())).groupValues[1]
        assertTrue("Kotlin $kotlin+" in TestFiles.file("kotlin/README.md").readText(), "the README does not ask for Kotlin $kotlin")
        assertTrue("implementation(files(\"libs/${File("android/build/outputs/aar/android-release.aar").name}\"))" in install)
    }
}
