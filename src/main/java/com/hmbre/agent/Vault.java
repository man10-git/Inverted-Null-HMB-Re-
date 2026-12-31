package com.hmbre.agent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Where HMB keeps what others must not get hold of.
 *
 * <p>Whoever looks for something in the memory of the game starts at the static fields of all
 * classes, at threads and at event handlers, and goes on from object to object. What is found is
 * emptied, exchanged or struck from its list. What is in here is connected to none of that: the
 * virtual machine has a place in every class for its signers, which is no field and shows up in no
 * search. The users of the vault have a number and nothing else.</p>
 */
public final class Vault {

    /** The two classes that carry the drawers. */
    private static final class Safe {}

    private static final class Spare {}

    private static final MethodHandle SIGN = sign();
    /** Only where the virtual machine does not let us near it. */
    private static ConcurrentHashMap<Long, Object> open;

    private Vault() {}

    private static MethodHandle sign() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
            Field trusted = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup lookup = (MethodHandles.Lookup) unsafe.getObject(
                    unsafe.staticFieldBase(trusted), unsafe.staticFieldOffset(trusted));
            MethodHandle sign = lookup.findVirtual(Class.class, "setSigners",
                    MethodType.methodType(void.class, Object[].class));
            Object[] test = {new Object()};
            sign.invoke(Safe.class, test);
            Object[] back = Safe.class.getSigners();
            sign.invoke(Safe.class, (Object[]) null);
            return back != null && back.length == 1 && back[0] == test[0] ? sign : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<Long, Object> in(Class<?> carrier) {
        Object[] s = carrier.getSigners();
        return s != null && s.length == 1 && s[0] instanceof ConcurrentHashMap<?, ?> m
                ? (ConcurrentHashMap<Long, Object>) m : null;
    }

    private static ConcurrentHashMap<Long, Object> drawers() {
        ConcurrentHashMap<Long, Object> all = in(Safe.class);
        return all != null ? all : missing();
    }

    private static synchronized ConcurrentHashMap<Long, Object> missing() {
        ConcurrentHashMap<Long, Object> all = in(Safe.class);
        if (all == null) {
            all = in(Spare.class);
        }
        if (all == null) {
            all = open != null ? open : new ConcurrentHashMap<>();
            all.putIfAbsent(0L, new AtomicLong());
        }
        store(all);
        return all;
    }

    private static void store(ConcurrentHashMap<Long, Object> all) {
        if (SIGN == null) {
            open = all;
            return;
        }
        try {
            SIGN.invoke(Safe.class, new Object[]{all});
            SIGN.invoke(Spare.class, new Object[]{all});
        } catch (Throwable t) {
            open = all;
        }
    }

    /** Puts something away and returns its number. */
    public static long put(Object what) {
        ConcurrentHashMap<Long, Object> all = drawers();
        long id = ((AtomicLong) all.get(0L)).incrementAndGet();
        all.put(id, what);
        return id;
    }

    /** What has this number, or null. */
    @SuppressWarnings("unchecked")
    public static <T> T get(long id) {
        return (T) drawers().get(id);
    }

    public static void set(long id, Object what) {
        if (what == null) {
            drawers().remove(id);
        } else {
            drawers().put(id, what);
        }
    }

    /**
     * For a thread that holds on to the drawers by itself, on its stack.
     *
     * @param held what this returned the last time, null at first
     */
    public static Object hold(Object held) {
        ConcurrentHashMap<Long, Object> now = drawers();
        if (held instanceof ConcurrentHashMap<?, ?> m && m != now) {
            @SuppressWarnings("unchecked")
            ConcurrentHashMap<Long, Object> ours = (ConcurrentHashMap<Long, Object>) m;
            now.forEach(ours::putIfAbsent);
            store(ours);
            return ours;
        }
        return now;
    }

    /**
     * A counter in the vault.
     *
     * <p>Neither this nor {@link Cell}, nor a list made of a drawer, may be kept in a field. Who goes
     * through the fields and finds an object that holds nothing but a number asks it for what it can
     * give, and empties that. A class keeps the number itself, from {@code lay}, in a constant called
     * {@code ..._AT}, and has a method of the same name that makes the object anew each time: then
     * there is no object of HMB's from which anything leads into the vault.</p>
     */
    public static final class Count {
        private final long id;

        public Count(long id) {
            this.id = id;
        }

        public static long lay(long first) {
            return put(new AtomicLong(first));
        }

        private AtomicLong at() {
            AtomicLong a = Vault.get(this.id);
            if (a == null) {
                a = new AtomicLong(System.currentTimeMillis()); // only that it does not go back matters
                Vault.set(this.id, a);
            }
            return a;
        }

        public long get() {
            return at().get();
        }

        public void set(long value) {
            at().set(value);
        }

        public long incrementAndGet() {
            return at().incrementAndGet();
        }

        /** Not below this from now on. */
        public void atLeast(long value) {
            at().accumulateAndGet(value, Math::max);
        }
    }

    /** One value in the vault; see {@link Count}. */
    public static final class Cell<T> {
        private final long id;

        public Cell(long id) {
            this.id = id;
        }

        public static <T> long lay(T first) {
            return put(new Object[]{first});
        }

        public T get() {
            Object[] at = Vault.get(this.id) instanceof Object[] a ? a : null;
            @SuppressWarnings("unchecked")
            T value = at == null ? null : (T) at[0];
            return value;
        }

        public void set(T value) {
            Vault.set(this.id, new Object[]{value});
        }
    }
}
