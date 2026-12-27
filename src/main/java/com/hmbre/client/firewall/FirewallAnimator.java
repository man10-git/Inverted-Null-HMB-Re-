package com.hmbre.client.firewall;

import com.hmbre.firewall.FirewallBarrierTimeline;
import com.hmbre.firewall.FirewallEase;
import com.hmbre.firewall.FirewallGeometry;
import com.hmbre.network.FirewallVisualPacket;
import org.joml.Vector3f;

import java.util.UUID;

/** Absolute, tick-based FIREWALL poses. No per-frame accumulation or linear-only motion. */
final class FirewallAnimator {
    private static final float BARRIER_RADIUS = 1.45F;
    private static final float MINI_RADIUS = 1.35F;

    static int closestIdleCore(UUID playerId, Vector3f direction, float time) {
        int best = 0;
        float bestDot = -Float.MAX_VALUE;
        Vector3f probe = new Vector3f();
        for (int index = 0; index < FirewallAccessoryModel.SMALL_CORE_COUNT; index++) {
            idleBase(index, playerId, time, probe);
            if (probe.lengthSquared() < 1.0E-6F) continue;
            probe.normalize();
            float dot = probe.dot(direction);
            if (dot > bestDot) {
                bestDot = dot;
                best = index;
            }
        }
        return best;
    }

    static Vector3f corePosition(int index, UUID playerId, FirewallEffect effect,
                                 float time, Vector3f out) {
        idlePosition(index, playerId, time, out);
        float idleX = out.x;
        float idleY = out.y;
        float idleZ = out.z;
        if (effect == null || effect.isExpired(time)) return out;

        float elapsed = effect.elapsed(time);
        Vector3f from = effect.fromPositions[index];
        float targetX;
        float targetY;
        float targetZ;
        if (effect.type == FirewallVisualPacket.Type.MINIATTACK) {
            if (index != effect.selectedCore) return out;
            targetX = effect.direction.x * MINI_RADIUS;
            targetY = effect.direction.y * MINI_RADIUS;
            targetZ = effect.direction.z * MINI_RADIUS;
            if (elapsed < 8.0F) {
                float progress = FirewallEase.easeOutCubic(elapsed / 8.0F);
                return out.set(from.x + (targetX - from.x) * progress,
                        from.y + (targetY - from.y) * progress,
                        from.z + (targetZ - from.z) * progress);
            }
            if (elapsed < FirewallEffect.MINI_PANEL_END_TICK) {
                return out.set(targetX, targetY, targetZ);
            }
            float progress = FirewallEase.easeInOutCubic(
                    (elapsed - FirewallEffect.MINI_PANEL_END_TICK) / 20.0F);
            return out.set(targetX + (idleX - targetX) * progress,
                    targetY + (idleY - targetY) * progress,
                    targetZ + (idleZ - targetZ) * progress);
        }

        FirewallGeometry.Vertex vertex = FirewallGeometry.vertices().get(index);
        targetX = vertex.x() * BARRIER_RADIUS;
        targetY = vertex.y() * BARRIER_RADIUS;
        targetZ = vertex.z() * BARRIER_RADIUS;
        if (elapsed < FirewallBarrierTimeline.CORE_TRAVEL_TICKS) {
            float progress = FirewallEase.easeOutExpo(
                    elapsed / FirewallBarrierTimeline.CORE_TRAVEL_TICKS);
            return out.set(from.x + (targetX - from.x) * progress,
                    from.y + (targetY - from.y) * progress,
                    from.z + (targetZ - from.z) * progress);
        }
        if (elapsed < FirewallEffect.BARRIER_COLLAPSE_START_TICK) {
            return out.set(targetX, targetY, targetZ);
        }
        float progress = FirewallEase.easeInOutCubic(
                (elapsed - FirewallEffect.BARRIER_COLLAPSE_START_TICK) / 30.0F);
        return out.set(targetX + (idleX - targetX) * progress,
                targetY + (idleY - targetY) * progress,
                targetZ + (idleZ - targetZ) * progress);
    }

