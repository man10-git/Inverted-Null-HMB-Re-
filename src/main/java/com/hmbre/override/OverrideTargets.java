package com.hmbre.override;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** What the space of the OVERRIDE sword takes in. */
public final class OverrideTargets {

    /** Same selection as the client: living non-players inside the radius, nearest first. */
    public static List<LivingEntity> select(net.minecraft.world.level.Level level, Vec3 origin, double radius) {
        List<LivingEntity> list = level.getEntitiesOfClass(LivingEntity.class,
                new AABB(origin, origin).inflate(radius),
                e -> !(e instanceof Player) && e.isAlive() && e.position().distanceTo(origin) <= radius);
        // nearest first, a Null always last (it is the one that resists)
        list.sort(Comparator.<LivingEntity>comparingInt(e -> isNull(e) ? 1 : 0)
                .thenComparingDouble(e -> e.position().distanceToSqr(origin)));
        if (list.size() > OverrideTimeline.MAX_TARGETS) {
            List<LivingEntity> nulls = new ArrayList<>();
            List<LivingEntity> others = new ArrayList<>();
            for (LivingEntity e : list) {
                (isNull(e) ? nulls : others).add(e);
            }
            int keep = Math.max(0, OverrideTimeline.MAX_TARGETS - nulls.size());
            list = new ArrayList<>(others.subList(0, Math.min(keep, others.size())));
            list.addAll(nulls);
        }
        return list;
    }

    public static boolean isNull(Entity e) {
        return e instanceof com.hmbre.nullboss.InvertedNullEntity;
    }

    private OverrideTargets() {}
}
