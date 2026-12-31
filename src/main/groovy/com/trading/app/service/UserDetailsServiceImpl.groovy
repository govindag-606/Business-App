package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserCapabilityRepository
import com.trading.app.repository.UserRepository
import com.trading.app.security.Capabilities
import com.trading.app.security.Roles
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.User as SpringUser
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service

@Service
class UserDetailsServiceImpl implements UserDetailsService {

    @PackageScope final UserRepository userRepository
    @PackageScope final UserCapabilityRepository userCapabilityRepository
    @PackageScope final FirmRepository firmRepository

    UserDetailsServiceImpl(UserRepository userRepository,
                           UserCapabilityRepository userCapabilityRepository,
                           FirmRepository firmRepository) {
        this.userRepository = userRepository
        this.userCapabilityRepository = userCapabilityRepository
        this.firmRepository = firmRepository
    }

    @Override
    UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        def user = userRepository.findByUsername(username)
            .orElseThrow { new UsernameNotFoundException("User not found: $username") }
        // Every firm user is blocked from login when their firm row is soft-deleted
        // (admin "firm off" switch lives on the firm, not on individual user rows).
        boolean firmInactive = false
        if (user.firmId != null) {
            def firm = firmRepository.findById(user.firmId).orElse(null)
            firmInactive = (firm == null)
        }
        boolean enabled = user.active && !firmInactive
        // Returning .disabled(true) lets AbstractUserDetailsAuthenticationProvider.preAuthenticationChecks
        // throw DisabledException unwrapped, so SecurityConfig's failure-handler mapping routes to
        // /login?disabled. Throwing DisabledException from here would be wrapped in
        // InternalAuthenticationServiceException by DaoAuthenticationProvider and miss the mapping.
        return SpringUser.builder()
            .username(user.username)
            .password(user.passwordHash)
            .disabled(!enabled)
            .authorities(buildAuthorities(user))
            .build()
    }

    // Grants:
    //   ROLE_<role>                        (always the user's own role)
    //   ROLE_FIRM_* for lower rungs        (hierarchy: ADMIN ⊃ EDITOR ⊃ VIEWER)
    //   CAP_<capability> per granted row
    //   CAP_* all for FIRM_ADMIN (implicit — no rows needed)
    // Super ADMIN is orthogonal: it gets only ROLE_ADMIN (does not implicitly act as a firm user).
    private List<GrantedAuthority> buildAuthorities(com.trading.app.entity.User user) {
        List<GrantedAuthority> auths = []
        auths << new SimpleGrantedAuthority("ROLE_${user.role}" as String)

        switch (user.role) {
            case Roles.FIRM_ADMIN:
                auths << new SimpleGrantedAuthority("ROLE_${Roles.FIRM_EDITOR}" as String)
                auths << new SimpleGrantedAuthority("ROLE_${Roles.FIRM_VIEWER}" as String)
                Capabilities.ALL.each { cap ->
                    auths << new SimpleGrantedAuthority(Capabilities.authority(cap))
                }
                break
            case Roles.FIRM_EDITOR:
                auths << new SimpleGrantedAuthority("ROLE_${Roles.FIRM_VIEWER}" as String)
                addGrantedCapabilities(auths, user.id)
                break
            case Roles.FIRM_VIEWER:
                addGrantedCapabilities(auths, user.id)
                break
            // ADMIN: role-only, no capabilities, no firm hierarchy.
        }
        return auths
    }

    private void addGrantedCapabilities(List<GrantedAuthority> auths, Long userId) {
        userCapabilityRepository.findByUserId(userId).each { grant ->
            if (Capabilities.isValid(grant.capability)) {
                auths << new SimpleGrantedAuthority(Capabilities.authority(grant.capability))
            }
        }
    }
}
