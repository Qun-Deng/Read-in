package com.readingagent.modules.ai.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * V2 writes require a dedicated AES-256 key. V1 is read-only during migration.
 */
@Component
public class ApiKeyEncryptor {
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String PREFIX = "v2:";

    private final SecretKey key;
    private final SecretKey previous;
    private final SecretKey legacy;
    private final SecureRandom secureRandom = new SecureRandom();

    public ApiKeyEncryptor(@Value("${jwt.secret}") String jwt,
                           @Value("${ai.byok.encryption-key:}") String current,
                           @Value("${ai.byok.previous-key:}") String old,
                           @Value("${ai.byok.allow-legacy:true}") boolean allowLegacy) {
        key = dedicated(current,jwt);
        previous = dedicated(old,jwt);
        if (previous!=null && (key==null || previous.equals(key)))
            throw new IllegalArgumentException("BYOK rotation requires two distinct keys");
        legacy = allowLegacy ? deriveKey(jwt) : null;
    }

    private static SecretKey dedicated(String encoded,String jwt) {
        if (encoded==null || encoded.isBlank()) return null;
        byte[] bytes=Base64.getDecoder().decode(encoded.strip());
        if (bytes.length!=32 || MessageDigest.isEqual(bytes,Base64.getDecoder().decode(jwt))) {
            throw new IllegalArgumentException("BYOK requires a separate Base64-encoded 32-byte key");
        }
        return new SecretKeySpec(bytes,"AES");
    }

    private static byte[] binding(long userId) {
        if (userId<=0) throw new IllegalArgumentException("Invalid key owner");
        return ("readin:deepseek:v2:"+userId).getBytes(StandardCharsets.UTF_8);
    }

    public String encrypt(long userId,String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        if (key==null) throw new com.readingagent.common.exception.BusinessException(503,
                "服务器尚未配置独立密钥，暂不能保存个人 API Key");
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(binding(userId));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[IV_LENGTH + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, IV_LENGTH);
            System.arraycopy(ciphertext, 0, combined, IV_LENGTH, ciphertext.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Failed to encrypt API key", exception);
        }
    }

    public String decrypt(long userId,String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            return null;
        }
        boolean modern=encrypted.startsWith(PREFIX);
        String payload=modern || encrypted.startsWith("v1:") ? encrypted.substring(3) : encrypted;
        try {
            byte[] combined = Base64.getDecoder().decode(payload);
            if (combined.length <= IV_LENGTH+TAG_BITS/8) {
                throw new IllegalArgumentException("Malformed encrypted API key");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] ciphertext = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, ciphertext, 0, ciphertext.length);
            if (!modern) return open(legacy,iv,ciphertext,null);
            try {
                return open(key,iv,ciphertext,binding(userId));
            } catch (javax.crypto.AEADBadTagException mismatch) {
                if (previous==null) throw mismatch;
                return open(previous,iv,ciphertext,binding(userId));
            }
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("Cannot open personal credential");
        }
    }

    private static String open(SecretKey secret,byte[] iv,byte[] ciphertext,byte[] aad) throws GeneralSecurityException {
        if (secret==null) throw new GeneralSecurityException("Missing decryption key");
        Cipher cipher=Cipher.getInstance(ALGORITHM);
        cipher.init(Cipher.DECRYPT_MODE,secret,new GCMParameterSpec(TAG_BITS,iv));
        if (aad!=null) cipher.updateAAD(aad);
        return new String(cipher.doFinal(ciphertext),StandardCharsets.UTF_8);
    }

    public static String mask(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        String trimmed = plaintext.trim();
        if (trimmed.length() <= 8) {
            return "****" + trimmed.substring(Math.max(0, trimmed.length() - 2));
        }
        String head = trimmed.startsWith("sk-") ? trimmed.substring(0, Math.min(6, trimmed.length())) : trimmed.substring(0, 3);
        String tail = trimmed.substring(trimmed.length() - 4);
        return head + "****" + tail;
    }

    private static SecretKey deriveKey(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(("read-in:user-ai-key:" + secret).getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(hash, "AES");
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
