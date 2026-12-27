package com.hmbre.transform;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.function.BiConsumer;

/**
 * Shared, Minecraft-independent un-remove neutralization rule.
 *
 * <p>Principle: the game assigns {@code null} to {@code Entity.removalReason} in one place only,
 * {@code Entity.unsetRemoved()}, for a player who is on the way to another level. That one write is
 * kept, but asks what is being undone (see {@code BodyGuard.revivedReason}). Anywhere else
 * the bytecode sequence
 * {@code ACONST_NULL -> PUTFIELD (desc = Lnet/minecraft/world/entity/Entity$RemovalReason;)}
 * uniquely identifies "undo removal = revive" code. Each match is replaced with {@code POP}.
 *
 * <p>Stack effect is identical (both consume the owner ref, net -1), so existing frame
 * verification still passes without recomputation.
 *
 * <p>Second rule (coremod hijack): some mods replace the *whole body* of
 * {@code Entity.setRemoved(RemovalReason)} / {@code Entity.unsetRemoved()} with a call to
 * their own transformer, so the field-write above is gone and removal silently becomes a
 * no-op. The injected sequences are
 * {@code ALOAD 0; ALOAD 1; INVOKEVIRTUAL <mod>.a(Entity,RemovalReason)V}
 * and {@code ALOAD 0; INVOKEVIRTUAL <mod>.b(Entity)V}. Both are rewritten
 * stack-neutrally in place: the first -> {@code PUTFIELD Entity.removalReason} (restores
 * the vanilla field write) and the second -> the same question as above. Neither
 * the class nor the method that is called has to be known.
 *
 * <p>This class is intentionally free of any Minecraft/Forge/modloader dependency so it can be
 * reused both from the ModLauncher launch plugin (classes loaded by the transforming loader)
 * and from a JVM agent transformer (classes loaded by *any* loader, including a mod's private
 * classloader). Only ASM is required.
 */
public final class UnRemoveRule {

    /** Entity.RemovalReason enum descriptor (class name is dev/prod common). */
    public static final String REMOVAL_REASON_DESC = "Lnet/minecraft/world/entity/Entity$RemovalReason;";

    private static final String ENTITY_OWNER = "net/minecraft/world/entity/Entity";

