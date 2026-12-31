package com.trading.app.service

import com.trading.app.entity.PermissionAudit
import com.trading.app.entity.User
import com.trading.app.entity.UserCapability
import com.trading.app.repository.UserCapabilityRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.Capabilities
import com.trading.app.security.Roles
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// Sub-user lifecycle under one firm (FIRM_ADMIN manages FIRM_EDITOR / FIRM_VIEWER).
// Every mutation writes an audit row. Guards:
//   * target must belong to `owner`'s firm (parentFirmUserId == owner.id)
//   * owner cannot act on own row here (self-service goes through /me/**)
//   * only FIRM_EDITOR / FIRM_VIEWER are assignable via this surface
@Service
class FirmUserService {

    private final UserRepository userRepository
    private final UserCapabilityRepository userCapabilityRepository
    private final PasswordEncoder passwordEncoder
    private final PermissionAuditService audit

    FirmUserService(UserRepository userRepository,
                    UserCapabilityRepository userCapabilityRepository,
                    PasswordEncoder passwordEncoder,
                    PermissionAuditService audit) {
        this.userRepository = userRepository
        this.userCapabilityRepository = userCapabilityRepository
        this.passwordEncoder = passwordEncoder
        this.audit = audit
    }

    List<User> listFor(User owner) {
        userRepository.findByParentFirmUserIdOrderByUsernameAsc(owner.id)
    }

    @Transactional
    User create(User owner, String username, String rawPassword, String role, List<String> capabilities) {
        requireOwner(owner)
        requireAssignableRole(role)
        if (!rawPassword || rawPassword.length() < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters")
        }
        if (userRepository.existsByUsername(username)) {
            throw new IllegalArgumentException("Username already exists")
        }
        if (userRepository.findByUsernameIncludingDeleted(username).isPresent()) {
            throw new IllegalArgumentException("Username was previously used and cannot be reused")
        }

        User created = userRepository.save(new User(
            username:           username,
            passwordHash:       passwordEncoder.encode(rawPassword),
            role:               role,
            parentFirmUserId:   owner.id,
            active:             true,
            mustChangePassword: false
        ))
        audit.record(owner.id, created.id, owner.id,
            PermissionAudit.TYPE_ROLE_CHANGE, null, role)
        saveCapabilities(owner, created, capabilities ?: [])
        return created
    }

    @Transactional
    void update(User owner, Long targetId, String newRole, List<String> capabilities) {
        requireOwner(owner)
        requireAssignableRole(newRole)
        User target = requireSubUser(owner, targetId)
        if (target.id == owner.id) {
            throw new IllegalArgumentException("Cannot change your own role here")
        }

        if (target.role != newRole) {
            String old = target.role
            target.role = newRole
            userRepository.save(target)
            audit.record(owner.id, target.id, owner.id,
                PermissionAudit.TYPE_ROLE_CHANGE, old, newRole)
        }
        saveCapabilities(owner, target, capabilities ?: [])
    }

    @Transactional
    void changeRole(User owner, Long targetId, String newRole) {
        requireOwner(owner)
        requireAssignableRole(newRole)
        User target = requireSubUser(owner, targetId)
        if (target.id == owner.id) {
            throw new IllegalArgumentException("Cannot change your own role here")
        }
        if (target.role == newRole) return
        String old = target.role
        target.role = newRole
        userRepository.save(target)
        audit.record(owner.id, target.id, owner.id,
            PermissionAudit.TYPE_ROLE_CHANGE, old, newRole)
    }

    @Transactional
    void setActive(User owner, Long targetId, boolean active) {
        requireOwner(owner)
        User target = requireSubUser(owner, targetId)
        if (target.id == owner.id) {
            throw new IllegalArgumentException("Cannot change your own active flag")
        }
        if (target.active == active) return
        String old = String.valueOf(target.active)
        target.active = active
        userRepository.save(target)
        audit.record(owner.id, target.id, owner.id,
            PermissionAudit.TYPE_ACTIVE_CHANGE, old, String.valueOf(active))
    }

    @Transactional
    void resetPassword(User owner, Long targetId, String newPassword) {
        requireOwner(owner)
        User target = requireSubUser(owner, targetId)
        if (!newPassword || newPassword.length() < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters")
        }
        target.passwordHash = passwordEncoder.encode(newPassword)
        target.mustChangePassword = true
        userRepository.save(target)
        audit.record(owner.id, target.id, owner.id,
            PermissionAudit.TYPE_PASSWORD_RESET, null, null)
    }

    @Transactional
    void softDelete(User owner, Long targetId) {
        requireOwner(owner)
        User target = requireSubUser(owner, targetId)
        if (target.id == owner.id) {
            throw new IllegalArgumentException("Cannot delete yourself")
        }
        // Sub-users don't own firm data (all rows are keyed to the owner), so this is a
        // pure user-row soft-delete. Capability grants go with them.
        userCapabilityRepository.deleteByUserId(target.id)
        String original = target.username
        target.deletedAt = new Date()
        target.username = "_del_${target.id}_${original}".take(64)
        userRepository.save(target)
        audit.record(owner.id, target.id, owner.id,
            PermissionAudit.TYPE_USER_DELETE, original, null)
    }

    // ---- helpers ----

    private static void requireOwner(User owner) {
        if (owner == null ||
            owner.role != Roles.FIRM_ADMIN ||
            owner.parentFirmUserId != null) {
            throw new IllegalStateException("Only the firm owner can manage sub-users")
        }
    }

    private User requireSubUser(User owner, Long targetId) {
        User target = userRepository.findById(targetId)
            .orElseThrow { new IllegalArgumentException("User not found") }
        if (target.parentFirmUserId != owner.id) {
            throw new IllegalArgumentException("User does not belong to your firm")
        }
        return target
    }

    private static void requireAssignableRole(String role) {
        if (!Roles.SUB_USER_ROLES.contains(role)) {
            throw new IllegalArgumentException("Role must be FIRM_EDITOR or FIRM_VIEWER")
        }
    }

    // Diff current grants against the posted set; write audit rows for each add/remove.
    private void saveCapabilities(User owner, User target, List<String> wanted) {
        Set<String> wantedSet = wanted.findAll { Capabilities.isValid(it) } as Set
        Set<String> current = userCapabilityRepository.findByUserId(target.id)
            *.capability as Set

        (wantedSet - current).each { cap ->
            userCapabilityRepository.save(new UserCapability(
                userId: target.id, capability: cap, ownerUserId: owner.id,
                dateCreated: new Date()
            ))
            audit.record(owner.id, target.id, owner.id,
                PermissionAudit.TYPE_CAPABILITY_GRANT, null, cap)
        }
        (current - wantedSet).each { cap ->
            userCapabilityRepository.deleteByUserIdAndCapability(target.id, cap)
            audit.record(owner.id, target.id, owner.id,
                PermissionAudit.TYPE_CAPABILITY_REVOKE, cap, null)
        }
    }
}
