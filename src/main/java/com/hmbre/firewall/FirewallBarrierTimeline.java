package com.hmbre.firewall;

/** Shared timing for the strong FIREWALL's core travel, edge wiring and face filling. */
public final class FirewallBarrierTimeline {
    public static final float CORE_TRAVEL_TICKS = 6.0F;
    public static final float EDGE_START_TICK = 0.0F;
    public static final float FACE_START_TICK = 7.0F;

    private static final float EDGE_STAGGER_TICKS = 0.2F;
    private static final float EDGE_DURATION_TICKS = 1.2F;
    private static final float FACE_STAGGER_TICKS = 0.12F;
    private static final float FACE_DURATION_TICKS = 0.8F;

    public static float edgeProgress(int edgeIndex, float elapsedTicks) {
        float local = (elapsedTicks - EDGE_START_TICK - edgeIndex * EDGE_STAGGER_TICKS)
                / EDGE_DURATION_TICKS;
        return FirewallEase.easeOutCubic(local);
    }

    public static float faceProgress(int faceIndex, float elapsedTicks) {
        float local = (elapsedTicks - FACE_START_TICK - faceIndex * FACE_STAGGER_TICKS)
                / FACE_DURATION_TICKS;
        return FirewallEase.easeOutCubic(local);
    }

    public static float completionTick() {
        return FACE_START_TICK + (FirewallGeometry.faces().size() - 1) * FACE_STAGGER_TICKS
                + FACE_DURATION_TICKS;
    }

    private FirewallBarrierTimeline() {}
}
