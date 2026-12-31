package com.hmbre.verify;

import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.util.UUID;

/** Takes an entity out of every structure of the level that holds it, whatever mod it is from. */
public final class GenericOps {

    /**
     * Generic structural erase. This is the same vanilla-structure chain the built-in remover
     * uses, minus every mod-specific step (controller neutralization, parallel-storage purge).
     * Never calls overridable entity methods first, so an overridden remove() cannot veto it.
     */
    public static void erase(ServerLevel level, Entity entity) {
        eraseHeavy(level, entity);
    }

    /**
     * LIGHT erase: only the vanilla-structure chain (tick list + rewrite, chunk tracker, PESM,
     * entity state). Mass sweeps (a boss's projectile/beam spam) use this for every entity, so
     * hundreds of bodies never trigger hidden-storage exploration per entity.
     */
    public static void eraseLight(ServerLevel level, Entity entity) {
        if (com.hmbre.verify.GenericSparringMob.spared(entity)) {
            return;
        }
        if (level == null || entity == null) {
            return;
        }
        vanillaErase(level, entity);
    }

    /**
     * HEAVY erase: the light chain plus controller neutralization, private-list detach and the
     * hidden-storage escalation. Reserved for the MAIN target after the light pass.
     */
    public static void eraseHeavy(ServerLevel level, Entity entity) {
        if (com.hmbre.verify.GenericSparringMob.spared(entity)) {
            return;
        }
        if (level == null || entity == null) {
            return;
        }
        heavyNeutralizers(entity);
        vanillaErase(level, entity);
        escalateIfPresent(level, entity);
        // A boss whose level enumeration is "vanilla + own instances - own dead set" only leaves
        // that enumeration through the mod's OWN kill helper (which writes its dead set).
        try {
            ModKillHooks.invoke(level, entity);
        } catch (Throwable ignored) {
        }
    }

    private static void heavyNeutralizers(Entity entity) {
        // When the entity is only what an object of its mod moves about, that object is taken out of
        // its mod's lists first. Otherwise it makes a new body on the next tick.
        try {
            com.hmbre.kill.BodyDrivers.release(entity);
        } catch (Throwable ignored) {
        }
    }

