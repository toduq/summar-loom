package dev.todaka.summarloom.mysql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MySqlErrorsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "1062 | Duplicate entry 'secret' for key 'user.email' | Duplicate entry '...' for key 'user.email'",
        "1062 | Duplicate entry 'a' for key 'secret' for key 'user.email' | Duplicate entry '...' for key 'user.email'",
        "1062 | Doppelter Eintrag 'secret' fuer Schluessel 'user.email' | Doppelter Eintrag '...'",
        "1366 | Incorrect integer value: 'se'cret' for column 'n' at row 1 | Incorrect integer value: '...' for column 'n' at row 1",
        "1292 | Truncated incorrect INTEGER value: 'secret' | Truncated incorrect INTEGER value: '...'",
        "1411 | Incorrect string value: 'secret' for function uuid_to_bin | Incorrect string value: '...' for function uuid_to_bin",
        "1690 | BIGINT value is out of range in '(9223372036854775807 + secret)' | BIGINT value is out of range in '...'",
        "1526 | Table has no partition for value secret | Table has no partition for the value",
        "1048 | Column 'name' cannot be null | Column 'name' cannot be null",
        "1146 | Table 'test.missing' doesn't exist | Table 'test.missing' doesn't exist",
    })
    void keepsValuesOutOfErrors(int code, String message, String expected) {
        assertEquals(expected + " (SQLSTATE HY000, error " + code + ")",
                MySqlErrors.translate(code, "HY000", message).getMessage());
    }
}
