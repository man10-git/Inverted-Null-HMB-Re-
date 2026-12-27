package com.hmbre.verify;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds where a body really keeps its health, for those that do not use the game's own.
 *
 * <p>Nothing is known by name: a place counts when it holds the number {@link LivingEntity#getHealth}
 * reports, and it stays changed only when emptying it lowers what is reported. Everything else gets
 * its value back.</p>
 */
final class VitalScan {

    private interface Place {
        Number get() throws Exception;

        void set(Number value) throws Exception;
    }

    private record Found(String name, Place place) {}

    private VitalScan() {}

    /** Empties the body's health. Returns the places it was in, null when none was found. */
    static String drain(LivingEntity e) {
        List<String> hit = new ArrayList<>();
        for (Found f : places(e)) {
            float health = e.getHealth();
            if (e.isDeadOrDying() || !(health > 0.0F)) {
                break;
            }
            try {
                Number old = f.place.get();
                if (old == null || !same(old.floatValue(), health)) {
                    continue;
                }
                f.place.set(0);
                if (e.isDeadOrDying() || e.getHealth() < health) {
                    hit.add(f.name);
                } else {
                    f.place.set(old);
                }
            } catch (Throwable ignored) {
                // not writable: not a way in
            }
        }
        return hit.isEmpty() ? null : String.join(", ", hit);
    }

    private static boolean same(float a, float b) {
        return a == b || Math.abs(a - b) <= 0.51F && Math.abs(a - b) <= Math.abs(b) * 0.05F;
    }

    private static List<Found> places(LivingEntity e) {
        List<Found> out = new ArrayList<>();
        for (Class<?> c = e.getClass(); foreign(c); c = c.getSuperclass()) {
            for (Field f : fields(c)) {
                try {
                    f.setAccessible(true);
                    if (Modifier.isStatic(f.getModifiers())) {
                        if (f.get(null) instanceof EntityDataAccessor<?> key) {
                            synced(out, e, key, c.getSimpleName() + "." + f.getName());
                        }
                        continue;
                    }
                    if (number(f.getType())) {
                        plain(out, e, f, c.getSimpleName() + "." + f.getName());
                        continue;
                    }
                    // one step further: a component of the mod that holds the numbers
                    Object part = f.getType().isPrimitive() ? null : f.get(e);
                    for (Class<?> p = part == null ? null : part.getClass();
                         foreign(p) && !(part instanceof net.minecraft.world.entity.Entity); p = p.getSuperclass()) {
                        for (Field inner : fields(p)) {
                            if (!Modifier.isStatic(inner.getModifiers()) && number(inner.getType())) {
                                inner.setAccessible(true);
                                plain(out, part, inner, c.getSimpleName() + "." + f.getName() + "." + inner.getName());
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // unreadable: not a way in
                }
            }
        }
        return out;
    }

    private static Field[] fields(Class<?> c) {
        try {
            return c.getDeclaredFields();
        } catch (Throwable missingClass) {
            return new Field[0];
        }
    }

    /** A class of a mod: the game's and the JDK's keep no second health. */
    private static boolean foreign(Class<?> c) {
        return c != null && !c.isArray() && c.getClassLoader() != null && !c.getName().startsWith("net.minecraft.")
                && !c.getName().startsWith("net.minecraftforge.");
    }

    private static boolean number(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == Float.class || t == Double.class || t == Integer.class || t == Long.class;
    }

    private static Object as(Class<?> t, Number v) {
        return t == float.class || t == Float.class ? (Object) v.floatValue()
                : t == double.class || t == Double.class ? (Object) v.doubleValue()
                : t == int.class || t == Integer.class ? (Object) v.intValue() : (Object) v.longValue();
    }

    private static void plain(List<Found> out, Object owner, Field f, String name) {
        if (Modifier.isFinal(f.getModifiers())) {
            return;
        }
        out.add(new Found(name, new Place() {
            @Override
            public Number get() throws Exception {
                return (Number) f.get(owner);
            }

            @Override
            public void set(Number value) throws Exception {
                f.set(owner, as(f.getType(), value));
            }
        }));
    }

    @SuppressWarnings("unchecked")
    private static void synced(List<Found> out, LivingEntity e, EntityDataAccessor<?> key, String name) {
        if (!(e.getEntityData().get(key) instanceof Number)) {
            return;
        }
        out.add(new Found(name, new Place() {
            @Override
            public Number get() {
                return (Number) e.getEntityData().get(key);
            }

            @Override
            public void set(Number value) {
                e.getEntityData().set((EntityDataAccessor<Object>) key, as(get().getClass(), value));
            }
        }));
    }
}
