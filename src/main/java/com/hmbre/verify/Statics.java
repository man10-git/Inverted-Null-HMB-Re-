package com.hmbre.verify;

import com.hmbre.agent.Firm;
import com.hmbre.agent.Hooks;
import com.hmbre.agent.Vault;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.RawReflect;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The constants of this mod. A static final field is nothing of the sort for whoever writes to memory
 * directly: it can be emptied or exchanged, and the tables it leads to can be zeroed. The mod would
 * go on without its colours, its layouts or the names of its own things, or stop with an exception.
 * All of them are noted down once and put back when they are different.
 *
 * <p>This class has no constants itself, for the same reason: what it needs is in one drawer of the
 * {@link Vault}, and the number of that is part of the code.</p>
 */
public final class Statics {

    /** Tells what was put back (diagnostics: a change of its own that is not marked as one). */
    private static void tell(State s, long at, Object base) {
        if (s.tell) {
            for (Class<?> c : s.known) {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()
                            && s.unsafe.staticFieldOffset(f) == at && s.unsafe.staticFieldBase(f) == base) {
                    }
                }
            }
        }
    }

    private static final class Constant {
        final Object base;
        final long at;
        final Object value;
        /** The array itself, or that of a text, and what was in it. */
        final Object table;
        final Object copy;

        Constant(Object base, long at, Object value, Object table) {
            this.base = base;
            this.at = at;
            this.value = value;
            this.table = table;
            this.copy = table == null ? null : copyOf(table);
        }
    }

    /** A field that is {@link Firm}: its last value, or what was in the container it leads to. */
    private static final class Kept {
        final Object base;
        final long at;
        final boolean container;
        Object value;
        Object[] in = {};

        Kept(Object base, long at, Object value, boolean container) {
            this.base = base;
            this.at = at;
            this.value = value;
            this.container = container;
        }
    }

    private static final class State {
        final sun.misc.Unsafe unsafe = unsafe();
        final long text = text(this.unsafe);
        final List<Constant> all = new ArrayList<>();
        final List<Kept> kept = new ArrayList<>();
        final List<Class<?>> waiting = new ArrayList<>();
        final boolean tell = Boolean.getBoolean("hmbre.image.tell");
        final List<Class<?>> known = new ArrayList<>();
        /** The same as {@link #all}, for looking through it without a lock. */
        volatile Constant[] quick = {};
        volatile long looked;
        long seen;
        long calls;
        boolean told;
    }

    private static final long DRAWER = -1L;
    private static final int TABLES_EVERY = 20;
    private static final long GLANCE = 1_000_000L;

    private static State state() {
        State s = Vault.get(DRAWER);
        if (s == null) {
            s = new State();
            Vault.set(DRAWER, s);
            Vault.set(Hooks.MENDER, (Runnable) Statics::mend);
        }
        return s;
    }

    private Statics() {}

    private static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static long text(sun.misc.Unsafe unsafe) {
        try {
            return unsafe.objectFieldOffset(String.class.getDeclaredField("value"));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1L;
        }
    }

    private static Object copyOf(Object table) {
        int n = Array.getLength(table);
        Object copy = Array.newInstance(table.getClass().getComponentType(), n);
        System.arraycopy(table, 0, copy, 0, n);
        return copy;
    }

    /** Once a tick from either side. */
    public static synchronized void keep() {
        State s = state();
        long call = ++s.calls;
        putBack(s, call % TABLES_EVERY == 0); // first of all: what comes next needs its own constants
        if (call % TABLES_EVERY == 1) {
            note(s);
        }
    }

    /** Before each piece of work: whether anything is missing. Costs next to nothing. */
    public static void glance() {
        State s = state();
        long now = System.nanoTime();
        if (now - s.looked < GLANCE) {
            return;
        }
        s.looked = now;
        for (Constant c : s.quick) {
            if (s.unsafe.getObject(c.base, c.at) != c.value) {
                mend();
                return;
            }
        }
    }

    /** Something went wrong in this mod's own code: everything is looked at. */
    public static synchronized void mend() {
        putBack(state(), true);
    }

    private static void putBack(State s, boolean tables) {
        int n = 0;
        for (Constant c : s.all) {
            if (s.unsafe.getObject(c.base, c.at) != c.value) {
                s.unsafe.putObjectVolatile(c.base, c.at, c.value);
                tell(s, c.at, c.base);
                n++;
            }
            if (tables && c.table != null && !same(c.table, c.copy)) {
                System.arraycopy(c.copy, 0, c.table, 0, Array.getLength(c.copy));
                tell(s, c.at, c.base);
                n++;
            }
        }
        for (Kept k : s.kept) {
            Object now = s.unsafe.getObject(k.base, k.at);
            if (now == null && k.value != null) {
                s.unsafe.putObjectVolatile(k.base, k.at, k.value);
                tell(s, k.at, k.base);
                n++;
            } else if (now != null && !k.container) {
                k.value = now;
            }
            if (k.container) {
                int back = refill(k, tables);
                if (back > 0) {
                    tell(s, k.at, k.base);
                }
                n += back;
            }
        }
        if (n > 0 && !s.told) {
            s.told = true;
        }
    }

    /** Puts back what is no longer in the container. */
    @SuppressWarnings("unchecked")
    private static int refill(Kept k, boolean closely) {
        java.util.Collection<Object> in = k.value instanceof java.util.Map<?, ?> m
                ? (java.util.Collection<Object>) (Object) m.entrySet() : (java.util.Collection<Object>) k.value;
        if (in.size() == k.in.length && !closely) {
            return 0;
        }
        int n = 0;
        for (Object o : k.in) {
            if (k.value instanceof java.util.Map<?, ?> m) {
                java.util.Map.Entry<Object, Object> e = (java.util.Map.Entry<Object, Object>) o;
                if (((java.util.Map<Object, Object>) m).putIfAbsent(e.getKey(), e.getValue()) == null) {
                    n++;
                }
            } else if (!in.contains(o)) {
                in.add(o);
                n++;
            }
        }
        if (in.size() != k.in.length) {
            List<Object> all = new ArrayList<>();
            for (Object o : in) {
                all.add(o instanceof java.util.Map.Entry<?, ?> e ? java.util.Map.entry(e.getKey(), e.getValue()) : o);
            }
            k.in = all.toArray();
        }
        return n;
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof Object[] x) {
            Object[] y = (Object[]) b;
            for (int i = 0; i < x.length; i++) {
                if (x[i] != y[i]) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof float[] x) {
            return Arrays.equals(x, (float[]) b);
        }
        if (a instanceof double[] x) {
            return Arrays.equals(x, (double[]) b);
        }
        if (a instanceof int[] x) {
            return Arrays.equals(x, (int[]) b);
        }
        if (a instanceof long[] x) {
            return Arrays.equals(x, (long[]) b);
        }
        if (a instanceof byte[] x) {
            return Arrays.equals(x, (byte[]) b);
        }
        if (a instanceof char[] x) {
            return Arrays.equals(x, (char[]) b);
        }
        if (a instanceof short[] x) {
            return Arrays.equals(x, (short[]) b);
        }
        return a instanceof boolean[] x && Arrays.equals(x, (boolean[]) b);
    }

    /** Classes that have been used for the first time since the last look. */
    private static void note(State s) {
        s.seen = LoadedClasses.since(s.seen, c -> {
            if (c.getModule() == Statics.class.getModule()) {
                s.waiting.add(c);
            }
        });
        s.waiting.removeIf(c -> {
            if (s.unsafe.shouldBeInitialized(c)) {
                return false;
            }
            if (s.tell) {
                s.known.add(c);
            }
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()
                        && (Modifier.isFinal(f.getModifiers()) || f.isAnnotationPresent(Firm.class))) {
                    add(s, f);
                }
            }
            return true;
        });
        if (s.quick.length != s.all.size()) {
            s.quick = s.all.toArray(new Constant[0]);
        }
    }

    private static void add(State s, Field f) {
        try {
            Object base = s.unsafe.staticFieldBase(f);
            long at = s.unsafe.staticFieldOffset(f);
            Object value = s.unsafe.getObject(base, at);
            boolean fixed = Modifier.isFinal(f.getModifiers());
            if (f.isAnnotationPresent(Firm.class)) {
                s.kept.add(new Kept(base, at, value, fixed));
            }
            if (value == null || !fixed) {
                return;
            }
            Object table = value.getClass().isArray() && !f.isAnnotationPresent(Loose.class) ? value
                    : value instanceof String && s.text >= 0L ? s.unsafe.getObject(value, s.text) : null;
            s.all.add(new Constant(base, at, value, table));
        } catch (RuntimeException ignored) {
            // records and hidden classes keep their fields to themselves, also from others
        }
    }
}
