package com.hmbre.nullboss;


/**
 * State of health of one Null, kept outside its body: a body whose fields are emptied, or that is
 * replaced, does not take it along. Keyed by the ledger record.
 */
final class NullPulse {

    private static final long ALL_AT = com.hmbre.verify.Shelf.lay();

    private static com.hmbre.verify.Shelf<Long, NullPulse> ALL() {
        return new com.hmbre.verify.Shelf<>(ALL_AT);
    }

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

    /** Ticks left without the ordinary tick of the game, for how long the last time, and whether it was just tried again. */
    int alone;
    int aloneFor;
    boolean wary;
    /** Its time at the last tick. */
    int lastNow;
    boolean timed;

    NullPulse(long seed) {
        this.pilot = new NullAutopilot(seed);
    }

    static NullPulse of(long record) {
        return ALL().computeIfAbsent(record, NullPulse::new);
    }

    /** Forgets the Nulls that have ended. */
    static void prune(java.util.function.LongPredicate recorded) {
        ALL().keySet().removeIf(id -> !recorded.test(id));
    }
}
