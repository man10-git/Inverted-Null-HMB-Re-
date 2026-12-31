package com.hmbre.util;

import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.forgespi.language.ModFileScanData;
import net.minecraftforge.forgespi.locating.IModFile;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The classes of the mod a class belongs to, for searches that have no JVM agent to list what is
 * loaded. Only classes that are already initialised are returned: looking must not start anything.
 */
public final class OwnerClasses {

    private OwnerClasses() {}

    /** The name in the mod's file. A class defined as a hidden one has an address behind it. */
    public static String plainName(Class<?> type) {
        String n = type.getName();
        int slash = n.indexOf('/');
        return slash < 0 ? n : n.substring(0, slash);
    }

    /** The files a class belongs to, by its plain name; the search in {@link #users} is not cheap. */
    private static final Map<String, List<IModFile>> FILES = new ConcurrentHashMap<>();

    /**
     * The mod files behind a class: the one that lists it, or - for a class its mod made at run time,
     * from data no scan has seen - those whose code speaks of it.
     */
    public static List<IModFile> files(Class<?> member) {
        String name = plainName(member);
        return FILES.computeIfAbsent(name, n -> {
            List<IModFile> out = new ArrayList<>();
            try {
                for (IModFileInfo info : ModList.get().getModFiles()) {
                    if (info.getFile().getScanResult().getClasses().stream()
                            .anyMatch(c -> c.clazz().getClassName().equals(n))) {
                        out.add(info.getFile());
                        return out;
                    }
                }
                if (!n.startsWith("net.minecraft") && !n.startsWith("java")) {
                    users(n, out);
                }
            } catch (Throwable ignored) {
            }
            return out;
        });
    }

    private static void users(String name, List<IModFile> out) {
        byte[] wanted = name.replace('.', '/').getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (IModFileInfo info : ModList.get().getModFiles()) {
            IModFile file = info.getFile();
            if (info.getMods().stream().anyMatch(m -> m.getModId().equals("minecraft")
                    || m.getModId().equals("forge") || m.getModId().equals(com.hmbre.HmbRe.MODID))) {
                continue;
            }
            for (ModFileScanData.ClassData c : file.getScanResult().getClasses()) {
                try {
                    if (contains(java.nio.file.Files.readAllBytes(
                            file.findResource(c.clazz().getInternalName() + ".class")), wanted)) {
                        out.add(file);
                        break;
                    }
                } catch (Throwable ignored) {
                    // not readable: no answer from this one
                }
            }
        }
    }

    private static boolean contains(byte[] in, byte[] wanted) {
        outer:
        for (int i = 0; i <= in.length - wanted.length; i++) {
            for (int j = 0; j < wanted.length; j++) {
                if (in[i + j] != wanted[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * {@link #of} in a hurry: behind a loader of the mod's own, what that has loaded has to do. Asking
     * the files of all mods who speaks of such a class takes seconds on a busy machine.
     */
    public static Class<?>[] near(Class<?> member) {
        List<Class<?>> loaded = ModClasses.isModPrivate(member) ? loadedBy(member.getClassLoader()) : List.of();
        return loaded.isEmpty() ? of(member) : loaded.toArray(new Class<?>[0]);
    }

    /** Trying again would fail again, and the loader writes the whole story into the log every time. */
    private static final Set<String> UNLOADABLE = ConcurrentHashMap.newKeySet();

    public static Class<?>[] of(Class<?> member) {
        Set<Class<?>> out = new LinkedHashSet<>();
        try {
            if (initialised(member)) {
                out.add(member);
            }
            if (ModClasses.isModPrivate(member)) {
                out.addAll(loadedBy(member.getClassLoader())); // in no file of the mod to be found
            }
            for (IModFile file : files(member)) {
                for (ModFileScanData.ClassData c : file.getScanResult().getClasses()) {
                    String n = c.clazz().getClassName();
                    if (n.toLowerCase(Locale.ROOT).contains("mixin")) {
                        continue; // never meant to be loaded as a class
                    }
                    if (UNLOADABLE.contains(n)) {
                        continue;
                    }
                    try {
                        Class<?> type = Class.forName(n, false, member.getClassLoader());
                        if (initialised(type)) {
                            out.add(type);
                        }
                    } catch (Throwable absent) {
                        // e.g. a class for the other side, or one that needs an absent mod
                        UNLOADABLE.add(n);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out.toArray(new Class<?>[0]);
    }

    public static boolean initialised(Class<?> type) {
        return UNSAFE != null && !UNSAFE.shouldBeInitialized(type);
    }

    /**
     * What a loader of a mod's own has loaded so far. A mod may keep a part of itself behind one,
     * and then neither its file nor the game's loader leads there.
     */
    public static List<Class<?>> loadedBy(ClassLoader loader) {
        List<Class<?>> out = new ArrayList<>();
        try {
            for (Field f : RawReflect.fields(ClassLoader.class)) {
                if (f.getName().equals("classes") && f.get(loader) instanceof java.util.Collection<?> all) {
                    for (Object c : all.toArray()) {
                        if (c instanceof Class<?> type && initialised(type)) {
                            out.add(type);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static final sun.misc.Unsafe UNSAFE = unsafe();

    private static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
