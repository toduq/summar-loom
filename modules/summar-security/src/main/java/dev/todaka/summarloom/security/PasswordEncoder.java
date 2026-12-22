package dev.todaka.summarloom.security;

/** Turns passwords into hashes that can be stored. */
public interface PasswordEncoder {

    /** Returns a hash with a new random salt, together with everything needed to check it later. */
    String encode(CharSequence rawPassword);

    /**
     * Tells whether the password belongs to the hash. Returns false if the hash is null or not
     * readable, after the same amount of work. Pass null if the user does not exist, so that the
     * time does not reveal it.
     */
    boolean matches(CharSequence rawPassword, String encodedPassword);

    /**
     * Tells whether the hash is weaker than those created now. If so, encode the password again after
     * a successful login.
     */
    boolean upgradeEncoding(String encodedPassword);
}