    static float barrierAlpha(FirewallEffect effect, float time) {
        if (effect == null || effect.type != FirewallVisualPacket.Type.STRONGATTACK) return 0.0F;
        float elapsed = effect.elapsed(time);
        if (elapsed < FirewallEffect.BARRIER_COLLAPSE_START_TICK) return 1.0F;
        if (elapsed >= FirewallEffect.BARRIER_COLLAPSE_END_TICK) return 0.0F;
        return 1.0F - FirewallEase.smoothStep(
                (elapsed - FirewallEffect.BARRIER_COLLAPSE_START_TICK)
                        / (FirewallEffect.BARRIER_COLLAPSE_END_TICK
                        - FirewallEffect.BARRIER_COLLAPSE_START_TICK));
    }

    static float barrierSpin(FirewallEffect effect, float time) {
        if (effect == null || effect.type != FirewallVisualPacket.Type.STRONGATTACK) return 0.0F;
        float elapsed = effect.elapsed(time) - FirewallBarrierTimeline.completionTick();
        if (elapsed <= 0.0F) return 0.0F;
        float activeTicks = Math.min(elapsed,
                FirewallEffect.BARRIER_COLLAPSE_START_TICK - FirewallBarrierTimeline.completionTick());
        float angle = activeTicks * 0.045F * FirewallEase.smoothStep(activeTicks / 12.0F);
        if (effect.elapsed(time) <= FirewallEffect.BARRIER_COLLAPSE_START_TICK) return angle;
        float collapse = (effect.elapsed(time) - FirewallEffect.BARRIER_COLLAPSE_START_TICK)
                / (FirewallEffect.BARRIER_COLLAPSE_END_TICK - FirewallEffect.BARRIER_COLLAPSE_START_TICK);
        return angle * (1.0F - FirewallEase.smoothStep(collapse));
    }

    static float barrierFlash(FirewallEffect effect, float time) {
        if (effect == null || effect.type != FirewallVisualPacket.Type.STRONGATTACK) return 0.0F;
        float struck = effect.struck(time);
        float elapsed = effect.elapsed(time) - FirewallBarrierTimeline.completionTick();
        if (elapsed < 0.0F || elapsed >= 6.0F) return struck;
        return Math.max(struck, 1.0F - elapsed / 6.0F);
    }

    static boolean localShieldVisible(FirewallEffect effect, float time) {
        return effect != null && effect.type == FirewallVisualPacket.Type.MINIATTACK
                && effect.elapsed(time) < FirewallEffect.MINI_PANEL_END_TICK;
    }

    static float localShieldScale(FirewallEffect effect, float time) {
        if (!localShieldVisible(effect, time)) return 0.0F;
        return Math.max(0.02F, 1.65F * FirewallEase.easeOutBack(effect.elapsed(time) / 8.0F));
    }

    static float localShieldAlpha(FirewallEffect effect, float time) {
        if (!localShieldVisible(effect, time)) return 0.0F;
        return 0.42F * FirewallEase.easeOutCubic(effect.elapsed(time) / 4.0F);
    }

    static float barrierRadius() {
        return BARRIER_RADIUS;
    }

    private static Vector3f idlePosition(int index, UUID playerId, float time, Vector3f out) {
        idleBase(index, playerId, time, out);
        float phase = (playerId.hashCode() & 255) * 0.013F + index * 0.71F;
        out.x += (float) Math.sin(time * 0.033F + phase) * 0.022F;
        out.y += (float) Math.sin(time * 0.051F + phase * 1.3F) * 0.038F;
        out.z += (float) Math.cos(time * 0.029F + phase) * 0.025F;
        return out;
    }

    private static void idleBase(int index, UUID playerId, float time, Vector3f out) {
        FirewallMotion.sample(playerId).anchorPosition(index, time, out);
    }

    private FirewallAnimator() {}
}
