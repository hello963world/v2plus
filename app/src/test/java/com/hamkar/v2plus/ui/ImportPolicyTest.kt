package com.hamkar.v2plus.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit F4: only an external (deep-link) import that would replace
 * an already-saved subscription needs explicit confirmation.
 * In-app imports (clipboard/QR) are user-initiated and commit
 * directly; a deep link with nothing saved yet is a first import.
 */
class ImportPolicyTest {

    @Test
    fun deepLinkReplacingSavedTokenRequiresConfirmation() {
        assertTrue(
            ImportPolicy.requiresReplaceConfirmation(
                fromClipboard = false, hasSavedToken = true
            )
        )
    }

    @Test
    fun deepLinkWithNothingSavedCommitsDirectly() {
        assertFalse(
            ImportPolicy.requiresReplaceConfirmation(
                fromClipboard = false, hasSavedToken = false
            )
        )
    }

    @Test
    fun clipboardImportNeverRequiresConfirmation() {
        assertFalse(
            ImportPolicy.requiresReplaceConfirmation(
                fromClipboard = true, hasSavedToken = true
            )
        )
        assertFalse(
            ImportPolicy.requiresReplaceConfirmation(
                fromClipboard = true, hasSavedToken = false
            )
        )
    }
}
