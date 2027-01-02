package com.trading.app.security

import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.userdetails.User as SpringUser

/** The login of a session, with the password it was made with: after a reset the session no longer matches. */
class SignedInUser extends SpringUser {

    // Spring empties its own password field after login. Transient: a session read back from disk has none and must sign in again.
    final transient String signedInWith

    SignedInUser(String username, String passwordHash, boolean enabled, Collection<? extends GrantedAuthority> rights) {
        super(username, passwordHash, enabled, true, true, true, rights)
        this.signedInWith = passwordHash
    }
}
