// spec: IMAGES.md draft 2 §4: the last-request view shows each image as "image · type · size · w×h", never base64 — on
// screen and in the copied text.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageBodyText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ImageBodyTextTest {
    private val png1x1 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    /** A baseline JPEG header with an SOF0 of 1536 × 2048, padded to 400 KB with bytes that need every letter of base64. */
    private fun jpeg(): ByteArray {
        val sof = byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0, 17, 8, (2048 shr 8).toByte(), (2048 and 0xFF).toByte(), (1536 shr 8).toByte(), (1536 and 0xFF).toByte(), 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 4, 0, 0) + sof + ByteArray(400 * 1024) { (it * 31 + it / 7).toByte() }
    }

    @Test fun anImageReadsAsItsTypeSizeAndDimensionsNeverItsBase64() {
        val b64 = Base64.getEncoder().encodeToString(jpeg())
        val body = """{"messages":[{"content":[{"text":"what is this?","type":"text"},{"image_url":{"url":"data:image/jpeg;base64,$b64"},"type":"image_url"}],"role":"user"}]}"""
        val shown = ImageBodyText.summarize(body)
        assertTrue(shown, shown.contains(""""url":"image · jpeg · 400 KB · 1536×2048""""))
        assertFalse("base64 survived", shown.contains(b64.take(40)))
        assertTrue(shown.contains("what is this?"))
    }

    @Test fun aPngReadsItsHeaderAndATinyOneIsOneKilobyte() {
        assertEquals(""""image · png · 1 KB · 1×1"""", ImageBodyText.summarize(""""data:image/png;base64,$png1x1""""))
    }

    /** protects: "copy" never copies a photo's bytes, whichever shape the request had and wherever an answer or an error quotes them (2026-12-25). */
    @Test fun noShapeOfAPhotoIsCopied() {
        val b64 = Base64.getEncoder().encodeToString(jpeg()); val png = png1x1
        val quoted = listOf(
            "a data address" to """{"url":"data:image/jpeg;base64,$b64"}""", "with escaped slashes" to """{"url":"data:image\/jpeg;base64,${b64.replace("/", "\\/")}"}""",
            "a source block" to """{"source":{"type":"base64","media_type":"image/jpeg","data":"$b64"}}""", "data first" to """{"source":{"data":"$png","media_type":"image/png","type":"base64"}}""",
            "quoted in a sentence" to "could not read data:image/jpeg;base64,$b64 as an image", "cut off" to """{"url":"data:image/jpeg;base64,${b64.take(5001)}…""",
            "wrapped at 76" to "body: ${b64.chunked(76).joinToString("\r\n")}\nnot accepted", "wrapped in json" to """{"data":"${b64.chunked(64).joinToString("\\n")}"}""",
            "a wrapped address" to "data:image/jpeg;base64,${b64.take(53)}\n${b64.drop(53).chunked(76).joinToString("\n")}\"", "url-safe" to """{"data":"${b64.replace('+', '-').replace('/', '_').trimEnd('=')}"}""",
            "echoed twice over" to """{"error":"{\\\"url\\\":\\\"data:image\\\\\\/jpeg;base64,${b64.replace("/", "\\\\\\/")}\\\"}"}""", "bare and echoed twice over" to """{"error":"bad data \\n${b64.replace("/", "\\\\\\/")}"}""",
            "plus signs as code points" to """{"data":"${b64.replace("+", "\\u002B").replace("=", "\\u003D")}"}""", "in capitals" to "DATA:IMAGE/JPEG;BASE64,$b64", "a type nobody named" to "data:application/octet-stream;base64,$b64",
            "bare webp" to "got ${"UklGRiQAAABXRUJQ".repeat(80)}!", "bare gif" to "got R0lGODlhAQABAIAAAAAAAP${"A".repeat(200)}!",
            "another type" to "data:image/webp;base64,${"UklGRiQAAABXRUJQ".repeat(80)}")
        val said = quoted.map { (name, text) ->
            val error = ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("p"), "refused", 400, requestBodyJson = text, messageHistory = text, responseBody = text, underlyingError = IllegalStateException(text))
            val turn = LastRequestDebugInfo(providerName = "p", modelID = "m", url = null, requestHeaders = null, requestBodyJson = text, responseBody = text, toolCalls = emptyList(), threadID = "t", totalDuration = null,
                timeToFirstToken = null, outputTokens = null, isE2EEActive = false, teeVerification = null)
            val left = listOf("shown" to ImageBodyText.summarize(text), "error" to ErrorCardText.debugText(error), "request" to RequestDebugText.debugText(turn))
                .filter { (_, out) -> Regex("[A-Za-z0-9+/=_-]{60,}").containsMatchIn(out.replace("\\", "").replace("\r", "").replace("\n", "")) || "image · " !in out }.map { it.first }
            "$name: $left"
        }
        assertEquals(quoted.joinToString("\n") { "${it.first}: []" }, said.joinToString("\n"))
        // a sealed or signed value is no photo
        val key = "A".repeat(400); assertEquals(key, ImageBodyText.summarize(key))
    }

    /** Text that is no photo stays as it is, also beside one, and a megabyte of anything is read in one pass. */
    @Test fun ordinaryTextStaysAndAMegabyteTakesOnePass() {
        val b64 = Base64.getEncoder().encodeToString(jpeg())
        val sealed = Base64.getEncoder().encodeToString(ByteArray(3000) { (it * 7 + it / 251).toByte() })
        for (text in listOf("a".repeat(5000), "words of a long answer, line by line.\n".repeat(400), sealed, sealed.chunked(76).joinToString("\n"), "sk-" + "9jUklGR0lGOD".repeat(3), "UklGR and /9j/ and iVBORw0KGgo are how three kinds begin",
            "data:image/png;base64, is how it starts", ";base64,".repeat(50))) assertEquals(text, ImageBodyText.summarize(text))
        assertEquals("before image · jpeg · 400 KB · 1536×2048\nThe photo was refused. ${"a".repeat(80)}", ImageBodyText.summarize("before $b64\nThe photo was refused. ${"a".repeat(80)}"))
        assertEquals("image · jpeg · 400 KB · 1536×2048\nfailed\n", ImageBodyText.summarize("${b64.chunked(76).joinToString("\n")}\nfailed\n"))
        val slow = listOf("/9j/", "\\", "/9j/\\", "/9j/\n", ";base64,", "data:image/", "data:image/png;base64,\\", "UklGR ", "\n", "A", "/9j/" + "A".repeat(80) + "\n", "é").associateWith { it.repeat(1_000_000 / it.length) }
            .mapValues { (_, text) -> val from = System.nanoTime(); ImageBodyText.summarize(text); (System.nanoTime() - from) / 1_000_000 }.filterValues { it > 3000 }
        assertEquals("ms for a megabyte", emptyMap<String, Long>(), slow)
    }

    @Test fun aBodyWithoutImagesIsUnchanged() {
        val body = """{"messages":[{"content":"hello","role":"user"}],"model":"m"}"""
        assertEquals(body, ImageBodyText.summarize(body))
    }
}
