package com.hmbre.nullboss.force;

import com.hmbre.nullboss.InvertedNullEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * What a force attack does when it lands ({@link NullForce#strike}). Pure gameplay: the
 * presentation runs from the synced timeline on its own and never calls into this.
 * Register a replacement with {@link NullForceEffects#register}.
 */
@FunctionalInterface
public interface ForceEffect {

    void apply(Context ctx);

    /**
     * @param targets every living body in the region fixed when the attack began (plus anyone
     *                who was in it then and left), the Null itself excluded
     * @param methods the illegitimate operations that caused the attack
     */
    record Context(ServerLevel level, InvertedNullEntity source, NullForce kind, Vec3 center, double radius,
                   List<LivingEntity> targets, List<String> methods) {
    }
}
