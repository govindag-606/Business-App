package com.trading.app.security

// String constants for the capability column on user_capability. These are independent
// of role: a FIRM_VIEWER can be granted CAN_EXPORT, for example. FIRM_ADMIN implicitly
// has every capability — the short-circuit lives in UserDetailsServiceImpl.
class Capabilities {
    static final String CAN_EXPORT          = "CAN_EXPORT"
    static final String CAN_BACKUP_RESTORE  = "CAN_BACKUP_RESTORE"
    static final String CAN_IMPORT_BILL     = "CAN_IMPORT_BILL"
    static final String CAN_MANAGE_USERS    = "CAN_MANAGE_USERS"

    static final List<String> ALL = [
        CAN_EXPORT, CAN_BACKUP_RESTORE, CAN_IMPORT_BILL, CAN_MANAGE_USERS
    ].asImmutable()

    static boolean isValid(String cap) { cap in ALL }

    // Spring Security authority form used in @PreAuthorize("hasAuthority('CAP_...')")
    static String authority(String cap) { "CAP_${cap}" }

    private Capabilities() {}
}
