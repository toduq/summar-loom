package dev.todaka.summarloom.mysql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;

/** Proves to the server that the client knows the password. */
final class Authentication {

    static final String CACHING_SHA2 = "caching_sha2_password";
    static final String NATIVE = "mysql_native_password";

    private Authentication() {}

    /**
     * Returns the first response for the method, which depends on random bytes chosen by the server.
     *
     * @return null if the method is not supported
     */
    static byte[] respond(String method, String password, byte[] scramble) {
        byte[] secret = password.getBytes(StandardCharsets.UTF_8);
        return switch (method) {
            case CACHING_SHA2 -> {
                if (secret.length == 0) {
                    yield secret;
                }
                byte[] once = hash("SHA-256", secret);
                yield xor(once, hash("SHA-256", hash("SHA-256", once), scramble));
            }
            case NATIVE -> {
                if (secret.length == 0) {
                    yield secret;
                }
                byte[] once = hash("SHA-1", secret);
                yield xor(once, hash("SHA-1", scramble, hash("SHA-1", once)));
            }
            // In particular not mysql_clear_password, which would reveal the password to the server
            default -> null;
        };
    }

    /** Encrypts the password with the public key of the server, which is in PEM format. */
    static byte[] encrypt(String password, byte[] scramble, byte[] pem) throws IOException {
        byte[] secret = password.getBytes(StandardCharsets.UTF_8);
        byte[] terminated = Arrays.copyOf(secret, secret.length + 1);
        for (int i = 0; i < terminated.length; i++) {
            terminated[i] ^= scramble[i % scramble.length];
        }
        try {
            String base64 = new String(pem, StandardCharsets.US_ASCII).replaceAll("-----[A-Z ]+-----|\\s", "");
            var key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
            var cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            return cipher.doFinal(terminated);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Cannot use the public key of the server", e);
        }
    }

    private static byte[] hash(String algorithm, byte[]... parts) {
        try {
            var digest = MessageDigest.getInstance(algorithm);
            for (byte[] part : parts) {
                digest.update(part);
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] xor(byte[] a, byte[] b) {
        var result = new byte[a.length];
        for (int i = 0; i < a.length; i++) {
            result[i] = (byte) (a[i] ^ b[i]);
        }
        return result;
    }
}
