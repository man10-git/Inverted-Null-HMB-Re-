package com.hmbre.firewall;

/** Allocation-free easing functions with progress clamped to [0, 1]. */
public final class FirewallEase {

    private static final float BACK_C1 = 1.70158F;
    private static final float BACK_C3 = BACK_C1 + 1.0F;

    public static float easeOutCubic(float t) {
        t = clamp01(t);
        float remaining = 1.0F - t;
        return 1.0F - remaining * remaining * remaining;
    }

    public static float easeInOutCubic(float t) {
        t = clamp01(t);
        if (t < 0.5F) {
            return 4.0F * t * t * t;
        }
        float remaining = -2.0F * t + 2.0F;
        return 1.0F - remaining * remaining * remaining / 2.0F;
    }

    public static float easeOutBack(float t) {
        t = clamp01(t);
        float remaining = t - 1.0F;
        return 1.0F + BACK_C3 * remaining * remaining * remaining
                + BACK_C1 * remaining * remaining;
    }

    public static float easeOutExpo(float t) {
        t = clamp01(t);
        if (t == 0.0F || t == 1.0F) {
            return t;
        }
        return 1.0F - (float) Math.pow(2.0D, -10.0D * t);
    }

    public static float smoothStep(float t) {
        t = clamp01(t);
        return t * t * (3.0F - 2.0F * t);
    }

    private static float clamp01(float t) {
        if (t <= 0.0F) return 0.0F;
        if (t >= 1.0F) return 1.0F;
        return t;
    }

    private FirewallEase() {}
}