    /** The entity manager's side of an entity: its {@code onRemove} is what ends the ticking. */
    private static final String PESM_CALLBACK =
            "net/minecraft/world/level/entity/PersistentEntitySectionManager$Callback";
    private static final String CALLBACK_INFO = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";
    /** Entity.setRemoved / unsetRemoved, both spellings. */
    private static final java.util.Set<String> REMOVED_SETTERS =
            java.util.Set.of("setRemoved", "m_142467_", "unsetRemoved", "m_146912_");
    private static final String REMOVAL_REASON_FIELD = "removalReason";
    private static final String WITH_REASON_DESC =
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity$RemovalReason;)V";
    private static final String ENTITY_ONLY_DESC = "(Lnet/minecraft/world/entity/Entity;)V";

    /** Outcome of applying the rule to one class. */
    public static final class Result {
        /** Total number of sites rewritten (both rules). */
        public int patched;
        /** Number of ACONST_NULL/PUTFIELD sites seen regardless of descriptor. */
        public int nullFieldSites;
        /** Number of calls put in the place of the removal reason that were taken out. */
        public int hijackSites;
        /** Number of handlers neutralized that called a removal off. */
        public int stopTickingSites;
    }

    /**
     * Applies the rule to a parsed class.
     *
     * @param cn       parsed class to rewrite in place
     * @param nearMiss optional callback for ACONST_NULL/PUTFIELD sites whose descriptor does not
     *                 match removalReason (className internal-name, field instruction); may be null
     * @return counts; {@code Result.patched == 0} means the class is unchanged
     */
    public static Result neutralize(ClassNode cn, BiConsumer<String, FieldInsnNode> nearMiss) {
        Result result = new Result();
        if (cn.methods == null || cn.methods.isEmpty()) {
            return result;
        }
        // v9 §3: never strip OUR OWN null-clears. HMB's healZombie()/repair() legitimately set
        // removalReason=null to un-poison a body; treating that like an attacker's un-remove was
        // silently deleting the cure (the field stayed KILLED forever).
        if (cn.name != null && cn.name.startsWith("com/hmbre/")) {
            return result;
        }
        for (MethodNode method : cn.methods) {
            if (method.instructions == null || method.instructions.size() == 0) {
                continue;
            }
            AbstractInsnNode insn = method.instructions.getFirst();
            while (insn != null) {
                if (insn.getOpcode() != Opcodes.ACONST_NULL) {
                    insn = insn.getNext();
                    continue;
                }
                AbstractInsnNode next = skipMetadata(insn.getNext());
                if (next == null || next.getOpcode() != Opcodes.PUTFIELD) {
                    insn = insn.getNext();
                    continue;
                }
                FieldInsnNode field = (FieldInsnNode) next;
                result.nullFieldSites++;
                if (!REMOVAL_REASON_DESC.equals(field.desc)) {
                    if (nearMiss != null) {
                        nearMiss.accept(cn.name, field);
                    }
                    insn = insn.getNext();
                    continue;
                }
                AbstractInsnNode resume = next.getNext();
                if (ENTITY_OWNER.equals(cn.name) && "()V".equals(method.desc) && REMOVED_SETTERS.contains(method.name)) {
                    askBeforeRevival(method, insn, field.name);
                    method.instructions.remove(insn);
                    result.patched++;
                    insn = resume;
                    continue;
                }
                // ACONST_NULL; PUTFIELD  ->  POP
                method.instructions.insert(insn, new InsnNode(Opcodes.POP));
                method.instructions.remove(insn);
                method.instructions.remove(next);
                result.patched++;
                insn = resume;
            }
        }
        neutralizeHijack(cn, result);
        neutralizeStopTickingGuard(cn, result);
        return result;
    }

    /**
     * Blanks what a mod has merged into the manager's {@code onRemove} so as to call it off: an entity
     * whose removal is called off stays in the game for ever. Known by what it does, a merged handler
     * that cancels; one that only looks on is left alone. Works on the target class, because the
     * handler is only there once Mixin has merged it. A bare {@code RETURN} needs no stack maps.
     */
    private static void neutralizeStopTickingGuard(ClassNode cn, Result result) {
        if (!PESM_CALLBACK.equals(cn.name) || cn.methods == null) {
            return;
        }
        for (MethodNode method : cn.methods) {
            if (method.name == null || method.name.indexOf('$') < 0
                    || method.desc == null || !method.desc.endsWith(")V")
                    || !method.desc.contains("L" + CALLBACK_INFO + ";") || !cancels(method)
                    || !calledOnRemove(cn, method)) {
                continue;
            }
            if (method.instructions == null) {
                continue;
            }
            method.instructions.clear();
            method.instructions.add(new InsnNode(Opcodes.RETURN));
            if (method.tryCatchBlocks != null) {
                method.tryCatchBlocks.clear();
            }
            if (method.localVariables != null) {
                method.localVariables.clear();
            }
            result.patched++;
            result.stopTickingSites++;
        }
    }

    private static boolean calledOnRemove(ClassNode cn, MethodNode handler) {
        for (MethodNode method : cn.methods) {
            if (method.instructions == null || !("(" + REMOVAL_REASON_DESC + ")V").equals(method.desc)) {
                continue;
            }
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call && handler.name.equals(call.name)
                        && handler.desc.equals(call.desc)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean cancels(MethodNode method) {
        if (method.instructions == null) {
            return false;
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode call && CALLBACK_INFO.equals(call.owner) && "cancel".equals(call.name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gives {@code Entity.setRemoved} and {@code unsetRemoved} their field write back when somebody has
     * put a call of its own in its place. The game writes the reason there itself; a call to a foreign
     * class that is handed the entity and the reason instead can only be such a stand-in. Both have the
     * same stack effect, so the frames stay valid.
     */
    private static void neutralizeHijack(ClassNode cn, Result result) {
        if (!ENTITY_OWNER.equals(cn.name)) {
            return;
        }
        for (MethodNode method : cn.methods) {
            if (method.instructions == null || !REMOVED_SETTERS.contains(method.name)) {
                continue;
            }
            AbstractInsnNode insn = method.instructions.getFirst();
            while (insn != null) {
                AbstractInsnNode next = insn.getNext();
                if (insn.getOpcode() == Opcodes.INVOKEVIRTUAL && insn instanceof MethodInsnNode call
                        && !ENTITY_OWNER.equals(call.owner)) {
                    if (WITH_REASON_DESC.equals(call.desc)) {
                        method.instructions.set(insn, new FieldInsnNode(Opcodes.PUTFIELD,
                                ENTITY_OWNER, reasonField(cn), REMOVAL_REASON_DESC));
                        result.patched++;
                        result.hijackSites++;
                    } else if (ENTITY_ONLY_DESC.equals(call.desc)) {
                        askBeforeRevival(method, insn, reasonField(cn));
                        method.instructions.set(insn, new FieldInsnNode(Opcodes.PUTFIELD,
                                ENTITY_OWNER, reasonField(cn), REMOVAL_REASON_DESC));
                        result.patched++;
                        result.hijackSites++;
                    }
                }
                insn = next;
            }
        }
    }

    /**
     * Puts {@code (RemovalReason) BodyGuard.revivedReason(this, this.removalReason)} in front of
     * {@code at}: the value to write instead of null. No branch, so no stack map is needed.
     */
    private static void askBeforeRevival(MethodNode method, AbstractInsnNode at, String field) {
        org.objectweb.asm.tree.InsnList ask = new org.objectweb.asm.tree.InsnList();
        ask.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, 0));
        ask.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, 0));
        ask.add(new FieldInsnNode(Opcodes.GETFIELD, ENTITY_OWNER, field, REMOVAL_REASON_DESC));
        ask.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "com/hmbre/agent/BodyGuard", "revivedReason",
                "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false));
        ask.add(new org.objectweb.asm.tree.TypeInsnNode(Opcodes.CHECKCAST,
                "net/minecraft/world/entity/Entity$RemovalReason"));
        method.instructions.insertBefore(at, ask);
        method.maxStack += 2;
    }

    /** The game's own name for the field differs between the workshop and the shipped game. */
    private static String reasonField(ClassNode entity) {
        if (entity.fields != null) {
            for (org.objectweb.asm.tree.FieldNode f : entity.fields) {
                if (REMOVAL_REASON_DESC.equals(f.desc)) {
                    return f.name;
                }
            }
        }
        return REMOVAL_REASON_FIELD;
    }

    /**
     * Skips label/line/frame metadata nodes (opcode == -1) and returns the next real
     * instruction, so a match is still found when another transformer inserted metadata.
     */
    private static AbstractInsnNode skipMetadata(AbstractInsnNode node) {
        while (node != null && node.getOpcode() == -1) {
            node = node.getNext();
        }
        return node;
    }

    private UnRemoveRule() {}
}
