package com.cards.api.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class Sha256Utils {

    private Sha256Utils() {
    }

    /**
     * Hex-encoded SHA-256 digest of the UTF-8 bytes of {@code value}. The canonical way the
     * project stores opaque credentials (verification tokens, refresh tokens, agent tokens).
     */
    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
