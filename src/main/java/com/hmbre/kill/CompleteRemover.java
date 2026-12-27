package com.hmbre.kill;

import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

/**
 * Phase 2 structural removal.
 * NEVER calls overridable entity methods first — a boss cannot veto this.
 * Manipulates the entity-management structures directly via AT-opened fields
 * (target set proven by Secret 4.2's accesstransformer.cfg).
 */
public final class CompleteRemover {

    public static void remove(ServerLevel level, Entity entity) {
        // 0) Proper PESM deregistration via the entity's own level callback. This runs vanilla
        // PersistentEntitySectionManager code (stopTracking -> onTickingEnd -> entityTickList
        // removal + section/visible-storage cleanup) WITHOUT going through the boss's
        // overridden setRemoved/remove, which vetoes removal based on the immediate caller.
        // Directly poking the maps (below) is not enough: PESM keeps the entity's "ticking"
        // status and re-adds it to the tick list on the next status pass.
        try {
            EntityInLevelCallback cb = entity.levelCallback;
            if (cb != null && cb != EntityInLevelCallback.NULL) {
                cb.onRemove(Entity.RemovalReason.DISCARDED);
            }
        } catch (Throwable t) { log(t, "levelCallback.onRemove"); }

        // 1) tick list. EntityTickList.remove(Entity) only touches `active` and, while the
        // list is being iterated, first swaps active/passive — which leaves the entity in
        // `passive` and thus still ticked (observed as post=present@tickList.passive).
        // Clear BOTH backing maps directly to guarantee it is gone from the tick list.
        clearTickList(level, entity);

        // 2) chunk tracker: unregister + manual removal packets.
        // Broadcast to EVERY player, not just te.seenBy: mod-spawned bosses are often
        // tracked with an empty/partial seenBy, so the client was never told to drop the
        // entity and kept a ghost (still visible, still showing its HP bar, still "hittable"
        // via client prediction) even though it was gone server-side.
        try {
            ChunkMap.TrackedEntity te =
                    level.getChunkSource().chunkMap.entityMap.remove(entity.getId());
            ClientboundRemoveEntitiesPacket removePacket =
                    new ClientboundRemoveEntitiesPacket(entity.getId());
            // This is OUR deliberate removal: let the client-side guard pass this one id so the
            // vanilla remove packet is not mistaken for an attacker's erase.
            try {
                com.hmbre.agent.BodyGuard.allowNextClientRemove(entity.getId());
            } catch (Throwable ignored) {}
            if (te != null) {
                for (ServerPlayerConnection conn : te.seenBy.toArray(new ServerPlayerConnection[0])) {
                    try {
                        conn.getPlayer().connection.send(removePacket);
                    } catch (Throwable ignored) {}
                }
            }
            try {
                for (net.minecraft.server.level.ServerPlayer p : level.players()) {
                    try {
                        p.connection.send(removePacket);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) { log(t, "tracker"); }

        // 3) persistent entity manager structures
        try {
            PersistentEntitySectionManager mgr = com.hmbre.util.LevelAccess.entities(level);
            mgr.visibleEntityStorage.byId.remove(entity.getId());
            mgr.visibleEntityStorage.byUuid.remove(entity.getUUID());
            mgr.knownUuids.remove(entity.getUUID());

            long key = SectionPos.of(entity).asLong();
            @SuppressWarnings("unchecked")
            EntitySection section = (EntitySection) mgr.sectionStorage.sections.get(key);
            if (section != null) {
                section.remove(entity);
                if (section.isEmpty()) {
                    mgr.sectionStorage.sections.remove(key);
                    mgr.sectionStorage.sectionIds.remove(key);
                }
            }
        } catch (Throwable t) { log(t, "entityManager"); }

        // 4) entity-side state without invoking overridable logic
        try { entity.removalReason = Entity.RemovalReason.DISCARDED; }
        catch (Throwable t) { log(t, "removalReason"); }
        try { entity.levelCallback = EntityInLevelCallback.NULL; }
        catch (Throwable t) { log(t, "levelCallback"); }
        try { entity.isAddedToWorld = false; } catch (Throwable ignored) {}

        // 5) re-assert structural removal. Deliberately NO entity.discard()/remove():
        // a boss can override remove()/setRemoved() and veto removal when the caller is not
        // vanilla or the mod, or re-register itself (observed: remove() aborts via NPE).
        // We already set removalReason + levelCallback directly, and the tracker/PESM
        // structures were cleared above, so the overridable call adds nothing but risk.
        clearTickList(level, entity);
        try {
            PersistentEntitySectionManager mgr = com.hmbre.util.LevelAccess.entities(level);
            mgr.visibleEntityStorage.byId.remove(entity.getId());
            mgr.visibleEntityStorage.byUuid.remove(entity.getUUID());
            mgr.knownUuids.remove(entity.getUUID());
            long key = SectionPos.of(entity).asLong();
            @SuppressWarnings("unchecked")
            EntitySection section = (EntitySection) mgr.sectionStorage.sections.get(key);
            if (section != null) {
                section.remove(entity);
                if (section.isEmpty()) {
                    mgr.sectionStorage.sections.remove(key);
                    mgr.sectionStorage.sectionIds.remove(key);
                }
            }
        } catch (Throwable t) { log(t, "entityManager-again"); }

        // 6) whatever else hangs on this level and still holds the body
        SideStorage.forget(level, entity);
    }

    /**
     * Removes the entity from the level tick list without ever touching the map
     * {@code EntityTickList.forEach} is currently walking.
     *
     * <p>{@code EntityTickList} has three fields: {@code active}, {@code passive} and
     * {@code iterated}. During iteration {@code iterated == active}. Any {@code add}/{@code remove}
     * (including {@code ensureActiveIsNotIterated}, which {@code cb.onRemove} triggers) copies
     * active into passive and swaps them, so afterwards {@code iterated == passive}. Blindly
     * removing from both maps therefore mutates the map being iterated, corrupts fastutil's
     * linked cursor and yields a null entity (NPE in {@code NovelHandler.novelized(null)} or in
     * {@code ServerLevel.m_184063_}). Compare identity instead: only clear the map that is not
     * {@code iterated} (when {@code iterated} is null, both are safe).
     */
    private static void clearTickList(ServerLevel level, Entity entity) {
        try {
            int id = entity.getId();
            net.minecraft.world.level.entity.EntityTickList list = level.entityTickList;
            Object iterated = list.iterated;
            if (list.active != iterated) {
                try { list.active.remove(id); } catch (Throwable t) { log(t, "tickList.active"); }
            }
            if (list.passive != iterated) {
                try { list.passive.remove(id); } catch (Throwable t) { log(t, "tickList.passive"); }
            }
        } catch (Throwable t) { log(t, "tickList"); }
    }

    private static void log(Throwable t, String step) {
    }

    private CompleteRemover() {}
}