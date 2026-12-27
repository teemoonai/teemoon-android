package ai.teemoon.nearai.verifier

import java.io.File
import java.lang.reflect.Member
import java.lang.reflect.Modifier
import java.nio.file.Files
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty
import kotlin.reflect.KVisibility
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PublicSurfaceTest {
    @Test fun claimsAndReportsCannotBeBuiltOrEditedOutsideTheLibrary() {
        for (type in listOf(HardwareClaims::class, VerifiedReport::class)) {
            val name = type.simpleName
            assertTrue(type.constructors.none { it.visibility == KVisibility.PUBLIC }, "$name has a public constructor")
            assertTrue(type.java.constructors.none { !it.isSynthetic }, "$name has a JVM-public constructor")
            assertTrue(type.memberFunctions.none { it.name == "copy" && it.visibility == KVisibility.PUBLIC }, "$name has a public copy")
            assertTrue(type.memberProperties.none { it is KMutableProperty<*> }, "$name has a mutable property")
            assertNoPublicDecoder(type)
        }
        for (type in listOf(TdxBootMeasurements::class, PreparedEvidence::class)) {
            assertTrue(type.constructors.none { it.visibility == KVisibility.PUBLIC }, "${type.simpleName} has a public constructor")
            assertTrue(type.java.constructors.none { !it.isSynthetic }, "${type.simpleName} has a JVM-public constructor")
            assertTrue(type.memberProperties.none { it is KMutableProperty<*> }, "${type.simpleName} has a mutable property")
            assertNoPublicDecoder(type)
        }
    }

    private fun assertNoPublicDecoder(type: KClass<*>) {
        val companion = type.companionObject
        if (companion != null) {
            assertTrue(
                companion.memberFunctions.none { it.name == "serializer" && it.visibility == KVisibility.PUBLIC },
                "${type.simpleName} has a public serializer",
            )
        }
        assertTrue(
            type.java.methods.none { it.name == "serializer" && Modifier.isStatic(it.modifiers) },
            "${type.simpleName} has a static serializer",
        )
        assertTrue(
            type.java.declaredClasses.none { it.simpleName == "\$serializer" && Modifier.isPublic(it.modifiers) },
            "${type.simpleName} has a public generated serializer",
        )
    }

    @Test fun rawCallsAndRootReplacementAreNotPublic() {
        for (type in listOf(SnpTdxVerifier::class, DcapVerifier::class)) {
            assertTrue(
                type.memberFunctions.none { it.name == "call" && it.visibility == KVisibility.PUBLIC },
                "${type.simpleName}.call is public",
            )
        }
        val publicVerify = DcapVerifier::class.memberFunctions.filter { it.name == "verify" && it.visibility == KVisibility.PUBLIC }
        assertTrue(publicVerify.isNotEmpty())
        assertTrue(publicVerify.none { f -> f.parameters.any { it.name == "rootCa" } }, "verify takes a root CA publicly")
        assertTrue(DcapVerifier::class.java.methods.none { m -> m.name == "verify" && m.parameterCount == 4 }, "JVM verify takes a root CA")
    }

    @Test fun verifiersOnlyLoadTheShippedModules() {
        for (type in listOf(SnpTdxVerifier::class, DcapVerifier::class)) {
            val public = type.constructors.filter { it.visibility == KVisibility.PUBLIC }
            assertEquals(listOf(listOf("engine", "limits")), public.map { c -> c.parameters.map { it.name } }, "${type.simpleName}")
        }
        assertTrue(WasmEngine::class.memberFunctions.single { it.name == "load" }.parameters.none { it.type.classifier == ByteArray::class })
    }

    @Test fun noAppCanSupplyAnEngine() {
        for (type in listOf(WasmEngine::class, LoadedModule::class, JsSandboxEngine::class, EngineHooks::class, VerifierGlue::class)) {
            assertEquals(KVisibility.INTERNAL, type.visibility, "${type.simpleName} is not internal")
        }
        assertTrue(VerifierEngine::class.isFinal, "VerifierEngine can be subclassed")
        assertTrue(VerifierEngine::class.constructors.none { it.visibility == KVisibility.PUBLIC }, "VerifierEngine has a public constructor")
        assertTrue(VerifierEngine::class.java.constructors.none { !it.isSynthetic }, "VerifierEngine has a JVM-public constructor")
        assertEquals(setOf("warmUp", "runSelfTest"), VerifierEngine::class.memberFunctions.filter { it.visibility == KVisibility.PUBLIC }.map { it.name }.toSet() - setOf("equals", "hashCode", "toString"))
        assertTrue(VerifierEngine::class.memberFunctions.single { it.name == "runSelfTest" }.annotations.any { it.annotationClass.simpleName == "EngineSelfTestApi" }, "runSelfTest needs no opt-in")
        assertTrue(VerifierEngine::class.memberFunctions.single { it.name == "warmUp" }.annotations.none { it.annotationClass.simpleName == "EngineSelfTestApi" }, "warmUp is an app's to call")
        assertTrue(VerifierEngine::class.memberProperties.none { it.visibility == KVisibility.PUBLIC }, "VerifierEngine shows its engine")
        assertTrue(VerifierEngine::class.companionObject!!.let { c -> c.visibility == KVisibility.INTERNAL && c.memberFunctions.none { it.visibility == KVisibility.PUBLIC && it.name == "of" } })
        for (type in listOf(SnpTdxVerifier::class, DcapVerifier::class)) {
            for (constructor in type.constructors.filter { it.visibility == KVisibility.PUBLIC }) {
                assertEquals(VerifierEngine::class, constructor.parameters.first().type.classifier, "${type.simpleName} takes another engine type")
            }
            assertTrue(type.java.constructors.filter { !it.isSynthetic }.all { it.parameterTypes.first() == VerifierEngine::class.java }, "${type.simpleName}: a JVM constructor takes another engine type")
        }
    }

    @Test fun theSandboxSeamIsInternalAndTheEngineHasNoPublicConstructor() {
        for (type in listOf(SandboxConnector::class, PendingSandbox::class, Sandbox::class, SandboxIsolate::class)) {
            assertEquals(KVisibility.INTERNAL, type.visibility, "${type.simpleName} is not internal")
        }
        assertTrue(JsSandboxEngine::class.constructors.none { it.visibility == KVisibility.PUBLIC }, "JsSandboxEngine has a public constructor")
        assertTrue(JsSandboxEngine::class.java.constructors.none { !it.isSynthetic }, "JsSandboxEngine has a JVM-public constructor")
    }

    @Test fun theErrorCasesAreTheseAndTheMainThreadErrorIsItsOwn() {
        assertEquals(
            setOf("ModuleHashMismatch", "UnexpectedImports", "InputTooLarge", "OutputTooLarge", "DeadlineExceeded", "Cancelled", "EngineUnavailable",
                "CalledOnMainThread", "Unavailable", "MemoryLimitExceeded", "Trap", "InvalidOutput", "Check", "Rejected", "InvalidInput"),
            VerifierException::class.sealedSubclasses.map { it.simpleName }.toSet(),
        )
        val error: VerifierException = VerifierException.CalledOnMainThread()
        assertTrue(error !is VerifierException.EngineUnavailable && error !is VerifierException.Unavailable &&
            error !is VerifierException.Rejected && error !is VerifierException.Check)
        assertEquals(VerifierException.CalledOnMainThread.MESSAGE, error.message)
        assertTrue(VerifierException.CalledOnMainThread() !== VerifierException.CalledOnMainThread(), "a new exception each time")
    }

    @Test fun theCoreUsesNoNetworkingAPI() {
        val forbidden = Regex("""java\.net\.|javax\.net\.|HttpURLConnection|okhttp|Socket|android\.net\.|\bURL\(|ai\.teemoon\.nearai\.(environment|cache|retry)""")
        val sources = listOf("kotlin/verifier/src/main", "kotlin/android/src/main").flatMap { java.io.File(Repo.root, it).walkTopDown().filter { f -> f.isFile && f.extension in setOf("kt", "java") } }
        assertTrue(sources.size >= 7, "found only $sources")
        val hits = sources.flatMap { file -> file.readLines().mapIndexedNotNull { n, line -> if (forbidden.containsMatchIn(line)) "${file.name}:${n + 1}: ${line.trim()}" else null } }
        assertEquals(emptyList(), hits, "the verifier core names a networking API or the high-level layer")
        val transport = java.io.File(Repo.root, "kotlin/sdk/src/main/kotlin/ai/teemoon/nearai/UrlConnectionTransport.kt").readText()
        assertTrue(forbidden.containsMatchIn(transport))
    }
}

