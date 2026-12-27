package com.hmbre.nullboss.force;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ledger of illegitimate removal attempts against one Null (server side).
 *
 * <p>Only operations that can have no other purpose than deleting the Null outside of Bane of
 * Null are recorded (kill / remove / discard / setHealth / die / health written behind its back
 * / damage that bypasses invulnerability). Damage counts once no weapon of the game could deal it.</p>
 *
 * <p>The stronger the logic of an attempt, the fewer of them are put up with: taking the body
 * away or writing its death is answered at once.</p>
 */
public final class NullViolations {

    /** Weight of the attempts within {@link #WINDOW} ticks that makes the Null answer. */
    public static final int THRESHOLD = 3;
    public static final int WINDOW = 600;
    /** One operation usually arrives through several overrides at once (kill -> remove...). */
    private static final int MERGE = 3;
    /** Different names kept for the display. */
    private static final int METHODS = 32;

    private final Deque<long[]> times = new ArrayDeque<>();
    private final Map<String, Integer> methods = new LinkedHashMap<>();
    private int answered;

    /**
     * Records an attempt; true when the threshold is reached. Something that goes on every tick is
     * one attempt every {@link #MERGE} ticks.
     *
     * @param weight 1 (absurd damage) up to {@link #THRESHOLD} (enough on its own)
     */
    public synchronized boolean record(long now, String method, int weight) {
        long[] last = this.times.peekLast();
        if (last == null || now - last[0] >= MERGE || now < last[0]) {
            this.times.addLast(new long[]{now, weight});
        } else {
            last[1] = Math.max(last[1], weight);
        }
        if (this.methods.containsKey(method) || this.methods.size() < METHODS) {
            this.methods.merge(method, 1, Integer::sum);
        }
        while (!this.times.isEmpty() && now - this.times.peekFirst()[0] > WINDOW) {
            this.times.pollFirst();
        }
        long sum = 0;
        for (long[] t : this.times) {
            sum += t[1];
        }
        return sum >= THRESHOLD;
    }

    /** The answer was given: start counting again. */
    public synchronized void consume() {
        this.times.clear();
        this.answered++;
    }

    /** Distinct methods seen so far with their counts, e.g. "Entity.kill() x3". */
    public synchronized List<String> methods() {
        List<String> out = new ArrayList<>();
        this.methods.forEach((m, n) -> out.add(n > 1 ? m + " x" + n : m));
        return out;
    }

    /** How many force attacks were already given. */
    public int answered() {
        return this.answered;
    }
}
