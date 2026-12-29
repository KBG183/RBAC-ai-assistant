package com.enterprise.assistant.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Exposes minimized profile metadata for the currently authenticated user.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthMeController {
    @GetMapping("/me")
    public CurrentUserResponse me(@AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        return new CurrentUserResponse(
                principal.userId(),
                principal.username(),
                principal.deptCode(),
                principal.roleLevel(),
                principal.roleName());
    }

    public record CurrentUserResponse(
            Long userId,
            String username,
            String deptCode,
            int roleLevel,
            String roleName) {}
}
