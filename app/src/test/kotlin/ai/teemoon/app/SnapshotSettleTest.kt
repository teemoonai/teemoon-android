// fix/120-ci-scroll: a chat snapshot with measured chrome draws the settled frame whatever state the test JVM's
// AndroidUiDispatcher.Main is in. CI run 47019336086 drew ten chat goldens 63 px too high (the first composition: a 0 px
// title) because, earlier in the same JVM, the dispatcher had been left unable to post (SnapshotLanding.kt has the
// mechanism). This draws ChatTitleRenameLargestSnapshotTest's titleResult chat (font 2.0, no chrome pin) as the JVM finds
// it, then with the dispatcher put in CI's state (SnapshotNotifierWedge), and holds both frames to that test's committed
// golden. Before the fix the second frame differed from it by 16.9% of the pixels: CI's frame.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import com.android.resources.Density
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.util.TimeZone
import javax.imageio.ImageIO

class SnapshotSettleTest {
    private val frames = ArrayList<BufferedImage>()
    private val keep = object : SnapshotHandler {
        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int) = object : SnapshotHandler.FrameHandler {
            override fun handle(image: BufferedImage) { frames += image }
            override fun close() {}
        }
        override fun close() {}
    }
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 891, density = Density.MEDIUM, fontScale = 2f)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, false, null), useDeviceResolution = true, theme = paparazziTheme(false), snapshotHandler = keep)
    private val f = TrustUi112Fixtures

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    /** ChatTitleRenameLooks.titleResult at the largest text, as that test draws it. */
    private fun shot() = paparazzi.snapshot { SnapshotLanding { TeemoonTheme(theme = Themes.TEEMOON, dark = true) {
        CompositionLocalProvider(LocalMoonDate provides java.time.LocalDate.of(2026, 11, 14)) {
            Surface(color = TeemoonColors.background) {
                val (_, p) = f.settled()
                val vm = ChatViewModel(provider = { p }).apply {
                    restore(listOf(
                        MessageEntity("m1", "t1", "user", "what should i pack for a weekend in lisbon in march?", f.now - 60_000, isE2EE = true),
                        MessageEntity("m2", "t1", "assistant", "March in Lisbon is mild but changeable, usually 12 to 18 °C with some rain. Pack a light waterproof jacket, shoes with good grip for the cobbled streets, and a warm layer for the evenings.", f.now - 50_000, isE2EE = true)))
                }
                ChatScreen(focusOnEmpty = false, vm = vm, title = "lisbon weekend", trust = f.snapshot(incidents = false), hasProvider = true, hasAnySetup = true, onOpenSettings = {},
                    webSearchState = WebSearchChipState.OFF, whereModel = "GLM-5.1-FP8", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        }
    } } }

    /**
     * The share of pixels that differ from [golden] as verify counts them: Paparazzi 2.0's default differ (OffByTwo)
     * calls a pixel different only when a channel is off by more than 2, or one side is transparent and the other not,
     * and verify allows 0.01% of them. An exact count failed the B3 moon's antialiasing on Linux that verify passes.
     */
    private fun differing(image: BufferedImage, golden: BufferedImage): Double {
        if (image.width != golden.width || image.height != golden.height) return 1.0
        var n = 0
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val a = image.getRGB(x, y); val b = golden.getRGB(x, y)
            if (a == b || (a ushr 24 == 0 && b ushr 24 == 0)) continue
            if ((0..24 step 8).any { s -> kotlin.math.abs(((a ushr s) and 0xFF) - ((b ushr s) and 0xFF)) > 2 }) n++
        }
        return n.toDouble() / (image.width * image.height)
    }

    // ChatTitleRenameLargestSnapshotTest was cut 2026-12-05 (test-time cut C); its golden stays as this test's fixture.
    private val goldenFile = File("src/test/snapshots/images/ai.teemoon.app_ChatTitleRenameLargestSnapshotTest_titleResult_dark-largest_c4_result.png")

    /**
     * The measure passes what verify passes and fails what this test exists for. Nightlies 47183461964 and 47455494515
     * (line/112 at 5f25cf1f, the B3 moon) failed here with "as found: 0.0101%" on Linux while verify passed the same
     * chat (ChatTitleRenameLargestSnapshotTest): the Mac-recorded golden and the runner's antialiasing differ by a
     * channel step or two on a few dozen pixels, which verify's differ ignores and an exact count does not.
     */
    @Test fun theMeasureIsVerifysAndStillCatchesTheDrift() {
        val golden = ImageIO.read(goldenFile)
        val copy = { BufferedImage(golden.width, golden.height, BufferedImage.TYPE_INT_ARGB).also { it.graphics.drawImage(golden, 0, 0, null) } }
        // antialiasing noise: 0.05% of the pixels, each channel off by 2
        val noisy = copy(); val step = 2000
        for (i in 0 until golden.width * golden.height step step) {
            val x = i % golden.width; val y = i / golden.width; val c = noisy.getRGB(x, y)
            val r = ((c shr 16) and 0xFF).let { if (it >= 2) it - 2 else it + 2 }
            noisy.setRGB(x, y, (c and 0xFF00FFFF.toInt()) or (r shl 16))
        }
        assertTrue("antialiasing noise passes, as verify passes it", differing(noisy, golden) <= 0.0001)
        // CI run 47019336086's failure: the chat drawn 63 px too high
        val shifted = copy().also { s -> s.graphics.let { g -> g.color = java.awt.Color.BLACK; g.fillRect(0, 0, s.width, s.height); g.drawImage(golden, 0, -63, null) } }
        assertTrue("the 63 px drift still fails", differing(shifted, golden) > 0.01)
    }

    @Test fun theChatDrawsSettledWhenTheDispatcherIsDead() {
        val golden = ImageIO.read(goldenFile)
        shot()
        SnapshotNotifierWedge.wedge()
        try { shot() } finally { SnapshotNotifierWedge.revive() }   // best effort: leave the JVM no worse than found
        assertTrue("two frames, got ${frames.size}", frames.size == 2)
        for ((i, frame) in frames.withIndex()) {
            val d = differing(frame, golden)
            assertTrue("${if (i == 0) "as found" else "dispatcher dead"}: ${"%.4f".format(d * 100)}% of the pixels differ from the settled golden", d <= 0.0001)
        }
    }
}
