package com.hmbre.guise;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.ProtectionDomain;

/**
 * Whatever HMB puts among the game's own things lies there for everybody to see, and its class says whose
 * it is. A mod that wants all of HMB gone goes through the lists of the game and takes out what has one of
 * HMB's classes; a list that is a stack short after that breaks the game itself. So such a thing goes there
 * under a name of the game's own, or of the Java library's.
 *
 * <p>The classes in this package are only patterns. They know nothing of HMB: each is defined a second
 * time, next to a class of the game's, and only that one is used.</p>
 */
public final class Guise {

    private Guise() {}

    /** Makes objects of {@code pattern}, defined again as {@code name} in the package of {@code near}. */
    public static MethodHandle maker(Class<?> pattern, Class<?> near, String name, Class<?>... takes) {
        Class<?> type = pattern;
        try {
            type = define(pattern, near, near.getPackageName() + '.' + name);
        } catch (Throwable t) {
        }
        try {
            return trusted().findConstructor(type, MethodType.methodType(void.class, takes));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Class<?> define(Class<?> pattern, Class<?> near, String name) throws Throwable {
        byte[] code;
        try (InputStream in = pattern.getResourceAsStream(pattern.getSimpleName() + ".class")) {
            code = in.readAllBytes();
        }
        ClassWriter out = new ClassWriter(0);
        new ClassReader(code).accept(new ClassRemapper(out, new SimpleRemapper(
                pattern.getName().replace('.', '/'), name.replace('.', '/'))), ClassReader.SKIP_DEBUG);
        code = out.toByteArray();
        MethodHandle define = trusted().findVirtual(ClassLoader.class, "defineClass", MethodType.methodType(
                Class.class, String.class, byte[].class, int.class, int.class, ProtectionDomain.class));
        return (Class<?>) define.invoke(near.getClassLoader(), name, code, 0, code.length, near.getProtectionDomain());
    }

    private static MethodHandles.Lookup trusted() throws ReflectiveOperationException {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
        Field own = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        return (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(own), unsafe.staticFieldOffset(own));
    }

    /** {@code ours} as something of the Java library's that does the same. */
    public static <T> T plain(Class<T> type, T ours) {
        return type.cast(Proxy.newProxyInstance(Guise.class.getClassLoader(), new Class<?>[] {type}, new Behind(ours)));
    }

    /** What stands behind such an object; any other object comes back as it is. */
    public static Object behind(Object o) {
        return o != null && Proxy.isProxyClass(o.getClass()) && Proxy.getInvocationHandler(o) instanceof Behind b
                ? b.ours : o;
    }

    private record Behind(Object ours) implements InvocationHandler {
        @Override
        public Object invoke(Object self, java.lang.reflect.Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class && method.getName().equals("equals")) {
                return this.ours.equals(behind(args[0]));
            }
            try {
                return method.invoke(this.ours, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
