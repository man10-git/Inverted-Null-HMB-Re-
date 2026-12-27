package com.hmbre;

import org.objectweb.asm.ClassReader;

import java.io.File;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.security.ProtectionDomain;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Gives the loader of the game the classes of this mod exactly as they are in its file.
 *
 * <p>Classes that are loaded the usual way pass through the transformers of all mods, and one of
 * them can write into every method of every other mod, for instance that it is to return at once. Then
 * nothing of this mod works, although nothing seems wrong. So all classes are defined here, before
 * the first of them is needed. This class and the mod class itself have come the usual way; both do
 * nothing after the start.</p>
 *
 * <p>Without the file (a run from the sources), or when something goes wrong with a class, it is
 * simply loaded the usual way later.</p>
 */
final class SelfLoad {

    private static final boolean SERVER = net.minecraftforge.fml.loading.FMLEnvironment.dist.isDedicatedServer();

    private final Map<String, byte[]> files = new HashMap<>();
    /** Those that are left to the usual way. */
    private final Set<String> left = new HashSet<>();
    private final ClassLoader loader = SelfLoad.class.getClassLoader();
    private final ProtectionDomain domain = SelfLoad.class.getProtectionDomain();
    private final MethodHandle define;
    /** How many classes were defined. */
    static int count;

    private SelfLoad() throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
        Field trusted = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        MethodHandles.Lookup lookup = (MethodHandles.Lookup) unsafe.getObject(
                unsafe.staticFieldBase(trusted), unsafe.staticFieldOffset(trusted));
        define = lookup.findVirtual(ClassLoader.class, "defineClass", MethodType.methodType(Class.class,
                String.class, byte[].class, int.class, int.class, ProtectionDomain.class));
    }

    static void run(File jar) {
        if (jar == null) {
            return;
        }
        try (ZipFile zip = new ZipFile(jar)) {
            SelfLoad self = new SelfLoad();
            String own = SelfLoad.class.getPackageName().replace('.', '/') + '/';
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements(); ) {
                ZipEntry e = all.nextElement();
                if (e.getName().startsWith(own) && e.getName().endsWith(".class")) {
                    try (InputStream in = zip.getInputStream(e)) {
                        self.files.put(e.getName().substring(0, e.getName().length() - 6), in.readAllBytes());
                    }
                }
            }
            for (String name : self.files.keySet().toArray(new String[0])) {
                self.define(name);
            }
        } catch (Throwable t) {
            // everything is loaded the usual way
        }
    }

    /**
     * What a class extends comes first, or the loader would fetch it the usual way.
     *
     * @return whether another class may build on this one
     */
    private boolean define(String name) {
        if (SERVER && (name.startsWith("net/minecraft/client/") || name.startsWith("com/mojang/blaze3d/"))) {
            return false; // not there
        }
        byte[] code = files.remove(name);
        if (code == null) {
            return !left.contains(name);
        }
        try {
            ClassReader reader = new ClassReader(code);
            boolean all = define(reader.getSuperName());
            for (String i : reader.getInterfaces()) {
                all &= define(i);
            }
            if (all) {
                define.invoke(loader, name.replace('/', '.'), code, 0, code.length, domain);
                count++;
                return true;
            }
        } catch (Throwable t) {
            // it is loaded already
        }
        left.add(name);
        return false;
    }
}
