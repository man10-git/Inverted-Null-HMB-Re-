package com.hmbre.util;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Multi-layer entity resolution for entities hidden from the standard lookup. */
public final class EntityResolver {

    /** A resolution result together with the layer it was found in (for diagnostics). */
    public static final class Resolved {
        public final Entity entity;
        public final String layer;

        public Resolved(Entity entity, String layer) {
            this.entity = entity;
            this.layer = layer;
        }

        public boolean found() {
            return entity != null;
        }
    }

    /** Layer 1-4: standard -> tickList -> chunk tracker -> a mod's own lists. */
    public static Entity resolve(ServerLevel level, UUID id) {
        return resolveVerbose(level, id).entity;
    }

    /**
     * Same lookup order as {@link #resolve}, but reports which layer matched
     * ("none" when nothing was found). This is what tells apart "entity really gone"
     * from "not visible to the standard lookup".
     */
    public static Resolved resolveVerbose(ServerLevel level, UUID id) {
        return resolveVerbose(level, id, true);
    }

    /** @param statics also look into what mods keep to themselves, which takes a while */
    public static Resolved resolveVerbose(ServerLevel level, UUID id, boolean statics) {
        try {
            for (Entity e : level.getAllEntities()) {
                if (e.getUUID().equals(id)) {
                    return new Resolved(e, "level");
                }
            }
        } catch (Throwable ignored) {}

        try {
            for (Entity e : level.entityTickList.active.values()) {
                if (e.getUUID().equals(id)) {
                    return new Resolved(e, "tickList.active");
                }
            }
        } catch (Throwable ignored) {}
        try {
            for (Entity e : level.entityTickList.passive.values()) {
                if (e.getUUID().equals(id)) {
                    return new Resolved(e, "tickList.passive");
                }
            }
        } catch (Throwable ignored) {}

        try {
            for (ChunkMap.TrackedEntity te : level.getChunkSource().chunkMap.entityMap.values()) {
                if (te.entity != null && te.entity.getUUID().equals(id)) {
                    return new Resolved(te.entity, "chunkTracker");
                }
            }
        } catch (Throwable ignored) {}

        // Generic private tick lists (any loaded class' static EntityTickList).
        try {
            for (Entity e : PrivateTickLists.snapshotAll()) {
                if (id.equals(e.getUUID())) {
                    return new Resolved(e, "privateTickList");
                }
            }
        } catch (Throwable ignored) {}

        // Last resort: a boss that hides in a mod's private static containers (observed on the
        // launches where neither N nor K can resolve the body, while a direct melee hit erases
        // it fine). Scan every loaded class' static maps/collections for the UUID.
        if (!statics) {
            return new Resolved(null, "none");
        }
        try {
            List<Entity> found = new ArrayList<>();
            Entity hidden = StructuralSweep.findInStatics(id, null, found);
            if (hidden != null) {
                return new Resolved(hidden, "staticStorage");
            }
        } catch (Throwable ignored) {}
        return new Resolved(null, "none");
    }

    /** Combined view of every entity we can reach (for raycast/nearest). */
    public static Iterable<Entity> allReachable(ServerLevel level) {
        List<Entity> out = new ArrayList<>();
        for (Entity e : level.getAllEntities()) out.add(e);
        try {
            for (Entity e : level.entityTickList.active.values()) {
                if (!out.contains(e)) out.add(e);
            }
        } catch (Throwable ignored) {}
        try {
            for (Entity e : level.entityTickList.passive.values()) {
                if (!out.contains(e)) out.add(e);
            }
        } catch (Throwable ignored) {}
        try {
            for (ChunkMap.TrackedEntity te : level.getChunkSource().chunkMap.entityMap.values()) {
                if (te.entity != null && !out.contains(te.entity)) out.add(te.entity);
            }
        } catch (Throwable ignored) {}
        try {
            for (Entity e : PrivateTickLists.snapshotAll()) {
                if (e != null && e.level() == level && !out.contains(e)) out.add(e);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private EntityResolver() {}
}
