// ports: teemoon/Views/Settings/AddEditProviderModel.swift (KeySaveCopy) (iOS v1.2.0)
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.1.2 final wording for the save check: approved by the maintainer 2026-11-26 ("Go", typed in the android session); iOS ships the same. */
class ApprovedKeySaveCopy112Test {
    @Test fun uncheckedNotice() {
        assertEquals("key saved, not checked", AddEditProviderModel.KeySaveCopy.UNCHECKED_TITLE)
        assertEquals(
            "teemoon couldn't check this key with the provider, so it was saved as typed. if a message fails, check the key here.",
            AddEditProviderModel.KeySaveCopy.UNCHECKED)
    }
}
