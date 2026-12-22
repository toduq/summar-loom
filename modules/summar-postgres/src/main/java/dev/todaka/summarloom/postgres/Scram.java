package dev.todaka.summarloom.postgres;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The client side of SCRAM-SHA-256 (RFC 5802, RFC 7677). The password is never sent, and the server
 * has to prove that it knows it too.
 */
final class Scram {

    static final String MECHANISM = "SCRAM-SHA-256";
    static final String MECHANISM_WITH_BINDING = "SCRAM-SHA-256-PLUS";

    /** Higher numbers would allow a server to keep the client busy. The default of PostgreSQL is 4096. */
    private static final int MAX_ITERATIONS = 1_000_000;

    private final String password;
    private final String header;
    private final byte[] bindingData;
    private final String firstBare;
    private final String nonce;
    private byte[] serverSignature;

    /**
     * Starts an authentication.
     *
     * @param header how to use channel binding: {@code n,,} for not at all, {@code y,,} if only the
     *         server does not support it, or {@code p=tls-server-end-point,,}
     * @param bindingData identifies the TLS connection; empty without channel binding
     */
    Scram(String password, String header, byte[] bindingData) {
        this(password, header, bindingData, randomNonce());
    }

    Scram(String password, String header, byte[] bindingData, String nonce) {
        this.password = password;
        this.header = header;
        this.bindingData = bindingData;
        this.nonce = nonce;
        // The server ignores this name in favor of the one it already knows
        this.firstBare = "n=,r=" + nonce;
    }

    private static String randomNonce() {
        var bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    String first() {
        return header + firstBare;
    }

    /** Returns the proof of the client for the challenge of the server. */
    String respond(String challenge) throws IOException {
        Map<Character, String> fields = parse(challenge);
        String serverNonce = fields.get('r');
        byte[] salt = decode(fields.get('s'));
        int iterations = iterations(fields.get('i'));
        if (serverNonce == null || !serverNonce.startsWith(nonce) || serverNonce.length() == nonce.length()) {
            throw new MalformedMessageException("Invalid nonce in the SCRAM challenge");
        }
        byte[] headerBytes = header.getBytes(StandardCharsets.US_ASCII);
        byte[] binding = Arrays.copyOf(headerBytes, headerBytes.length + bindingData.length);
        System.arraycopy(bindingData, 0, binding, headerBytes.length, bindingData.length);
        String withoutProof = "c=" + Base64.getEncoder().encodeToString(binding) + ",r=" + serverNonce;
        String messages = firstBare + "," + challenge + "," + withoutProof;
        try {
            var key = new PBEKeySpec(normalize(password).toCharArray(), salt, iterations, 256);
            byte[] salted = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).getEncoded();
            byte[] clientKey = hmac(salted, "Client Key");
            byte[] storedKey = MessageDigest.getInstance("SHA-256").digest(clientKey);
            byte[] signature = hmac(storedKey, messages);
            for (int i = 0; i < clientKey.length; i++) {
                clientKey[i] ^= signature[i];
            }
            serverSignature = hmac(hmac(salted, "Server Key"), messages);
            return withoutProof + ",p=" + Base64.getEncoder().encodeToString(clientKey);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Cannot compute the SCRAM response: " + e.getMessage(), e);
        }
    }

    /** Fails unless the server has proved that it knows the password. */
    void verify(String message) throws IOException {
        byte[] signature = decode(parse(message).get('v'));
        if (serverSignature == null || !MessageDigest.isEqual(signature, serverSignature)) {
            throw new IOException("The server does not know the password. It could be an impostor");
        }
    }

    private static Map<Character, String> parse(String message) throws MalformedMessageException {
        var fields = new HashMap<Character, String>();
        for (String field : message.split(",")) {
            if (field.length() < 2 || field.charAt(1) != '=' || field.charAt(0) == 'm'
                    || fields.put(field.charAt(0), field.substring(2)) != null) {
                throw new MalformedMessageException("Invalid SCRAM message");
            }
        }
        return fields;
    }

    private static byte[] decode(String text) throws MalformedMessageException {
        try {
            if (text != null) {
                return Base64.getDecoder().decode(text);
            }
        } catch (IllegalArgumentException _) {
            // Handled below
        }
        throw new MalformedMessageException("Invalid SCRAM message");
    }

    private static int iterations(String text) throws MalformedMessageException {
        try {
            int iterations = text == null ? 0 : Integer.parseInt(text);
            if (iterations > 0 && iterations <= MAX_ITERATIONS) {
                return iterations;
            }
        } catch (NumberFormatException _) {
            // Handled below
        }
        throw new MalformedMessageException("Invalid number of SCRAM iterations");
    }

    private static byte[] hmac(byte[] key, String message) throws GeneralSecurityException {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (InvalidKeyException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Applies SASLprep (RFC 4013). Like the server, uses the password unchanged if it contains
     * characters that are not allowed.
     */
    static String normalize(String password) {
        if (password.chars().allMatch(c -> c >= 0x20 && c < 0x7f)) {
            return password;
        }
        var mapped = new StringBuilder();
        password.codePoints().filter(c -> !isMappedToNothing(c))
                .map(c -> Character.getType(c) == Character.SPACE_SEPARATOR || c == 0x200b ? ' ' : c)
                .forEach(mapped::appendCodePoint);
        String normalized = Normalizer.normalize(mapped, Normalizer.Form.NFKC);
        boolean allowed = !normalized.isEmpty() && normalized.codePoints().noneMatch(c -> switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE,
                    Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            default -> false;
        });
        return allowed ? normalized : password;
    }

    private static boolean isMappedToNothing(int c) {
        return c == 0xad || c == 0x34f || c == 0x1806 || c >= 0x180b && c <= 0x180d || c == 0x200c || c == 0x200d
                || c == 0x2060 || c >= 0xfe00 && c <= 0xfe0f || c == 0xfeff;
    }

    /** Returns the hash of the certificate for tls-server-end-point (RFC 5929), or null if it is not defined. */
    static byte[] endPoint(X509Certificate certificate) throws GeneralSecurityException {
        String algorithm = certificate.getSigAlgName().toUpperCase(Locale.ROOT);
        int with = algorithm.indexOf("WITH");
        if (with < 0) {
            return null;
        }
        String hash = algorithm.substring(0, with);
        String name = switch (hash) {
            case "MD5", "SHA1", "SHA256" -> "SHA-256";
            case "SHA224", "SHA384", "SHA512" -> "SHA-" + hash.substring(3);
            default -> null;
        };
        return name == null ? null : MessageDigest.getInstance(name).digest(certificate.getEncoded());
    }

}
