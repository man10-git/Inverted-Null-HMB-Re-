package com.hmbre.verify;

import com.hmbre.util.OwnerClasses;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bodies that are made again after they were erased.
 *
 * <p>That a mob spawns once more is nothing special. It is, if it has the id of the one that was
 * erased, or if one after the other is put on the very same spot: somebody wants <em>this</em> one to
 * be there. Its mod then keeps the boss somewhere else and files it under the body's own id, which on
 * its own would only be a note of the body, or under no id at all, just with its place.</p>
 *
 * <p>So this is where the search for the boss starts whose bodies do not say what they stand for.
 * {@link CoreEraser} does the ending.</p>
 */
final class Comebacks {

    private static final int MOST = 64;
    /** Two on the same spot within this time belong together. */
    private static final int WINDOW = 200;
    private static final int FIRST_WAIT = 40;
    private static final int LONGEST_WAIT = 1200;

    private static final class Kind {
        /** The bodies that were erased, by their ids. */
        final Map<UUID, Reference<Entity>> gone = new LinkedHashMap<>();
        final Map<BlockPos, Integer> spots = new HashMap<>();
        /** Of those that were put in since. */
        final Set<UUID> newIds = new HashSet<>();
        Entity again;
        ServerLevel level;
        BlockPos at;
        int notBefore;
        int wait = FIRST_WAIT;
    }

    /** Server thread only. */
    private static final long KINDS_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Kind>>lay(new HashMap<String, Kind>());

    private static com.hmbre.agent.Vault.Cell<Map<String, Kind>> KINDS() {
        return new com.hmbre.agent.Vault.Cell<>(KINDS_AT);
    }

    private Comebacks() {}

    static void erased(Entity body) {
        Kind kind = KINDS().get().computeIfAbsent(OwnerClasses.plainName(body.getClass()), k -> new Kind());
        if (kind.gone.put(body.getUUID(), new WeakReference<>(body)) == null && kind.gone.size() > MOST) {
            kind.gone.remove(kind.gone.keySet().iterator().next());
        }
    }

    /** Whether one of this kind was erased together with what its mod keeps of it. */
    static boolean follows(Entity body) {
        return KINDS().get().containsKey(OwnerClasses.plainName(body.getClass()));
    }

    /** One is in the level. The erased body itself, not quite gone yet, does not count. */
    static void returned(ServerLevel level, Entity body) {
        Kind kind = KINDS().get().get(OwnerClasses.plainName(body.getClass()));
        Reference<Entity> old = kind == null ? null : kind.gone.get(body.getUUID());
        boolean banned = DeepErase.isBanned(body.getClass());
        if ((kind != null || banned) && (old == null || old.get() != body)) {
            refused(level, body);
        }
    }

    /** Its mod has tried to put in one of a kind that is not let in any more. */
    static void refused(ServerLevel level, Entity body) {
        // the ban outlasts the world, what was noted of the bodies does not
        Kind kind = KINDS().get().computeIfAbsent(OwnerClasses.plainName(body.getClass()), k -> new Kind());
        if (kind.again != null) {
            return;
        }
        int now = level.getServer().getTickCount();
        BlockPos at = body.blockPosition();
        Integer before = kind.spots.get(at);
        if (kind.gone.containsKey(body.getUUID()) || CoreEraser.isFiledByOwnId(OwnerClasses.plainName(body.getClass())) || before != null && before != now && now - before <= WINDOW) {
            kind.again = body;
            kind.newIds.add(body.getUUID());
            kind.level = level;
            kind.at = at;
        }
        if (before == null || now - before > WINDOW) {
            if (kind.spots.size() >= MOST) {
                kind.spots.clear();
            }
            kind.spots.put(at, now);
        }
    }

    /** With the JVM agent there is no event for them: they are kept out before. */
    private static void askGuard() {
        for (Object o : com.hmbre.agent.BodyGuard.takeTurnedAway()) {
            if (o instanceof Entity body && body.level() instanceof ServerLevel level) {
                DeepErase.turnedAway(level, body);
            }
        }
    }

    static void tick(MinecraftServer server) {
        int now = server.getTickCount();
        askGuard();
        for (Map.Entry<String, Kind> e : KINDS().get().entrySet()) {
            Kind kind = e.getValue();
            Entity body = kind.again;
            if (body == null || now < kind.notBefore) {
                continue;
            }
            kind.again = null;
            int ended = 0;
            try {
                Class<?>[] owner = OwnerClasses.of(body.getClass());
                Set<UUID> ids = new HashSet<>(kind.gone.keySet());
                ids.addAll(kind.newIds);
                kind.newIds.clear();
                ended = CoreEraser.endReturning(server, e.getKey(), owner, ids);
                if (ended == 0) {
                    ended = CoreEraser.endAt(kind.level, kind.at, e.getKey(), owner);
                }
                if (ended > 0) {
                    BodilessBosses.hideLeftBars(kind.level, owner);
                }
            } catch (Throwable t) {
            }
            kind.wait = ended > 0 ? FIRST_WAIT : Math.min(kind.wait * 2, LONGEST_WAIT);
            kind.notBefore = now + (ended > 0 ? 2 : kind.wait);
        }
    }

    static void clear() {
        KINDS().get().clear();
        CoreEraser.forgetReturning();
    }
}
