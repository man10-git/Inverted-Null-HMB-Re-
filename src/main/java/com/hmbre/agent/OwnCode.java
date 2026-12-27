package com.hmbre.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Keeps the code of this mod what it is in its file.
 *
 * <p>Another mod can write into the methods of all others, for instance that they are to return at
 * once, and then nothing of this mod works while nothing seems wrong. Who did it and how is of no
 * interest: the body of every method that is in the file is taken from there. What the platform has
 * added to a class (methods, fields, constructors) stays, so the shape of a loaded class never
 * changes.</p>
 */
final class OwnCode {

    private static final String OURS = "com/hmbre/";

    private OwnCode() {}

    static boolean is(String className) {
        return className != null && className.startsWith(OURS);
    }

    /**
     * @param guards what this mod itself does to its classes when they are loaded
     * @return the class as it should be, or null if it is
     */
    static byte[] restored(ClassLoader loader, String className, byte[] now, UnaryOperator<byte[]> guards) {
        try {
            byte[] file = file(loader, className);
            if (file == null) {
                return null; // made at run time
            }
            byte[] guarded = guards.apply(file);
            ClassNode node = read(now);
            boolean changed = put(read(guarded == null ? file : guarded), node);
            if (!changed) {
                return null;
            }
            ClassWriter out = new ClassWriter(0);
            node.accept(out);
            return out.toByteArray();
        } catch (Throwable t) {
            return null; // as good as it was
        }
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
