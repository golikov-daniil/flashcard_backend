package com.flashcardgroup.flashcard_backend.security;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final Algorithm algorithm;
    private final JWTVerifier verifier;

    public JwtService(@Value("${jwt.secret}") String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Missing JWT_SECRET environment variable");
        }
        // Allow both base64 and raw secrets
        byte[] secretBytes;
        try {
            secretBytes = Base64.getDecoder().decode(secret.strip());
        } catch (IllegalArgumentException e) {
            secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (secretBytes.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must contain at least 32 decoded bytes");
        }
        this.algorithm = Algorithm.HMAC256(secretBytes);
        this.verifier = JWT.require(algorithm)
                .withClaimPresence("exp")
                .withClaim("sub", (claim, jwt) -> claim.asString() != null && !claim.asString().isBlank())
                .withClaim("username", (claim, jwt) -> claim.asString() != null && !claim.asString().isBlank())
                .ignoreIssuedAt().build();
    }

    public String generateToken(String userId, String username, long ttlSeconds) {
        Instant now = Instant.now();
        return JWT.create()
                .withSubject(userId)
                .withClaim("username", username)
                .withIssuedAt(now)
                .withExpiresAt(now.plusSeconds(ttlSeconds))
                .sign(algorithm);
    }

    public DecodedJWT parseToken(String token) {
        return verifier.verify(token);
    }
}
