package com.hamkar.v2plus.ui

/**
 * Import entry-point policy (backend audit F4).
 *
 * The `v2plus://import/<token>` deep link is BROWSABLE: any web page
 * can fire it, and the token it carries validates (it is a real
 * token — the attacker's). Committing it silently would replace the
 * user's saved subscription and wipe their server list. So a
 * deep-link import that would replace a DIFFERENT saved token must
 * be confirmed by the user first.
 *
 * Imports the user initiates inside the app (paste from the
 * clipboard sheet, QR scan, edit-token screen) are already explicit
 * in-app actions and keep their direct flow, as does a deep link
 * arriving when no token is saved yet (first import).
 */
object ImportPolicy {

    /**
     * True when an import must ask before replacing: an external
     * (deep-link) import while a subscription is already saved. The
     * caller separately handles the same-token case (a no-op
     * re-import), so this is only consulted for a different token.
     */
    fun requiresReplaceConfirmation(fromClipboard: Boolean, hasSavedToken: Boolean): Boolean =
        !fromClipboard && hasSavedToken
}
