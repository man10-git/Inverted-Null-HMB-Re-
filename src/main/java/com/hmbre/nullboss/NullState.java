package com.hmbre.nullboss;

/**
 * Lifecycle of the Inverted Null encounter. Durations are in ticks; -1 = open ended.
 */
public enum NullState {
    /** Ground cracks, eyes appear in the rift, hands grab the edge, Null crawls out. */
    EMERGE(200),
    /** Impact frame + radial burst + shockwave: the cyber space is deployed. */
    EXPAND(40),
    /** World is overwritten in four stages: cracks, distortion, sky, full glitch. */
    CORRUPT(260),
    /** Boss bar visible, full combat. */
    FIGHT(-1),
    /** Structural collapse and cyber space recession. */
    DYING(100);

    public final int duration;

    NullState(int duration) {
        this.duration = duration;
    }

    public static NullState byId(int id) {
        NullState[] v = values();
        return id >= 0 && id < v.length ? v[id] : FIGHT;
    }

    // ---- shared timeline constants (server + client must agree) ----

    /** EMERGE: crack network finished spreading. */
    public static final int EM_CRACK_END = 60;
    /** EMERGE: eyes appear in the dark. */
    public static final int EM_EYES = 62;
    /** EMERGE: hands grab the rift edge. */
    public static final int EM_HANDS = 92;
    /** EMERGE: crawl starts. */
    public static final int EM_CRAWL = 112;
    /** EMERGE: fully above ground. */
    public static final int EM_STAND = 168;

    /** CORRUPT stage boundaries. */
    public static final int CO_DISTORT = 60;
    public static final int CO_SKY = 120;
    /** Screen glitch builds up. */
    public static final int CO_GLITCH = 196;
    /** Shockwave: the floor is overwritten in one sweep, travelling with the wave front. */
    public static final int CO_REVEAL = 214;
    /** Reveal sweep length (ticks). */
    public static final int CO_REVEAL_LEN = 16;
    /** Fully converted. */
    public static final int CO_FULL = CO_REVEAL + CO_REVEAL_LEN;

    /** Reveal radius (blocks) at CORRUPT time t. Expansion: ease-out. */
    public static float revealRadius(float t) {
        if (t < CO_REVEAL) {
            return 0.0F;
        }
        return 480.0F * NullEase.outCubic((t - CO_REVEAL) / CO_REVEAL_LEN);
    }
}
