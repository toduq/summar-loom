package dev.todaka.summarloom.mysql;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MySqlOptionsTest {

    @Test
    void parsesUrls() {
        var options = MySqlOptions.parse("jdbc:mysql://db.example:3307/my%20db?sslMode=verify_ca&connectTimeout=500"
                + "&user=u&password=a%2Bb+c&useAffectedRows=true", null, null);
        assertEquals("db.example:3307", options.toString());
        assertEquals("my db", options.database());
        assertEquals("u", options.username());
        assertEquals("a+b+c", options.password());
        assertEquals(SslMode.VERIFY_CA, options.sslMode());
        assertEquals(Duration.ofMillis(500), options.connectTimeout());
        assertTrue(options.useAffectedRows());

        var minimal = MySqlOptions.parse("mysql://[::1]", "root", "x");
        assertEquals("::1:3306", minimal.toString());
        assertEquals("", minimal.database());
        assertEquals("root", minimal.username());
        assertNull(minimal.sslMode());
        assertFalse(minimal.allowPublicKeyRetrieval());
    }

    @ParameterizedTest
    @ValueSource(strings = {"h/d?useSSL=false", "h/d?sslMode=OFF", "h:x/d", "h:99999/d", "u:secret@h/d", "a,b/d",
        "h/d?allowPublicKeyRetrieval=1", "h/%zz", "h/d?socketTimeout=0", "h/d?flag"})
    void rejectsInvalidUrls(String url) {
        var e = assertThrows(IllegalArgumentException.class,
                () -> MySqlOptions.parse("jdbc:mysql://" + url, null, null));
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }
}
