package com.hmbre.util;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the game has loaded so far. The JVM agent knows it best; without it the class loaders are
 * asked, which keep a list of their own. A loader a mod made for itself is known from the bodies it
 * puts into the world. Asking starts nothing: classes that have not been used yet are left out.
 */
public final class LoadedClasses {

    private static final ClassLoader GAME = Entity.class.getClassLoader();
    private static final Set<ClassLoader> LOADERS = ConcurrentHashMap.newKeySet();
    private static final Field LIST = list();

    static {
        LOADERS.add(GAME);
    }

    private static final ClassValue<Field[]> STATICS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            try {
                for (Field f : RawReflect.fields(type)) {
                    if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()
                            && f.getType() != String.class) {
                        out.add(f);
                    }
                }
            } catch (Throwable ignored) {
                // speaks of a class that is not there
            }
            return out.toArray(new Field[0]);
        }
    };

    private LoadedClasses() {}

    private static Field list() {
        for (Field f : RawReflect.fields(ClassLoader.class)) {
            if (f.getName().equals("classes") && Collection.class.isAssignableFrom(f.getType())) {
                return f;
            }
        }
        return null;
    }

    /** A body was met: its loader may be one of its mod's own. */
    public static void met(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        if (loader != GAME && loader != null && !LOADERS.contains(loader) && ModClasses.isModPrivate(type)) {
            LOADERS.add(loader);
        }
    }

    /** Static fields of a class that can hold something; kept, because the question is not cheap. */
    public static Field[] statics(Class<?> type) {
        return STATICS.get(type);
    }

    /**
     * The classes of the game's loader that came after the given number of others.
     *
     * @return how many there are now
     */
    public static long since(long known, java.util.function.Consumer<Class<?>> look) {
        List<Class<?>> fresh = new ArrayList<>();
        long all = known;
        try {
            Object held = LIST == null ? null : LIST.get(GAME);
            if (held instanceof List<?> classes) {
                synchronized (held) {
                    all = classes.size();
                    for (int i = (int) Math.min(known, all); i < all; i++) {
                        fresh.add((Class<?>) classes.get(i));
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // no list, nothing to look at
        }
        fresh.forEach(look);
        return all;
    }

    /** Null without the agent. */
    static Class<?>[] fromAgent() {
        try {
            Class<?> bridge = Class.forName("com.hmbre.agent.AgentBridge", true, ClassLoader.getSystemClassLoader());
            return bridge.getMethod("loadedClasses").invoke(null) instanceof Class<?>[] all && all.length > 0
                    ? all : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Once it is there it stays. Asking it for its list only to see that costs as much as the list. */
    private static volatile boolean agentSeen;

    static boolean agent() {
        return agentSeen || (agentSeen = fromAgent() != null);
    }

    /** Neither the game itself nor Forge nor this mod: they keep no boss of a mod's. */
    private static boolean ofAMod(Class<?> c) {
        Module m = c.getModule();
        return m != Entity.class.getModule() && m != LoadedClasses.class.getModule()
                && m != net.minecraftforge.common.MinecraftForge.class.getModule();
    }

    /** Written by another mod, whatever it calls itself; not the game, not Forge, not a library. */
    public static boolean isOfAMod(Class<?> c) {
        return !c.isArray() && !c.isPrimitive()
                && (c.getClassLoader() == GAME ? ofAMod(c)
                : ModClasses.isModPrivate(c) && !BROUGHT_ALONG.contains(c.getClassLoader())
                && !FORGE.contains(c.getModule()));
    }

    /** The loaders of what the game comes with: the one of its commands, and of Forge's events. */
    private static final Set<ClassLoader> BROUGHT_ALONG = own(
            com.mojang.brigadier.CommandDispatcher.class.getClassLoader(),
            net.minecraftforge.eventbus.api.Event.class.getClassLoader());
    /** Forge's loading, which shares its loader with what mods bring for theirs. */
    private static final Set<Module> FORGE = Set.copyOf(List.of(
            net.minecraftforge.fml.ModList.class.getModule(),
            net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.class.getModule(),
            net.minecraftforge.fml.loading.FMLLoader.class.getModule()));

    private static Set<ClassLoader> own(ClassLoader... loaders) {
        Set<ClassLoader> out = new java.util.HashSet<>();
        for (ClassLoader loader : loaders) {
            if (loader != null && loader != GAME) {
                out.add(loader);
            }
        }
        return out;
    }

    /** Whether a class the agent knows can keep something of a mod's. */
    private static final ClassValue<Boolean> WORTH_A_LOOK = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            String name = c.getName();
            return !c.isArray() && !c.isPrimitive() && (isOfAMod(c) || name.startsWith("com.hmbre.gametest.")
                    // what other agents brought along
                    || c.getClassLoader() == ClassLoader.getSystemClassLoader() && !name.startsWith("com.hmbre."));
        }
    };

    /**
     * The classes of mods that are in use. The agent also knows those behind loaders nobody has met.
     * It knows the game's and Java's as well, but going through all of them stops the game for seconds.
     */
    public static Class<?>[] all() {
        List<Class<?>> out = new ArrayList<>();
        Class<?>[] agent = fromAgent();
        if (agent != null) {
            for (Class<?> c : agent) {
                if (WORTH_A_LOOK.get(c) && OwnerClasses.initialised(c)) {
                    out.add(c);
                }
            }
            return out.toArray(new Class<?>[0]);
        }
        for (ClassLoader loader : LOADERS) {
            for (Class<?> c : of(loader, 0)) {
                if (ofAMod(c) && OwnerClasses.initialised(c)) {
                    out.add(c);
                }
            }
        }
        return out.toArray(new Class<?>[0]);
    }

    /** What a loader has loaded, from the given place in its list on. The list only grows. */
    private static List<Class<?>> of(ClassLoader loader, int from) {
        List<Class<?>> out = new ArrayList<>();
        try {
            Collection<?> all = (Collection<?>) LIST.get(loader);
            Object[] copy;
            synchronized (all) {
                copy = all.toArray();
            }
            for (int i = from; i < copy.length; i++) {
                if (copy[i] instanceof Class<?> c) {
                    out.add(c);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * Goes through the loaded classes little by little, each of them once. For questions that are
     * asked again and again while the game runs.
     */
    public static final class Reader {
        private final java.util.Map<ClassLoader, Integer> at = new java.util.HashMap<>();
        private final java.util.ArrayDeque<Class<?>> waiting = new java.util.ArrayDeque<>();

        synchronized boolean done() {
            return waiting.isEmpty();
        }

        /** @param nanos how long this may take; 0 for no limit */
        public synchronized void read(long nanos, java.util.function.Consumer<Class<?>> to) {
            for (ClassLoader loader : LOADERS) {
                List<Class<?>> more = of(loader, at.getOrDefault(loader, 0));
                at.merge(loader, more.size(), Integer::sum);
                more.stream().filter(LoadedClasses::ofAMod).forEach(waiting::add);
            }
            long end = System.nanoTime() + nanos;
            while (!waiting.isEmpty() && (nanos == 0 || System.nanoTime() < end)) {
                to.accept(waiting.poll());
            }
        }
    }
}
