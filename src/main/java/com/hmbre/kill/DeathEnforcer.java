package com.hmbre.kill;

import com.hmbre.defense.DefenseManager;
import com.hmbre.defense.DefenseState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * "Dead means dead" enforcement: any registered-dead entity found in the
 * level is structurally removed again — even if a boss mod re-added it
 * via a path we do not hook. Runs on a level-tick interval.
 */
public final class DeathEnforcer {

    /** Per-UUID re-removal count: high counts prove same-instance revival. */
    private static final long HITS_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Integer>>lay(new HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Integer>> HITS() {
        return new com.hmbre.agent.Vault.Cell<>(HITS_AT);
    }

    // Reused per tick: this runs on every level tick and used to allocate a fresh set + list
    // each time, which was measurable once a world contained many entities.
    // The references keep them out of sight of a search for living ones through static collections.
    private static final long SEEN_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Set<Entity>>lay(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));

    private static com.hmbre.agent.Vault.Cell<java.util.Set<Entity>> SEEN() {
        return new com.hmbre.agent.Vault.Cell<>(SEEN_AT);
    }

    private static final long DOOMED_AT = com.hmbre.agent.Vault.Cell.<List<Entity>>lay(new ArrayList<>());

    private static com.hmbre.agent.Vault.Cell<List<Entity>> DOOMED() {
        return new com.hmbre.agent.Vault.Cell<>(DOOMED_AT);
    }

    public static int enforce(ServerLevel level) {
        List<Entity> doomed = DOOMED().get();
        java.util.Set<Entity> seen = SEEN().get();
        doomed.clear();
        seen.clear();
        String[] lockedNames;
        try {
            java.util.List<String> names = new ArrayList<>();
            for (DefenseState st : DefenseManager.activeStates()) {
                if (st != null && st.active && st.lockedName != null && !st.lockedName.isEmpty()) {
                    names.add(st.lockedName);
                }
            }
            lockedNames = names.isEmpty() ? null : names.toArray(new String[0]);
        } catch (Throwable t) {
            lockedNames = null;
        }
        // Scan EVERY layer, not just getAllEntities(): a mod may add new boss instances
        // directly into ServerLevel.entityTickList (seen sitting in the passive list with
        // ids that never appear in the level / chunk tracker), so a level-only scan misses
        // the very instances that keep acting.
        for (Entity e : level.getAllEntities()) consider(e, doomed, seen, lockedNames);
        try {
            for (Entity e : level.entityTickList.active.values()) consider(e, doomed, seen, lockedNames);
        } catch (Throwable ignored) {}
        try {
            for (Entity e : level.entityTickList.passive.values()) consider(e, doomed, seen, lockedNames);
        } catch (Throwable ignored) {}
        try {
            for (net.minecraft.server.level.ChunkMap.TrackedEntity te
                    : level.getChunkSource().chunkMap.entityMap.values()) {
                if (te.entity != null) consider(te.entity, doomed, seen, lockedNames);
            }
        } catch (Throwable ignored) {}
        for (Entity e : com.hmbre.util.PrivateTickLists.snapshotAll()) consider(e, doomed, seen, lockedNames);

        for (Entity e : doomed) {
            int n = HITS().get().merge(e.getUUID(), 1, Integer::sum);
            com.hmbre.verify.DeepErase.noteReturned(level, e);
            KillEngine.prepareDeath(e);
            CompleteRemover.remove(level, e);
            if (n % 20 == 0) {
                // it is put back again and again: from a record its mod keeps of it
                com.hmbre.verify.BodyRecords.release(e);
                com.hmbre.verify.BodyRecords.hideBars(level.getServer(), e);
            }
        }
        return doomed.size();
    }

    private static void consider(Entity e, List<Entity> doomed, java.util.Set<Entity> seen,
                                 String[] lockedNames) {
        if (e == null || !seen.add(e)) return;
        com.hmbre.util.LoadedClasses.met(e.getClass());
        // Layer 1: player-shaped non-vanilla entity = the fake "player" entity.
        if (e instanceof Player && !(e instanceof net.minecraft.server.level.ServerPlayer)
                && !(e instanceof net.minecraft.client.player.LocalPlayer)) {
            doomed.add(e);
            return;
        }
        if (e instanceof Player) return;
        // Layer 2: any mod mob that claims the protected player's display name
        // (some mods summon player-lookalike mobs named exactly like the real player).
        // getName() allocates a Component, so only pay it when a name lock exists and the
        // entity could possibly carry one.
        if (lockedNames != null && e instanceof net.minecraft.world.entity.LivingEntity) {
            String ename = e.getName().getString();
            for (String locked : lockedNames) {
                if (locked.equals(ename)) {
                    doomed.add(e);
                    return;
                }
            }
        }
        if (DeathRegistry.contains(e) || KillEngine.isErasedType(e)) doomed.add(e);
    }

    private DeathEnforcer() {}
}
