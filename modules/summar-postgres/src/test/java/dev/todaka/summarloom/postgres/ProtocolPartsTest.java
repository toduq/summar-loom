package dev.todaka.summarloom.postgres;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.postgres.PostgresOptions.ChannelBinding;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProtocolPartsTest {

    @Test
    void parsesUrls() {
        var options = PostgresOptions.parse("jdbc:postgresql://db.example:5433/my%20db?sslmode=verify-ca&connectTimeout=5"
                + "&password=a%2Bb+c&currentSchema=app&channelBinding=require&sslrootcert=/ca.pem", "u", null);
        assertEquals("db.example:5433", options.toString());
        assertEquals("my db", options.database());
        assertEquals("a+b+c", options.password());
        assertEquals(SslMode.VERIFY_CA, options.sslMode());
        assertEquals(ChannelBinding.REQUIRE, options.channelBinding());
        assertEquals("app", options.schema());
        assertEquals("/ca.pem", options.trust().location());
        assertEquals(Duration.ofSeconds(5), options.connectTimeout());

        var minimal = PostgresOptions.parse("postgres://[::1]", "root", "x");
        assertEquals("::1:5432", minimal.toString());
        assertEquals("root", minimal.database());
        assertNull(minimal.sslMode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"h/d?ssl=false", "h/d?sslmode=allow", "h:x/d", "u:secret@h/d", "a,b/d", "h/d%00x", "h/d?flag"})
    void rejectsInvalidUrls(String url) {
        var e = assertThrows(IllegalArgumentException.class,
                () -> PostgresOptions.parse("jdbc:postgresql://" + url, "u", null));
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "a = ? AND b = ?             | a = $1 AND b = $2                | 2",
        "'?' \"?\" /* ? /* ? */ ? */ ? | '?' \"?\" /* ? /* ? */ ? */ $1 | 1",
        "$$ ? $$ $x$ ? $$ $x$ ?      | $$ ? $$ $x$ ? $$ $x$ $1          | 1",
        "data ?? ?                    | data ? $1                        | 1",
        "E'\\'?' ?                   | E'\\'?' $1                       | 1",
        "'\\' ?                      | '\\' $1                          | 1",
    })
    void replacesPlaceholders(String sql, String expected, int count) {
        assertEquals(new Placeholders(expected, count), Placeholders.parse(sql));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "23505 | duplicate key value violates unique constraint \"item_name_key\" | Key (name)=(secret) already exists."
                + " | duplicate key value violates unique constraint \"item_name_key\"",
        "23502 | null value in column \"name\" of relation \"item\" violates not-null constraint"
                + " | Failing row contains (1, null, secret)."
                + " | null value in column \"name\" of relation \"item\" violates not-null constraint",
        "22P02 | invalid input syntax for type integer: \"a \"secret\" b\" | | invalid input syntax for type integer: \"...\"",
        "22003 | value \"secret\" is out of range for type integer | | value \"...\" is out of range for type integer",
        "42P01 | relation \"missing\" does not exist | | relation \"missing\" does not exist",
    })
    void keepsValuesOutOfErrors(String state, String message, String detail, String expected) {
        var fields = new HashMap<>(Map.of('C', state, 'M', message));
        if (detail != null) {
            fields.put('D', detail);
        }
        assertEquals(expected + " (SQLSTATE " + state + ")", PostgresErrors.translate(fields).getMessage());
    }

    /** The example of RFC 7677, except that PostgreSQL clients send an empty name. */
    @Test
    void computesScramProofs() throws Exception {
        String nonce = "rOprNGfwEbeRWgbNEkqO";
        String challenge = "r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,s=W22ZaJ0SNY7soEsUEjb6gQ==,i=4096";
        var scram = new Scram("pencil", "n,,", new byte[0], nonce);
        assertEquals("n,,n=,r=" + nonce, scram.first());
        assertTrue(scram.respond(challenge).startsWith("c=biws,r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,p="));
        // The signature of the example is for another name, so it must be refused
        assertThrows(IOException.class, () -> scram.verify("v=6rriTRBi23WpRR/wtup+mMhUZUn/dB5nLTJRsjl95G4="));
        for (String invalid : new String[] {"", "r=x,s=W22Z,i=4096", "r=" + nonce + ",s=W22Z,i=4096", challenge + "0000000",
            challenge.replace("i=4096", "i=0"), challenge.replace("s=", "t="), challenge.replace("s=", "s=!"),
            "m=x," + challenge, challenge + ",i=1"}) {
            assertThrows(IOException.class, () -> new Scram("pencil", "n,,", new byte[0], nonce).respond(invalid), invalid);
        }
        assertThrows(IOException.class, () -> new Scram("p", "n,,", new byte[0]).verify("v=AAAA"));
    }

    @Test
    void normalizesPasswords() {
        assertEquals("IX", Scram.normalize("I\u00adX"));
        assertEquals("a", Scram.normalize("\u00aa"));
        assertEquals("IX", Scram.normalize("\u2168"));
        assertEquals("a b", Scram.normalize("a\u00a0b"));
        assertEquals("é\u0007", Scram.normalize("é\u0007"));
    }
}
