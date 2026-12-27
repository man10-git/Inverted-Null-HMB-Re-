package com.hmbre.firewall;

/** Shared blocks-per-tick thresholds for FIREWALL motion and trail rules. */
public final class FirewallMotionRules {
    public static final float ORBIT_LIMIT = 0.005F;
    public static final float TRAIL_LIMIT = 0.90F;
    public static final float STATIONARY_LIMIT = 0.005F;

    public static boolean shouldOrbit(float speed) {
        return speed < ORBIT_LIMIT;
    }

    public static boolean shouldTrail(float speed) {
        return speed >= TRAIL_LIMIT;
    }

    public static float organicScale(float speed) {
        return speed < STATIONARY_LIMIT ? 0.12F : 1.0F;
    }

    private FirewallMotionRules() {}
}
