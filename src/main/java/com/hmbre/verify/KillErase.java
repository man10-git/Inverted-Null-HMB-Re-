package com.hmbre.verify;

import com.hmbre.nullboss.InvertedNullEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraftforge.entity.PartEntity;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Ends a body by its own death. Everything that hangs on a death takes place: the death event, loot,
 * experience, the kill's credit, and what a boss tells its fight or its raid while it is dying.
 *
 * <p>A body that refuses is asked less and less politely, but it is always the body's own code or
 * the game's that takes it out. No type is banned and no structure is edited; what survives that is
 * left to the removing modes.</p>
 */
public final class KillErase {

    /** A mod's own death animation may take this long before the body is taken out. */
    private static final int DYING_TICKS = 60;
    /** Tries on a body that will not die. */
    private static final int TRIES = 10;
    /** The longest death of the game itself is the dragon's, 200 ticks. */
    private static final int DEATH_STEPS = 400;
    private static final int RECENT_TICKS = 40;
    /** By then a protection that came from its equipment has worn off. */
    private static final int UNARMED_TRY = 4;
    private static final long DISARMED_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Set<Entity>>lay(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    private static com.hmbre.agent.Vault.Cell<java.util.Set<Entity>> DISARMED() {
        return new com.hmbre.agent.Vault.Cell<>(DISARMED_AT);
    }

    private static final int ASKED_TICKS = 10;
    /** Hits of one kind, for bodies that cap the damage of each. */
    private static final int MAX_HITS = 200;

    private static final Method TICK_DEATH =
            ObfuscationReflectionHelper.findMethod(LivingEntity.class, "m_6153_");
    private static final Method DROP_LOOT =
            ObfuscationReflectionHelper.findMethod(LivingEntity.class, "m_6668_", DamageSource.class);
    private static final Method WITHER_ROSE =
            ObfuscationReflectionHelper.findMethod(LivingEntity.class, "m_21268_", LivingEntity.class);

    private static final class Job {
        final ServerLevel level;
        final UUID by;
        int dying;
        int tries = 1;
        /** Since its own mod was asked to end it. */
        int asked;

        Job(ServerLevel level, UUID by) {
            this.level = level;
            this.by = by;
        }
    }

    private static final long JOBS_AT =
            com.hmbre.agent.Vault.Cell.<Map<Entity, Job>>lay(new IdentityHashMap<Entity, Job>());

    private static com.hmbre.agent.Vault.Cell<Map<Entity, Job>> JOBS() {
        return new com.hmbre.agent.Vault.Cell<>(JOBS_AT);
    }

    /** Who was killed a moment ago: the second report of the same click must not look for another. */
    private static final long RECENT_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Integer>>lay(new java.util.HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Integer>> RECENT() {
        return new com.hmbre.agent.Vault.Cell<>(RECENT_AT);
    }

    /** A body that comes back under its own identity shortly after its death dies again. */
    private static final long WATCHED_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Watch>>lay(new java.util.HashMap<UUID, Watch>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Watch>> WATCHED() {
        return new com.hmbre.agent.Vault.Cell<>(WATCHED_AT);
    }

    private static final int WATCH_TICKS = 100;
    private static final int RETURNS = 5;
    private static int ticks;

    private static final class Watch {
        final ServerLevel level;
        final Class<?> type;
        final UUID by;
        final int since;
        int returns;

        Watch(ServerLevel level, Class<?> type, UUID by, int since) {
            this.level = level;
            this.type = type;
            this.by = by;
            this.since = since;
        }
    }

    /** A body that stood for a boss elsewhere: its death may mean nothing to that boss. */
    private record Behind(ServerLevel level, Class<?> type, Component name, java.util.Set<UUID> ids, UUID by, int due) {}

    private static final long BEHIND_AT =
            com.hmbre.agent.Vault.Cell.<java.util.List<Behind>>lay(new java.util.ArrayList<Behind>());

    private static com.hmbre.agent.Vault.Cell<java.util.List<Behind>> BEHIND() {
        return new com.hmbre.agent.Vault.Cell<>(BEHIND_AT);
    }

    /** Kinds without one, and until when that is taken for granted: a crowd is not searched one by one. */
    private static final long ALONE_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Integer>>lay(new java.util.HashMap<String, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<String, Integer>> ALONE() {
        return new com.hmbre.agent.Vault.Cell<>(ALONE_AT);
    }

    private static void noteBoss(ServerLevel level, Entity e, ServerPlayer by) {
        String type = com.hmbre.util.OwnerClasses.plainName(e.getClass());
        if (ALONE().get().getOrDefault(type, -1) > ticks) {
            return;
        }
        try {
            java.util.Set<UUID> ids = CoreEraser.coresOf(level, e);
            if (!ids.isEmpty()) {
                BEHIND().get().removeIf(b -> b.ids.equals(ids)); // one report for each boss
                BEHIND().get().add(new Behind(level, e.getClass(), e.getName(), ids, by == null ? null : by.getUUID(),
                        ticks + WATCH_TICKS));
                return;
            }
        } catch (Throwable ignored) {
            // only the report depends on it
        }
        ALONE().get().put(type, ticks + WATCH_TICKS);
    }

    /** Says so when only the body has died. */
    private static void reportBosses() {
        for (Behind b : new java.util.ArrayList<>(BEHIND().get())) {
            if (ticks < b.due) {
                continue;
            }
            BEHIND().get().remove(b);
            try {
                if (CoreEraser.alive(b.level.getServer(), b.type, b.ids).isEmpty()) {
                    continue;
                }
            } catch (Throwable t) {
                continue;
            }
        }
    }

    private KillErase() {}

    /** Returns true when the body is gone already. */
    public static boolean kill(ServerLevel level, Entity target, ServerPlayer by) {
        if (com.hmbre.verify.GenericSparringMob.spared(target)) {
            return false;
        }
        Entity e = target instanceof PartEntity<?> part ? part.getParent() : target;
        if (e == null || e instanceof Player) {
            return false;
        }
        RECENT().get().put(e.getUUID(), ticks);
        if (e.isRemoved()) {
            return true;
        }
        WATCHED().get().putIfAbsent(e.getUUID(), new Watch(level, e.getClass(), by == null ? null : by.getUUID(), ticks));
        if (e instanceof InvertedNullEntity) {
            return false; // it does not die of anything
        }
        if (JOBS().get().containsKey(e)) {
            return false;
        }
        noteBoss(level, e, by);
        attempt(level, e, by, 1);
        if (e.isRemoved()) {
            return true;
        }
        JOBS().get().put(e, new Job(level, by == null ? null : by.getUUID()));
        return false;
    }

    public static boolean recentlyKilled(UUID id) {
        return RECENT().get().containsKey(id);
    }

    /** End of every server tick. */
    public static void tick() {
        ticks++;
        RECENT().get().values().removeIf(at -> ticks - at > RECENT_TICKS);
        catchReturning();
        if (!BEHIND().get().isEmpty()) {
            reportBosses();
        }
        if (JOBS().get().isEmpty()) {
            return;
        }
        for (Map.Entry<Entity, Job> entry : new java.util.ArrayList<>(JOBS().get().entrySet())) {
            Entity e = entry.getKey();
            Job job = entry.getValue();
            if (job.asked > 0) {
                // a mod may put the body back once more before it notices
                if (++job.asked <= ASKED_TICKS) {
                    if (job.level.getEntity(e.getUUID()) == e) {
                        ModKillHooks.invoke(job.level, e);
                    }
                    continue;
                }
                JOBS().get().remove(e);
                verdict(e, job, job.level.getEntity(e.getUUID()) != e);
                continue;
            }
            if (e.isRemoved()) {
                JOBS().get().remove(e);
                continue;
            }
            ServerPlayer by = job.by == null ? null : job.level.getServer().getPlayerList().getPlayer(job.by);
            if (e instanceof LivingEntity le && le.isDeadOrDying()) {
                if (++job.dying < DYING_TICKS) {
                    continue;
                }
            } else if (++job.tries <= TRIES) {
                attempt(job.level, e, by, job.tries);
                continue;
            }
            takeOut(e);
            boolean gone = e.isRemoved() && job.level.getEntity(e.getUUID()) != e;
            if (!gone && ModKillHooks.invoke(job.level, e) > 0) { // the way its own mod ends it
                job.asked = 1;
                continue;
            }
            JOBS().get().remove(e);
            verdict(e, job, gone);
        }
    }

    private static void verdict(Entity e, Job job, boolean gone) {
        if (gone) {
            return;
        }
        WATCHED().get().remove(e.getUUID());
    }

    private static void catchReturning() {
        if (WATCHED().get().isEmpty()) {
            return;
        }
        WATCHED().get().values().removeIf(w -> ticks - w.since > WATCH_TICKS);
        for (Map.Entry<UUID, Watch> entry : new java.util.ArrayList<>(WATCHED().get().entrySet())) {
            Watch w = entry.getValue();
            Entity back = w.level.getEntity(entry.getKey());
            if (back == null || back.isRemoved() || back.getClass() != w.type || JOBS().get().containsKey(back)) {
                continue;
            }
            if (++w.returns > RETURNS) {
                WATCHED().get().remove(entry.getKey());
                continue;
            }
            JOBS().get().put(back, new Job(w.level, w.by));
        }
    }

    public static void clear() {
        JOBS().get().clear();
        DISARMED().get().clear();
        BEHIND().get().clear();
        ALONE().get().clear();
        WATCHED().get().clear();
        RECENT().get().clear();
    }

    /** The wielder while a body is being killed: some hand every damage back to who dealt it. */
    private static ServerPlayer shielded;

    public static void install() {
        com.hmbre.event.EventAnchor.anchor(net.minecraftforge.event.entity.living.LivingAttackEvent.class,
                net.minecraftforge.eventbus.api.EventPriority.HIGHEST, event -> {
                    if (shielded != null && event.getEntity() == shielded) {
                        com.hmbre.event.EventAnchor.cancel(event);
                    }
                });
    }

    private static void attempt(ServerLevel level, Entity e, ServerPlayer by, int turn) {
        ServerPlayer outer = shielded;
        shielded = by;
        try {
            if (e instanceof LivingEntity le) {
                die(level, le, by, turn);
            } else {
                e.kill();
            }
        } catch (Throwable t) {
        } finally {
            shielded = outer;
        }
    }

    private static void die(ServerLevel level, LivingEntity e, ServerPlayer by, int turn) throws Throwable {
        DamageSource source = new DamageSource(level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(DamageTypes.GENERIC_KILL), by, by);
        e.setInvulnerable(false);
        e.removeAllEffects(); // resistance and the like
        e.setAbsorptionAmount(0.0F);
        if (by != null) {
            e.setLastHurtByPlayer(by);
        }
        // 1. damage, of a kind and a size the body accepts
        beat(level, e, source, by);
        if (e.isRemoved()) {
            return;
        }
        // 2. it accepts none: the game's own health, then wherever the body really keeps it
        if (!e.isDeadOrDying()) {
            e.setHealth(0.0F);
            if (e.getHealth() > 0.0F) {
                e.entityData.set(LivingEntity.DATA_HEALTH_ID, 0.0F);
            }
        }
        if (!e.isDeadOrDying()) {
            String where = VitalScan.drain(e);
        }
        if (!e.dead) {
            e.die(source);
        }
        // 3. somebody cancelled the death. Once: its mark may not stick, and it drops loot
        if (!e.dead && !e.isRemoved()) {
            if (turn == 1 && com.hmbre.kill.KillEngine.strip(e)) {
                DISARMED().get().add(e); // what it wore may be what keeps it alive: that needs a tick to wear off
                return;
            }
            if (turn == 1 || turn == UNARMED_TRY && DISARMED().get().remove(e)) {
                dieUnasked(level, e, source, by);
            }
        }
        // the rest of its death at once; whatever it does on the way out is its own code
        for (int i = 0; i < DEATH_STEPS && !e.isRemoved() && e.isDeadOrDying(); i++) {
            TICK_DEATH.invoke(e);
        }
    }

    /**
     * Bosses take only certain damage (a player's, say), ignore absurd amounts, or cap what a single
     * hit can do. So each kind is tried in a large and in an ordinary size, and one that lowers the
     * health is repeated for as long as it does.
     */
    private static void beat(ServerLevel level, LivingEntity e, DamageSource kill, ServerPlayer by) {
        var sources = level.damageSources();
        java.util.List<DamageSource> kinds = new java.util.ArrayList<>();
        kinds.add(kill);
        if (by != null) {
            kinds.add(sources.playerAttack(by));
        }
        kinds.add(sources.fellOutOfWorld());
        kinds.add(sources.indirectMagic(by, by));
        for (DamageSource kind : kinds) {
            for (float amount : new float[]{Float.MAX_VALUE, 50.0F}) {
                for (int hit = 0; hit < MAX_HITS; hit++) {
                    float before = e.getHealth();
                    e.invulnerableTime = 0;
                    try {
                        e.hurt(kind, amount);
                    } catch (Throwable ignored) {
                        break; // its own damage handling is not needed below
                    }
                    if (e.isRemoved() || e.isDeadOrDying()) {
                        return;
                    }
                    if (!(e.getHealth() < before)) {
                        break;
                    }
                }
            }
        }
    }

    /** {@link LivingEntity#die} without the question to the event bus. */
    public static void dieUnasked(ServerLevel level, LivingEntity e, DamageSource source, ServerPlayer by)
            throws ReflectiveOperationException {
        e.dead = true;
        LivingEntity credit = e.getKillCredit();
        if (credit != null) {
            credit.awardKillScore(e, 0, source);
        }
        if (e.isSleeping()) {
            e.stopSleeping();
        }
        e.getCombatTracker().recheckStatus();
        if (by == null || by.killedEntity(level, e)) {
            e.gameEvent(GameEvent.ENTITY_DIE);
            DROP_LOOT.invoke(e, source);
            WITHER_ROSE.invoke(e, credit);
        }
        level.broadcastEntityEvent(e, (byte) 3);
        e.setPose(Pose.DYING);
    }

    /** Its own removal first, then the game's, then what the game's does. */
    private static void takeOut(Entity e) {
        try {
            e.remove(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
        }
        if (!e.isRemoved()) {
            e.setRemoved(Entity.RemovalReason.KILLED);
        }
        if (e.level() instanceof ServerLevel level && level.getEntity(e.getUUID()) == e) {
            e.removalReason = Entity.RemovalReason.KILLED;
            e.levelCallback.onRemove(Entity.RemovalReason.KILLED);
            e.levelCallback = net.minecraft.world.level.entity.EntityInLevelCallback.NULL;
        }
    }
}
