// backlog #43 (1.2.0, 0943d317): the Where sheet's phone tab, with both on-device models already downloaded and no
// "show only" filter, drew the "get" header over an empty inset group. The condition was
// `getRows.isNotEmpty() || showOnly.isEmpty()`, true whenever no filter was set, so an empty get list still drew its
// section. The comment over it already said what it should do: a get list left empty drops the section.
package ai.teemoon.app

import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereGetPolicy
import ai.teemoon.providers.WhereLocality
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class WhereGetSectionEmptyTest {
    @get:Rule val rule = createComposeRule()

    /** Every catalog model installed: the phone tab has nothing left to get, so there is no "get" section at all. */
    @Test fun phoneTabWithEveryModelInstalledDrawsNoGetSection() {
        val locals = LocalModelCatalog.all.mapIndexed { i, m -> Provider.local(m).copy(id = "local$i") }
        rule.setContent {
            TeemoonTheme(dark = true) { Surface {
                WhereSheet(
                    providers = locals, selectedId = locals.first().id, problem = null, onSelect = {}, onBack = {},
                    hasKey = { false },
                    // the phone tab whatever the picker says: its policy is what the tab draws from
                    policyFor = { WhereGetPolicy(WhereLocality.PHONE, locals, true, emptyMap(), { "" }, { "" }) },
                    installed = { true },
                    onRefreshHome = {},
                )
            } }
        }
        rule.onAllNodesWithText("get").assertCountEquals(0)
    }

    /**
     * The phone tab's memory line is the get section's footer on iOS (WhereGetSection.getSectionBody), so it leaves
     * with the section: with nothing left to download it was a caption under "ready now" about what could run.
     */
    @Test fun phoneTabWithEveryModelInstalledDropsTheMemoryLineWithTheSection() {
        val locals = LocalModelCatalog.all.mapIndexed { i, m -> Provider.local(m).copy(id = "local$i") }
        phoneTab(locals)
        rule.onAllNodesWithText("of memory free", substring = true).assertCountEquals(0)
    }

    /** With a download still on offer the section stays, and its memory line with it. */
    @Test fun phoneTabWithADownloadLeftKeepsTheSectionAndItsMemoryLine() {
        val locals = listOf(Provider.local(LocalModelCatalog.all.first()).copy(id = "local0"))
        phoneTab(locals)
        rule.onAllNodesWithText("get").assertCountEquals(1)
        rule.onAllNodesWithText("of memory free", substring = true).assertCountEquals(1)
    }

    private fun phoneTab(locals: List<Provider>) {
        rule.setContent {
            TeemoonTheme(dark = true) { Surface {
                WhereSheet(
                    providers = locals, selectedId = locals.first().id, problem = null, onSelect = {}, onBack = {},
                    hasKey = { false },
                    policyFor = { WhereGetPolicy(WhereLocality.PHONE, locals, true, emptyMap(), { "" }, { "" }) },
                    installed = { m -> locals.any { it.localModelID == m.id } },
                    availableMB = 6144,
                    onRefreshHome = {},
                )
            } }
        }
    }
}
