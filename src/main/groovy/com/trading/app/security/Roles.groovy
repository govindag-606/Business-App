package com.trading.app.security

// String constants for the role column on app_user. Kept as strings (not an enum)
// so the existing varchar(16) column and all existing queries continue to work.
// Hierarchy (view ⊂ edit ⊂ admin) is enforced in UserDetailsServiceImpl by granting
// multiple ROLE_* authorities, not in the database.
class Roles {
    static final String ADMIN        = "ADMIN"         // super admin: manages firm owners, no firm data
    static final String FIRM_ADMIN   = "FIRM_ADMIN"    // firm owner: full access within own firm
    static final String FIRM_EDITOR  = "FIRM_EDITOR"   // sub-user: view + create/edit, no delete
    static final String FIRM_VIEWER  = "FIRM_VIEWER"   // sub-user: read-only

    static final List<String> FIRM_ROLES = [FIRM_ADMIN, FIRM_EDITOR, FIRM_VIEWER].asImmutable()
    static final List<String> SUB_USER_ROLES = [FIRM_EDITOR, FIRM_VIEWER].asImmutable()

    static boolean isFirmRole(String role) { role in FIRM_ROLES }
    static boolean isSubUser(String role)  { role in SUB_USER_ROLES }

    private Roles() {}
}