class JavaSurfaceTest {
    private val pkg = "ai.teemoon.nearai.verifier"

    private fun mangled(type: Class<*>, prefix: String): String =
        assertNotNull(
            type.declaredMethods.map { it.name }.firstOrNull { it.startsWith("$prefix\$") && !it.endsWith("\$default") },
            "${type.name} has no internal $prefix: update the snippet",
        )

    private fun mangledOrPlain(type: Class<*>, prefix: String): String =
        assertNotNull(
            type.declaredMethods.map { it.name }.firstOrNull { it == prefix || it.startsWith("$prefix\$") },
            "${type.name} has no $prefix: update the snippet",
        )

    @Test fun aJavaEngineThatSaysVerifiedCannotBeHandedToAVerifier() {
        val forged = """
            import $pkg.*;
            class Forged implements WasmEngine {
                public LoadedModule load(VerifierModule module) { return null; }
                public void warmUp() {}
                public void close() {}
            }
        """
        assertTrue(compileJava("$forged\nclass Client { Object make() { return new Forged(); } }").first)
        val attempts = listOf(
            "new SnpTdxVerifier(new Forged());",
            "new DcapVerifier(new Forged());",
            "new SnpTdxVerifier(new Forged(), new VerifierLimits());",
            "new VerifierEngine(new Forged());",
            "VerifierEngine.Companion.of(new Forged());",
        )
        val compiled = attempts.filter { compileJava("$forged\nclass Client { void attempt() throws Exception { $it } }").first }
        assertEquals(emptyList(), compiled, "Java app code can hand a verifier its own engine")
    }

