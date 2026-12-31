package com.hmbre.defense;

import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Some mods write down whom they are killing and go on every tick. The list is known by when the
 * victim got onto it: whatever names it now and did not while all was quiet, was filled by the attack.
 * A mod may keep it in its own classes or have it woven into those of the game that the player, the
 * world and the server are made of. The victim is taken off those; lists from quieter times are none
 * of HMB's business. Only what the running game has in memory changes.
 *
 * <p>What is there in quiet times is looked through a little every tick. Before that has been done once,
 * and before an attack has got through twice, no list is touched for a player.</p>
 */
public final class HostileLists {

    private static final int MOST = 20_000;
    /** So long after the last blow it counts as quiet again. */
    private static final int QUIET = 200;
    private static final long FIRST = 3_000_000L;
    private static final long LATER = 300_000L;

    private static final class Known {
        Set<Object> quiet;
        Set<Object> next = identity();
        Object[] names;
        int struck = -QUIET - 1;
        int blows;
        int enough = 2;
        boolean due;
        boolean whole; // was there, and left alone, since the walk began
        int seen;
    }

    private static final long KNOWN_AT =
            com.hmbre.agent.Vault.Cell.<Map<Object, Known>>lay(new java.util.HashMap<Object, Known>());

    private static com.hmbre.agent.Vault.Cell<Map<Object, Known>> KNOWN() {
        return new com.hmbre.agent.Vault.Cell<>(KNOWN_AT);
    }

    @com.hmbre.agent.Firm
    private static Class<?>[] walk = {};
    private static int at;
    private static boolean walked;
    @com.hmbre.agent.Firm
    private static Set<Field> found = new java.util.LinkedHashSet<>();
    @com.hmbre.agent.Firm
    private static Set<Field> lists = new java.util.LinkedHashSet<>();
    private static Object server;

    private HostileLists() {}

    private static Set<Object> identity() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /**
     * Somebody got a death or more through.
     *
     * @param sure it was no accident: no ordinary death takes a player out of the world's records
     */
    static void struck(ServerPlayer player, boolean sure) {
        Known k = KNOWN().get().get(player.getUUID());
        if (k != null) {
            k.due = true;
            if (sure) {
                k.blows = Math.max(k.blows, k.enough);
                k.struck = player.server.getTickCount();
            }
        }
    }

    /**
     * Another body of HMB's own is lost.
     *
     * @param key  what stays the same from body to body
     * @param next the id of the one to follow
     */
    public static void lost(MinecraftServer server, Object key, Object next) {
        Known k = KNOWN().get().get(key);
        if (k != null) {
            Object[] names = java.util.Arrays.copyOf(k.names, k.names.length + 1);
            names[k.names.length] = next;
            k.names = names;
            blow(server, k, k.names[1]);
        }
    }

    /** It is there and may be known by these: its id, the class, its name. */
    public static void alive(MinecraftServer server, Object key, Object... names) {
        Known k = KNOWN().get().computeIfAbsent(key, x -> {
            Known own = new Known();
            own.quiet = identity(); // HMB's own body: no list of a mod's is the worse for losing it
            own.enough = 1;
            return own;
        });
        k.names = names;
        k.seen = server.getTickCount();
    }

    /** Once a tick. */
    static void tick(MinecraftServer now) {
        if (server != now) {
            server = now;
            KNOWN().get().clear();
        }
        int time = now.getTickCount();
        for (ServerPlayer player : now.getPlayerList().getPlayers()) {
            Known k = KNOWN().get().computeIfAbsent(player.getUUID(), x -> new Known());
            k.names = new Object[]{player.getUUID()};
            k.seen = time;
            if (k.due) {
                k.due = false;
                if (DefenseManager.get(player) != null) {
                    blow(now, k, player.getGameProfile().getName());
                }
            }
        }
        KNOWN().get().values().removeIf(k -> time - k.seen > 1200);
        if (KNOWN().get().isEmpty()) {
            return;
        }
        long until = System.nanoTime() + (walked ? LATER : FIRST);
        while (System.nanoTime() < until) {
            if (at >= walk.length) {
                if (walk.length > 0) {
                    walked = true;
                    lists = found;
                }
                found = new java.util.LinkedHashSet<>();
                for (Known k : KNOWN().get().values()) {
                    if (k.whole) {
                        k.quiet = k.next;
                    }
                    k.next = identity();
                    k.whole = time - k.struck > QUIET;
                }
                at = 0;
                walk = classes(now);
                return;
            }
            Class<?> c = walk[at++];
            for (Field f : LoadedClasses.statics(c)) {
                Class<?> type = f.getType();
                if (type != Object.class && !Map.class.isAssignableFrom(type)
                        && !Collection.class.isAssignableFrom(type) && type != Iterable.class) {
                    continue;
                }
                found.add(f);
                Object list = read(f);
                for (Known k : KNOWN().get().values()) {
                    if (k.whole && holdsAny(list, k.names)) {
                        k.next.add(list);
                    }
                }
            }
        }
    }

