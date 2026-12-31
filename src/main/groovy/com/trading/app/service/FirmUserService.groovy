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

// Users under one firm. A FIRM_ADMIN manages any FIRM_ADMIN / FIRM_EDITOR / FIRM_VIEWER
// row that carries the same firm_id. Every mutation writes an audit row. Guards:
//   * actor must be an active FIRM_ADMIN of the target's firm
//   * actor cannot act on own row here (self-service goes through /me/**)
//   * last-active-admin invariant: a firm must always keep ≥ 1 active FIRM_ADMIN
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

    List<User> listFor(User actor) {
        requireFirmAdmin(actor)
        userRepository.findByFirmIdOrderByUsernameAsc(actor.firmId)
    }

    @Transactional
    User create(User actor, String username, String rawPassword, String role, List<String> capabilities) {
        requireFirmAdmin(actor)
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
            firmId:             actor.firmId,
            active:             true,
            mustChangePassword: false
        ))
        audit.record(actor.firmId, created.id, actor.id,
            PermissionAudit.TYPE_ROLE_CHANGE, null, role)
        saveCapabilities(actor, created, capabilities ?: [])
        return created
    }

    @Transactional
    void update(User actor, Long targetId, String newRole, List<String> capabilities) {
        requireFirmAdmin(actor)
        requireAssignableRole(newRole)
        User target = requireSameFirm(actor, targetId)
        if (target.id == actor.id) {
            throw new IllegalArgumentException("Cannot change your own role here")
        }

        if (target.role != newRole) {
            String old = target.role
            if (target.role == Roles.FIRM_ADMIN && newRole != Roles.FIRM_ADMIN) {
                requireKeepsAdmin(actor.firmId, target.id)
            }
            target.role = newRole
            userRepository.save(target)
            audit.record(actor.firmId, target.id, actor.id,
                PermissionAudit.TYPE_ROLE_CHANGE, old, newRole)
        }
        saveCapabilities(actor, target, capabilities ?: [])
    }

    @Transactional
    void changeRole(User actor, Long targetId, String newRole) {
        requireFirmAdmin(actor)
        requireAssignableRole(newRole)
        User target = requireSameFirm(actor, targetId)
        if (target.id == actor.id) {
            throw new IllegalArgumentException("Cannot change your own role here")
        }
        if (target.role == newRole) return
        if (target.role == Roles.FIRM_ADMIN && newRole != Roles.FIRM_ADMIN) {
            requireKeepsAdmin(actor.firmId, target.id)
        }
        String old = target.role
        target.role = newRole
        userRepository.save(target)
        audit.record(actor.firmId, target.id, actor.id,
            PermissionAudit.TYPE_ROLE_CHANGE, old, newRole)
    }

    @Transactional
    void setActive(User actor, Long targetId, boolean active) {
        requireFirmAdmin(actor)
        User target = requireSameFirm(actor, targetId)
        if (target.id == actor.id) {
            throw new IllegalArgumentException("Cannot change your own active flag")
        }
        if (target.active == active) return
        // Deactivating the last active admin would lock the firm out.
        if (!active && target.role == Roles.FIRM_ADMIN) {
            requireKeepsAdmin(actor.firmId, target.id)
        }
        String old = String.valueOf(target.active)
        target.active = active
        userRepository.save(target)
        audit.record(actor.firmId, target.id, actor.id,
            PermissionAudit.TYPE_ACTIVE_CHANGE, old, String.valueOf(active))
    }

    @Transactional
    void resetPassword(User actor, Long targetId, String newPassword) {
        requireFirmAdmin(actor)
        User target = requireSameFirm(actor, targetId)
        if (!newPassword || newPassword.length() < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters")
        }
        target.passwordHash = passwordEncoder.encode(newPassword)
        target.mustChangePassword = true
        userRepository.save(target)
        audit.record(actor.firmId, target.id, actor.id,
            PermissionAudit.TYPE_PASSWORD_RESET, null, null)
    }

    @Transactional
    void softDelete(User actor, Long targetId) {
        requireFirmAdmin(actor)
        User target = requireSameFirm(actor, targetId)
        if (target.id == actor.id) {
            throw new IllegalArgumentException("Cannot delete yourself")
        }
        if (target.role == Roles.FIRM_ADMIN) {
            requireKeepsAdmin(actor.firmId, target.id)
        }
        // User row soft-delete only — firm data is scoped to firm_id, not to the user, so
        // deleting a user never deletes rows in party/transaction/etc.
        userCapabilityRepository.deleteByUserId(target.id)
        String original = target.username
        target.deletedAt = new Date()
        target.username = "_del_${target.id}_${original}".take(64)
        userRepository.save(target)
        audit.record(actor.firmId, target.id, actor.id,
            PermissionAudit.TYPE_USER_DELETE, original, null)
    }

    // ---- helpers ----

    private static void requireFirmAdmin(User actor) {
        if (actor == null ||
            actor.role != Roles.FIRM_ADMIN ||
            actor.firmId == null) {
            throw new IllegalStateException("Only a firm admin can manage firm users")
        }
    }

    private User requireSameFirm(User actor, Long targetId) {
        User target = userRepository.findById(targetId)
            .orElseThrow { new IllegalArgumentException("User not found") }
        if (target.firmId != actor.firmId) {
            throw new IllegalArgumentException("User does not belong to your firm")
        }
        return target
    }

    private static void requireAssignableRole(String role) {
        if (!Roles.FIRM_ROLES.contains(role)) {
            throw new IllegalArgumentException("Role must be FIRM_ADMIN, FIRM_EDITOR or FIRM_VIEWER")
        }
    }

    // Blocks the mutation that would remove the firm's last active admin (self-lockout).
    // excludeUserId is the user whose role/active state is about to change — exclude them
    // from the count because they are the one being demoted, deactivated or deleted.
    private void requireKeepsAdmin(Long firmId, Long excludeUserId) {
        long activeAdmins = userRepository
            .findByFirmIdAndRoleOrderByUsernameAsc(firmId, Roles.FIRM_ADMIN)
            .count { it.active && it.id != excludeUserId }
        if (activeAdmins < 1) {
            throw new IllegalStateException("Firm must have at least one active admin")
        }
    }

    // Diff current grants against the posted set; write audit rows for each add/remove.
    private void saveCapabilities(User actor, User target, List<String> wanted) {
        Set<String> wantedSet = wanted.findAll { Capabilities.isValid(it) } as Set
        Set<String> current = userCapabilityRepository.findByUserId(target.id)
            *.capability as Set

        (wantedSet - current).each { cap ->
            userCapabilityRepository.save(new UserCapability(
                userId: target.id, capability: cap, firmId: actor.firmId,
                dateCreated: new Date()
            ))
            audit.record(actor.firmId, target.id, actor.id,
                PermissionAudit.TYPE_CAPABILITY_GRANT, null, cap)
        }
        (current - wantedSet).each { cap ->
            userCapabilityRepository.deleteByUserIdAndCapability(target.id, cap)
            audit.record(actor.firmId, target.id, actor.id,
                PermissionAudit.TYPE_CAPABILITY_REVOKE, cap, null)
        }
    }
}
