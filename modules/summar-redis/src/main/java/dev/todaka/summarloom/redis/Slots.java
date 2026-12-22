package dev.todaka.summarloom.redis;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Which node of a cluster owns which slot. Single slots can be changed by any thread. */
final class Slots {

    static final int COUNT = 16384;

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int crc = i << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? crc << 1 ^ 0x1021 : crc << 1;
            }
            CRC_TABLE[i] = crc & 0xffff;
        }
    }

    private final AtomicReferenceArray<RedisNode> owners = new AtomicReferenceArray<>(COUNT);
    private final List<RedisNode> masters;

    Slots(Collection<RedisNode> masters) {
        this.masters = List.copyOf(Set.copyOf(masters));
    }

    /**
     * Returns the slot of a key. If it contains a text in braces, only this text counts, so that
     * related keys can be placed on the same node.
     */
    static int of(byte[] key) {
        int start = 0;
        int end = key.length;
        for (int i = 0; i < key.length; i++) {
            if (key[i] == '{') {
                for (int j = i + 1; j < key.length; j++) {
                    if (key[j] == '}') {
                        if (j > i + 1) {
                            start = i + 1;
                            end = j;
                        }
                        break;
                    }
                }
                break;
            }
        }
        int crc = 0;
        for (int i = start; i < end; i++) {
            crc = (crc << 8 ^ CRC_TABLE[(crc >>> 8 ^ key[i]) & 0xff]) & 0xffff;
        }
        return crc % COUNT;
    }

    void set(int slot, RedisNode owner) {
        owners.set(slot, owner);
    }

    /** Returns the owner of the slot. If it is not known, or the slot is negative, returns any node, which will know. */
    RedisNode owner(int slot) {
        RedisNode owner = slot < 0 ? null : owners.get(slot);
        return owner != null ? owner : masters.get(ThreadLocalRandom.current().nextInt(masters.size()));
    }

    /** Returns all nodes that own slots. */
    List<RedisNode> masters() {
        return masters;
    }
}
