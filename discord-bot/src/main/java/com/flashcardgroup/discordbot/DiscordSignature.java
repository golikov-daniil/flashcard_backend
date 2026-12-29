package com.flashcardgroup.discordbot;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

public final class DiscordSignature {
    // RFC 8410 SubjectPublicKeyInfo prefix for a raw 32-byte Ed25519 public key.
    private static final String ED25519_KEY_PREFIX = "302a300506032b6570032100";
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);
    private final PublicKey publicKey;
    private final Clock clock;

    public DiscordSignature(String publicKeyHex, Clock clock) {
        if (!publicKeyHex.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("DISCORD_PUBLIC_KEY must be a 32-byte hex public key");
        }
        try {
            byte[] encoded = HexFormat.of().parseHex(ED25519_KEY_PREFIX + publicKeyHex);
            this.publicKey = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid Discord public key", e);
        }
        this.clock = clock;
    }

    public boolean verifies(String timestamp, String signatureHex, byte[] body) {
        if (timestamp == null || !timestamp.matches("[0-9]{1,12}")
                || signatureHex == null || !signatureHex.matches("[0-9a-fA-F]{128}")) {
            return false;
        }
        Instant signedAt = Instant.ofEpochSecond(Long.parseLong(timestamp));
        if (Duration.between(signedAt, clock.instant()).abs().compareTo(MAX_CLOCK_SKEW) > 0) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            verifier.update(timestamp.getBytes(StandardCharsets.US_ASCII));
            verifier.update(body);
            return verifier.verify(HexFormat.of().parseHex(signatureHex));
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
