package com.hmbre.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Keeps the code of this mod what it is in its file.
 *
 * <p>Another mod can write into the methods of all others, for instance that they are to return at
 * once, and then nothing of this mod works while nothing seems wrong. Who did it and how is of no
 * interest: the body of every method that is in the file is taken from there. What the platform has
 * added to a class (methods, fields, constructors) stays, so the shape of a loaded class never
 * changes.</p>
 *
 * <p>The file bytes and the guarded version are read once per class and the code a class should
 * have is remembered, so looking at hundreds of classes again (every retransformation of them)
 * costs a byte comparison instead of a trip through the class loader for each.</p>
 */
final class OwnCode {

    private static final String OURS = "com/hmbre/";

    private static final Map<String, byte[]> GUARDED = new ConcurrentHashMap<>();
    private static final Set<String> NONE = ConcurrentHashMap.newKeySet();
    private static final Map<String, byte[]> CANONICAL = new ConcurrentHashMap<>();
    /** The raw bytes a class was seen with when CANONICAL was worked out (a retransformation hands those back). */
    private static final Map<String, byte[]> RAW = new ConcurrentHashMap<>();

    private OwnCode() {}

    static boolean is(String className) {
        return className != null && className.startsWith(OURS);
    }

    /** What a transformer is to answer with, and the code the class should have. */
    static final class Restored {
        final byte[] response;
        final byte[] canonical;

        Restored(byte[] response, byte[] canonical) {
            this.response = response;
            this.canonical = canonical;
        }
    }

    /**
     * @param guards what this mod itself does to its classes when they are loaded
     * @return response: the class as it should be, or null if it is; canonical: the code the
     *         class should have (null when unknown)
     */
    static Restored restore(ClassLoader loader, String className, byte[] now, UnaryOperator<byte[]> guards) {
        byte[] known = CANONICAL.get(className);
        if (known != null) {
            if (Arrays.equals(known, now)) {
                return new Restored(null, known);
            }
            byte[] raw = RAW.get(className);
            if (raw != null && Arrays.equals(raw, now)) {
                return new Restored(known, known);
            }
        }
        try {
            byte[] guarded = guarded(loader, className, guards);
            if (guarded == null) {
                return new Restored(null, known); // made at run time
            }
            ClassNode node = read(now);
            boolean changed = put(read(guarded), node);
            if (!changed) {
                byte[] same = now.clone();
                CANONICAL.put(className, same);
                RAW.put(className, now.clone());
                return new Restored(null, same);
            }
            ClassWriter out = new ClassWriter(0);
            node.accept(out);
            byte[] canonical = out.toByteArray();
            CANONICAL.put(className, canonical);
            RAW.put(className, now.clone());
            return new Restored(canonical, canonical);
        } catch (Throwable t) {
            return new Restored(null, known); // as good as it was
        }
    }

    private static byte[] guarded(ClassLoader loader, String className, UnaryOperator<byte[]> guards) {
        byte[] g = GUARDED.get(className);
        if (g != null || NONE.contains(className)) {
            return g;
        }
        byte[] file;
        try {
            file = file(loader, className);
        } catch (Throwable t) {
            return null; // not that it has no file: try again next time
        }
        if (file == null) {
            NONE.add(className);
            return null;
        }
        byte[] patched = guards.apply(file);
        g = patched == null ? file : patched;
        byte[] prev = GUARDED.putIfAbsent(className, g);
        return prev != null ? prev : g;
    }

    private static boolean put(ClassNode right, ClassNode node) {
        Map<String, MethodNode> methods = new HashMap<>();
        for (MethodNode m : right.methods) {
            methods.put(m.name + m.desc, m);
        }
        boolean changed = false;
        for (int i = 0; i < node.methods.size(); i++) {
            MethodNode is = node.methods.get(i);
            MethodNode should = is.name.startsWith("<") ? null : methods.get(is.name + is.desc);
            if (should != null && should.access == is.access && !same(is, should)) {
                node.methods.set(i, should);
                changed = true;
            }
        }
        return changed;
    }

    private static byte[] file(ClassLoader loader, String className) throws java.io.IOException {
        String path = className + ".class";
        try (InputStream in = loader == null ? ClassLoader.getSystemResourceAsStream(path)
                : loader.getResourceAsStream(path)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    private static ClassNode read(byte[] code) {
        ClassNode node = new ClassNode();
        new ClassReader(code).accept(node, 0);
        return node;
    }

    private static boolean same(MethodNode a, MethodNode b) {
        AbstractInsnNode x = next(a.instructions.getFirst());
        AbstractInsnNode y = next(b.instructions.getFirst());
        while (x != null && y != null) {
            if (x.getOpcode() != y.getOpcode() || !named(x).equals(named(y))) {
                return false;
            }
            x = next(x.getNext());
            y = next(y.getNext());
        }
        return x == null && y == null;
    }

    /** Labels, lines and frames aside. */
    private static AbstractInsnNode next(AbstractInsnNode n) {
        while (n != null && n.getOpcode() < 0) {
            n = n.getNext();
        }
        return n;
    }

    private static String named(AbstractInsnNode n) {
        if (n instanceof org.objectweb.asm.tree.MethodInsnNode m) {
            return m.owner + '.' + m.name + m.desc;
        }
        if (n instanceof org.objectweb.asm.tree.FieldInsnNode f) {
            return f.owner + '.' + f.name;
        }
        if (n instanceof org.objectweb.asm.tree.LdcInsnNode c) {
            return String.valueOf(c.cst);
        }
        return n instanceof org.objectweb.asm.tree.IntInsnNode i ? String.valueOf(i.operand)
                : n instanceof org.objectweb.asm.tree.VarInsnNode v ? String.valueOf(v.var) : "";
    }
}
