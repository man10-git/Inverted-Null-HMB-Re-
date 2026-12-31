package com.hmbre.override;

import com.hmbre.HmbRe;
import com.hmbre.item.EraseMode;
import com.hmbre.item.OverrideSword;
import com.hmbre.network.ModPackets;
import com.hmbre.nullboss.InvertedNullEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Server side of the OVERRIDE debug space: which bodies it holds and when each one goes.
 * {@link #run} plays it through at once (the command); the sword {@link #hold}s it open and
 * {@link #release}s it.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class OverrideSequence {

    private static final int SWORD_RADIUS = 48;
    /** Dying can call new ones in (a slime falls apart): the last sweep is repeated this long. */
    private static final int KILL_SWEEP_TICKS = 12;

    private static final class Target {
        UUID id;
        final boolean isNull;
        /** Ledger record of a Null, 0 for everything else. */
        final long record;
        /** Leave to delete a Null, drawn when the player acted. */
        OverrideGate.Ticket ticket;
        boolean done;

        Target(UUID id, boolean isNull, long record) {
            this.id = id;
            this.isNull = isNull;
            this.record = record;
        }
    }

    private static final class Session {
        ServerLevel level;
        long start;
        Vec3 origin;
        int radius;
        int userId;
        boolean erase;
        OverrideTimeline timeline;
        final List<Target> targets = new ArrayList<>();
        /** Every target of the sequence, replaced bodies included. */
        final Set<UUID> held = new HashSet<>();

        /** The sword's: also sweeps up what is not shown. Null for the command. */
        UUID owner;
        EraseMode mode;
        OverrideGate.Ticket rest;
        final Set<Class<?>> seen = new HashSet<>();
        int sweeps;

        long raw() {
            return this.level.getGameTime() - this.start;
        }

        float time() {
            return this.timeline.at(raw());
        }

        void drop() {
            this.targets.forEach(t -> OverrideGate.drop(t.ticket));
            OverrideGate.drop(this.rest);
        }
    }

    private static final long SESSIONS_AT =
            com.hmbre.agent.Vault.Cell.<List<Session>>lay(new ArrayList<>());

    private static com.hmbre.agent.Vault.Cell<List<Session>> SESSIONS() {
        return new com.hmbre.agent.Vault.Cell<>(SESSIONS_AT);
    }

    private static List<Session> sessions() {
        return SESSIONS().get();
    }

    private OverrideSequence() {}

    // ------------------------------------------------------------------ start, hold, release

    /** Everything at once. Returns the number of targets. */
    public static int run(ServerLevel level, Entity user, Vec3 pos, int radius, boolean erase) {
        Session s = open(level, user, pos, radius, erase);
        int[] ids = pick(s);
        s.timeline = new OverrideTimeline(s.targets.stream().anyMatch(t -> t.isNull));
        send(s, OverrideFxPacket.Kind.RUN, ids);
        sessions().add(s);
        return ids.length;
    }

    /** The sword is held: the space unfolds and waits. Nothing happens while one is still at work. */
    public static void hold(ServerPlayer player) {
        for (Iterator<Session> it = sessions().iterator(); it.hasNext(); ) {
            Session s = it.next();
            if (player.getUUID().equals(s.owner)) {
                if (s.level == player.level() && s.time() < s.timeline.release()) {
                    return;
                }
                s.drop();
                it.remove();
            }
        }
        Session s = open(player.serverLevel(), player, player.position(), SWORD_RADIUS, true);
        s.owner = player.getUUID();
        s.mode = EraseMode.of(player); // for its colour; what counts is the mode at the release
        s.timeline = new OverrideTimeline(pick(s).length > 0 && s.targets.stream().anyMatch(t -> t.isNull));
        s.targets.clear(); // chosen anew on release
        s.held.clear();
        s.timeline.hold();
        send(s, OverrideFxPacket.Kind.HOLD, new int[0]);
        sessions().add(s);
    }

    /** The sword was let go: the deletion starts, once the space is fully deployed. */
    public static void release(ServerPlayer player) {
        for (Session s : sessions()) {
            if (player.getUUID().equals(s.owner) && s.timeline.held()) {
                s.mode = EraseMode.of(player);
                s.rest = OverrideGate.ticket();
                int[] ids = pick(s);
                s.timeline.resume(s.raw(), s.targets.stream().anyMatch(t -> t.isNull), false);
                send(s, OverrideFxPacket.Kind.RELEASE, ids);
                return;
            }
        }
    }

    private static void cancel(Session s) {
        s.timeline.resume(s.raw(), false, true);
        send(s, OverrideFxPacket.Kind.CANCEL, new int[0]);
    }

    private static Session open(ServerLevel level, Entity user, Vec3 pos, int radius, boolean erase) {
        Session s = new Session();
        s.level = level;
        s.start = level.getGameTime();
        s.origin = new Vec3(pos.x, Math.floor(pos.y + 0.01), pos.z);
        s.radius = radius;
        s.userId = user != null ? user.getId() : -1;
        s.erase = erase;
        return s;
    }

    /** Chooses the targets; returns their entity ids in deletion order. */
    private static int[] pick(Session s) {
        List<LivingEntity> found = OverrideTargets.select(s.level, s.origin, s.radius);
        // the command shows a Null, but only the sword deletes one
        boolean nulls = s.owner != null || !s.erase;
        if (!nulls) {
            found.removeIf(OverrideTargets::isNull);
        }
        List<Integer> ids = new ArrayList<>();
        for (LivingEntity e : found) {
            s.targets.add(new Target(e.getUUID(), OverrideTargets.isNull(e), recordOf(e)));
            ids.add(e.getId());
        }
        // a Null the search missed because it is cut out of the level right now (Nulls go last)
        for (InvertedNullEntity.SelfDrivenRecord rec : InvertedNullEntity.records(s.level)) {
            if (nulls && s.origin.distanceTo(new Vec3(rec.x(), rec.y(), rec.z())) <= s.radius
                    && found.stream().noneMatch(e -> recordOf(e) == rec.id())) {
                s.targets.add(new Target(rec.uuid(), true, rec.id()));
                ids.add(rec.entityId());
            }
        }
        for (Target t : s.targets) {
            s.held.add(t.id);
            if (s.rest != null && t.isNull) {
                t.ticket = OverrideGate.ticket();
            }
        }
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void send(Session s, OverrideFxPacket.Kind kind, int[] ids) {
        ModPackets.CHANNEL.send(PacketDistributor.DIMENSION.with(s.level::dimension),
                new OverrideFxPacket(kind, s.timeline.slow, (int) s.raw(), s.userId, s.origin.x, s.origin.y,
                        s.origin.z, s.level.getMinBuildHeight(), s.radius, s.start, s.erase, s.mode == EraseMode.FULL, ids));
    }

    // ------------------------------------------------------------------ the bodies

    private static long recordOf(Entity e) {
        return e instanceof InvertedNullEntity n ? n.managedId() : 0L;
    }

    /** A held body was replaced by another one: the sequence goes on with the replacement. */
    public static void replaceTarget(UUID old, UUID now) {
        for (Session s : sessions()) {
            if (s.held.contains(old)) {
                s.held.add(now);
            }
            for (Target t : s.targets) {
                if (old.equals(t.id)) {
                    t.id = now;
                }
            }
        }
    }

    /** True while an OVERRIDE sequence holds this entity (it must not move or act). */
    public static boolean isHeld(Entity e) {
        if (sessions().isEmpty() || e == null) {
            return false;
        }
        for (Session s : sessions()) {
            if (s.level == e.level() && (s.held.contains(e.getUUID()) || recordOf(e) > 0L
                    && s.targets.stream().anyMatch(t -> !t.done && t.record == recordOf(e)))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ tick

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || sessions().isEmpty()) {
            return;
        }
        for (Iterator<Session> it = sessions().iterator(); it.hasNext(); ) {
            Session s = it.next();
            ServerPlayer owner = s.owner == null ? null : s.level.getServer().getPlayerList().getPlayer(s.owner);
            if (s.timeline.held()) {
                if (owner != null && owner.level() == s.level && !owner.isUsingItem()) {
                    // still in the hand and not let go of: some mod keeps stopping it
                    for (net.minecraft.world.InteractionHand hand : net.minecraft.world.InteractionHand.values()) {
                        if (!owner.isUsingItem() && owner.getItemInHand(hand).getItem() instanceof OverrideSword) {
                            owner.startUsingItem(hand);
                        }
                    }
                }
                // changed the slot, died, left: letting go would have been reported
                if (owner == null || owner.level() != s.level || !owner.isUsingItem()
                        || !(owner.getUseItem().getItem() instanceof OverrideSword)) {
                    cancel(s);
                }
                continue;
            }
            float t = s.time();
            if (s.erase) {
                deleteDue(s, owner, t);
            }
            if (t > s.timeline.end()) {
                s.drop();
                it.remove();
            }
        }
    }

    private static void deleteDue(Session s, ServerPlayer owner, float t) {
        int last = s.timeline.deleteStart() + OverrideTimeline.DELETE_HIDE;
        for (int i = 0; i < s.targets.size(); i++) {
            Target target = s.targets.get(i);
            int at = s.timeline.hideAt(i, target.isNull);
            last = Math.max(last, at);
            // "from then on", not "at that tick": a skipped tick must not spare the target
            if (target.done || t < at) {
                continue;
            }
            target.done = true;
            if (target.record > 0L) {
                OverrideGate.redeem(target.ticket, () -> InvertedNullEntity.overrideEnd(s.level, target.record));
                continue;
            }
            Entity e = s.level.getEntity(target.id);
            if (e instanceof InvertedNullEntity n) {
                OverrideGate.redeem(target.ticket, n::purge);
            } else if (e != null) {
                OverrideGate.drop(target.ticket);
                try {
                    if (s.owner != null) {
                        OverrideSword.eraseBody(s.level, e, owner, s.mode, s.seen);
                    } else {
                        e.discard();
                    }
                } catch (Throwable ignored) {
                    // a target that refuses removal stays; the visual still runs
                }
            }
        }
        if (s.rest != null && t >= last) {
            OverrideGate.redeem(s.rest, () -> endNulls(s.level));
            s.rest = null;
            s.sweeps = s.mode == EraseMode.KILL ? KILL_SWEEP_TICKS : 1;
        }
        if (s.sweeps > 0) {
            s.sweeps--;
            OverrideSword.sweep(s.level, s.origin, owner, s.mode, s.seen);
        }
    }

    /** The Nulls outside the shown radius, also those without a body at this moment. */
    private static void endNulls(ServerLevel level) {
        for (InvertedNullEntity.SelfDrivenRecord rec : InvertedNullEntity.records(level)) {
            InvertedNullEntity.overrideEnd(level, rec.id());
        }
        List<InvertedNullEntity> left = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof InvertedNullEntity n) {
                left.add(n);
            }
        }
        left.forEach(InvertedNullEntity::purge);
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        sessions().forEach(Session::drop);
        sessions().clear();
    }
}
