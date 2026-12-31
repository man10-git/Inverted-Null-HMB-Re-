package com.hmbre.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Methods that are to have no effect for now. Such a method gives back what it was given, says no, or
 * says nothing: what the game would have if it had never been asked. Nothing but the code of the method
 * is changed, so it can be put back at any time.
 *
 * <p>Knows neither the game nor any mod; {@code verify/Seams} tells what is meant.</p>
 */
final class Seam implements ClassFileTransformer {

    /** Class (internal name) to methods (name and descriptor); true: a thread may be going round in it. */
    private static final long CUT_AT = Vault.Cell.<Map<String, Map<String, Boolean>>>lay(new ConcurrentHashMap<>());

    private static Map<String, Map<String, Boolean>> cut() {
        return new Vault.Cell<Map<String, Map<String, Boolean>>>(CUT_AT).get();
    }

    private static volatile Instrumentation on;

    private Seam() {}

    /** Whether a method of this kind can be without effect and the caller still go on. */
    static boolean possible(int access, String name, String desc) {
        return !name.startsWith("<") && (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                && (Type.getReturnType(desc).getSort() < Type.ARRAY || sameAs(desc) >= 0);
    }

    /** The parameter that is of the type to be returned, or -1. */
    private static int sameAs(String desc) {
        Type[] given = Type.getArgumentTypes(desc);
        for (int i = 0; i < given.length; i++) {
            if (given[i].equals(Type.getReturnType(desc))) {
                return i;
            }
        }
        return -1;
    }

    static synchronized int change(Instrumentation inst, Class<?>[] classes, Map<String, Set<String>> methods,
                                   boolean round, boolean off) {
        if (inst == null || !inst.isRetransformClassesSupported()) {
            return -1;
        }
        if (on != inst) {
            inst.addTransformer(new Seam(), true);
            on = inst;
        }
        List<Class<?>> todo = new ArrayList<>();
        for (Class<?> c : classes) {
            String name = c.getName().replace('.', '/');
            Set<String> wanted = methods.get(c.getName());
            if (wanted == null || !inst.isModifiableClass(c)) {
                continue;
            }
            Map<String, Boolean> now = cut().computeIfAbsent(name, k -> new ConcurrentHashMap<>());
            boolean any = false;
            for (String m : wanted) {
                any |= off ? now.putIfAbsent(m, round) == null : now.remove(m) != null;
            }
            if (any) {
                todo.add(c);
            }
        }
        int done = 0;
        for (Class<?> c : todo) {
            hmbguard.Guardian.beginSelf();
            try {
                inst.retransformClasses(c);
                done++;
            } catch (Throwable t) {
                cut().remove(c.getName().replace('.', '/'));
            } finally {
                hmbguard.Guardian.endSelf();
            }
        }
        return done;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> loaded,
                            ProtectionDomain domain, byte[] code) {
        Map<String, Boolean> wanted = className == null ? null : cut().get(className);
        if (wanted == null || wanted.isEmpty()) {
            return null;
        }
        try {
            ClassNode node = new ClassNode();
            new ClassReader(code).accept(node, 0);
            for (MethodNode m : node.methods) {
                Boolean round = wanted.get(m.name + m.desc);
                if (round != null && possible(m.access, m.name, m.desc)) {
                    empty(m, round);
                }
            }
            ClassWriter out = new ClassWriter(0);
            node.accept(out);
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void empty(MethodNode m, boolean round) {
        m.instructions.clear();
        m.tryCatchBlocks.clear();
        m.localVariables = null;
        m.visibleLocalVariableAnnotations = null;
        m.invisibleLocalVariableAnnotations = null;
        Type back = Type.getReturnType(m.desc);
        if (round && back.getSort() == Type.VOID) {
            // whoever goes round and round, and waited in here, still waits
            m.instructions.add(new LdcInsnNode(1_000_000L));
            m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/concurrent/locks/LockSupport",
                    "parkNanos", "(J)V", false));
        }
        int same = back.getSort() == Type.VOID ? -1 : sameAs(m.desc);
        if (back.getSort() == Type.BOOLEAN) {
            same = -1; // a question, and the answer is no
        }
        if (same >= 0) {
            int slot = (m.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
            Type[] given = Type.getArgumentTypes(m.desc);
            for (int i = 0; i < same; i++) {
                slot += given[i].getSize();
            }
            m.instructions.add(new VarInsnNode(back.getOpcode(Opcodes.ILOAD), slot));
        } else if (back.getSort() != Type.VOID) {
            m.instructions.add(new InsnNode(switch (back.getSort()) {
                case Type.LONG -> Opcodes.LCONST_0;
                case Type.FLOAT -> Opcodes.FCONST_0;
                case Type.DOUBLE -> Opcodes.DCONST_0;
                default -> Opcodes.ICONST_0;
            }));
        }
        m.instructions.add(new InsnNode(back.getOpcode(Opcodes.IRETURN)));
        m.maxStack = 2;
        m.maxLocals = (Type.getArgumentsAndReturnSizes(m.desc) >> 2) - ((m.access & Opcodes.ACC_STATIC) != 0 ? 1 : 0);
    }
}
