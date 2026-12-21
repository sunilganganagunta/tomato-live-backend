package com.tomatolive.auth.security;

import com.tomatolive.auth.domain.RoleName;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public class AuthenticatedUser implements UserDetails {

    private final UUID userId;
    private final UUID actorId;
    private final String email;
    private final String passwordHash;
    private final RoleName role;
    private final boolean active;

    public AuthenticatedUser(UUID userId, UUID actorId, String email, String passwordHash, RoleName role, boolean active) {
        this.userId = userId;
        this.actorId = actorId;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
        this.active = active;
    }

    public UUID getUserId() { return userId; }
    public UUID getActorId() { return actorId; }
    public String getEmail() { return email; }
    public RoleName getRole() { return role; }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() { return passwordHash; }

    @Override
    public String getUsername() { return email; }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return active; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() { return active; }
}
