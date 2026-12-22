package dev.todaka.summarloom.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ByteReaderTest {

    private static ByteReader reader(String input) {
        // A tiny buffer, so that lines always span several reads
        return new ByteReader(new ByteArrayInputStream(input.getBytes(StandardCharsets.ISO_8859_1))::read, 3);
    }

    @Test
    void readsLinesAcrossBufferBoundaries() throws Exception {
        var reader = reader("hello world\r\n\r\nrest");
        assertEquals("hello world", reader.readLine(100));
        assertEquals("", reader.readLine(100));
        byte[] rest = new byte[10];
        assertEquals('r', reader.read());
        int count = reader.read(rest, 0, 10);
        assertTrue(count > 0);
    }

    @Test
    void limitIncludesTheTerminator() throws Exception {
        assertEquals("abc", reader("abc\r\n").readLine(5));
        assertThrows(ByteReader.LimitExceededException.class, () -> reader("abc\r\n").readLine(4));
        assertThrows(ByteReader.LimitExceededException.class, () -> reader("a".repeat(1000)).readLine(10));
    }

    @Test
    void rejectsBareLineBreaks() {
        assertThrows(ByteReader.MalformedLineException.class, () -> reader("a\nb\r\n").readLine(100));
        assertThrows(ByteReader.MalformedLineException.class, () -> reader("a\rb\r\n").readLine(100));
    }

    @Test
    void distinguishesEndOfStreamFromATruncatedLine() throws Exception {
        assertNull(reader("").readLine(100));
        assertThrows(EOFException.class, () -> reader("abc").readLine(100));
    }
}
