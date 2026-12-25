package com.flashcardgroup.flashcard_backend.security;

import com.auth0.jwt.exceptions.JWTVerificationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String BASE64_SECRET = "Q29tcGF0aWJpbGl0eSBKV1QgdGVzdCBrZXkgb25seSE=";

    @Test
    void acceptsTokensIssuedBeforeTheLibraryUpgrade() {
        // Issued by JJWT 0.11.5 using BASE64_SECRET for subject 42.
        String oldToken = "eyJhbGciOiJIUzI1NiJ9."
                + "eyJzdWIiOiI0MiIsImlhdCI6MTczNTY4OTYwMCwiZXhwIjo0MTAyNDQ0ODAwfQ."
                + "-_BNB6A31WcZv_5l-JnUHzJ0BPnXpUXbRanA5QiTfDo";

        assertThat(new JwtService(BASE64_SECRET).parseToken(oldToken).getSubject()).isEqualTo("42");
    }

    @Test
    void issuesAndVerifiesTokensWithARawSecret() {
        JwtService service = new JwtService("A raw test secret with at least 32 bytes!");

        assertThat(service.parseToken(service.generateToken(42L, 60)).getSubject()).isEqualTo("42");
    }

    @Test
    void rejectsExpiredTokensAndTokensSignedWithAnotherKey() {
        JwtService service = new JwtService(BASE64_SECRET);
        JwtService otherService = new JwtService("A different raw secret of at least 32 bytes!");
        String expiredToken = service.generateToken(42L, -60);
        String otherToken = otherService.generateToken(42L, 60);

        assertThatThrownBy(() -> service.parseToken(expiredToken)).isInstanceOf(JWTVerificationException.class);
        assertThatThrownBy(() -> service.parseToken(otherToken)).isInstanceOf(JWTVerificationException.class);
    }
}
