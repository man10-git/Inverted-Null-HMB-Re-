package com.hmbre.nullboss;

import java.util.Random;

/**
 * Inverted Null attacks. {@code windup} is scaled by the phase multiplier at start time and
 * synced, {@code active} is fixed. Client VFX and server logic both key off the same timeline;
 * every random layout below is generated from the synced attack start time so both sides agree.
 */
public enum NullAttack {
    NONE(0, 0, 0, 0),
    MELEE(0, 7, 6, 18),
    GLITCH_BURST(0, 16, 12, 50),
    BINARY_BEAM(1, 46, 30, 90),
    DATA_PRISON(2, 26, 54, 110),
    WORLD_CORRUPTION(3, 30, 64, 130),
    DIMENSIONAL_GRID(3, 40, 40, 150),
    NULL_FIELD(4, 30, 96, 170),
    // ---- added (ordinals appended so existing ids stay stable)
    DATA_SPIKE(1, 18, 24, 60),
    BINARY_ORBIT(2, 40, 16, 100),
    DATA_RAIN(2, 34, 66, 170),
    REALITY_OVERWRITE(4, 44, 74, 320);

    public final int minPhase;
    public final int windup;
    public final int active;
    public final int cooldown;

    NullAttack(int minPhase, int windup, int active, int cooldown) {
        this.minPhase = minPhase;
        this.windup = windup;
        this.active = active;
        this.cooldown = cooldown;
    }

    public static NullAttack byId(int id) {
        NullAttack[] v = values();
        return id >= 0 && id < v.length ? v[id] : NONE;
    }

    /** Windup multiplier per phase: "予備動作の短縮". */
    public static float windupScale(int phase) {
        return switch (phase) {
            case 0 -> 1.0F;
            case 1 -> 0.9F;
            case 2 -> 0.8F;
            case 3 -> 0.68F;
            default -> 0.55F;
        };
    }

    // ---- DIMENSIONAL GRID layout ----

    public static final int GRID_N = 9;
    public static final float GRID_CELL = 6.0F;
    public static final int GRID_WAVES = 3;
    public static final int GRID_WAVE_GAP = 12;

    /** Bit set of the cells (index = z * GRID_N + x) that collapse in the given wave. */
    public static long[] gridWave(int seed, int wave) {
        long[] bits = new long[2];
        Random r = new Random(seed * 31L + wave * 7919L + 12345L);
        for (int i = 0; i < GRID_N * GRID_N; i++) {
            if (r.nextFloat() < 0.34F) {
                bits[i >> 6] |= 1L << (i & 63);
            }
        }
        return bits;
    }

    public static boolean gridHas(long[] bits, int cell) {
        return (bits[cell >> 6] & (1L << (cell & 63))) != 0;
    }

    // ---- DATA SPIKE layout ----

    public static final int SPIKES = 6;
    /** Rise / hold / break-up durations of one spike (ticks). */
    public static final int SPIKE_RISE = 3;
    public static final int SPIKE_HOLD = 4;
    public static final int SPIKE_BREAK = 9;

    /**
     * Spike k: {dx, dz, delay, heightScale}. Spike 0 is exactly under the target, the others
     * scatter irregularly around it.
     */
    public static float[][] spikeLayout(int seed) {
        Random r = new Random(seed * 131L + 77L);
        float[][] out = new float[SPIKES][4];
        out[0] = new float[]{0.0F, 0.0F, 0.0F, 1.0F};
        for (int k = 1; k < SPIKES; k++) {
            double a = r.nextDouble() * Math.PI * 2.0;
            double rad = 1.3 + r.nextDouble() * 1.9;
            out[k][0] = (float) (Math.cos(a) * rad);
            out[k][1] = (float) (Math.sin(a) * rad);
            out[k][2] = 1 + r.nextInt(6);
            out[k][3] = 0.55F + r.nextFloat() * 0.45F;
        }
        return out;
    }

    // ---- BINARY ORBIT ----

    /** Ticks the orbs need from their orbit to the locked point. */
    public static final int ORBIT_TRAVEL = 7;

    // ---- DATA RAIN ----

    public static final int RAIN_STRIKES = 14;
    public static final int RAIN_GAP = 4;
    /** Warning time between the marker appearing and the pillar landing. */
    public static final int RAIN_WARN = 12;
    public static final float RAIN_RADIUS = 2.2F;

    // ---- REALITY OVERWRITE ----

    public static final int OW_REGIONS = 4;
    /** Shift starts at windup + OW_SHIFT and lasts OW_SHIFT_LEN ticks. */
    public static final int OW_SHIFT = 6;
    public static final int OW_SHIFT_LEN = 12;
    /** Collapse starts this many ticks before the attack ends. */
    public static final int OW_COLLAPSE = 20;
    public static final int OW_COLLAPSE_LEN = 12;

    /**
     * Irregular rectangular regions relative to the attack center:
     * {cx, cz, halfW, halfD, shiftX, shiftZ, quarterTurns}.
     */
    public static float[][] overwriteRegions(int seed) {
        Random r = new Random(seed * 2654435761L + 99L);
        float[][] out = new float[OW_REGIONS][7];
        for (int i = 0; i < OW_REGIONS; i++) {
            double a = r.nextDouble() * Math.PI * 2.0;
            double d = i == 0 ? 2.0 + r.nextDouble() * 3.0 : 5.0 + r.nextDouble() * 16.0;
            out[i][0] = (float) (Math.cos(a) * d);
            out[i][1] = (float) (Math.sin(a) * d);
            out[i][2] = 1.5F + r.nextFloat() * 4.5F;
            out[i][3] = 1.5F + r.nextFloat() * 4.5F;
            float sx;
            float sz;
            do {
                sx = (r.nextFloat() - 0.5F) * 16.0F;
                sz = (r.nextFloat() - 0.5F) * 16.0F;
            } while (sx * sx + sz * sz < 12.0F);
            out[i][4] = sx;
            out[i][5] = sz;
            out[i][6] = r.nextInt(4);
        }
        return out;
    }
}
