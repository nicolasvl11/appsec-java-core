package com.nicolas.appsec.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Encrypts TOTP secrets with AES-256-GCM. Unlike a password, a TOTP secret has to be readable to
 * check a code, so it cannot be hashed. The key lives outside the database: a leaked database does
 * not reveal the secrets. The username is authenticated too, so a secret cannot be moved to another
 * account.
 */
@Component
public class TotpSecretCipher {

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public TotpSecretCipher(@Value("${app.totp.encryption-key:}") String base64Key) {
        if (base64Key.isBlank()) {
            this.key = null;
            return;
        }
        byte[] bytes = Base64.getDecoder().decode(base64Key.trim());
        if (bytes.length != 32) {
            throw new IllegalStateException("app.totp.encryption-key must be 32 bytes in Base64");
        }
        this.key = new SecretKeySpec(bytes, "AES");
    }

    public String encrypt(byte[] secret, String username) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] encrypted = run(Cipher.ENCRYPT_MODE, iv, secret, username);
        byte[] out = Arrays.copyOf(iv, IV_BYTES + encrypted.length);
        System.arraycopy(encrypted, 0, out, IV_BYTES, encrypted.length);
        return Base64.getEncoder().encodeToString(out);
    }

    public byte[] decrypt(String stored, String username) {
        byte[] in = Base64.getDecoder().decode(stored);
        return run(Cipher.DECRYPT_MODE, Arrays.copyOf(in, IV_BYTES),
                Arrays.copyOfRange(in, IV_BYTES, in.length), username);
    }

    private byte[] run(int mode, byte[] iv, byte[] input, String username) {
        if (key == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Two-factor authentication is not configured on this server.");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(username.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP secret could not be processed", e);
        }
    }
}
