package com.hmbre.nullboss.force;

/**
 * Force attacks: the Null's answer to an illegitimate removal (anything but Bane of Null).
 *
 * <p>Only the kind and its start tick are synced; the presentation
 * ({@code client/NullForceFx}) and the gameplay ({@link NullForceEffects}) both key off this
 * timeline and never off each other, so either side can be replaced on its own.</p>
 *
 * <p>{@code strike} is the tick (since the start) at which the attack lands on the region that
 * was fixed when the attack began.</p>
 */
public enum NullForce {
    NONE(0, 0),
    /** The whole space is shut down and rebuilt: freeze, white grid, coordinate lines, void. */
    WORLD_TERMINATION(170, 130),
    /** Quiet erasure: colour drains, the space vanishes from the far side inwards. */
    ZERO_DIMENSION(220, 180),
    /** Giant system messages, wireframe, the space is rewritten. */
    SYSTEM_OVERRIDE(220, 170),
    /** The horizon flares, the sky flips, the grid folds, the whole space inverts once. */
    INVERTED_HORIZON(200, 160);

    public final int duration;
    public final int strike;

    NullForce(int duration, int strike) {
        this.duration = duration;
        this.strike = strike;
    }

    public static NullForce byId(int id) {
        NullForce[] v = values();
        return id >= 0 && id < v.length ? v[id] : NONE;
    }

    // ---- shared timeline marks (ticks since start) --------------------------------------

    /** WORLD TERMINATION: grid turns white / animation freezes / lines appear / converge / B&W / void. */
    public static final int WT_WHITE = 8;
    public static final int WT_FREEZE = 22;
    public static final int WT_LINES = 34;
    public static final int WT_CONVERGE = 74;
    public static final int WT_BW = 108;
    public static final int WT_VOID = 113;

    /** ZERO DIMENSION: colour loss ends / erasure runs from far to near / only lines remain. */
    public static final int ZD_DRAIN = 60;
    public static final int ZD_ERASE0 = 30;
    public static final int ZD_ERASE1 = 135;

    /** SYSTEM OVERRIDE: one message line every LINE ticks, rewrite bar, wireframe. */
    public static final int SO_LINE = 16;
    public static final int SO_REWRITE = 100;
    public static final int SO_WIRE = 150;

    /** INVERTED HORIZON: horizon flare / distortion / sky flip / fold / inversion. */
    public static final int IH_GLOW = 45;
    public static final int IH_WARP0 = 25;
    public static final int IH_FLIP0 = 60;
    public static final int IH_FLIP1 = 110;
    public static final int IH_FOLD0 = 80;
    public static final int IH_INVERT = 148;
}
