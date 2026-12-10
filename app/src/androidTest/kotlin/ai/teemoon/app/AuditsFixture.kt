package ai.teemoon.app

// android-only: the committed audits index a device test launches with (UiTestSeeding.EXTRA_AUDITS_INDEX), so no test waits
// on the live index host and each one decides whether near.ai's one-time incident sheet (b253688a) rises.

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry

object AuditsFixture {
    /** teemoonai/audits' index.json shape with no incident: no sheet, no orange lock. The default for the journeys. */
    const val CLEAN = "audits/index_clean.json"

    /**
     * The record teemoonai/audits 39eed56 published for near.ai (6–8 November, provider scope, its own summary and sources),
     * byte for byte but OPEN — no `window.to`, status "open" — so it warns on the everyday screen and raises the sheet on any
     * date (a closed record leaves the everyday screen 30 days after it ends: IncidentWarning.EVERYDAY_AFTER_CLOSE_MS).
     */
    const val INCIDENT = "audits/index_incident_open.json"

    private fun body(asset: String): String =
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) }

    /** The launch extra for a clean index. */
    fun clean(): Pair<String, Any> = UiTestSeeding.EXTRA_AUDITS_INDEX to body(CLEAN)

    /** The launch extra for the index with near.ai's open incident. */
    fun withIncident(): Pair<String, Any> = UiTestSeeding.EXTRA_AUDITS_INDEX to body(INCIDENT)

    /** Forgets every incident sheet this install has closed ("got it" is remembered per record), so the next one rises again. */
    fun forgetSeenSheets(ctx: Context) {
        val sp = ctx.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE)
        sp.edit().apply { sp.all.keys.filter { it.startsWith(IncidentSheetSeen.KEY_PREFIX) }.forEach(::remove) }.commit()
    }
}
