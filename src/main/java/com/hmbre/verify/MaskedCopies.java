package com.hmbre.verify;

import com.hmbre.util.RawReflect;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Copies of a boss that cannot be read: numbers its mod has scrambled, so that no id is found in them.
 *
 * <p>Such a copy gives itself away by what it does. The boss was ended and is there again, without a
 * body and without a file being read; so it was put back from something in memory. That something
 * follows the boss: it is written each time the boss is. Therefore the bare numbers its mod keeps are
 * looked at whenever the boss is ended and whenever it is back, and those that were written in between
 * <em>every</em> time are the copy. They are set to zero in the same moment as the boss itself, and
 * then its mod has nothing to put back. Numbers that stay as they are - keys, tables - are not touched.</p>
 */
final class MaskedCopies {

    private static final int MAX_NODES = 50_000;
    private static final int MAX_LENGTH = 1 << 20;
    private static final int MAX_DEPTH = 5;
    /** Written in so many returns in a row. */
    static final int ROUNDS = 3;

    private record Print(Object array, long content) {}

    private Class<?>[] owner;
    private Map<String, Print> atTheEnd = Map.of();
    private final Map<String, Integer> written = new HashMap<>();

    MaskedCopies(Class<?>[] owner) {
        this.owner = owner;
    }

    /** The classes of its mod that are in use; there may be more of them than the last time. */
    void in(Class<?>[] owner) {
        this.owner = owner;
    }

    /** The boss is back: what has been written since its end? */
    void back() {
        Map<String, Print> now = read();
        written.keySet().retainAll(now.keySet());
        now.forEach((where, print) -> {
            Print before = atTheEnd.get(where);
            if (before == null || before.array != print.array || before.content != print.content) {
                written.merge(where, 1, Integer::sum);
            } else {
                written.remove(where);
            }
        });
    }

    /**
     * The boss has just been ended.
     *
     * @return how many copies went with it
     */
    int ended() {
        Map<String, Print> now = read();
        Set<String> gone = new TreeSet<>();
        written.forEach((where, times) -> {
            if (times >= ROUNDS && now.get(where) != null) {
                Object a = now.get(where).array;
                System.arraycopy(Array.newInstance(a.getClass().getComponentType(), Array.getLength(a)), 0, a, 0,
                        Array.getLength(a));
                gone.add(where);
            }
        });
        atTheEnd = gone.isEmpty() ? now : read();
        return gone.size();
    }

    private Map<String, Print> read() {
        Map<String, Print> out = new HashMap<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Class<?> c : owner) {
            if (CoreEraser.foreign(c)) {
                continue;
            }
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                    look(CoreEraser.get(f, null), c.getName() + "." + f.getName(), 0, seen, out);
                }
            }
        }
        return out;
    }

    private static void look(Object o, String where, int depth, Set<Object> seen, Map<String, Print> out) {
        if (o == null || depth > MAX_DEPTH || seen.size() > MAX_NODES) {
            return;
        }
        Class<?> type = o.getClass();
        boolean array = type.isArray();
        boolean list = o instanceof Map<?, ?> || o instanceof Collection<?>
                || o instanceof java.util.concurrent.atomic.AtomicReference<?>;
        if (!array && !list && (CoreEraser.foreign(type) || o instanceof net.minecraft.world.entity.Entity
                || o instanceof net.minecraft.world.level.Level || o instanceof Enum<?>) || !seen.add(o)) {
            return;
        }
        try {
            if (array && type.getComponentType().isPrimitive()) {
                int n = Array.getLength(o);
                if (n > 0 && n <= MAX_LENGTH) {
                    out.put(where, new Print(o, content(o)));
                }
            } else if (o instanceof Object[] all) {
                for (int i = 0; i < all.length; i++) {
                    look(all[i], where + "[" + i + "]", depth + 1, seen, out);
                }
            } else if (o instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> e : List.copyOf(map.entrySet())) {
                    look(e.getValue(), where + "{" + name(e.getKey()) + "}", depth + 1, seen, out);
                }
            } else if (o instanceof Collection<?> all) {
                int i = 0;
                for (Object e : all.toArray()) {
                    look(e, where + "[" + i++ + "]", depth + 1, seen, out);
                }
            } else if (o instanceof java.util.concurrent.atomic.AtomicReference<?> ref) {
                look(ref.get(), where, depth + 1, seen, out);
            } else {
                for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                    for (Field f : RawReflect.fields(c)) {
                        if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                            look(CoreEraser.get(f, o), where + "." + f.getName(), depth + 1, seen, out);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // being changed just now, or it does not want to be read
        }
    }

    /** Keys are only told apart by what stays the same about them. */
    private static String name(Object key) {
        return key instanceof String || key instanceof Number || key instanceof java.util.UUID
                || key instanceof Enum<?> ? key.toString() : Integer.toHexString(System.identityHashCode(key));
    }

    private static long content(Object array) {
        long h = 1125899906842597L;
        if (array instanceof long[] a) {
            for (long x : a) {
                h = 31 * h + x;
            }
        } else if (array instanceof int[] a) {
            for (int x : a) {
                h = 31 * h + x;
            }
        } else if (array instanceof byte[] a) {
            for (byte x : a) {
                h = 31 * h + x;
            }
        } else {
            for (int i = 0, n = Array.getLength(array); i < n; i++) {
                h = 31 * h + Array.get(array, i).hashCode();
            }
        }
        return h;
    }
}
