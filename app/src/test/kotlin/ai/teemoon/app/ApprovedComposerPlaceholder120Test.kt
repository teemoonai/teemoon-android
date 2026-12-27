package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.2.0 composer placeholder: approved by the maintainer 2026-11-30 in review (an AskUserQuestion pick, the planning notes
 * ~174, review aafa1a0 "design: composer placeholder wording go \"ask anything\" (the maintainer)"). A change here is a new go.
 */
class ApprovedComposerPlaceholder120Test {
    @Test fun composerPlaceholder() = assertEquals("ask anything", COMPOSER_PLACEHOLDER)
}
