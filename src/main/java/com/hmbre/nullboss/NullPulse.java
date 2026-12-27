package com.hmbre.nullboss;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * State of health of one Null, kept outside its body: a body whose fields are emptied, or that is
 * replaced, does not take it along. Keyed by the ledger record.
 */
final class NullPulse {

    private static final Map<Long, NullPulse> ALL = new ConcurrentHashMap<>();

    final NullAutopilot pilot;
    /** What was done to it and what it owes in return. */
    final com.hmbre.nullboss.force.NullForceController.Memory force =
            new com.hmbre.nullboss.force.NullForceController.Memory();
    final NullGrudge grudge = new NullGrudge();
    /** The autopilot has the body: the brain does not work, or the body was not ticked. */
    boolean standIn;
    /** Only the legs: the brain works, but what it decides does not move the body. */
    boolean limp;
    /** Ticks in a row without a working brain, and without a step although it wanted one. */
    int failures;
    int stalled;
    /** The body was given up by the Null itself; its successor does not call that an attack. */
    boolean ownReplacement;
    /** Ticks bridged so far, brain stops and leg stops (diagnostics and tests). */
    int bridged;
    int stops;
    int limps;

    NullPulse(long seed) {
        this.pilot = new NullAutopilot(seed);
    }

    static NullPulse of(long record) {
        return ALL.computeIfAbsent(record, NullPulse::new);
    }

    /** Forgets the Nulls that have ended. */
    static void prune(java.util.function.LongPredicate recorded) {
        ALL.keySet().removeIf(id -> !recorded.test(id));
    }
}
