package com.hmbre.util;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Takes an entry out of an id map whose public methods have been overridden to refuse it.
 *
 * <p>A mod may swap one of the game's maps for a subclass that ignores {@code remove}. The hash map
 * underneath is still the library's own, and so is the private method it removes an entry with.</p>
 */
public final class GuardedMaps {

    private GuardedMaps() {}

    /** @return whether {@code id} no longer leads to {@code expected} */
    public static boolean forget(Int2ObjectMap<?> map, int id, Object expected) {
        if (map == null || map.get(id) != expected) {
            return true;
        }
        try {
            map.remove(id);
        } catch (Throwable ignored) {
        }
        if (map.get(id) != expected) {
            return true;
        }
        for (Class<?> c = map.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m;
                if (id == 0) {
                    m = c.getDeclaredMethod("removeNullEntry");
                    m.setAccessible(true);
                    m.invoke(map);
                } else {
                    Field keys = c.getDeclaredField("key");
                    m = c.getDeclaredMethod("removeEntry", int.class);
                    keys.setAccessible(true);
                    m.setAccessible(true);
                    int slot = slotOf((int[]) keys.get(map), id);
                    if (slot >= 0) {
                        m.invoke(map, slot);
                    }
                }
                break;
            } catch (NoSuchFieldException | NoSuchMethodException next) {
                // not the library's class yet
            } catch (Throwable t) {
                return false;
            }
        }
        return map.get(id) != expected;
    }

    private static int slotOf(int[] keys, int id) {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] == id) {
                return i;
            }
        }
        return -1;
    }
}
