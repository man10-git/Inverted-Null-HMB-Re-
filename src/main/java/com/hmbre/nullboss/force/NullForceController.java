package com.hmbre.nullboss.force;

import com.hmbre.nullboss.InvertedNullEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Server driver of the force attacks for one Null: collects violation reports, starts an
 * attack when the ledger says so, fixes the region at the start and hands the strike to
 * {@link NullForceEffects}. The Null only asks {@link #tick} whether it owns the turn.
 */
public final class NullForceController {

    /** What the controller needs from its Null (kept narrow on purpose). */
    public interface Host {
        InvertedNullEntity self();

        NullForce force();

        int forceStart();

        void setForce(NullForce kind, int start);

        /** Can a force attack run right now (fight going, not held / dying)? */
        boolean canForce();

        /** Called once when an attack starts: cancel what the Null was doing. */
        void interrupt();

        int now();

        int phase();

        /** Never null; the same one for every body the Null has. */
        Memory memory();
    }

    /**
     * What has to outlive the body: whoever wipes the fields of a Null or has its body replaced
     * all the time would otherwise never be answered.
     */
    public static final class Memory {
        private final NullViolations ledger = new NullViolations();
        private final Set<UUID> fixed = new HashSet<>();
        private Vec3 center = Vec3.ZERO;
        private volatile boolean pending;
        /** No answer to violations before this time (see {@link #REST}). */
        private int restUntil = Integer.MIN_VALUE;
        private boolean struck;
    }

    /**
     * Ordinary fighting between two answers. Something that keeps erasing the Null every tick
     * would otherwise keep it in one force attack after the other, and it would never chase or
     * attack anyone again.
     */
    private static final int REST = 200;

    private final Host host;

    public NullForceController(Host host) {
        this.host = host;
    }

    private Memory memory() {
        return this.host.memory();
    }

    /** An illegitimate removal attempt was refused. {@code weight}: see {@link NullViolations#record}. */
    public void report(String method, int weight) {
        Memory m = memory();
        if (m.ledger.record(this.host.now(), method, weight)) {
            m.pending = true;
        }
    }

    /** Starts a force attack now (debug / scripted). */
    public void trigger(NullForce kind) {
        if (kind != NullForce.NONE) {
            begin(kind);
        }
    }

    /** @return true while a force attack owns the Null this tick (no AI, no normal attacks). */
    public boolean tick() {
        InvertedNullEntity n = this.host.self();
        NullForce kind = this.host.force();
        if (kind != NullForce.NONE) {
            int t = this.host.now() - this.host.forceStart();
            if (!this.host.canForce()) {
                this.host.setForce(NullForce.NONE, 0);
                return false;
            }
            Memory m = memory();
            if (t >= kind.strike && !m.struck) {
                m.struck = true; // before it: one that fails is not tried again and again
                strike(n, kind);
            }
            if (t >= kind.duration) {
                this.host.setForce(NullForce.NONE, 0);
                m.restUntil = this.host.now() + REST;
            }
            return true;
        }
        Memory m = memory();
        if (m.pending && this.host.now() >= m.restUntil && this.host.canForce()) {
            m.pending = false;
            begin(NullForceEffects.choose(m.ledger.answered(), this.host.phase()));
            return true;
        }
        return false;
    }

    private void begin(NullForce kind) {
        InvertedNullEntity n = this.host.self();
        this.host.interrupt();
        Memory m = memory();
        m.ledger.consume();
        m.struck = false;
        // the region is fixed now: wherever anyone goes afterwards, they were in it
        m.center = Vec3.atBottomCenterOf(n.getOrigin());
        m.fixed.clear();
        for (LivingEntity t : collect(n)) {
            m.fixed.add(t.getUUID());
        }
        this.host.setForce(kind, this.host.now());
        n.playSound(SoundEvents.BEACON_DEACTIVATE, 6.0F, 0.4F);
    }

    private void strike(InvertedNullEntity n, NullForce kind) {
        if (!(n.level() instanceof ServerLevel sl)) {
            return;
        }
        List<LivingEntity> targets = collect(n);
        Set<UUID> seen = new HashSet<>();
        targets.forEach(t -> seen.add(t.getUUID()));
        for (UUID id : memory().fixed) {
            if (seen.contains(id)) {
                continue;
            }
            Entity e = sl.getEntity(id);
            if (e == null) {
                Player p = sl.getServer().getPlayerList().getPlayer(id);
                e = p;
            }
            if (e instanceof LivingEntity le && le.isAlive() && !le.isSpectator()) {
                targets.add(le);
            }
        }
        n.playSound(SoundEvents.WARDEN_SONIC_BOOM, 8.0F, 0.3F);
        n.playSound(SoundEvents.GENERIC_EXPLODE, 6.0F, 0.3F);
        NullForceEffects.apply(new ForceEffect.Context(sl, n, kind, memory().center, NullForceEffects.RADIUS,
                targets, methods()));
    }

    private List<LivingEntity> collect(InvertedNullEntity n) {
        double r = NullForceEffects.RADIUS;
        Vec3 c = Vec3.atBottomCenterOf(n.getOrigin());
        AABB box = new AABB(c.x - r, n.level().getMinBuildHeight() - 64, c.z - r,
                c.x + r, n.level().getMaxBuildHeight() + 64, c.z + r);
        List<LivingEntity> out = new ArrayList<>();
        for (LivingEntity t : n.level().getEntitiesOfClass(LivingEntity.class, box,
                e -> !(e instanceof InvertedNullEntity) && e.isAlive() && !e.isSpectator())) {
            if (NullForceEffects.inRegion(c, t)) {
                out.add(t);
            }
        }
        return out;
    }

    /** Methods reported so far (shown by SYSTEM OVERRIDE). */
    public List<String> methods() {
        return memory().ledger.methods();
    }
}
