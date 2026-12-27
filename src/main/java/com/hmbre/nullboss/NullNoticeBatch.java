package com.hmbre.nullboss;

import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Coalesces the Null's interference notices on the server. The first notice of a kind (and
 * method text) goes out at once; everything of the same kind within {@link #WINDOW} ticks is
 * only counted and leaves as ONE notice carrying the count. A spammed attack therefore costs
 * one packet and one analysis display per window instead of one per hit.
 */
final class NullNoticeBatch {

    /** Ticks between two notices of the same kind. */
    static final int WINDOW = 6;

    interface Sink {
        void send(byte kind, int count, float value, Vec3 v, String text);
    }

    private static final class Batch {
        byte kind;
        String text;
        int count;
        float value;
        Vec3 v = Vec3.ZERO;
        int last = Integer.MIN_VALUE / 2;
    }

    private final Map<String, Batch> batches = new HashMap<>();

    void post(int now, byte kind, float value, Vec3 v, String text, Sink sink) {
        String key = kind + "|" + text;
        Batch b = this.batches.get(key);
        if (b == null) {
            b = new Batch();
            b.kind = kind;
            b.text = text;
            this.batches.put(key, b);
        }
        if (b.count == 0 && now - b.last >= WINDOW) {
            b.last = now;
            sink.send(kind, 1, value, v, text);
            return;
        }
        b.count++;
        b.value += value;
        b.v = v;
    }

    /** Sends what was held back once its window has passed (call every server tick). */
    void flush(int now, Sink sink) {
        if (this.batches.isEmpty()) {
            return;
        }
        for (Iterator<Batch> it = this.batches.values().iterator(); it.hasNext(); ) {
            Batch b = it.next();
            if (b.count > 0 && now - b.last >= WINDOW) {
                sink.send(b.kind, b.count, b.value, b.v, b.text);
                b.last = now;
                b.count = 0;
                b.value = 0.0F;
            } else if (b.count == 0 && now - b.last > 200) {
                it.remove();
            }
        }
    }
}
