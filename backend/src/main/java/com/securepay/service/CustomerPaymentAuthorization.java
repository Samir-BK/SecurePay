package com.securepay.service;

import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import com.securepay.entity.User;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;

final class CustomerPaymentAuthorization {
    private CustomerPaymentAuthorization() {}

    static void requirePrincipal(UUID actorId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (actorId == null || auth == null || !auth.isAuthenticated() ||
                !actorId.toString().equals(auth.getName()) || auth.getAuthorities().stream()
                        .noneMatch(a -> "ROLE_CUSTOMER".equals(a.getAuthority()))) {
            throw new AccessDeniedException("Authenticated customer identity is required");
        }
    }

    static void requireEligibleCustomer(User actor) {
        if (actor.getRole() != Role.CUSTOMER || actor.getStatus() != UserStatus.ACTIVE) {
            throw new AccessDeniedException("An active customer is required");
        }
    }
}
