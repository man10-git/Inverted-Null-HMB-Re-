package com.hmbre.client.firewall;

import com.hmbre.network.FirewallVisualPacket;
import org.joml.Vector3f;

/** One manually triggered visual effect. No damage or defense state is stored here. */
final class FirewallEffect {
    static final int MINI_PANEL_END_TICK = 44;
    static final int MINI_END_TICK = 64;
    static final int BARRIER_COLLAPSE_START_TICK = 100;
    static final int BARRIER_COLLAPSE_END_TICK = 112;
    static final int STRONG_END_TICK = 130;

    final FirewallVisualPacket.Type type;
    final long startTick;
    /** Towards the attack, in the space of the wearer's body; follows as they turn. See {@link #aim}. */
    final Vector3f direction;
    private final Vector3f worldDirection;
    /** False if nobody could tell where the attack came from. */
    final boolean known;
    final Vector3f[] fromPositions;
    final int selectedCore;
    private float struckAt = Float.NEGATIVE_INFINITY;

    /** @param worldDirection zero if unknown */
    FirewallEffect(FirewallVisualPacket.Type type, long startTick, Vector3f worldDirection, float bodyYaw,
                   Vector3f[] fromPositions, int selectedCore) {
        this.type = type;
        this.startTick = startTick;
        this.known = worldDirection.lengthSquared() > 1.0E-6F;
        this.worldDirection = new Vector3f(worldDirection);
        this.direction = new Vector3f(0.0F, 0.0F, 1.0F);
        this.aim(bodyYaw, 0.0F);
        this.fromPositions = fromPositions;
        this.selectedCore = selectedCore;
    }

    /** World to body space as the player model has it: y up, but left and right swapped. */
    static Vector3f toBody(Vector3f world, float bodyYaw) {
        Vector3f body = new Vector3f(world).rotateY((float) Math.toRadians(bodyYaw - 180.0F));
        body.x = -body.x;
        return body.normalize();
    }

    /** @param spin of the barrier, which the direction does not take part in */
    void aim(float bodyYaw, float spin) {
        if (this.known) {
            this.direction.set(toBody(this.worldDirection, bodyYaw)).rotateY(-spin);
        }
    }

    /** Hit again while the barrier stands. */
    void strike(float time) {
        this.struckAt = time;
    }

    /** Bright at the moment of another hit, soon 0. */
    float struck(float time) {
        float t = (time - this.struckAt) / 8.0F;
        return t < 0.0F || t >= 1.0F ? 0.0F : 0.7F * (1.0F - t);
    }

    float elapsed(float time) {
        return Math.max(0.0F, time - this.startTick);
    }

    boolean isExpired(float time) {
        float end = this.type == FirewallVisualPacket.Type.STRONGATTACK
                ? STRONG_END_TICK : MINI_END_TICK;
        return this.elapsed(time) >= end;
    }
}
