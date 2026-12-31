package com.hmbre.verify;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Asks the mod a body comes from to end it, where it has a way to do so: a static method that is given
 * the body and whose name says in everyday words that it ends it ({@link com.hmbre.agent.Verbs}).
 *
 * <p>Some mods keep a list of their dead and show every body that is not on it, so that taking it out
 * of the game's structures is not enough. Only the mod of the body is asked, and only through
 * methods whose other arguments can be told from their types.
 *
 * <p>It is the last thing tried: what such a method does besides, and whether its mod writes that down
 * for good, is not known. So nobody is asked about a body that is gone already, and as soon as one of
 * them was enough the others are left alone. What was found is kept for 30 s.
 */
public final class ModKillHooks {

    private record Found(long at, List<Method> methods) {}

    private static final long FOUND_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<Class<?>, Found>>lay(java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>()));

    private static com.hmbre.agent.Vault.Cell<java.util.Map<Class<?>, Found>> FOUND() {
        return new com.hmbre.agent.Vault.Cell<>(FOUND_AT);
    }

    /** Still counted among the entities of the level, by whatever answers for them. */
    private static boolean stillThere(ServerLevel level, Entity entity) {
        if (level.getEntity(entity.getUUID()) == entity) {
            return true;
        }
        for (Entity e : level.getAllEntities()) {
            if (e == entity) {
                return true;
            }
        }
        return false;
    }

    /** @return how many of them were asked */
    public static int invoke(ServerLevel level, Entity entity) {
        if (com.hmbre.verify.GenericSparringMob.spared(entity)) {
            return 0;
        }
        if (level == null || entity == null || !stillThere(level, entity)) {
            return 0;
        }
        java.util.List<Method> hooks = methods(entity);
        int asked = 0;
        for (Method m : hooks) {
            if (asked > 0 && !stillThere(level, entity)) {
                break;
            }
            asked++;
            try {
                com.hmbre.util.RawReflect.open(m);
                m.invoke(null, arguments(m, level, entity));
            } catch (Throwable t) {
            }
        }
        return asked;
    }

    private static List<Method> methods(Entity entity) {
        Class<?> body = entity.getClass();
        long now = System.nanoTime();
        Found known = FOUND().get().get(body);
        if (known != null && now - known.at < 30_000_000_000L) {
            return known.methods;
        }
        java.util.Set<Class<?>> classes = new java.util.LinkedHashSet<>();
        String own = body.getName();
        if (!own.startsWith("net.minecraft.") && !own.startsWith("com.hmbre.")) {
            java.util.Collections.addAll(classes, com.hmbre.util.OwnerClasses.of(body));
        }
        List<Method> found = new ArrayList<>();
        for (Class<?> c : classes) {
            if (c == null || c.getName().startsWith("com.hmbre.") || c.getName().startsWith("java.")
                    || c.getName().startsWith("javax.") || c.getName().startsWith("jdk.")
                    || c.getName().startsWith("sun.") || c.getName().startsWith("com.sun.")) {
                continue;
            }
            try {
                for (Method m : com.hmbre.util.RawReflect.methods(c)) {
                    if (isKillHook(m, body)) {
                        found.add(m);
                    }
                }
            } catch (Throwable ignored) {
                // names a class that is not there
            }
        }
        FOUND().get().put(body, new Found(now, found));
        return found;
    }

    private static boolean isKillHook(Method m, Class<?> body) {
        if (!Modifier.isStatic(m.getModifiers()) || !com.hmbre.agent.Verbs.endsBody(m.getName())) {
            return false;
        }
        Class<?> result = m.getReturnType();
        if (result != void.class && result != boolean.class && result != Boolean.class) {
            return false;
        }
        boolean taken = false;
        for (Class<?> p : m.getParameterTypes()) {
            if (!taken && Entity.class.isAssignableFrom(p) && p.isAssignableFrom(body)) {
                taken = true; // the first one is the body, others are who did it: nobody
            } else if (!known(p)) {
                return false;
            }
        }
        return taken;
    }

    private static boolean known(Class<?> p) {
        return p.isAssignableFrom(ServerLevel.class) && net.minecraft.world.level.Level.class.isAssignableFrom(p)
                || p == Entity.RemovalReason.class || Entity.class.isAssignableFrom(p)
                || p == net.minecraft.world.damagesource.DamageSource.class;
    }

    private static Object[] arguments(Method m, ServerLevel level, Entity entity) {
        Class<?>[] types = m.getParameterTypes();
        Object[] out = new Object[types.length];
        boolean taken = false;
        for (int i = 0; i < types.length; i++) {
            if (!taken && Entity.class.isAssignableFrom(types[i]) && types[i].isInstance(entity)) {
                out[i] = entity;
                taken = true;
            } else if (net.minecraft.world.level.Level.class.isAssignableFrom(types[i])) {
                out[i] = level;
            } else if (types[i] == Entity.RemovalReason.class) {
                out[i] = Entity.RemovalReason.KILLED;
            } else if (types[i] == net.minecraft.world.damagesource.DamageSource.class) {
                out[i] = level.damageSources().genericKill();
            }
        }
        return out;
    }

    private ModKillHooks() {}
}
