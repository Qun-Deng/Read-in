package com.readingagent.modules.ai.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ApiKeyEncryptorTest {

    @Test
    void encryptsWithFreshIvAndDecryptsRoundTrip() {
        ApiKeyEncryptor encryptor = new ApiKeyEncryptor("test-secret-key-at-least-32-bytes-long");
        String plaintext = "sk-deepseek-1234567890abcdef";

        String first = encryptor.encrypt(plaintext);
        String second = encryptor.encrypt(plaintext);

        assertThat(first).startsWith("v1:").doesNotContain(plaintext);
        assertThat(second).startsWith("v1:").isNotEqualTo(first);
        assertThat(encryptor.decrypt(first)).isEqualTo(plaintext);
        assertThat(encryptor.decrypt(second)).isEqualTo(plaintext);
    }

    @Test
    void rejectsWrongSecretOrTamperedCiphertext() {
        ApiKeyEncryptor primary = new ApiKeyEncryptor("secret-one-for-unit-testing-32bytes");
        ApiKeyEncryptor other = new ApiKeyEncryptor("secret-two-for-unit-testing-32bytes");

        String encrypted = primary.encrypt("sk-secret-value-9876543210");

        assertThatThrownBy(() -> other.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> primary.decrypt("v1:not-valid-base64!!!"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void handlesBlankInputsAndMasking() {
        ApiKeyEncryptor encryptor = new ApiKeyEncryptor("test-secret-key-at-least-32-bytes-long");

        assertThat(encryptor.encrypt(null)).isNull();
        assertThat(encryptor.encrypt("   ")).isNull();
        assertThat(encryptor.decrypt(null)).isNull();
        assertThat(encryptor.decrypt("   ")).isNull();
        assertThat(ApiKeyEncryptor.mask("sk-1234567890abcd")).isEqualTo("sk-123****abcd");
        assertThat(ApiKeyEncryptor.mask("short")).isEqualTo("****rt");
    }
}
