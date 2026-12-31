package com.hmbre.nullboss;

import com.hmbre.HmbRe;
import com.hmbre.defense.DefenseManager;
import com.hmbre.nullboss.force.NullForceEffects;
import com.hmbre.item.EraseMode;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What a hit of the Null does. The attacks only say how heavy they are ({@code weight}, 3 to 16
 * points); the phase and the victim's Null Protection decide the rest.
 *
 * <p>Without any Null Protection a phase is a way of killing, not a number: a heavy vanilla hit,
 * thousands of points, the damage of the kill command, the bare call of the death, and the erasure
 * by OVERRIDE. With it, every phase is an ordinary fight that gets harder ({@link #protectedFactor}).
 */
public final class NullWrath {

    /** Ways of attacking the Null, by the phase that answers them. */
    public static final int ABSURD_DAMAGE = 1;
    public static final int KILL = 2;
    public static final int DEATH_WRITTEN = 3;
    public static final int REMOVED = 4;

    /** Damage beyond anything the game's own weapons do. */
    public static final float ABSURD = 1000.0F;

    private static final ResourceKey<DamageType> PLAIN = type("null_attack");
    /** Goes through shields: vanilla equipment must not be an answer. */
    private static final ResourceKey<DamageType> HEAVY = type("null_heavy");
    /** Goes past the vanilla enchantments: only Null Protection counts against the Null. */
    private static final ResourceKey<DamageType> FAIR = type("null_fair");

    /** weight 9 -> 135: a wither (300) falls in three hits, a warden (500) in four. */
    private static final float PLAIN_FACTOR = 15.0F;
    /**
     * weight 3 -> 1500. Full netherite with Protection IV and Resistance IV lets 3.4 % through,
     * so even the weakest hit takes 50 points.
     */
    private static final float HEAVY_FACTOR = 500.0F;

    /** Share of the weight that is dealt in phase 2 with the given level on all four pieces. */
    private static final float[] BY_LEVEL = {6.0F, 2.7F, 1.6F, 0.8F};
    /** Late phases also attack far more often, so the single hit grows only a little there. */
    private static final float[] BY_PHASE = {0.75F, 0.875F, 1.0F, 1.05F, 1.1F};

    /** Players that were erased: whatever brings the same body back to life within this time fails. */
    private static final int HOLD_TICKS = 40;

    private record Erased(ServerLevel level, LivingEntity body, DamageSource source, int[] age) {}

    private static final long ERASED_AT = com.hmbre.agent.Vault.Cell.<List<Erased>>lay(new ArrayList<>());

    private static com.hmbre.agent.Vault.Cell<List<Erased>> ERASED() {
        return new com.hmbre.agent.Vault.Cell<>(ERASED_AT);
    }

    private static List<Erased> struck() {
        return ERASED().get();
    }

    private NullWrath() {}

    private static ResourceKey<DamageType> type(String name) {
        return ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation(HmbRe.MODID, name));
    }

    private static DamageSource source(InvertedNullEntity by, ResourceKey<DamageType> type) {
        return new DamageSource(by.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(type), by);
    }

    /**
     * Factor on the weight of an attack for a victim with this many levels of Null Protection in
     * total (16 = level IV everywhere). Between whole levels, and with pieces missing, it goes on
     * evenly in proportion.
     */
    public static float protectedFactor(int levels, int phase) {
        float full = levels / 4.0F - 1.0F; // 0 = level I everywhere
        int i = Mth.clamp(Mth.floor(full), 0, BY_LEVEL.length - 2);
        double step = BY_LEVEL[i + 1] / BY_LEVEL[i];
        return (float) (BY_LEVEL[i] * Math.pow(step, full - i)) * BY_PHASE[Mth.clamp(phase, 0, 4)];
    }

    /** One hit of an attack. */
    public static void strike(InvertedNullEntity by, LivingEntity victim, float weight) {
        if (!(by.level() instanceof ServerLevel level) || !victim.isAlive()) {
            return;
        }
        float before = victim.getHealth();
        strike(level, by, victim, weight);
        by.noteStruck(victim, by.getPhase() >= 2 && NullEnchantments.protection(victim) == 0, before);
    }

    private static void strike(ServerLevel level, InvertedNullEntity by, LivingEntity victim, float weight) {
        int phase = Mth.clamp(by.getPhase(), 0, 4);
        int levels = NullEnchantments.protection(victim);
        if (levels > 0) {
            victim.hurt(source(by, FAIR), weight * protectedFactor(levels, phase));
            return;
        }
        if (victim instanceof Player p) {
            if (p.getAbilities().invulnerable) {
                phase = Math.min(phase, 1); // creative: only ever hit when it was named as the target
            } else if (DefenseManager.isActive(p)) {
                phase = Math.min(phase, 2); // the FIREWALL is asked, not gone around
            }
        }
        switch (phase) {
            case 0 -> victim.hurt(source(by, PLAIN), weight * PLAIN_FACTOR);
            case 1 -> victim.hurt(source(by, HEAVY), weight * HEAVY_FACTOR);
            case 2 -> victim.hurt(source(by, NullForceEffects.DAMAGE), Float.MAX_VALUE);
            case 3 -> callDeath(victim, source(by, NullForceEffects.DAMAGE));
            default -> erase(level, victim, source(by, NullForceEffects.DAMAGE));
        }
    }

    /** Nothing is asked and nothing is calculated: the health is gone, the death is called. */
    private static void callDeath(LivingEntity victim, DamageSource source) {
        if (victim instanceof Player) {
            victim.getCombatTracker().recordDamage(source, victim.getHealth()); // only for the death message
        }
        victim.entityData.set(LivingEntity.DATA_HEALTH_ID, 0.0F);
        victim.die(source);
    }

    /**
     * The erasure of the OVERRIDE sword. Its ban on the whole kind is left out: the Null hits
     * whoever stands there, and a mod's animals must be able to come again.
     *
     * <p>A player cannot be taken out of the world like that without breaking the connection and
     * the save. It dies instead, whoever objects, and stays dead until it respawns.
     */
    private static void erase(ServerLevel level, LivingEntity victim, DamageSource source) {
        for (Erased e : struck()) {
            if (e.body == victim) {
                return;
            }
        }
        struck().add(new Erased(level, victim, source, new int[1]));
        if (victim instanceof Player) {
            holdDead(victim, source);
            return;
        }
        Set<Class<?>> noBan = new HashSet<>();
        noBan.add(victim.getClass());
        com.hmbre.item.OverrideSword.eraseBody(level, victim, null, EraseMode.REMOVE, noBan);
    }

    private static void holdDead(LivingEntity victim, DamageSource source) {
        if (!victim.dead) {
            // a player's death does not set the mark of a body's; the place of the death is its last line
            var place = victim instanceof Player p ? p.getLastDeathLocation() : null;
            if (victim instanceof Player p) {
                p.setLastDeathLocation(java.util.Optional.empty());
            }
            try {
                callDeath(victim, source);
            } catch (Throwable t) {
            }
            if (victim instanceof Player p) {
                if (p.getLastDeathLocation().isPresent()) {
                    victim.dead = true;
                } else {
                    p.setLastDeathLocation(place);
                }
            }
        }
        if (!victim.dead) {
            // the death was called off by an event: it happens without the question
            try {
                com.hmbre.verify.KillErase.dieUnasked((ServerLevel) victim.level(), victim, source, null);
            } catch (ReflectiveOperationException e) {
                victim.dead = true;
            }
            if (victim instanceof ServerPlayer sp) {
                sp.connection.send(new ClientboundPlayerCombatKillPacket(sp.getId(),
                        Component.empty().append(source.getLocalizedDeathMessage(sp))));
            }
        }
        if (victim.entityData.get(LivingEntity.DATA_HEALTH_ID) > 0.0F) {
            victim.entityData.set(LivingEntity.DATA_HEALTH_ID, 0.0F);
        }
    }

    /** End of every server tick. */
    public static void tick() {
        for (int i = struck().size() - 1; i >= 0; i--) {
            Erased e = struck().get(i);
            if (++e.age[0] > HOLD_TICKS) {
                struck().remove(i);
                continue;
            }
            try {
                if (e.body instanceof ServerPlayer sp) {
                    // a respawn makes a new body: that one is left alone
                    if (sp.isRemoved() || sp.server.getPlayerList().getPlayer(sp.getUUID()) != sp) {
                        struck().remove(i);
                    } else {
                        holdDead(sp, e.source);
                    }
                } else if (e.age[0] % 10 == 1) {
                    Entity back = e.level.getEntity(e.body.getUUID());
                    if (back != null && back.getClass() == e.body.getClass()) {
                        com.hmbre.verify.GenericOps.eraseHeavy(e.level, back);
                    }
                }
            } catch (Throwable t) {
                struck().remove(i);
            }
        }
    }

    public static void clear() {
        struck().clear();
    }
}
