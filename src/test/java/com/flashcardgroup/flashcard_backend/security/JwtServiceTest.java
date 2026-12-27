package com.flashcardgroup.flashcard_backend.security;

import com.auth0.jwt.exceptions.JWTVerificationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String BASE64_SECRET = "Q29tcGF0aWJpbGl0eSBKV1QgdGVzdCBrZXkgb25seSE=";

    @Test
    void requiresSignInAgainForTokensWithoutAUsername() {
        // Issued by JJWT 0.11.5 using BASE64_SECRET for subject 42.
        String oldToken = "eyJhbGciOiJIUzI1NiJ9."
                + "eyJzdWIiOiI0MiIsImlhdCI6MTczNTY4OTYwMCwiZXhwIjo0MTAyNDQ0ODAwfQ."
                + "-_BNB6A31WcZv_5l-JnUHzJ0BPnXpUXbRanA5QiTfDo";

        assertThatThrownBy(() -> new JwtService(BASE64_SECRET).parseToken(oldToken))
                .isInstanceOf(JWTVerificationException.class);
    }

    @Test
    void issuesAndVerifiesTokensWithABase64Secret() {
        JwtService service = new JwtService(BASE64_SECRET);

        var token = service.parseToken(service.generateToken("42", "Réader", 60));
        assertThat(token.getSubject()).isEqualTo("42");
        assertThat(token.getClaim("username").asString()).isEqualTo("Réader");
    }

    @Test
    void rejectsRawAndShortSecrets() {
        assertThatThrownBy(() -> new JwtService("A raw test secret with at least 32 bytes!"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("valid Base64");
        assertThatThrownBy(() -> new JwtService("c2hvcnQ="))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("32 decoded bytes");
    }

    @Test
    void rejectsExpiredTokensAndTokensSignedWithAnotherKey() {
        JwtService service = new JwtService(BASE64_SECRET);
        JwtService otherService = new JwtService(java.util.Base64.getEncoder().encodeToString(new byte[32]));
        String expiredToken = service.generateToken("42", "Réader", -60);
        String otherToken = otherService.generateToken("42", "Réader", 60);

        assertThatThrownBy(() -> service.parseToken(expiredToken)).isInstanceOf(JWTVerificationException.class);
        assertThatThrownBy(() -> service.parseToken(otherToken)).isInstanceOf(JWTVerificationException.class);
    }
}