    private static Class<?>[] classes(MinecraftServer now) {
        Set<Class<?>> where = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Class<?> c : LoadedClasses.all()) {
            if (LoadedClasses.isOfAMod(c)) {
                where.add(c);
            }
        }
        ServerLevel level = now.overworld();
        java.util.List<Object> parts = new java.util.ArrayList<>(java.util.List.of(now, now.getPlayerList(), level,
                level.entityManager, level.getChunkSource(), level.getChunkSource().chunkMap));
        for (ServerPlayer player : now.getPlayerList().getPlayers()) {
            parts.addAll(java.util.List.of(player, player.connection, player.connection.connection));
        }
        for (Object o : parts) {
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                where.add(c);
            }
        }
        return where.toArray(new Class<?>[0]);
    }

    private static Object read(Field f) {
        try {
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void blow(MinecraftServer now, Known k, Object who) {
        int time = now.getTickCount();
        k.blows = time - k.struck > QUIET ? 1 : k.blows + 1;
        k.struck = time;
        k.whole = false;
        if (k.quiet == null || k.blows < k.enough) {
            return;
        }
        Set<Field> in = new java.util.LinkedHashSet<>(lists);
        in.addAll(found);
        for (Field f : in) {
            Object list = read(f);
            if (list == null || k.quiet.contains(list)) {
                continue;
            }
            for (Object name : k.names) {
                if (holds(list, name)) {
                    boolean off = takeOff(list, f, name, 0);
                }
            }
        }
    }

    private static boolean holdsAny(Object list, Object[] names) {
        for (Object name : names) {
            if (holds(list, name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean holds(Object list, Object id) {
        try {
            if (list instanceof Map<?, ?> m) {
                return !m.isEmpty() && m.containsKey(id);
            }
            return list instanceof Collection<?> c && !c.isEmpty() && (list instanceof Set || c.size() < MOST)
                    && c.contains(id);
        } catch (Throwable t) {
            return false; // sorted, or for another kind of key
        }
    }

    private static boolean takeOff(Object list, Field field, Object id, int depth) {
        Collection<?> all = list instanceof Map<?, ?> m ? m.keySet() : (Collection<?>) list;
        try {
            if (list instanceof Map<?, ?> m) {
                m.remove(id);
            } else {
                all.remove(id);
            }
        } catch (Throwable ignored) {
        }
        if (!holds(list, id)) {
            return true;
        }
        // its own methods refuse: what it is made of does not
        if (depth < 3) {
            for (Class<?> c = list.getClass(); c != null && LoadedClasses.isOfAMod(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    try {
                        RawReflect.open(f);
                        Object part = f.get(list);
                        if (part != list && holds(part, id)) {
                            takeOff(part, null, id, depth + 1);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (!holds(list, id)) {
            return true;
        }
        try {
            for (Iterator<?> it = all.iterator(); it.hasNext(); ) {
                if (id.equals(it.next())) {
                    it.remove();
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (!holds(list, id)) {
            return true;
        }
        if (field == null) {
            return false;
        }
        Object copy = ContainerRewrite.filteredCopy(list, key -> !id.equals(key), v -> !id.equals(v));
        return copy != null && field.getType().isInstance(copy) && ContainerRewrite.write(field, null, copy);
    }
}
