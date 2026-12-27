package com.hmbre.agent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Finds an ALREADY-EXISTING {@link java.lang.instrument.Instrumentation} instance inside this
 * JVM by shape, and hands it to {@link HmbAgent#attachGrabbed}.
 *
 * <p>Why: another transformer host may rewrite {@code ProcessBuilder.start} to return
 * null, which kills the child-process self-attach, and -javaagent is not something a player
 * should have to configure. But a mod that already self-attached (through its own
 * attach helper) holds a live Instrumentation instance in this very JVM - and an
 * Instrumentation is not owned by whoever created it. Registering OUR transformer on it gives
 * the guards full coverage with zero player setup.
 *
 * <p>Detection is shape-only, never a mod or class name: scan every loaded class for a static
 * method returning {@code Instrumentation} (no args) or a static field of that type. Cached for
 * 10s so the periodic retry from the game loop stays cheap.
 */
public final class InstrumentationGrabber {

    private static volatile java.lang.instrument.Instrumentation cached;
    private static volatile boolean exhausted;
    private static volatile long nextScanNanos;

    private InstrumentationGrabber() {}

    /** Returns a live Instrumentation grabbed from any loaded class, or null. */
    public static java.lang.instrument.Instrumentation grab() {
        if (cached != null) {
            return cached;
        }
        if (exhausted && System.nanoTime() < nextScanNanos) {
            return null;
        }
        exhausted = true;
        nextScanNanos = System.nanoTime() + 10_000_000_000L;
        for (Class<?> c : loadedClasses()) {
            if (c == null || c.getName().startsWith("java.")
                    || c.getName().startsWith("javax.") || c.getName().startsWith("jdk.")) {
                continue;
            }
            Method[] methods;
            try {
                methods = c.getDeclaredMethods();
            } catch (Throwable ignored) {
                continue;
            }
            for (Method m : methods) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) {
                    continue;
                }
                if (m.getReturnType() != java.lang.instrument.Instrumentation.class) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object v = m.invoke(null);
                    if (v instanceof java.lang.instrument.Instrumentation inst) {
                        cached = inst;
                        return inst;
                    }
                } catch (Throwable ignored) {
                }
            }
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                if (!Modifier.isStatic(f.getModifiers())
                        || f.getType() != java.lang.instrument.Instrumentation.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof java.lang.instrument.Instrumentation inst) {
                        cached = inst;
                        return inst;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Class<?>[] loadedClasses() {
        try {
            Class<?> bridge = Class.forName("com.hmbre.agent.AgentBridge", true,
                    ClassLoader.getSystemClassLoader());
            Object loaded = bridge.getMethod("loadedClasses").invoke(null);
            return loaded instanceof Class<?>[] classes ? classes : new Class<?>[0];
        } catch (Throwable ignored) {
            return new Class<?>[0];
        }
    }
}
