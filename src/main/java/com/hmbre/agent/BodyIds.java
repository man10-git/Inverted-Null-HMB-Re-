package com.hmbre.agent;

import java.util.UUID;

/**
 * The UUIDs of the bodies the ledger makes. Each holds the number of its record and a counter, so that
 * a saved copy can be told by its UUID alone; but nobody else can see that two of them belong together,
 * or that they are anything but an ordinary random UUID. One that is noted down leads to no other.
 */
public final class BodyIds {

    private static final long HALF = (1L << 61) - 1L;
    private static final long[] KEYS = {0x6A09E667F3BCC908L, 0xBB67AE8584CAA73BL, 0x3C6EF372FE94F82BL,
            0xA54FF53A5F1D36F1L, 0x510E527FADE682D1L, 0x9B05688C2B3E6C1FL};
    private static final int COUNTER = 40;

    private BodyIds() {}

    /** The record's number in the one half, with the upper part of the counter; the rest in the other. */
    public static UUID make(long record, long counter) {
        long a = record & 0xFFFFFFFFL;
        long b = counter & (1L << COUNTER) - 1L;
        for (long key : KEYS) {
            long c = a ^ mix(b ^ key) & HALF;
            a = b;
            b = c;
        }
        // 122 free bits; the others say "version 4", as in every random one
        long hi = a >>> 13 << 16 | 0x4000L | a >>> 1 & 0xFFFL;
        long lo = 0x8000000000000000L | (a & 1L) << 61 | b;
        return new UUID(hi, lo);
    }

    /** The number of the record, or 0 when the UUID is none of these. */
    public static long record(UUID id) {
        if (id == null) {
            return 0L;
        }
        long hi = id.getMostSignificantBits();
        long lo = id.getLeastSignificantBits();
        if ((hi & 0xFFFFFFFF00000000L) == 0x484D425200000000L && lo < 0L) {
            return hi & 0xFFFFFFFFL; // from older saves
        }
        if ((hi & 0xF000L) != 0x4000L || lo >>> 62 != 2L) {
            return 0L;
        }
        long a = hi >>> 16 << 13 | (hi & 0xFFFL) << 1 | lo >>> 61 & 1L;
        long b = lo & HALF;
        for (int i = KEYS.length - 1; i >= 0; i--) {
            long c = b;
            b = a;
            a = c ^ mix(b ^ KEYS[i]) & HALF;
        }
        return a >>> 32 == 0L && b >>> COUNTER == 0L ? a : 0L;
    }

    private static long mix(long x) {
        x = (x ^ x >>> 30) * 0xBF58476D1CE4E5B9L;
        x = (x ^ x >>> 27) * 0x94D049BB133111EBL;
        return x ^ x >>> 31;
    }
}
