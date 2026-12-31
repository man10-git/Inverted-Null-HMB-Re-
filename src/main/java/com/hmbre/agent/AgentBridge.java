package com.hmbre.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cross-classloader discovery service, reachable from the mod through the system classloader
 * ({@code Class.forName("com.hmbre.agent.AgentBridge", true, ClassLoader.getSystemClassLoader())}).
 *
 * <p>Finds a mod's static collection (e.g. a list of render controllers) without knowing any
 * class or field name: it enumerates every class loaded by the same private classloader as the
 * reference class and returns the first non-empty static {@code Collection} whose elements are
 * all instances of the reference class's topmost same-loader ancestor. This is what makes the K
 * key independent of class renames.
 */
public final class AgentBridge {

    private static final Object MISS = new Object();
    private static final Map<Class<?>, Object> CACHE = new ConcurrentHashMap<>();

    /**
     * Returns the JVM-wide class census through the agent's own classloader. Mod-side classes must
     * call this method reflectively through the system loader: their identically named HmbAgent
     * copy does not hold the Instrumentation instance captured by premain.
     */
    public static Class<?>[] loadedClasses() {
        Instrumentation inst = HmbAgent.instrumentation();
        if (inst == null) {
            return new Class<?>[0];
        }
        try {
            return inst.getAllLoadedClasses();
        } catch (Throwable ignored) {
            return new Class<?>[0];
        }
    }

    /**
     * Takes the effect out of methods, or gives it back.
     *
     * @param methods name and descriptor, by the name of the class
     * @param round   they are what a thread does over and over
     * @return how many classes were changed, or -1 where that cannot be done
     */
    public static int seam(Class<?>[] classes, Map<String, java.util.Set<String>> methods, boolean round, boolean off) {
        return Seam.change(HmbAgent.instrumentation(), classes, methods, round, off);
    }

    /** Registers an erased type in the AGENT-loader BodyGuard copy as well as the mod-side one. */
    public static void blockType(String className) {
        BodyGuard.blockType(className);
    }

    public static void stopDrivers(String className) {
        BodyGuard.stopDrivers(className);
    }

    public static void letDrive(String className) {
        BodyGuard.letDrive(className);
    }

    /** Runs the render retransform through the agent-loaded HmbAgent, never the mod-side copy. */
    public static int retransformClientRender() {
        return HmbAgent.retransformClientRender();
    }

    /**
     * @param elementClass a controller class (from the same mod classloader as the wanted list)
     * @return the static collection holding such elements, or null when not found
     */
    @SuppressWarnings("unchecked")
    public static Collection<Object> findStaticCollection(Class<?> elementClass) {
        if (elementClass == null) return null;
        Object cached = CACHE.get(elementClass);
        if (cached == MISS) return null;
        if (cached != null) return (Collection<Object>) cached;
        Collection<Object> found = scan(elementClass);
        CACHE.put(elementClass, found == null ? MISS : found);
        return found;
    }

    @SuppressWarnings("unchecked")
    private static Collection<Object> scan(Class<?> elementClass) {
        Instrumentation inst = HmbAgent.instrumentation();
        if (inst == null) return null;
        ClassLoader loader = elementClass.getClassLoader();
        if (loader == null) return null;
        Class<?> base = elementClass;
        while (base.getSuperclass() != null && base.getSuperclass().getClassLoader() == loader) {
            base = base.getSuperclass();
        }
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (c == null || c.getClassLoader() != loader) continue;
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) continue;
                if (!Collection.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (!(v instanceof Collection<?> coll) || coll.isEmpty()) continue;
                    boolean all = true;
                    for (Object o : coll) {
                        if (o == null || !base.isInstance(o)) {
                            all = false;
                            break;
                        }
                    }
                    if (all) {
                        return (Collection<Object>) coll;
                    }
                } catch (Throwable ignored) {
                    // concurrent modification / inaccessible: try the next field
                }
            }
        }
        return null;
    }

    private AgentBridge() {}
}
