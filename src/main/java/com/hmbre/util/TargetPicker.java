package com.hmbre.util;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.function.Predicate;

/** Selector-free targeting: crosshair-ray or nearest. Bypasses command filtering. */
public final class TargetPicker {

    public static Entity pickFromRay(Player player, Iterable<Entity> candidates, double maxDist) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : candidates) {
            if (e == player) continue;
            Vec3 center = e.position().add(0, e.getBbHeight() * 0.5, 0);
            Vec3 toEntity = center.subtract(eye);
            double along = toEntity.dot(look);
            if (along < 0 || along > maxDist) continue;
            Vec3 closest = eye.add(look.scale(along));
            double off = closest.distanceTo(center);
            double allowed = Math.max(e.getBbWidth(), e.getBbHeight()) * 0.6 + 0.6;
            if (off > allowed) continue;
            double score = along + off * 2.0;
            if (score < bestScore) { bestScore = score; best = e; }
        }
        return best;
    }

    /**
     * Broad "what is the player looking at" pick, used when the strict ray test finds nothing.
     * Custom-render bosses draw their model away from the entity origin (or park the real body
     * far from the visible model), so a strict hitbox test reports hit=null and the erase falls
     * through to an unrelated nearest entity. This allows ~12 degrees of slack plus the body's
     * own size, and prefers on-axis candidates over merely close ones.
     */
    public static Entity pickAimedBroad(Player player, Iterable<Entity> candidates, double maxDist) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : candidates) {
            if (e == player) continue;
            Vec3 center = e.position().add(0, e.getBbHeight() * 0.5, 0);
            Vec3 toEntity = center.subtract(eye);
            double along = toEntity.dot(look);
            if (along < 0 || along > maxDist) continue;
            Vec3 closest = eye.add(look.scale(along));
            double off = closest.distanceTo(center);
            double allowed = Math.max(e.getBbWidth(), e.getBbHeight()) * 0.75 + 1.0 + along * 0.21;
            if (off > allowed) continue;
            double score = off * 4.0 + along * 0.05;
            if (score < bestScore) { bestScore = score; best = e; }
        }
        return best;
    }

    public static Entity pickNearest(Player player, Iterable<Entity> candidates,
                                     double radius, Predicate<Entity> filter) {
        Entity best = null;
        double bestDist = radius * radius;
        for (Entity e : candidates) {
            if (e == player || !filter.test(e)) continue;
            double d = e.distanceToSqr(player);
            if (d < bestDist) { bestDist = d; best = e; }
        }
        return best;
    }

    private TargetPicker() {}
}