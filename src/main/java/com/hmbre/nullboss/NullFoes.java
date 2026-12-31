package com.hmbre.nullboss;

import com.hmbre.verify.BodilessBosses;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Enemies without a body, for the Null to turn on ({@link BodilessBosses}). A boss bar that nothing
 * in the level explains gives them away at once; those that draw a bar of their own are come across
 * by looking around now and then. Server thread only.
 */
public final class NullFoes {

    /** Ticks between two searches, and how long a bar counts after it was last seen. */
    private static final int SEARCH_EVERY = 200;
    private static final int MEMORY = 120;
    /** The same for looking around without a bar. */
    private static final int LOOK_EVERY = 400;
    /** Such an enemy cannot be hit, so the Null takes turns when there is another one. */
    private static final int TURN = 160;

    private static final class Watch {
        final List<NullFoe> foes = new ArrayList<>();
        int heard;
        int next;
        int look;
        /** Found by a bar: over when that is gone. */
        boolean byBar;
        boolean busy;
    }

    private static final long WATCHES_AT =
            com.hmbre.agent.Vault.Cell.<Map<ServerLevel, Watch>>lay(new WeakHashMap<>());

    private static com.hmbre.agent.Vault.Cell<Map<ServerLevel, Watch>> WATCHES() {
        return new com.hmbre.agent.Vault.Cell<>(WATCHES_AT);
    }

    private static Map<ServerLevel, Watch> watches() {
        return WATCHES().get();
    }

    private NullFoes() {}

    /** A player near a Null sees these bars, and nothing in the level stands behind them. */
    public static void seen(ServerLevel level, Vec3 at, Set<UUID> bars) {
        if (bars.isEmpty() || InvertedNullEntity.records(level).isEmpty()) {
            return;
        }
        Watch w = watches().computeIfAbsent(level, k -> new Watch());
        int now = level.getServer().getTickCount();
        w.heard = now;
        if (w.busy || !w.foes.isEmpty() || now < w.next) {
            return;
        }
        w.next = now + SEARCH_EVERY;
        search(level, w, at, bars);
    }

    private static void search(ServerLevel level, Watch w, Vec3 at, Set<UUID> bars) {
        w.busy = true;
        BodilessBosses.find(level, at, bars, found -> {
            w.busy = false;
            w.byBar = !bars.isEmpty();
            found.forEach((who, sources) -> w.foes.add(new NullFoe(level, who, sources)));
        });
    }

    /** The nearest one, moved on to where it is now. */
    @Nullable
    static LivingEntity nearest(InvertedNullEntity n) {
        if (!(n.level() instanceof ServerLevel level)) {
            return null;
        }
        Watch w = watches().computeIfAbsent(level, k -> new Watch());
        int now = level.getServer().getTickCount();
        if (w.foes.isEmpty()) {
            if (!w.busy && now >= w.look) {
                w.look = now + LOOK_EVERY;
                search(level, w, n.position(), Set.of());
            }
            return null;
        }
        if (w.byBar && now - w.heard > MEMORY) {
            w.foes.clear();
            return null;
        }
        w.foes.removeIf(f -> !f.follow(n));
        NullFoe best = null;
        for (NullFoe f : w.foes) {
            if (best == null || n.distanceToSqr(f) < n.distanceToSqr(best)) {
                best = f;
            }
        }
        return best;
    }

    /** Which of the two it goes for now. */
    @Nullable
    static LivingEntity between(InvertedNullEntity n, @Nullable LivingEntity foe, @Nullable LivingEntity other) {
        if (foe == null || other == null) {
            return foe == null ? other : foe;
        }
        return n.now() / TURN % 2 == 0 ? foe : other;
    }

    public static void clear() {
        watches().clear();
    }
}