    @Test fun javaCodeCatchesTheTypedFailuresAndCannotIgnoreThem() {
        val (ok, output) = compileJava(
            """
            import $pkg.*;
            class Client {
                String why(SnpTdxVerifier snp, DcapVerifier dcap) {
                    try {
                        snp.prepare("");
                        dcap.parseQuote(new byte[0]);
                        return "prepared";
                    } catch (VerifierException.EngineUnavailable e) {
                        EngineUnavailableDetail which = e.getDetailCode();
                        Integer floor = e.getMinWebViewMajor(), installed = e.getWebViewMajor();
                        return e.getReason().getCode() + (which == null ? "" : " " + which.getCode() + " " + floor + " " + installed);
                    } catch (VerifierException.CalledOnMainThread e) {
                        return VerifierException.CalledOnMainThread.MESSAGE;
                    } catch (VerifierException.Rejected e) {
                        return e.getMessage();
                    } catch (VerifierException e) {
                        return "failed";
                    }
                }
            }
            """,
        )
        assertTrue(ok, "a Java app cannot catch the typed failures:\n$output")
        val unhandled = listOf(
            "snp.prepare(\"\");", "snp.snpCollateralPaths(null);", "snp.verifySnpReport(null, null, 0L);", "snp.verifyDeployment(\"\", \"\", null);",
            "dcap.parseQuote(null);", "dcap.parsePckExtension(null);", "dcap.verify(null, (QuoteCollateralV3) null, 0L);", "dcap.verify(null, \"\", 0L);",
            "HardwareClaims.fromVerifiedTdx(null);", "new SnpTdxVerifier((VerifierEngine) null);", "new DcapVerifier((VerifierEngine) null);",
        ).filter { compileJava("import $pkg.*;\nclass Client { void call(SnpTdxVerifier snp, DcapVerifier dcap) { $it } }").first }
        assertEquals(emptyList(), unhandled, "operations a Java app can call without handling VerifierException")
    }

    @Test fun javaAppCodeCompiles() {
        val (ok, output) = compileJava(
            """
            import $pkg.*;
            import java.util.List;
            class Client {
                void use(SnpTdxVerifier snp, DcapVerifier dcap, HardwareClaims claims, VerifiedReport report,
                         QuoteCollateralV3 collateral, VerifierEngine engine) throws Exception {
                    snp.verifyDeployment("", "", claims);
                    SnpReport snpReport = snp.prepare("").getSnpReport();
                    SnpCollateralPaths paths = snp.snpCollateralPaths(new SnpReport(new byte[0]));
                    snp.verifySnpReport(snpReport, new SnpCollateral(new byte[0]), 0L);
                    snp.verifySnpReport(new SnpReport(new byte[0], List.of(new byte[0])), new SnpCollateral(new byte[0]), 0L, new TcbPolicy(TcbStatus.listOf("UpToDate")));
                    TdxBootMeasurements boot = claims.getBootMeasurements();
                    String appId = snp.verifyDeployment("", "", claims).getAppId();
                    HardwareClaims.fromVerifiedTdx(report);
                    HardwareClaims.fromVerifiedTdx(report, new TcbPolicy());
                    dcap.verify(new byte[0], collateral, 0L);
                    String data = claims.getReportData();
                    String status = report.getStatus();
                    new SnpTdxVerifier(engine);
                    new DcapVerifier(engine, new VerifierLimits());
                    engine.warmUp();
                    List<TcbStatus> defaults = TcbPolicy.DEFAULT_ACCEPTED_STATUSES;
                }
            }
            """,
        )
        assertTrue(ok, "control snippet failed to compile:\n$output")
    }

