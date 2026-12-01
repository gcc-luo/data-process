package com.example.governance.serviceapi;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

public final class ServiceToken {
    private static final SecureRandom RANDOM = new SecureRandom();
    private ServiceToken() {}

    public record Issued(String token, String digest) {
        @Override public String toString() { return "Issued[token=[redacted], digest=[redacted]]"; }
    }

    public static Issued issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        try {
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            return new Issued(token, digest(token));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public static String digest(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Invalid token");
        byte[] decoded;
        try { decoded = Base64.getUrlDecoder().decode(token); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid token"); }
        try {
            if (decoded.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(token))
                throw new IllegalArgumentException("Invalid token");
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 unavailable", impossible);
            }
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }
}
