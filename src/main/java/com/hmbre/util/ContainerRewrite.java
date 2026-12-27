package com.hmbre.util;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Last-resort removal for containers whose {@code remove()}, {@code containsKey()} and
 * {@code entrySet().iterator().remove()} are all vetoed (a guarded boss registry that silently
 * refuses every removal API, which is exactly what "purged 0 but still present" means).
 *
 * <p>Instead of fighting the vetoes, build a FILTERED COPY of the container (same class when
 * possible, stock implementation otherwise) and write it back over the field - array slots are
 * written directly, and static final fields are written through {@code sun.misc.Unsafe}. The
 * guarded map never gets a chance to object because it is simply replaced.
 */
public final class ContainerRewrite {

    /** Builds a same-type copy containing only entries/elements accepted by the predicates. */
    public static Object filteredCopy(Object container, Predicate<Object> keepKey,
                                      Predicate<Object> keepValue) {
        if (container instanceof Map<?, ?> map) {
            Object copy = newContainer(container);
            if (copy == null) {
                return null;
            }
            try {
                @SuppressWarnings("unchecked")
                Map<Object, Object> out = (Map<Object, Object>) copy;
                boolean any = false;
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (keepKey.test(e.getKey()) && keepValue.test(e.getValue())) {
                        out.put(e.getKey(), e.getValue());
                        any = true;
                    }
                }
                return any && out.isEmpty() ? null : out; // it lets nobody in: the others would be lost
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (container instanceof Collection<?> collection) {
            Object copy = newContainer(container);
            if (copy == null) {
                return null;
            }
            try {
                @SuppressWarnings("unchecked")
                Collection<Object> out = (Collection<Object>) copy;
                List<Object> kept = new ArrayList<>();
                for (Object v : collection) {
                    if (keepValue.test(v)) {
                        kept.add(v);
                        out.add(v);
                    }
                }
                if (out.size() < kept.size() && !(out instanceof Set)) {
                    // it lets nobody add either: what is to stay must not be lost with the rest
                    return out instanceof ArrayList<?> list && fill(list, kept) ? out : null;
                }
                return out.isEmpty() && !kept.isEmpty() ? null : out;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static final Field ITEMS = storage("elementData");
    private static final Field SIZE = storage("size");

    private static Field storage(String name) {
        for (Field f : RawReflect.fields(ArrayList.class)) {
            if (f.getName().equals(name)) {
                return f;
            }
        }
        return null;
    }

    /** Writes the contents of a list whose own methods refuse. */
    private static boolean fill(ArrayList<?> list, List<Object> with) {
        try {
            ITEMS.set(list, with.toArray(new Object[0]));
            SIZE.setInt(list, with.size());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Takes these very objects out of a list or out of the values of a map, and nothing else.
     *
     * @param field where the container is kept, null if it is not kept in a field
     * @return whether they are out
     */
    public static boolean remove(Object container, Field field, Set<Object> out) {
        Collection<?> all = container instanceof Map<?, ?> m ? m.values() : (Collection<?>) container;
        try {
            all.removeIf(out::contains);
        } catch (Throwable ignored) {
        }
        if (!holds(all, out)) {
            return true;
        }
        if (container instanceof ArrayList<?> list) {
            List<Object> kept = new ArrayList<>();
            for (Object o : list.toArray()) {
                if (!out.contains(o)) {
                    kept.add(o);
                }
            }
            if (fill(list, kept) && !holds(list, out)) {
                return true;
            }
        }
        Object copy = field == null ? null : filteredCopy(container, k -> true, v -> !out.contains(v));
        return copy != null && field.getType().isInstance(copy) && write(field, null, copy);
    }

    /**
     * A container that refuses is mostly a wrapper: the one it wraps does not.
     *
     * @return whether the wrapper holds none of them any more
     */
    public static boolean removeWithin(Object wrapper, Collection<?> keys) {
        java.util.function.BooleanSupplier left = () -> keys.stream().anyMatch(k ->
                wrapper instanceof Map<?, ?> m ? m.containsKey(k) : ((Collection<?>) wrapper).contains(k));
        for (Object at = wrapper; at != null; ) {
            Object inner = null;
            for (Class<?> c = at.getClass(); c != null && inner == null; c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    try {
                        if (!Modifier.isStatic(f.getModifiers()) && f.get(at) != at
                                && (f.get(at) instanceof Map<?, ?> m ? keys.stream().anyMatch(m::containsKey)
                                : f.get(at) instanceof Collection<?> l && keys.stream().anyMatch(l::contains))) {
                            inner = f.get(at);
                            break;
                        }
                    } catch (Throwable ignored) {
                        // keyed by something else
                    }
                }
            }
            if (inner != null) {
                try {
                    for (Object k : keys) {
                        if (inner instanceof Map<?, ?> m) {
                            m.remove(k);
                        } else {
                            ((Collection<?>) inner).remove(k);
                        }
                    }
                } catch (Throwable ignored) {
                    // refuses as well: one further in
                }
            }
            if (!left.getAsBoolean()) {
                return true;
            }
            at = inner;
        }
        return false;
    }

    private static boolean holds(Collection<?> all, Set<Object> any) {
        for (Object o : all.toArray()) {
            if (any.contains(o)) {
                return true;
            }
        }
        return false;
    }

    private static Object newContainer(Object container) {
        Class<?> type = container.getClass();
        try {
            Constructor<?> ctor = type.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Throwable ignored) {
        }
        // Interface-typed fields tolerate a stock implementation.
        if (container instanceof Map) {
            return new LinkedHashMap<>();
        }
        if (container instanceof Set) {
            return new HashSet<>();
        }
        if (container instanceof List) {
            return new ArrayList<>();
        }
        return null;
    }

    /** Writes a field, falling back to Unsafe for static final / otherwise inaccessible fields. */
    public static boolean write(Field field, Object owner, Object value) {
        try {
            field.setAccessible(true);
            field.set(owner, value);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Object unsafe = unsafe();
            Class<?> uc = unsafe.getClass();
            if (owner == null || Modifier.isStatic(field.getModifiers())) {
                Object base = uc.getMethod("staticFieldBase", Field.class).invoke(unsafe, field);
                long offset = (Long) uc.getMethod("staticFieldOffset", Field.class)
                        .invoke(unsafe, field);
                uc.getMethod("putObject", Object.class, long.class, Object.class)
                        .invoke(unsafe, base, offset, value);
            } else {
                long offset = (Long) uc.getMethod("objectFieldOffset", Field.class)
                        .invoke(unsafe, field);
                uc.getMethod("putObject", Object.class, long.class, Object.class)
                        .invoke(unsafe, owner, offset, value);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object unsafe() throws Exception {
        Class<?> uc = Class.forName("sun.misc.Unsafe");
        Field f = uc.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return f.get(null);
    }

    private ContainerRewrite() {}
}