    @Test fun javaAppCodeCannot() {
        val claimsFactory = mangled(HardwareClaims.Companion::class.java, "fromModuleResult")
        val reportFactory = mangled(VerifiedReport.Companion::class.java, "fromModuleResult")
        val attempts = mapOf(
            "build claims from a Wire" to """new HardwareClaims.Wire("tdx", "00", null, null, null, null);""",
            "decode claims" to """HardwareClaims.Wire.Companion.serializer();""",
            "build claims from module JSON" to """HardwareClaims.Companion.$claimsFactory(null);""",
            "encode claims as module JSON" to
                """((HardwareClaims) null).${mangled(HardwareClaims::class.java, "toModuleJson")}();""",
            "build boot measurements" to """new TdxBootMeasurements("", "", "", "");""",
            "build boot measurements, the factory" to """TdxBootMeasurements.Companion.of("", "", "", "");""",
            "build prepared evidence" to """new PreparedEvidence("tdx", "", null);""",
            "build prepared evidence from module JSON" to """PreparedEvidence.Companion.fromModuleResult(null);""",
            "build a report from a Wire" to """new VerifiedReport.Wire("UpToDate", java.util.List.of(), null, null, null, null);""",
            "build a report from module JSON" to """VerifiedReport.Companion.$reportFactory(null);""",
            "make a raw dcap call" to """new DcapVerifier(null).${mangled(DcapVerifier::class.java, "call")}("{}");""",
            "make a raw snp call" to """new SnpTdxVerifier(null).${mangled(SnpTdxVerifier::class.java, "call")}("{}");""",
            "replace the Intel root" to
                """new DcapVerifier(null).${mangled(DcapVerifier::class.java, "verify")}(new byte[0], null, 0L, new byte[] {1});""",
            "decode an snp reply" to
                """SnpTdxVerifier.Companion.${mangled(SnpTdxVerifier.Companion::class.java, "decodeReply")}(new byte[0]);""",
            "decode a dcap reply" to
                """DcapVerifier.Companion.${mangled(DcapVerifier.Companion::class.java, "decodeReply")}(new byte[0]);""",
            "build an engine handle" to """new VerifierEngine(null);""",
            "build an engine handle, the factory" to """VerifierEngine.Companion.of(null);""",
            "reach the engine inside a handle" to """((VerifierEngine) null).${mangledOrPlain(VerifierEngine::class.java, "getWasm")}();""",
            "hand a verifier its own engine" to """new SnpTdxVerifier((WasmEngine) null);""",
            "hand a verifier its own engine and limits" to """new DcapVerifier((WasmEngine) null, new VerifierLimits());""",
            "hand a verifier a loaded module" to """new SnpTdxVerifier((LoadedModule) null);""",
            "run unpinned module bytes" to
                """((JsSandboxEngine) null).${mangled(JsSandboxEngine::class.java, "callUnpinned")}(new byte[0], ModuleShape.ALLOC_RUN, new byte[0], new VerifierLimits());""",
            "give the engine another glue" to """new JsSandboxEngine(null, 0, null);""",
            "build the engine over a connector" to """new JsSandboxEngine(null);""",
            "build the engine over a connector, the factory" to
                """JsSandboxEngine.Companion.${mangled(JsSandboxEngine.Companion::class.java, "create")}(null);""",
            "build engine hooks" to """EngineHooks.Companion.invoke(null, "", null, null, null, null);""",
            "build engine hooks directly" to """new EngineHooks(null, "", null, null, null, null);""",
            "decode a glue envelope" to """VerifierGlue.INSTANCE.decode("{}", 0);""",
            "make a self-test vector" to """SelfTestVector.Companion.of("a", "b", "c");""",
            "read the engine's hooks" to """JsSandboxEngine.Companion.withHooks(null, 0, null);""",
        )
        val compiled = attempts.filter { (_, line) ->
            compileJava("import $pkg.*;\nclass Client { void attempt() throws Exception { $line } }").first
        }.keys
        assertEquals(emptySet(), compiled, "Java app code can do these")
    }

