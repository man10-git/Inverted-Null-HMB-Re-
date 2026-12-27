package com.hmbre.verify;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * An erased body that is only in one of the sections the space is divided into. Nobody sees it and it
 * does nothing, but whoever looks for what is at a place finds it: it catches every click. A mod that
 * enters its bodies in a section by its own hand leaves them where they were then, not where they are.
 */
public final class Leftovers {

    public static final int WATCH_TICKS = 100;
    public static final int EVERY = 5;

    /** Erased on the server, and how long they are still looked for. Server thread. */
    private static final Map<UUID, Integer> ERASED = new HashMap<>();

    private Leftovers() {}

    static void look(Entity erased) {
        if (!(erased instanceof Player) && !CoreEraser.foreign(erased.getClass())) {
            ERASED.put(erased.getUUID(), WATCH_TICKS);
        }
    }

    /** End of every server tick. */
    static void tick(MinecraftServer server) {
        if (ERASED.isEmpty()) {
            return;
        }
        Set<UUID> due = due(ERASED);
        if (!due.isEmpty()) {
            for (ServerLevel level : server.getAllLevels()) {
                var manager = com.hmbre.util.LevelAccess.entities(level);
                clear(manager.sectionStorage, due, id -> manager.visibleEntityStorage.getEntity(id) != null);
            }
        }
    }

    static void onServerStopped() {
        ERASED.clear();
    }

    /** Counts down; every few ticks it is the turn of an individual. */
    public static Set<UUID> due(Map<UUID, Integer> watched) {
        Set<UUID> due = new HashSet<>();
        watched.replaceAll((id, left) -> {
            if (left % EVERY == 0) {
                due.add(id);
            }
            return left - 1;
        });
        watched.values().removeIf(left -> left <= 0);
        return due;
    }

    /** @param known whether the level itself knows of somebody by this id: then it is no leftover */
    @SuppressWarnings("unchecked")
    public static int clear(EntitySectionStorage<?> storage, Set<UUID> erased, Predicate<UUID> known) {
        int n = 0;
        try {
            for (Object s : new ArrayList<Object>(storage.sections.values())) {
                EntitySection<Entity> section = (EntitySection<Entity>) s;
                List<Entity> left = new ArrayList<>();
                section.getEntities().forEach(e -> {
                    if (e != null && !(e instanceof Player) && erased.contains(e.getUUID()) && !known.test(e.getUUID())) {
                        left.add(e);
                    }
                });
                for (Entity e : left) {
                    // it may have been entered more than once
                    for (int i = 0; i < 64 && section.remove(e); i++) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
            // being changed just now: looked at again in a few ticks
        }
        return n;
    }
}
