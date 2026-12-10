package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.2.0 composer placeholder: approved by the maintainer 2026-11-30 in pm (an AskUserQuestion pick, private notes
 * ~174, pm aafa1a0 "design: composer placeholder wording go \"ask anything\" (the maintainer)"). A change here is a new go.
 */
class ApprovedComposerPlaceholder120Test {
    @Test fun composerPlaceholder() = assertEquals("ask anything", COMPOSER_PLACEHOLDER)
}