    @Test fun noInternalMemberIsVisibleToJava() {
        val visible = libraryClasses().filter(::reachable).flatMap { type ->
            val members: List<Member> = type.declaredConstructors.toList() + type.declaredMethods + type.declaredFields
            members.filter { !it.isSynthetic && (Modifier.isPublic(it.modifiers) || Modifier.isProtected(it.modifiers)) }
                .map { type to it }
        }
        val mangledNames = visible.filter { (_, member) -> member !is java.lang.reflect.Constructor<*> && '$' in member.name }.map { (type, member) -> "${type.name}.${member.name}" }
        assertEquals(emptyList(), mangledNames, "internal members Java can call")
        val seam = setOf(SandboxConnector::class.java, PendingSandbox::class.java, Sandbox::class.java, SandboxIsolate::class.java,
            WasmEngine::class.java, LoadedModule::class.java)
        val engineMethods = (WasmEngine::class.java.methods + LoadedModule::class.java.methods).map { it.name }.toSet()
        fun implementsEngine(type: Class<*>) = WasmEngine::class.java.isAssignableFrom(type) || LoadedModule::class.java.isAssignableFrom(type)
        val internalClasses = visible.filter { (type, member) ->
            (type.simpleName.endsWith("Kt") || !kotlinPublic(type)) && !(member is java.lang.reflect.Field && member.name == "Companion") &&
                !(type in seam && member is java.lang.reflect.Method && Modifier.isAbstract(member.modifiers)) &&
                !(implementsEngine(type) && !kotlinPublic(type) && member is java.lang.reflect.Method && member.name in engineMethods) &&
                !(member is java.lang.reflect.Field && Modifier.isStatic(member.modifiers) && Modifier.isFinal(member.modifiers) && member.type.isPrimitive)
        }.map { (type, member) -> "${type.name}.${member.name}" }
        assertEquals(emptyList(), internalClasses, "members of internal classes Java can call")
        for (type in listOf(SnpTdxVerifier::class.java, DcapVerifier::class.java)) {
            val constructors = visible.filter { it.first == type && it.second is java.lang.reflect.Constructor<*> }
                .map { (it.second as java.lang.reflect.Constructor<*>).parameterTypes.map { p -> p.simpleName } }
            assertEquals(setOf(listOf("VerifierEngine"), listOf("VerifierEngine", "VerifierLimits")), constructors.toSet(), type.simpleName)
        }
        for (type in listOf(HardwareClaims::class.java, VerifiedReport::class.java, TdxBootMeasurements::class.java, PreparedEvidence::class.java)) {
            assertTrue(visible.none { it.first == type && it.second is java.lang.reflect.Constructor<*> }, type.simpleName)
        }
    }

    private fun kotlinPublic(type: Class<*>): Boolean {
        var current: Class<*>? = type
        while (current != null) {
            val metadata = current.getAnnotation(Metadata::class.java)
            if (metadata != null && metadata.kind == 1 && current.kotlin.visibility != kotlin.reflect.KVisibility.PUBLIC) return false
            current = current.enclosingClass
        }
        return true
    }

    private fun reachable(type: Class<*>): Boolean {
        var current: Class<*>? = type
        while (current != null) {
            if (!Modifier.isPublic(current.modifiers)) return false
            current = current.enclosingClass
        }
        return true
    }

    private fun libraryClasses(): List<Class<*>> {
        val root = File(HardwareClaims::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = pkg.replace('.', '/') + "/"
        val names = if (root.isDirectory) {
            File(root, prefix).listFiles()!!.map { it.name }.filter { it.endsWith(".class") }
        } else {
            java.util.zip.ZipFile(root).use { jar ->
                jar.entries().asSequence().map { it.name }.filter { it.startsWith(prefix) && it.endsWith(".class") && '/' !in it.removePrefix(prefix) }
                    .map { it.removePrefix(prefix) }.toList()
            }
        }
        assertTrue(names.size > 20, "found only $names")
        return names.map { Class.forName("$pkg.${it.removeSuffix(".class")}") }
    }
}

fun compileJava(source: String): Pair<Boolean, String> {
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
