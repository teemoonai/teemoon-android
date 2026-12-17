// ports: teemoonTests/ChatPathPendingTests.swift (iOS v1.2.1; suite "ChatPath pending is not ambiguous": the four cases take a PathTrace, unchanged in meaning;
//        a record that can never be traced is .untraceable: ChatPathUntraceableRollupTest)
//        before: suite "ChatPath pending (nil) is not ambiguous" (iOS v1.2.1; iOS fix/121-chatpath-pending: red 9e32e46, fix 0336c7a), all four cases
//
// While near.ai's checks are still running the chat path isn't traced yet (PathTrace.Pending). iOS's ModelNodeAudit.rollup used to treat
// that like an ambiguous path, so the pack-small-models recipe LEAKS page, which names only model-sg-flux2-klein-4b-tp1 (another service
// on the node), coloured the lock orange and the sheet showed the ambiguous-path copy before any trace had run. Not traced yet is a gap
// (grey), never a finding and never green. A trace that can never land is PathTrace.Untraceable and counts (1.2.1 audit FIX 2). Android's rollup is nodeAuditRollup, reached through
// modelNodeAuditOver. Fixtures are inline, never under conformance/.
package ai.teemoon.app

import ai.teemoon.confidential.AmbiguousPathCopy
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ChatPath
import ai.teemoon.confidential.DeployLog
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.PathTrace
import ai.teemoon.confidential.PlaintextExposure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatPathPendingRollupTest {
    private val engineImage = "nearaidev/vllm"
    private val engineDigest = "e1".repeat(32)
    /** The pack-small-models revision; its recipe page is manifests/nearai/cvm-compose-files/prod/pack-small-models/sha256-a08263aa….md (sha padded here). */
    private val pack = DeployLog.Source("c0ffee", "prod/pack-small-models.yaml", "a08263aa" + "00".repeat(28))
    private val flux = "model-sg-flux2-klein-4b-tp1"

    private fun page(url: String) = AuditIndex.pagePath(url)!!

    /**
     * The model enclave's engine image (reviewed private, or [engineClass] with no services: a firm page) and the node's recipe page, the
     * real one: class LEAKS, recipe exposure, services [model-sg-flux2-klein-4b-tp1]. Fresh for the everyday claim.
     */
    private fun fixture(engineClass: String = "private"): Triple<AuditIndex, EnclaveGroup, String> {
        val base = AuditIndex.Index(schema = 1, images = mapOf(AuditIndex.normalizedRef(engineImage) to listOf(engineDigest)),
            manifests = mapOf("nearai/cvm-compose-files/${pack.file}" to listOf(pack.fileSha256)), measured = emptyList())
        val bare = AuditIndex(fixedIndex = base)
        val imageURL = bare.imageAuditURL(engineImage, "sha256:$engineDigest")!!
        val recipeURL = bare.manifestAuditURL(pack.file, pack.fileSha256)!!
        assertEquals("precondition: the real page", "manifests/nearai/cvm-compose-files/prod/pack-small-models/sha256-${pack.fileSha256}.md", page(recipeURL))
        val classes = mapOf(page(imageURL) to engineClass, page(recipeURL) to "leaks")
        val exposure = mapOf(
            page(imageURL) to AuditIndex.Exposure("the engine sends prompts out", scopeKind = "image"),
            page(recipeURL) to AuditIndex.Exposure("flux logs prompts", scopeKind = "recipe", services = listOf(flux)))
        val audit = AuditIndex(fixedIndex = base.copy(verdictClass = classes, exposure = exposure), fetch = { AuditIndex.Reply(304, ByteArray(0)) }, nowMs = { 1_000L })
            .also { runBlocking { it.refresh() } }
        val row = ImageEntry(id = "engine", name = engineImage, kind = ImageEntry.Kind.REGISTRY, plaintextRole = PlaintextExposure.Role.MODEL_SERVER, auditURL = imageURL)
        val group = EnclaveGroup(id = "model", role = "model enclave", primary = true, binding = "", mrConfig = null, quoteVerified = true, images = listOf(row),
            recipe = EnclaveGroup.RecipeCard(fileSHA = pack.fileSha256, yamlLink = null, verification = null, auditURL = recipeURL))
        return Triple(audit, group, imageURL)
    }

    private fun rollup(audit: AuditIndex, group: EnclaveGroup, trace: PathTrace) =
        modelNodeAuditOver(group, hasAttestation = true, trace = trace, runningSources = listOf(pack), composeManager = null, host = null, walking = false, audit = audit)

    @Test fun aPathNotTracedYetIsPendingNotAFinding() {
        val (audit, group, _) = fixture()
        val r = rollup(audit, group, PathTrace.Pending)
        assertEquals("not traced yet is a gap: grey, never orange and never green", EverydayAuditState.INCOMPLETE, r.state)
        assertNull("no ambiguous-path copy before any trace ran", r.leaksExposure)
    }

    @Test fun aRealAmbiguousPathStillCountsEveryServiceAndKeepsTheCopy() {
        val (audit, group, _) = fixture()
        val r = rollup(audit, group, PathTrace.Traced(ChatPath.Result.Ambiguous("several server blocks match")))
        assertEquals(EverydayAuditState.LEAKS, r.state)
        assertEquals(AmbiguousPathCopy.FINDING, r.leaksExposure)
    }

    @Test fun aResolvedPathOffFluxIsNotOrange() {
        val (audit, group, _) = fixture()
        val path = ChatPath.Result.Path(listOf(
            ChatPath.Hop("nginx", pack, ImageRef("docker.io/library/nginx", "aa".repeat(32))),
            ChatPath.Hop("vllm-proxy", pack, ImageRef(engineImage, engineDigest))))
        val r = rollup(audit, group, PathTrace.Traced(path))
        assertNotEquals(EverydayAuditState.LEAKS, r.state)
        assertEquals(EverydayAuditState.REVIEWED, r.state)
        assertNull(r.leaksExposure)
    }

    @Test fun aFirmFindingStillShowsWhilePending() {
        val (audit, group, imageURL) = fixture(engineClass = "leaks")
        val r = rollup(audit, group, PathTrace.Pending)
        assertEquals("a page with no services doesn't wait on the path", EverydayAuditState.LEAKS, r.state)
        assertEquals(audit.exposureSummary(imageURL), r.leaksExposure)
    }
}
