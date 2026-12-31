package com.hmbre.util;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Discovers and mutates <b>private entity tick lists</b> held in static fields of any loaded
 * class, WITHOUT knowing any mod name or field name.
 *
 * <p>Why this exists: some mods keep their own {@code EntityTickList}-shaped structure and tick
 * entities from it (so a removed entity keeps acting, and a "revived" one is re-registered through
 * that private path). The obvious fix - reflect into a guessed class/field name - breaks the moment
 * the mod renames or relocates it. Instead we enumerate every class the JVM has loaded (via the
 * agent, or without it from the class loaders) and collect every static field whose type is
 * {@link EntityTickList}. That is a pure TYPE/STRUCTURE match: no mod names, no observed field
 * names, robust across renames and updates.
 *
 * <p>The scan is cached and re-run on a short cooldown, so a tick-by-tick caller stays cheap while
 * lists that are created late (mod class actually loading after the first world tick) are still
 * found.
 */
public final class PrivateTickLists {

    /** Re-scan interval: lists created late are found within this window. */
    private static final long RESCAN_NANOS = 2_000_000_000L;

    @com.hmbre.agent.Firm
    private static volatile EntityTickList[] cache = new EntityTickList[0];
    private static volatile long nextScanNanos;
    /** Guard against overlapping scans (server thread + watchdog thread). */
    private static final Object SCAN_LOCK = new Object();

    /** Removes the entity from every discovered private tick list. Returns how many lists it left. */
    public static int removeEverywhere(Entity target) {
        if (target == null) {
            return 0;
        }
        int removedFrom = 0;
        int id = target.getId();
        for (EntityTickList list : lists()) {
            boolean hit = false;
            try {
                if (list.active != null && list.active.remove(id) != null) {
                    hit = true;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (list.passive != null && list.passive.remove(id) != null) {
                    hit = true;
                }
            } catch (Throwable ignored) {
            }
            if (hit) {
                removedFrom++;
            }
        }
        return removedFrom;
    }

    /** Union of every entity held in any private tick list (active + passive), deduplicated. */
    public static List<Entity> snapshotAll() {
        List<Entity> out = new ArrayList<>();
        java.util.Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (EntityTickList list : lists()) {
            collect(list.active, out, seen);
            collect(list.passive, out, seen);
        }
        return out;
    }

    private static void collect(
            it.unimi.dsi.fastutil.ints.Int2ObjectMap<Entity> map,
            List<Entity> out, java.util.Set<Entity> seen) {
        if (map == null) {
            return;
        }
        try {
            for (Entity e : map.values()) {
                if (e != null && seen.add(e)) {
                    out.add(e);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Looking for new lists may take one part in so many of the time. */
    private static final int SHARE = 50;

    /** The discovered lists, refreshing the cache on the cooldown (or when it was empty). */
    private static EntityTickList[] lists() {
        EntityTickList[] cur = cache;
        long now = System.nanoTime();
        if (cur.length > 0 && now < nextScanNanos) {
            return cur;
        }
        if (cur.length == 0 && now < nextScanNanos) {
            return cur; // scanned recently and found none: throttle so a world without one is cheap
        }
        synchronized (SCAN_LOCK) {
            cur = cache;
            now = System.nanoTime();
            if ((cur.length > 0 || now >= nextScanNanos) && now < nextScanNanos) {
                return cur;
            }
            nextScanNanos = now + (LoadedClasses.agent() || READER.done() ? RESCAN_NANOS : 50_000_000L);
            EntityTickList[] found = scan();
            // while somebody keeps rewriting classes the list of them takes long to come: not all the time then
            nextScanNanos = Math.max(nextScanNanos, now + (System.nanoTime() - now) * SHARE);
            cache = found;
            return found;
        }
    }

    /** Fields that can hold such a list, found so far. Each loaded class is looked at once. */
    private static final List<Field> FIELDS = new ArrayList<>();
    private static final java.util.Set<Class<?>> LOOKED_AT =
            Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final LoadedClasses.Reader READER = new LoadedClasses.Reader();
    private static final long READ_NANOS = 3_000_000L;

    private static EntityTickList[] scan() {
        if (!LoadedClasses.agent()) {
            READER.read(READ_NANOS, PrivateTickLists::look);
        } else {
            for (Class<?> c : LoadedClasses.all()) {
                look(c);
            }
        }
        List<EntityTickList> found = new ArrayList<>();
        java.util.Set<EntityTickList> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Field f : FIELDS) {
            try {
                if (OwnerClasses.initialised(f.getDeclaringClass()) && f.get(null) instanceof EntityTickList list
                        && seen.add(list)) {
                    found.add(list);
                }
            } catch (Throwable ignored) {
            }
        }
        return found.toArray(new EntityTickList[0]);
    }

    private static void look(Class<?> c) {
        if (c == null || !LOOKED_AT.add(c)) {
            return;
        }
        for (Field f : LoadedClasses.statics(c)) {
            if (isTickListType(f.getType())) {
                FIELDS.add(f);
            }
        }
    }

    /** Matches by assignability AND by stable name, so a foreign-loader duplicate still counts. */
    private static boolean isTickListType(Class<?> type) {
        if (type == null) {
            return false;
        }
        if (EntityTickList.class.isAssignableFrom(type)) {
            return true;
        }
        return "net.minecraft.world.level.entity.EntityTickList".equals(type.getName());
    }

    private PrivateTickLists() {}
}
