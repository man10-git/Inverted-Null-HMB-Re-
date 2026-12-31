package com.hmbre.util;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;

/**
 * What the code of a loaded class calls, as it runs now, whoever has written into it on the way. The
 * virtual machine keeps the names for its own use; neither the file nor an agent is needed.
 */
public final class PoolReader {

    private static final MethodHandle POOL;
    private static final MethodHandle SIZE;
    private static final MethodHandle TAG;
    private static final MethodHandle MEMBER;

    static {
        MethodHandle pool = null;
        MethodHandle size = null;
        MethodHandle tag = null;
        MethodHandle member = null;
        try {
            for (Method m : RawReflect.methods(Class.class)) {
                if (m.getName().equals("getConstantPool")) {
                    RawReflect.open(m);
                    pool = MethodHandles.lookup().unreflect(m).asType(MethodType.methodType(Object.class, Class.class));
                    for (Method p : RawReflect.methods(m.getReturnType())) {
                        RawReflect.open(p);
                        switch (p.getName()) {
                            case "getSize" -> size = MethodHandles.lookup().unreflect(p)
                                    .asType(MethodType.methodType(int.class, Object.class));
                            case "getTagAt" -> tag = MethodHandles.lookup().unreflect(p)
                                    .asType(MethodType.methodType(Object.class, Object.class, int.class));
                            case "getMemberRefInfoAt" -> member = MethodHandles.lookup().unreflect(p)
                                    .asType(MethodType.methodType(String[].class, Object.class, int.class));
                            default -> { }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            pool = null; // another virtual machine: callers do without
        }
        POOL = size == null || tag == null || member == null ? null : pool;
        SIZE = size;
        TAG = tag;
        MEMBER = member;
    }

    private PoolReader() {}

    public static boolean works() {
        return POOL != null;
    }

    /** @param to the class (with dots) a method is called on, and its name and descriptor */
    public static void calls(Class<?> in, BiConsumer<String, String> to) {
        if (POOL == null || in.isArray() || in.isPrimitive()) {
            return;
        }
        try {
            Object pool = (Object) POOL.invokeExact(in);
            int size = (int) SIZE.invokeExact(pool);
            for (int i = 1; i < size; i++) {
                Object tag = (Object) TAG.invokeExact(pool, i);
                String kind = ((Enum<?>) tag).name();
                if (kind.equals("METHODREF") || kind.equals("INTERFACEMETHODREF")) {
                    String[] m = (String[]) MEMBER.invokeExact(pool, i);
                    to.accept(m[0].replace('/', '.'), m[1] + m[2]);
                }
            }
        } catch (Throwable ignored) {
            // not linked yet: it calls nobody so far
        }
    }
}
