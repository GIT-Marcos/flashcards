package com.cards.api.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Sha256Utils")
class Sha256UtilsTest {

    @Test
    @DisplayName("should hash with the well-known SHA-256 vectors")
    void shouldHashWithKnownVectors() {
        // Known-good SHA-256 vectors (independent source of truth, not recomputed by the util)
        assertThat(Sha256Utils.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(Sha256Utils.sha256Hex(""))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    @DisplayName("should return a 64-char lowercase hex digest")
    void shouldReturnLowercaseHexDigest() {
        assertThat(Sha256Utils.sha256Hex("any value"))
                .hasSize(64)
                .matches("[0-9a-f]{64}");
    }
}
