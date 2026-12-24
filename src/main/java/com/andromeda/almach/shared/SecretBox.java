package com.andromeda.almach.shared;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** Encrypts credentials of outside services before they reach the database. Each value is bound to its owner row. */
@Component
public class SecretBox {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE = 12;
    private final SecretKeySpec key;

    public SecretBox(@Value("${almach.secrets-key:}") String encoded) {
        byte[] bytes = encoded.isBlank() ? new byte[0] : Base64.getDecoder().decode(encoded.strip());
        if (bytes.length != 0 && bytes.length != 32) throw new IllegalStateException("ALMACH_SECRETS_KEY requires 32 bytes encoded in Base64");
        key = bytes.length == 0 ? null : new SecretKeySpec(bytes, "AES");
    }

    public boolean enabled() {
        return key != null;
    }

    public String seal(String value, String owner) {
        byte[] nonce = new byte[NONCE];
        RANDOM.nextBytes(nonce);
        byte[] sealed = crypt(Cipher.ENCRYPT_MODE, nonce, value.getBytes(StandardCharsets.UTF_8), owner);
        byte[] result = new byte[NONCE + sealed.length];
        System.arraycopy(nonce, 0, result, 0, NONCE);
        System.arraycopy(sealed, 0, result, NONCE, sealed.length);
        return Base64.getEncoder().encodeToString(result);
    }

    public String open(String sealed, String owner) {
        byte[] bytes = Base64.getDecoder().decode(sealed);
        byte[] nonce = java.util.Arrays.copyOf(bytes, NONCE);
        return new String(crypt(Cipher.DECRYPT_MODE, nonce, java.util.Arrays.copyOfRange(bytes, NONCE, bytes.length), owner), StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] data, String owner) {
        if (key == null) throw new IllegalStateException("Configure ALMACH_SECRETS_KEY");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(owner.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Secret encryption failure", failure);
        }
    }
}
