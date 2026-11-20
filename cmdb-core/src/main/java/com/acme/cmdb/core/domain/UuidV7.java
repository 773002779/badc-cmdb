package com.acme.cmdb.core.domain;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Application-generated UUIDv7 (RFC 9562): 48-bit big-endian Unix timestamp in
 * milliseconds, 4-bit version, 12 random bits, 2-bit variant and 62 random
 * bits. Time-ordered ids keep the primary-key index and {@code updated_at}
 * scans in insertion order, as required by the database design ("应用生成
 * UUIDv7，便于排序").
 */
public final class UuidV7 {

    private UuidV7() {
    }

    public static UUID generate() {
        return generate(System.currentTimeMillis());
    }

    static UUID generate(long timestampMillis) {
        long randA = ThreadLocalRandom.current().nextLong() & 0x0FFFL;
        long randB = ThreadLocalRandom.current().nextLong();
        long msb = ((timestampMillis & 0xFFFF_FFFF_FFFFL) << 16) | 0x7000L | randA;
        long lsb = (randB & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }
}