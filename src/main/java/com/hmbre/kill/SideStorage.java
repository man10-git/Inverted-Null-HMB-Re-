package com.hmbre.kill;

import com.hmbre.util.LevelAccess;
import com.hmbre.util.RawReflect;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Takes a removed body out of every other place its level still keeps it in.
 *
 * <p>The game holds an entity in a handful of known containers, but anything may add more of them
 * next to those: a second id map, a second set of known UUIDs, a tick list of its own. A body left
 * in one of them goes on acting after it is gone from the game's own.</p>
 *
 * <p>Nothing is recognised by name. A container counts because of where it hangs (the level, its
 * chunk map, its entity manager and lookup) and because this very body is in it.</p>
 */
public final class SideStorage {

    private SideStorage() {}

    public static void forget(ServerLevel level, Entity body) {
        try {
            sweep(level, body, true);
            sweep(level.getChunkSource().chunkMap, body, false);
            Object manager = LevelAccess.entities(level);
            sweep(manager, body, false);
            for (Object value : values(manager)) {
                // a lookup may be wrapped in another one
                for (int depth = 0; value instanceof EntityLookup<?> && depth < 4; depth++) {
                    sweep(value, body, false);
                    Object inner = null;
                    for (Object next : values(value)) {
                        if (next instanceof EntityLookup<?> && next != value) {
                            inner = next;
                        }
                    }
                    value = inner;
                }
            }
        } catch (Throwable t) {
        }
    }

    private static void sweep(Object owner, Entity body, boolean holders) {
        for (Object value : values(owner)) {
            if (value instanceof Set<?> || value instanceof Map<?, ?>) {
                take(value, body);
            } else if (holders && foreign(value)) {
                List<Object> inside = values(value);
                for (Object container : inside) {
                    // A list being walked right now points at the walked map a second time.
                    // Taking an entry out of it would break the walk; the next pass gets it.
                    if (container instanceof Map<?, ?> && inside.stream().filter(o -> o == container).count() == 1) {
                        take(container, body);
                    }
                }
            }
        }
    }

    private static void take(Object container, Entity body) {
        try {
            if (container instanceof Set<?> set) {
                set.remove(body);
                set.remove(body.getUUID());
            } else if (container instanceof Map<?, ?> map) {
                for (Object key : new Object[]{body.getId(), body.getUUID()}) {
                    Object held = map.get(key);
                    if (held == body) {
                        map.remove(key);
                    } else if (held instanceof ChunkMap.TrackedEntity tracked && tracked.entity == body) {
                        map.remove(key);
                        tracked.broadcastRemoved();
                    }
                }
            }
        } catch (Throwable ignored) {
            // keyed by something else, or refuses to change
        }
    }

    /** Neither the game's, the loader's nor a library's: an object somebody added to the level. */
    private static boolean foreign(Object value) {
        String name = value.getClass().getName();
        return !(value instanceof Entity) && !name.startsWith("net.minecraft") && !name.startsWith("java")
                && !name.startsWith("com.mojang.") && !name.startsWith("it.unimi.")
                && !name.startsWith("com.google.") && !value.getClass().isArray();
    }

    private static List<Object> values(Object owner) {
        List<Object> out = new ArrayList<>();
        for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object value = f.get(owner);
                    if (value != null) {
                        out.add(value);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }
}
