package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.repository.UserRepository
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.User as SpringUser
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service

@Service
class UserDetailsServiceImpl implements UserDetailsService {

    @PackageScope final UserRepository userRepository

    UserDetailsServiceImpl(UserRepository userRepository) {
        this.userRepository = userRepository
    }

    @Override
    UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        def user = userRepository.findByUsername(username)
            .orElseThrow { new UsernameNotFoundException("User not found: $username") }
        if (!user.active) {
            throw new UsernameNotFoundException("User inactive: $username")
        }
        return SpringUser.builder()
            .username(user.username)
            .password(user.passwordHash)
            .authorities(new SimpleGrantedAuthority("ROLE_${user.role}"))
            .build()
    }
}
