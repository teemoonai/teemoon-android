// The maintainer 2026-12-03 (via pm): "on android, when i open teemoon dev from closed, the logo shows up with a black border".
// The Android 12+ splash drew @mipmap/ic_launcher, the adaptive icon (the moon on a #000000 background layer), masked
// to a circle. Through 1.1.1 the splash ground was black, so the disc was invisible; 1.2.0's light ground (#F5F4F2,
// 1a3328d0) shows it as a black ring around the moon. The splash draws the moon alone (the launcher foreground, no
// background layer) on the splash ground, with the icon background set to that same ground: no ring or box, light or dark.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SplashIconTest {
    private val res = File("src/main/res")

    private fun items(file: File): List<Map<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val styles = doc.getElementsByTagName("style")
        return (0 until styles.length).map { i ->
            val s = styles.item(i) as org.w3c.dom.Element
            val its = s.getElementsByTagName("item")
            (0 until its.length).associate { j -> (its.item(j) as org.w3c.dom.Element).let { it.getAttribute("name") to it.textContent.trim() } } +
                ("@style" to s.getAttribute("name"))
        }
    }

    /** True if a drawable reference resolves (in any qualifier) to an adaptive icon, whose background layer the splash would draw. */
    private fun isAdaptive(ref: String): Boolean {
        val (type, name) = ref.removePrefix("@").split("/")
        return res.listFiles()!!.filter { it.name == type || it.name.startsWith("$type-") }
            .any { File(it, "$name.xml").let { f -> f.exists() && f.readText().contains("<adaptive-icon") } }
    }

    @Test fun theSplashDrawsTheMoonAloneOnItsOwnGround() {
        val themes = listOf("values-v31/themes.xml", "values-night-v31/themes.xml").map { File(res, it) }
        var splashes = 0
        for (f in themes) for (style in items(f)) {
            val icon = style["android:windowSplashScreenAnimatedIcon"] ?: continue
            val where = "${f.parentFile!!.name} ${style["@style"]}"
            splashes++
            assertFalse("$where: $icon is an adaptive icon; its black background layer draws as a ring", isAdaptive(icon))
            assertEquals("$where: the icon's background is the splash ground",
                style["android:windowSplashScreenBackground"], style["android:windowSplashScreenIconBackgroundColor"])
        }
        assertEquals("every splash style checked (4 in values-v31, 1 in values-night-v31)", 5, splashes)
    }

    @Test fun theSplashIconIsTheLaunchersMoonWithATransparentGround() {
        // the launcher foreground: the moon on transparent, as the adaptive icon's foreground layer
        val png = javax.imageio.ImageIO.read(File(res, "mipmap-xxxhdpi/ic_launcher_foreground.png"))
        assertTrue("the corner is transparent", (png.getRGB(0, 0) ushr 24) == 0)
        assertTrue("the centre is the moon", (png.getRGB(png.width / 2, png.height / 2) ushr 24) == 0xFF)
    }
}
