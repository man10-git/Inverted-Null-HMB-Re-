package com.hmbre.kill;

import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.ModClasses;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Some bosses are a plain object in a list of their mod, and the entity is only what it moves about:
 * erase the entity and the object makes a new one. Such a driver is known by its links alone. It
 * belongs to the body's mod, lives in a level, sits in a list the mod keeps for good, and it and the
 * body hold each other, or one of them the other. It is taken out of those lists and its boss bar goes;
 * everything else of the mod stays as it is. What a mod saves of its bosses it saves from those lists,
 * so no file has to be touched.
 */
public final class BodyDrivers {

    private static final String[] GAME = {"java.", "javax.", "jdk.", "sun.", "net.minecraft.", "net.minecraftforge.",
            "com.mojang.", "it.unimi.", "com.google.", "org.", "cpw.mods.", "io.netty."};
    private static final int KEEP_TICKS = 100;

    private record Mod(Class<?>[] classes, long until) {}

    /** Server and client thread both come here in single player. */
    private static final long MODS_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Mod>>lay(Collections.synchronizedMap(new HashMap<>()));

    private static com.hmbre.agent.Vault.Cell<Map<String, Mod>> MODS() {
        return new com.hmbre.agent.Vault.Cell<>(MODS_AT);
    }

    private static final ClassValue<Field[]> HELD = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !ofGame(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private BodyDrivers() {}

    private static boolean ofGame(Class<?> c) {
        if (ModClasses.isModPrivate(c)) {
            return false; // whatever it calls itself
        }
        String n = c.getName();
        for (String p : GAME) {
            if (n.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static Object get(Field f, Object of) {
        try {
            return f.get(of);
        } catch (Throwable t) {
            return null;
        }
    }

    /** A plain object of a mod that is somewhere in a level. */
    private static boolean lives(Object o) {
        if (o == null || o instanceof Entity || o instanceof Level || o instanceof Enum<?> || ofGame(o.getClass())) {
            return false;
        }
        for (Field f : HELD.get(o.getClass())) {
            if (Level.class.isAssignableFrom(f.getType()) || linkType(f)) {
                Object v = get(f, o);
                if (v instanceof Level || v instanceof Entity) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A field for a body of the mod's own. A target or an owner is any creature, so it does not count. */
    private static boolean linkType(Field f) {
        return Entity.class.isAssignableFrom(f.getType()) && !ofGame(f.getType());
    }

    private static boolean same(Entity a, Entity b) {
        return a == b || a.getUUID().equals(b.getUUID());
    }

    /** 1: moves this body, -1: moves another kind of body, 0: does not say. */
    private static int link(Object driver, Entity body) {
        int says = 0;
        for (Field f : HELD.get(driver.getClass())) {
            if (linkType(f) && get(f, driver) instanceof Entity e) {
                if (same(e, body)) {
                    return 1;
                }
                says = -1;
            }
        }
        return says;
    }

    /** The bodies a driver of this mod moves; empty for anything else. */
    private static Class<?>[] mod(Class<?> body) {
        long now = System.nanoTime() / 50_000_000L;
        Mod known = MODS().get().get(body.getName());
        if (known == null || now > known.until) {
            Set<Class<?>> all = new LinkedHashSet<>();
            Collections.addAll(all, OwnerClasses.of(body));
            if (ModClasses.isModPrivate(body)) {
                all.addAll(OwnerClasses.loadedBy(body.getClassLoader()));
            }
            known = new Mod(all.toArray(new Class<?>[0]), now + KEEP_TICKS);
            MODS().get().put(body.getName(), known);
        }
        return known.classes;
    }

    /** @return how many drivers of this body were taken out of their mod's lists */
    public static int release(Entity body) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return 0;
        }
        if (body == null || body instanceof Player || ofGame(body.getClass())
                || body.getClass().getName().startsWith("com.hmbre.")) {
            return 0;
        }
        try {
            Set<Object> held = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Field f : HELD.get(body.getClass())) {
                Object v = get(f, body);
                if (lives(v) && (link(v, body) >= 0 || movesItsKind(v, body))) {
                    held.add(v);
                }
            }
            Set<Object> gone = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Class<?> c : mod(body.getClass())) {
                for (Field f : LoadedClasses.statics(c)) {
                    cut(get(f, null), f, body, held, gone, 0);
                }
            }
            for (Object driver : gone) {
                bars(driver);
            }
            return gone.size();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** It may have a new body already: the one it knows is of the same kind then. */
    private static boolean movesItsKind(Object driver, Entity body) {
        for (Field f : HELD.get(driver.getClass())) {
            if (linkType(f) && get(f, driver) instanceof Entity e
                    && !ModClasses.sameSimpleClass(e.getClass(), body.getClass())) {
                return false;
            }
        }
        return true;
    }

    private static void cut(Object list, Field field, Entity body, Set<Object> held, Set<Object> gone, int depth) {
        if (!(list instanceof Map<?, ?> || list instanceof Collection<?>)) {
            return;
        }
        Set<Object> out = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (Object o : (list instanceof Map<?, ?> m ? m.values() : (Collection<?>) list).toArray()) {
                if (held.contains(o) || lives(o) && link(o, body) > 0) {
                    out.add(o);
                } else if (depth < 2) {
                    cut(o, null, body, held, gone, depth + 1); // by level, by player
                }
            }
        } catch (Throwable ignored) {
            return; // does not want to be read
        }
        if (!out.isEmpty() && ContainerRewrite.remove(list, field, out)) {
            gone.addAll(out);
        }
    }

    private static void bars(Object driver) {
        for (Field f : HELD.get(driver.getClass())) {
            if (get(f, driver) instanceof ServerBossEvent bar) {
                try {
                    bar.removeAllPlayers();
                    bar.setVisible(false);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
