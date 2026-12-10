// What lies over a text the smoke tour reads (pm 2026-12-08): a reply's "copy" menu, a popup window from the chat behind,
// sat over the where sheet on the Pixel (napCat light, 4326ad3a) and the contrast check sampled the popup's flat fill as
// both ink and ground: "recently used" and "fake-model" read 1.00:1 (#E2EAD5 on #E2EAD5). A text another window covers is
// not on screen to read; the tour names the cover instead of blaming the sheet's colours. Pure, so the JVM holds it.
package ai.teemoon.app

/** A box in screen pixels, [left, top, right, bottom). */
data class ScreenBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val empty get() = right <= left || bottom <= top
    fun overlaps(o: ScreenBox) = !empty && !o.empty && left < o.right && o.left < right && top < o.bottom && o.top < bottom
}

object WindowCover {
    /** The first of [covers] lying over any part of [text], or null when the text is wholly uncovered. */
    fun coverOf(text: ScreenBox, covers: List<ScreenBox>): ScreenBox? = covers.firstOrNull { it.overlaps(text) }

    /** The failure for [popups] (each one's texts) open over [step], or null when none is: "a popup is open over <step>: <its text>". */
    fun strayPopup(step: String, popups: List<List<String>>): String? =
        if (popups.isEmpty()) null
        else "a popup is open over $step: " + popups.joinToString(" | ") { t -> t.filter { it.isNotBlank() }.joinToString(", ").ifEmpty { "(no text)" } }
}