    private static void vanillaErase(ServerLevel level, Entity entity) {
        BodyRecords.watchBars(entity);
        Leftovers.look(entity);
        // Detach from EVERY private static EntityTickList discovered across all loaded classes
        // (type/structure match only - no mod or field name). This stays in the LIGHT path: the
        // list cache makes it cheap, and the class-sweep tests require a removed-flagged body to
        // be detached from private tick lists even during a mass sweep.
        try {
            int lists = com.hmbre.util.PrivateTickLists.removeEverywhere(entity);
        } catch (Throwable ignored) {
        }
        // 0) Proper PESM deregistration through the entity's own level callback. For mod-private
        // entities we deliberately skip this: some mods inject a callback handler that vetoes
        // removal (and throws internally), which is exactly what made such bosses stick.
        // The direct structural cleanup below already performs the same bookkeeping.
        boolean modPrivate = com.hmbre.util.ModClasses.isModPrivate(entity.getClass());
        if (!modPrivate) {
            try {
                EntityInLevelCallback cb = entity.levelCallback;
                if (cb != null && cb != EntityInLevelCallback.NULL) {
                    cb.onRemove(Entity.RemovalReason.DISCARDED);
                }
            } catch (Throwable t) {
            }
        }

        // 1) Tick list.
        clearTickList(level, entity);

        // 2) Chunk tracker: unregister and send the remove packet to everyone.
        try {
            ChunkMap.TrackedEntity te =
                    level.getChunkSource().chunkMap.entityMap.remove(entity.getId());
            ClientboundRemoveEntitiesPacket packet =
                    new ClientboundRemoveEntitiesPacket(entity.getId());
            try {
                com.hmbre.agent.BodyGuard.allowNextClientRemove(entity.getId());
            } catch (Throwable ignored) {
            }
            if (te != null) {
                for (ServerPlayerConnection conn : te.seenBy.toArray(new ServerPlayerConnection[0])) {
                    try {
                        conn.getPlayer().connection.send(packet);
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                for (net.minecraft.server.level.ServerPlayer p : level.players()) {
                    try {
                        p.connection.send(packet);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
        }

        // 3) Persistent entity manager structures.
        clearPersistent(level, entity);

        // 4) Entity-side state without invoking overridable logic.
        try {
            entity.removalReason = Entity.RemovalReason.DISCARDED;
        } catch (Throwable ignored) {
        }
        try {
            entity.levelCallback = EntityInLevelCallback.NULL;
        } catch (Throwable ignored) {
        }
        try {
            entity.isAddedToWorld = false;
        } catch (Throwable ignored) {
        }

        // 5) Re-assert after the state writes.
        clearTickList(level, entity);
        clearPersistent(level, entity);
        // whatever else hangs on this level and still holds the body, such as a tick list of its own
        com.hmbre.kill.SideStorage.forget(level, entity);
        // A boss that no-ops setRemoved/discard/kill cannot be erased structurally: its only
        // real exit is its own safeRemove() (client packet + resurrection/invulnerability cleanup).
        // Invoke it by name+signature across every entity class (never a per-mod special case).
        invokeSafeRemove(entity);
    }

    private static void invokeSafeRemove(Entity entity) {
        for (Class<?> c = entity.getClass(); c != null && c != Object.class;
                c = c.getSuperclass()) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod("safeRemove");
                m.setAccessible(true);
                m.invoke(entity);
                return;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
        }
    }

    private static void escalateIfPresent(ServerLevel level, Entity entity) {
        // 6) Verify and escalate. A mod that wraps/vetoes the vanilla containers or re-adds the
        // erased body from private storage keeps it visible through getAllEntities() even after
        // every standard step above. The escalation is a pure structure-based sweep (type shape
        // only, no mod or field names), so it stays generic.
        try {
            if (stillPresent(level, entity)) {
                java.util.List<String> hits = new java.util.ArrayList<>();
                int containers = com.hmbre.util.StructuralSweep.purge(level, entity, hits);
                int statics = com.hmbre.util.StructuralSweep.purgeStatics(entity, hits);
                // Re-assert the standard steps once more: the sweep may have freed a wrapped map
                // that was shadowing the vanilla one.
                clearTickList(level, entity);
                clearPersistent(level, entity);
                // Counted among the level's entities without being in it: its mod has it on record.
                if (!inContainers(level, entity) && BodyRecords.release(entity) > 0) {
                    BodyRecords.hideBars(level.getServer(), entity);
                    vanillaErase(level, entity);
                }
            }
        } catch (Throwable t) {
        }
    }

    /**
     * A TARGETED generic erase (OVERRIDE): the structural erase plus the
     * generic anti-respawn registrations the specialized K path already uses. These are all
     * class-identity/UUID based - no mod names - so they stay generic:
     * <ul>
     *   <li>{@code KillEngine.noteErasedType} for mod-private classes: the join event refuses the
     *       class, the agent refuses it at the PESM insertion point too (the Forge-bypass path a
     *       boss driver uses to respawn without firing events), and DeathEnforcer re-erases any
     *       survivor every tick. Without this, a continuously-summoning boss (waves of same-class
     *       avatars) always comes back;</li>
     *   <li>{@code SpawnBlocklist.add}: the erased UUID can never re-enter the level;</li>
     *   <li>{@code EraseNoticePacket} to every player: strips the client render-controller, so the
     *       visible model dies on every screen, not just the clicker's.</li>
     * </ul>
     */
    public static void eraseTargeted(ServerLevel level, Entity target, String via) {
        eraseTargeted(level, target, via, true);
    }

    /** The same without a search through its mod for what is behind the body, which takes time. */
    public static void eraseQuick(ServerLevel level, Entity target, String via) {
        eraseTargeted(level, target, via, false);
    }

    private static void eraseTargeted(ServerLevel level, Entity target, String via, boolean search) {
        if (com.hmbre.verify.GenericSparringMob.spared(target)) {
            return;
        }
        if (level == null || target == null || target instanceof net.minecraft.world.entity.player.Player) {
            return;
        }
        UUID id = target.getUUID();
        String cls = target.getClass().getName();
        erase(level, target);
        // Never type-erase / UUID-block our own test bench: registering an HMB verification class
        // blocks that whole class at the PESM insertion point, so the defense tests' protected
        // bodies can never rejoin and generic defense looks broken (observed v1 failure).
        boolean ownBench = target.getClass().getName().startsWith("com.hmbre.");
        // Register the type ban for EVERY target, not just private-loader classes: the coremod's
        // injected reference variants live in net.minecraft.* on the GAME loader, so a
        // private-loader-only ban misses exactly the bodies that are unkillable on some launches.
        if (!ownBench) {
            com.hmbre.kill.KillEngine.noteErasedType(target);
            com.hmbre.level.SpawnBlocklist.add(target);
        }
        if (!ownBench) {
            com.hmbre.network.EraseNoticePacket notice =
                    new com.hmbre.network.EraseNoticePacket(id, cls);
            for (net.minecraft.server.level.ServerPlayer sp : level.players()) {
                com.hmbre.network.ModPackets.CHANNEL.sendTo(notice, sp.connection.connection,
                        net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
            }
        }
        if (search) {
            DeepErase.noteErased(target);
        }
        GenericEraseJob.start(id, target.getClass());
        // The entity may know its boss only by id: nothing to follow from object to object then.
        if (!ownBench) {
            try {
                CoreEraser.endBehind(level, target, via);
            } catch (Throwable t) {
            }
        }
        // A proxy is only the front of the boss: kill the controller/linked bodies that would
        // otherwise keep attacking after the visible entity is gone.
        try {
            LinkedEraser.eraseLinked(level, target);
        } catch (Throwable ignored) {
        }
    }

    private static boolean inContainers(ServerLevel level, Entity entity) {
        var lookup = com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage;
        return lookup.byId.get(entity.getId()) == entity || lookup.byUuid.get(entity.getUUID()) == entity;
    }

    private static boolean stillPresent(ServerLevel level, Entity entity) {
        try {
            UUID id = entity.getUUID();
            for (Entity e : level.getAllEntities()) {
                if (id.equals(e.getUUID())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void clearPersistent(ServerLevel level, Entity entity) {
        try {
            PersistentEntitySectionManager<?> mgr = com.hmbre.util.LevelAccess.entities(level);
            mgr.visibleEntityStorage.byId.remove(entity.getId());
            mgr.visibleEntityStorage.byUuid.remove(entity.getUUID());
            mgr.knownUuids.remove(entity.getUUID());
            long key = SectionPos.of(entity).asLong();
            Object raw = mgr.sectionStorage.sections.get(key);
            if (raw instanceof EntitySection<?> rawSection) {
                @SuppressWarnings("unchecked")
                EntitySection<Entity> section = (EntitySection<Entity>) rawSection;
                section.remove(entity);
                if (section.isEmpty()) {
                    mgr.sectionStorage.sections.remove(key);
                    mgr.sectionStorage.sectionIds.remove(key);
                }
            }
        } catch (Throwable t) {
        }
    }

    /**
     * Removes the entity from the level tick list without touching the map
     * {@code EntityTickList.forEach} is currently walking (same identity rule as the built-in
     * remover: only the map that is not {@code iterated} is cleared).
     */
    private static void clearTickList(ServerLevel level, Entity entity) {
        try {
            int id = entity.getId();
            net.minecraft.world.level.entity.EntityTickList list = level.entityTickList;
            Object iterated = list.iterated;
            if (list.active != iterated) {
                try { list.active.remove(id); } catch (Throwable ignored) { }
            }
            if (list.passive != iterated) {
                try { list.passive.remove(id); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
        }
    }

    private GenericOps() {}
}
