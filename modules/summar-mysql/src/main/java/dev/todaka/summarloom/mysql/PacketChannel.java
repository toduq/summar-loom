package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.SocketConnection;
import dev.todaka.summarloom.mysql.PacketReader.MalformedPacketException;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;

/** Exchanges packets, each of which consists of a length, a sequence number, and a payload. */
final class PacketChannel {

    /** A payload of this size continues in the next packet. */
    static final int MAX_PART = 0xffffff;

    private static final int INITIAL_BUFFER = 64 * 1024;

    private final SocketConnection connection;
    private final int maxPayload;
    private int sequence;

    PacketChannel(SocketConnection connection, int maxPayload) {
        this.connection = connection;
        this.maxPayload = maxPayload;
    }

    /** Starts a new command, whose packets are numbered from 0. */
    void resetSequence() {
        sequence = 0;
    }

    void write(byte[] payload) throws IOException {
        int offset = 0;
        int length;
        do {
            length = Math.min(MAX_PART, payload.length - offset);
            byte[] packet = new byte[length + 4];
            packet[0] = (byte) length;
            packet[1] = (byte) (length >>> 8);
            packet[2] = (byte) (length >>> 16);
            packet[3] = (byte) sequence++;
            System.arraycopy(payload, offset, packet, 4, length);
            connection.output().write(packet, 0, packet.length);
            offset += length;
        } while (length == MAX_PART);
    }

    byte[] read() throws IOException {
        byte[] payload = readPart(new byte[0]);
        int length = payload.length;
        while (length > 0 && length % MAX_PART == 0) {
            byte[] extended = readPart(payload);
            if (extended.length == length) {
                break;
            }
            payload = extended;
            length = payload.length;
        }
        return payload;
    }

    /** Returns the previous bytes followed by those of the next packet. */
    private byte[] readPart(byte[] previous) throws IOException {
        var header = new PacketReader(readFully(new byte[0], 4));
        int length = (int) header.integer(3);
        if (header.integer(1) != (sequence++ & 0xff)) {
            throw new MalformedPacketException("Packets out of order");
        }
        if (length > maxPayload - previous.length) {
            throw new MalformedPacketException("A packet exceeds maxAllowedPacket, which is " + maxPayload + " bytes");
        }
        return readFully(previous, length);
    }

    private byte[] readFully(byte[] previous, int count) throws IOException {
        int end = previous.length + count;
        int position = previous.length;
        // Grows with the data that has really arrived, and not on the word of the server
        byte[] buffer = Arrays.copyOf(previous, position + Math.min(count, INITIAL_BUFFER));
        while (position < end) {
            if (position == buffer.length) {
                buffer = Arrays.copyOf(buffer, (int) Math.min(end, buffer.length * 2L));
            }
            int read = connection.reader().read(buffer, position, buffer.length - position);
            if (read < 0) {
                throw new EOFException("The server has closed the connection");
            }
            position += read;
        }
        return buffer;
    }
}
