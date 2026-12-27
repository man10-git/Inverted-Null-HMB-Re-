package com.hmbre.nullboss;

/**
 * Easing helpers shared by server timing and client visuals.
 * Rule of thumb for this boss: expansions ease OUT, contractions ease IN.
 */
public final class NullEase {
    private NullEase() {}

    public static float clamp01(float x) {
        return x < 0.0F ? 0.0F : (x > 1.0F ? 1.0F : x);
    }

    public static float outCubic(float x) {
        x = clamp01(x);
        float u = 1.0F - x;
        return 1.0F - u * u * u;
    }

    public static float inCubic(float x) {
        x = clamp01(x);
        return x * x * x;
    }

    public static float outExpo(float x) {
        x = clamp01(x);
        return x >= 1.0F ? 1.0F : 1.0F - (float) Math.pow(2.0, -10.0 * x);
    }

    public static float outBack(float x) {
        x = clamp01(x);
        float c1 = 1.70158F;
        float c3 = c1 + 1.0F;
        float u = x - 1.0F;
        return 1.0F + c3 * u * u * u + c1 * u * u;
    }

    public static float inOutCubic(float x) {
        x = clamp01(x);
        return x < 0.5F ? 4.0F * x * x * x : 1.0F - (float) Math.pow(-2.0 * x + 2.0, 3.0) / 2.0F;
    }

    /** Normalised position of x in [a, b], clamped. */
    public static float span(float a, float b, float x) {
        return clamp01((x - a) / (b - a));
    }

    public static float smooth(float a, float b, float x) {
        float t = span(a, b, x);
        return t * t * (3.0F - 2.0F * t);
    }
}
