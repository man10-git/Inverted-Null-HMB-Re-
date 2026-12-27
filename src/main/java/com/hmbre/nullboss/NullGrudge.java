package com.hmbre.nullboss;

import com.hmbre.util.LiveStack;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Who did what to one Null, and to whom it did something. Part of its {@link NullPulse}, so a new body
 * goes on with it. Server thread only.
 */
final class NullGrudge {

    /** Ticks an illegitimate attacker is gone for before all others, after the last attempt. */
    private static final int HUNT = 1200;
    /** Ticks whoever hit it is the target, and may be one at all in creative mode. */
    private static final int ANSWER = 100;
    private static final int REMEMBER = 600;
    private static final double REACH = 128.0D;
    /** Ticks between a blow of the Null and a death that still counts as its work. */
    private static final int BLOW = 100;
    /** Deadly blows without any effect that make a protection out of what could be luck. */
    private static final int UNHARMED = 3;
    private static final int APART = 20;
    /** A player who has just come back to life is not hurt by anything for a while. */
    private static final int FRESH = 100;

    private record Struck(ServerPlayer body, int time) {}

    /** Attacked by other means than Bane of Null: last time. Forgotten when the Null has killed them. */
    private final Map<UUID, Integer> offenders = new HashMap<>();
    /** Hit it in any way: last time. */
    private final Map<UUID, Integer> attackers = new HashMap<>();
    private final Map<UUID, int[]> unharmed = new HashMap<>();
    private final Map<UUID, Struck> struck = new HashMap<>();
    private int asked = Integer.MIN_VALUE / 2;
    /** When it leaves ({@link NullMercy}), 0 = it does not. */
    int leaveAt;

    // ---- what was done to it ----

    void hitBy(LivingEntity who, int now) {
        this.attackers.put(who.getUUID(), now);
    }

    void offendedBy(LivingEntity who, int now) {
        this.offenders.put(who.getUUID(), now);
    }

    /** Somebody just tried to delete it, but nobody says who: the running code knows whom it works for. */
    void offendedNow(int now) {
        if (now - this.asked < 5 && now >= this.asked) {
            return;
        }
        this.asked = now;
        for (LiveStack.Frame f : LiveStack.here(96)) {
            if (f.owner().getName().startsWith("com.hmbre.")) {
                continue; // knows the Null's own target, too
            }
            for (List<Object> values : List.of(f.values(), f.at())) {
                for (Object o : values) {
                    LivingEntity who = behind(o);
                    if (who != null) {
                        offendedBy(who, now);
                        return;
                    }
                }
            }
        }
        // done later than it was meant: by whoever has just attacked it
        UUID last = null;
        int when = now - ANSWER;
        for (Map<UUID, Integer> known : List.of(this.attackers, this.offenders)) {
            for (Map.Entry<UUID, Integer> e : known.entrySet()) {
                if (e.getValue() >= when) {
                    last = e.getKey();
                    when = e.getValue();
                }
            }
        }
        if (last != null) {
            this.offenders.put(last, now);
        }
    }

    @Nullable
    private static LivingEntity behind(Object o) {
        Object who = o;
        if (o instanceof ServerGamePacketListenerImpl c) {
            who = c.player;
        } else if (o instanceof CommandSourceStack c) {
            who = c.getEntity();
        } else if (o instanceof DamageSource s) {
            who = s.getEntity();
        } else if (o instanceof TickEvent.PlayerTickEvent e) {
            who = e.player;
        } else if (o instanceof EntityEvent e) {
            who = e.getEntity();
        }
        return who instanceof LivingEntity l && !l.level().isClientSide && !(l instanceof InvertedNullEntity)
                && !(l instanceof NullFoe) ? l : null;
    }

    // ---- whom it goes for ----

    /** The last one that attacked by illegitimate means and can be reached. */
    @Nullable
    LivingEntity offender(InvertedNullEntity n, int now) {
        return latest(this.offenders, n, now, HUNT);
    }

    /** Whoever has just hit it, in creative mode as well. */
    @Nullable
    LivingEntity attacker(InvertedNullEntity n, int now) {
        LivingEntity who = latest(this.attackers, n, now, ANSWER);
        return who instanceof ServerPlayer ? who : null;
    }

    /** Has a hand in the fight although the game mode would keep them out of it. */
    boolean involves(UUID who, int now) {
        return now - this.attackers.getOrDefault(who, Integer.MIN_VALUE / 2) <= REMEMBER
                || now - this.offenders.getOrDefault(who, Integer.MIN_VALUE / 2) <= HUNT;
    }

    @Nullable
    private static LivingEntity latest(Map<UUID, Integer> of, InvertedNullEntity n, int now, int within) {
        LivingEntity best = null;
        int last = 0;
        if (!of.isEmpty() && n.level() instanceof ServerLevel level) {
            for (Map.Entry<UUID, Integer> e : of.entrySet()) {
                net.minecraft.world.entity.player.Player player = level.getPlayerByUUID(e.getKey());
                if (now - e.getValue() <= within && (best == null || e.getValue() > last)
                        && (player != null ? player : level.getEntity(e.getKey())) instanceof LivingEntity l && l.isAlive() && !l.isSpectator()
                        && l != n && l.distanceToSqr(n) <= REACH * REACH) {
                    best = l;
                    last = e.getValue();
                }
            }
        }
        return best;
    }

    // ---- what it did ----

    /**
     * The Null has struck this player.
     *
     * @param deadly nothing of the game withstands this blow
     * @param before the health until then
     */
    void struck(ServerPlayer body, boolean deadly, float before, int now) {
        if (body.isCreative() || body.isSpectator()) {
            return;
        }
        this.struck.put(body.getUUID(), new Struck(body, now));
        if (deadly && body.tickCount > FRESH && body.isAlive() && body.getHealth() >= before) {
            int[] seen = this.unharmed.computeIfAbsent(body.getUUID(), k -> new int[]{0, now - APART});
            if (now - seen[1] >= APART) {
                seen[0]++;
                seen[1] = now;
            }
        }
    }

    /**
     * A player died of it who had neither attacked it by illegitimate means nor stood there unharmed.
     * Either is forgotten with the death: whoever comes back starts anew.
     */
    boolean fairlyBeaten(int now) {
        boolean fair = false;
        for (Struck s : new ArrayList<>(this.struck.values())) {
            UUID id = s.body.getUUID();
            if (s.body.isDeadOrDying()) {
                this.struck.remove(id);
                int[] stood = this.unharmed.remove(id);
                boolean offended = this.offenders.remove(id) != null;
                fair |= !offended && (stood == null || stood[0] < UNHARMED);
            } else if (now - s.time > BLOW || s.body.hasDisconnected()) {
                this.struck.remove(id);
            }
        }
        return fair;
    }
}
