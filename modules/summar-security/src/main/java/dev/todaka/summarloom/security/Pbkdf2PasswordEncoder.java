package dev.todaka.summarloom.security;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Hashes passwords with PBKDF2 and HMAC-SHA-256 of the JDK. The result has the form
 * {@code $pbkdf2-sha256$i=600000$salt$hash}.
 *
 * <p>Hashing takes a noticeable amount of processor time on purpose. Because virtual threads are not
 * interrupted while computing, at most half of the processors are used at once by all instances
 * together. Other callers wait.
 */
public final class Pbkdf2PasswordEncoder implements PasswordEncoder {

    /** The number recommended by OWASP for this algorithm. */
    private static final int DEFAULT_ITERATIONS = 600_000;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final Pattern FORMAT =
            Pattern.compile("\\$pbkdf2-sha256\\$i=([1-9][0-9]{0,8})\\$([A-Za-z0-9+/]{11,86})\\$([A-Za-z0-9+/]{43})");

    private static final Semaphore PROCESSORS =
            new Semaphore(Math.max(1, Runtime.getRuntime().availableProcessors() / 2), true);

    private final SecureRandom random = new SecureRandom();
    private final int iterations;

    public Pbkdf2PasswordEncoder() {
        this(DEFAULT_ITERATIONS);
    }

    /** @param iterations the amount of work. Existing hashes keep the number they were created with */
    public Pbkdf2PasswordEncoder(int iterations) {
        if (iterations < 1 || iterations > 999_999_999) {
            throw new IllegalArgumentException("Invalid number of iterations: " + iterations);
        }
        this.iterations = iterations;
    }

    @Override
    public String encode(CharSequence rawPassword) {
        var salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        var base64 = Base64.getEncoder().withoutPadding();
        return "$pbkdf2-sha256$i=" + iterations + "$" + base64.encodeToString(salt) + "$"
                + base64.encodeToString(hash(rawPassword, salt, iterations));
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        Matcher parts = parse(encodedPassword);
        if (parts == null) {
            hash(rawPassword, new byte[SALT_BYTES], iterations);
            return false;
        }
        var base64 = Base64.getDecoder();
        byte[] expected = base64.decode(parts.group(3));
        return MessageDigest.isEqual(expected,
                hash(rawPassword, base64.decode(parts.group(2)), Integer.parseInt(parts.group(1))));
    }

    @Override
    public boolean upgradeEncoding(String encodedPassword) {
        Matcher parts = parse(encodedPassword);
        return parts == null || Integer.parseInt(parts.group(1)) < iterations;
    }

    /** Returns null if the hash has another format. */
    private static Matcher parse(String encoded) {
        if (encoded == null) {
            return null;
        }
        Matcher matcher = FORMAT.matcher(encoded);
        // A single character left over is no valid Base64
        return matcher.matches() && matcher.group(2).length() % 4 != 1 ? matcher : null;
    }

    private static byte[] hash(CharSequence password, byte[] salt, int iterations) {
        var characters = new char[password.length()];
        for (int i = 0; i < characters.length; i++) {
            characters[i] = password.charAt(i);
        }
        var specification = new PBEKeySpec(characters, salt, iterations, HASH_BYTES * 8);
        try {
            PROCESSORS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a processor", e);
        }
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(specification).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot hash the password", e);
        } finally {
            PROCESSORS.release();
            specification.clearPassword();
        }
    }
}
