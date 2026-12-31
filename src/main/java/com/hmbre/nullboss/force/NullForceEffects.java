package com.hmbre.nullboss.force;

import com.hmbre.HmbRe;
import com.hmbre.item.EraseMode;
import com.hmbre.item.OverrideSword;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Gameplay of the force attacks, one {@link ForceEffect} per kind. This is the only place that
 * decides what a force attack does to its targets: change or {@link #register} an effect
 * without touching the timeline, the presentation or the Null.
 *
 * <p>Everyone but the players is deleted the way the OVERRIDE sword does it with its thorough search
 * ({@link #overwrite}), also bosses that have no body; the effects below are for the players.</p>
 *
 * <p>The defaults hit with {@code hmbre:null_force}, a damage type that bypasses invulnerability,
 * armour, effects, resistance and enchantments (data/hmbre/damage_type). A hit that something
 * still cancels is written into the health directly.</p>
 */
public final class NullForceEffects {

    public static final ResourceKey<DamageType> DAMAGE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation(HmbRe.MODID, "null_force"));

    /** Region the attack covers around the Null's origin (blocks, horizontal; full height). */
    public static final double RADIUS = 192.0D;

    private static final long EFFECTS_AT =
            com.hmbre.agent.Vault.Cell.<Map<NullForce, ForceEffect>>lay(new EnumMap<>(NullForce.class));

    private static com.hmbre.agent.Vault.Cell<Map<NullForce, ForceEffect>> EFFECTS() {
        return new com.hmbre.agent.Vault.Cell<>(EFFECTS_AT);
    }

    static {
        // the space ends: lethal for anyone in it
        register(NullForce.WORLD_TERMINATION, ctx -> ctx.targets().forEach(t -> erase(ctx, t, 1.0F)));
        // erased dimension: heavy loss, the eyes take a while to come back
        register(NullForce.ZERO_DIMENSION, ctx -> ctx.targets().forEach(t -> {
            erase(ctx, t, 0.8F);
            t.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 120, 0));
        }));
        // the world state is rewritten: every benefit the target carried is gone
        register(NullForce.SYSTEM_OVERRIDE, ctx -> ctx.targets().forEach(t -> {
            for (MobEffectInstance inst : new ArrayList<>(t.getActiveEffects())) {
                if (inst.getEffect().getCategory() == MobEffectCategory.BENEFICIAL) {
                    t.removeEffect(inst.getEffect());
                }
            }
            t.setAbsorptionAmount(0.0F);
            erase(ctx, t, 0.6F);
        }));
        // up and down change places: thrown upwards
        register(NullForce.INVERTED_HORIZON, ctx -> ctx.targets().forEach(t -> {
            erase(ctx, t, 0.7F);
            t.setDeltaMovement(t.getDeltaMovement().multiply(0.2, 0.0, 0.2).add(0, 1.1, 0));
            t.hurtMarked = true;
        }));
    }

    private NullForceEffects() {}

    /** Replaces the gameplay of one force attack. */
    public static void register(NullForce kind, ForceEffect effect) {
        EFFECTS().get().put(kind, effect);
    }

    public static void apply(ForceEffect.Context ctx) {
        overwrite(ctx); // first: what a player drops when it dies now is not to be deleted
        ForceEffect e = EFFECTS().get().get(ctx.kind());
        if (e != null) {
            List<LivingEntity> players = new ArrayList<>(ctx.targets());
            players.removeIf(t -> !(t instanceof Player));
            e.apply(new ForceEffect.Context(ctx.level(), ctx.source(), ctx.kind(), ctx.center(), ctx.radius(),
                    players, ctx.methods()));
        }
    }

    /**
     * The end of an OVERRIDE sequence, with the Nulls left out by the sweep itself. Things of the game
     * that are not alive (dropped items, frames, boats) are nobody's weapon and stay.
     */
    private static void overwrite(ForceEffect.Context ctx) {
        try {
            OverrideSword.sweep(ctx.level(), ctx.source().position(), null, EraseMode.DEEP, new HashSet<>(),
                    t -> t instanceof LivingEntity || !t.getClass().getName().startsWith("net.minecraft."));
        } catch (Throwable t) {
        }
    }

    /** Picks the answer for the n-th force attack (0 = first) in the given phase. */
    public static NullForce choose(int answered, int phase) {
        if (answered == 0) {
            // the first answer names what was detected
            return NullForce.SYSTEM_OVERRIDE;
        }
        if (answered == 1) {
            // white first form / black final form: the quiet erasure
            return phase == 0 || phase >= 4 ? NullForce.ZERO_DIMENSION : NullForce.INVERTED_HORIZON;
        }
        if (answered == 2) {
            return phase == 0 || phase >= 4 ? NullForce.INVERTED_HORIZON : NullForce.ZERO_DIMENSION;
        }
        return NullForce.WORLD_TERMINATION;
    }

    // ---- helpers for effects -------------------------------------------------------------

    public static DamageSource source(ForceEffect.Context ctx) {
        return new DamageSource(ctx.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(DAMAGE), ctx.source());
    }

    /**
     * Takes {@code fraction} of the target's max health. Goes through {@code hurt} first; if
     * something cancels it, the health is written directly (and death is run if it hits 0).
     */
    public static void erase(ForceEffect.Context ctx, LivingEntity t, float fraction) {
        if (!t.isAlive()) {
            return;
        }
        ctx.source().noteStruck(t, false, t.getHealth());
        if (ctx.source().getPhase() >= 1 && com.hmbre.nullboss.NullEnchantments.protection(t) == 0) {
            com.hmbre.nullboss.NullWrath.strike(ctx.source(), t, 16.0F);
            return;
        }
        DamageSource src = source(ctx);
        float amount = t.getMaxHealth() * fraction;
        float before = t.getHealth();
        t.invulnerableTime = 0;
        t.hurt(src, amount);
        if (t.isAlive() && t.getHealth() > before - amount * 0.5F) {
            float left = Math.max(0.0F, before - amount);
            t.setHealth(left);
            if (left <= 0.0F && !t.isRemoved()) {
                t.die(src);
            }
        }
    }

    /** Living bodies in the region of a force attack centred on {@code center}. */
    public static boolean inRegion(Vec3 center, LivingEntity t) {
        double dx = t.getX() - center.x;
        double dz = t.getZ() - center.z;
        return dx * dx + dz * dz <= RADIUS * RADIUS;
    }
}
