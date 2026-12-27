package com.flashcardgroup.flashcard_backend.security;

import org.springframework.security.core.AuthenticatedPrincipal;

public record SignedInUser(String userId, String username) implements AuthenticatedPrincipal {
    @Override
    public String getName() {
        return userId;
    }
}
