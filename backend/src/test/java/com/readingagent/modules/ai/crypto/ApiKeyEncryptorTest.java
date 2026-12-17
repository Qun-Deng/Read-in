package com.readingagent.modules.ai.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ApiKeyEncryptorTest {
    private static String key(int value) {
        byte[] bytes=new byte[32];
        java.util.Arrays.fill(bytes,(byte)value);
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    @Test void separateKeysPreserveOldValuesAndRejectOwnerChanges() {
        var legacy=new ApiKeyEncryptor("legacy-jwt","","",true);
        assertThat(legacy.decrypt(9,"v1:kCNpQcTBJm1UcNI569up2J6UF/GcRaOh4jwJy+z6t3JzVcn0l6Bxag=="))
                .isEqualTo("legacy-value");
        assertThatThrownBy(()->legacy.encrypt(9,"secret")).isInstanceOf(com.readingagent.common.exception.BusinessException.class);
        assertThatThrownBy(()->new ApiKeyEncryptor(key(3),key(3),"",true)).isInstanceOf(IllegalArgumentException.class);
        var previous=new ApiKeyEncryptor(key(1),key(2),"",false);
        String old=previous.encrypt(42,"test");
        var current=new ApiKeyEncryptor(key(3),key(4),key(2),false);
        assertThat(current.decrypt(42,old)).isEqualTo("test");
        assertThatThrownBy(()->current.decrypt(43,old)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->current.decrypt(42,old.replace("v2:","v1:"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void encryptsWithFreshIvAndDecryptsRoundTrip() {
        ApiKeyEncryptor encryptor = new ApiKeyEncryptor(key(1),key(2),"",false);
        String plaintext = "sk-deepseek-1234567890abcdef";

        String first = encryptor.encrypt(1,plaintext);
        String second = encryptor.encrypt(1,plaintext);

        assertThat(first).startsWith("v2:").doesNotContain(plaintext);
        assertThat(second).startsWith("v2:").isNotEqualTo(first);
        assertThat(encryptor.decrypt(1,first)).isEqualTo(plaintext);
        assertThat(encryptor.decrypt(1,second)).isEqualTo(plaintext);
    }

    @Test
    void rejectsWrongSecretOrTamperedCiphertext() {
        ApiKeyEncryptor primary = new ApiKeyEncryptor(key(1),key(2),"",false);
        ApiKeyEncryptor other = new ApiKeyEncryptor(key(1),key(3),"",false);

        String encrypted = primary.encrypt(1,"sk-secret-value-9876543210");

        assertThatThrownBy(() -> other.decrypt(1,encrypted))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> primary.decrypt(1,"v1:not-valid-base64!!!"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void handlesBlankInputsAndMasking() {
        ApiKeyEncryptor encryptor = new ApiKeyEncryptor(key(1),key(2),"",false);

        assertThat(encryptor.encrypt(1,null)).isNull();
        assertThat(encryptor.encrypt(1,"   ")).isNull();
        assertThat(encryptor.decrypt(1,null)).isNull();
        assertThat(encryptor.decrypt(1,"   ")).isNull();
        assertThat(ApiKeyEncryptor.mask("sk-1234567890abcd")).isEqualTo("sk-123****abcd");
        assertThat(ApiKeyEncryptor.mask("short")).isEqualTo("****rt");
    }
}
