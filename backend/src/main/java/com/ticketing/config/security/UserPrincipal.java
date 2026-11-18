package com.ticketing.config.security;

import java.util.UUID;

public record UserPrincipal(UUID id, String email, String role) {
    public boolean isAdmin() { return "ADMIN".equals(role); }
}
