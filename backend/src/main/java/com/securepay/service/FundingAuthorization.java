package com.securepay.service;

import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import com.securepay.entity.User;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;

final class FundingAuthorization {
    private FundingAuthorization() {}

    static void requirePrincipal(UUID actorId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (actorId == null || auth == null || !auth.isAuthenticated() ||
                !actorId.toString().equals(auth.getName()) || auth.getAuthorities().stream()
                        .noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
            throw new AccessDeniedException("Authenticated administrator identity is required");
        }
    }

    static void requireEligibleAdmin(User user) {
        if (user.getRole() != Role.ADMIN || user.getStatus() != UserStatus.ACTIVE) {
            throw new AccessDeniedException("An active administrator is required");
        }
    }
}
