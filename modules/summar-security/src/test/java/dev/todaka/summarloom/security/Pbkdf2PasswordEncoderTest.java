package dev.todaka.summarloom.security;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class Pbkdf2PasswordEncoderTest {

    private final PasswordEncoder encoder = new Pbkdf2PasswordEncoder(10);

    @ParameterizedTest
    @ValueSource(strings = {"password", "パスワード😀", "", " ", "a\0b"})
    void matchesOnlyTheSamePassword(String password) {
        String encoded = encoder.encode(password);
        assertTrue(encoded.startsWith("$pbkdf2-sha256$i=10$"), encoded);
        assertTrue(encoder.matches(password, encoded));
        assertFalse(encoder.matches(password + "x", encoded));
        assertNotEquals(encoded, encoder.encode(password), "The salt is random");
    }

    @Test
    void distinguishesLongPasswords() {
        String password = "x".repeat(1000);
        assertFalse(encoder.matches(password + "y", encoder.encode(password)));
    }

    /** Created with hashlib.pbkdf2_hmac of Python. */
    @Test
    void readsHashesOfOtherImplementations() {
        String encoded = "$pbkdf2-sha256$i=1000$MDEyMzQ1Njc4OWFiY2RlZg$YcTXcoFUGzNAg98yPctmlW5ojvmiFGtYYbylTivdqdU";
        assertTrue(encoder.matches("パスワード", encoded));
        assertFalse(encoder.matches("パスワート", encoded));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "password", "$2a$10$abcdefghijklmnopqrstuv", "$pbkdf2-sha256$i=0$AAAAAAAAAAAAAAAAAAAAAA$x",
        "$pbkdf2-sha256$i=9999999999$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
        "$pbkdf2-sha256$i=1$AAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void rejectsUnreadableHashes(String encoded) {
        assertFalse(encoder.matches("password", encoded));
        assertTrue(encoder.upgradeEncoding(encoded));
    }

    @Test
    void readsHashesWithOtherIterations() {
        var stronger = new Pbkdf2PasswordEncoder(20);
        String encoded = encoder.encode("password");
        assertTrue(stronger.matches("password", encoded));
        assertTrue(stronger.upgradeEncoding(encoded));
        assertFalse(encoder.upgradeEncoding(stronger.encode("password")));
        assertTrue(new Pbkdf2PasswordEncoder().encode("password").startsWith("$pbkdf2-sha256$i=600000$"));
    }
}
