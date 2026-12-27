package com.hmbre.util;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.SoftReference;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads a class the way the virtual machine knows it.
 *
 * <p>{@link Class#getDeclaredFields()} answers from a cache inside the class object. A mod can empty
 * that cache, and then its class seems to have no members; or it can live in a module that opens its
 * packages to nobody. Neither changes what the class is. Falls back to the ordinary calls when the
 * lookup is not available.</p>
 */
public final class RawReflect {

    private static final Field[] NO_FIELDS = {};
    private static final Method[] NO_METHODS = {};
    private static final MethodHandle FIELDS;
    private static final MethodHandle METHODS;
    private static final MethodHandle OPEN;

    static {
        MethodHandle fields = null;
        MethodHandle methods = null;
        MethodHandle open = null;
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
            Field trusted = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            MethodHandles.Lookup lookup = (MethodHandles.Lookup) unsafe.getObject(
                    unsafe.staticFieldBase(trusted), unsafe.staticFieldOffset(trusted));
            fields = lookup.findVirtual(Class.class, "getDeclaredFields0",
                    MethodType.methodType(Field[].class, boolean.class));
            methods = lookup.findVirtual(Class.class, "getDeclaredMethods0",
                    MethodType.methodType(Method[].class, boolean.class));
            open = lookup.findVirtual(AccessibleObject.class, "setAccessible0",
                    MethodType.methodType(boolean.class, boolean.class));
        } catch (Throwable ignored) {
        }
        FIELDS = fields;
        METHODS = methods;
        OPEN = open;
    }

    private RawReflect() {}

    /** Asking the virtual machine makes every field anew; searches ask for thousands of classes. */
    private static final ClassValue<AtomicReference<SoftReference<Field[]>>> KNOWN = new ClassValue<>() {
        @Override
        protected AtomicReference<SoftReference<Field[]>> computeValue(Class<?> type) {
            return new AtomicReference<>();
        }
    };

    /** Fields declared by {@code type}, already accessible where that is possible. */
    public static Field[] fields(Class<?> type) {
        AtomicReference<SoftReference<Field[]>> known = KNOWN.get(type);
        SoftReference<Field[]> ref = known.get();
        Field[] out = ref == null ? null : ref.get();
        if (out == null) {
            out = read(type);
            if (out.length > 0) { // nothing may also mean that it could not be told just now
                known.set(new SoftReference<>(out));
            }
        }
        return out.length == 0 ? out : out.clone();
    }

    private static Field[] read(Class<?> type) {
        Field[] out = null;
        try {
            out = FIELDS == null ? type.getDeclaredFields() : (Field[]) FIELDS.invokeExact(type, false);
        } catch (Throwable t) {
            try {
                out = type.getDeclaredFields();
            } catch (Throwable ignored) {
            }
        }
        if (out == null) {
            return NO_FIELDS;
        }
        for (Field f : out) {
            open(f);
        }
        return out;
    }

    /** Methods declared by {@code type}. */
    public static Method[] methods(Class<?> type) {
        try {
            return METHODS == null ? type.getDeclaredMethods() : (Method[]) METHODS.invokeExact(type, false);
        } catch (Throwable t) {
            try {
                return type.getDeclaredMethods();
            } catch (Throwable ignored) {
                return NO_METHODS;
            }
        }
    }

    public static void open(AccessibleObject member) {
        try {
            if (OPEN != null) {
                boolean done = (boolean) OPEN.invokeExact(member, true);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            member.setAccessible(true);
        } catch (Throwable ignored) {
        }
    }
}
