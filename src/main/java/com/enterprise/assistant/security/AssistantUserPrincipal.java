package com.enterprise.assistant.security;

import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * Authenticated enterprise user principal carrying server-verified department and role level.
 */
public record AssistantUserPrincipal(
        Long userId,
        String username,
        String passwordHash,
        String deptCode,
        int roleLevel,
        String roleName) implements UserDetails {

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + roleName));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public String toString() {
        return "AssistantUserPrincipal[userId=" + userId
                + ", username=" + username
                + ", passwordHash=[PROTECTED]"
                + ", deptCode=" + deptCode
                + ", roleLevel=" + roleLevel
                + ", roleName=" + roleName + "]";
    }
}
