package com.hmbre.agent;

import com.hmbre.transform.UnRemoveRule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.Collections;

/**
 * Agent-level un-remove neutralizer.
 *
 * <p>Unlike the ModLauncher launch plugin, this transformer is invoked by the JVM for every
 * class definition regardless of classloader, so it also reaches a mod's privately-defined
 * classes (e.g. classes injected under {@code net.minecraft.*} / {@code net.*}).
 *
 * <p>It also injects the defense guards into the vanilla player-body mutators: a head branch
 * that calls {@link InvGuard#allow}/{@link BodyGuard#allow} (stack-based, mod frames refused) or
 * {@link BodyGuard#blockDeath} (state-based). Guard rows are matched by class + descriptor only,
 * never by mod names. A manual {@code F_FULL} frame is emitted for the branch target, so no
 * frame recomputation is needed and even the huge vanilla classes stay verifiable.
 *
 * <p>ASM is used deliberately: since the same jar is loaded by the system classloader when
 * attached as {@code -javaagent}, ASM is expected on the system classpath (fmlloader/modlauncher
 * depend on it). If it is somehow unavailable, the transformer disables itself cleanly after one
 * diagnostic instead of spamming the log per class.
 */
public final class UnRemoveAgentTransformer implements ClassFileTransformer {

    private static volatile boolean disabled;

    /**
     * Classes whose definition must never trigger our (possibly class-loading) code.
     * Skipping by name is allocation-free and prevents re-entrancy / ClassCircularityError
     * while the JVM is still bootstrapping (e.g. java.lang.Long$LongCache via SecureJar).
     */
    private static final String[] SKIP_PREFIXES = {
            "java/", "javax/", "jdk/", "sun/", "com/sun/",
            "org/objectweb/asm/", "com/hmbre/agent/", "com/hmbre/transform/"
    };

    /**
     * Constant-pool names touched by {@link com.hmbre.transform.UnRemoveRule}. If a class file
     * contains none of these as raw bytes, no rule can possibly match it, so the (relatively
     * expensive) ASM parse can be skipped. This is what keeps world loading fast.
     */
    private static final byte[][] NEUTRALIZE_MARKERS = {
            ascii("removalReason"), ascii("RemovalReason"),
            ascii("CallbackInfo"),
            // Vanilla/mod level-enumeration getters: these are wrapped by patchEnumerationFilter so
            // erased entities cannot be reintroduced through a mod's own getAllEntities() path.
            ascii("getAllEntities"), ascii("entitiesForRendering")
    };

    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) s.charAt(i);
        }
        return b;
    }
    /** Allocation-free substring search over the raw class bytes. */
    private static boolean mentionsAny(byte[] haystack, byte[][] needles) {
        for (byte[] needle : needles) {
            if (contains(haystack, needle)) {
                return true;
            }
        }
        return false;
    }

    /** Single-string variant of {@link #mentionsAny}. */
    private static boolean mnemonicPresent(byte[] haystack, String needle) {
        return contains(haystack, ascii(needle));
    }

    /** A method that is given an entity first. */
    private static final byte[][] TAKES_ENTITY = {ascii("(Lnet/minecraft/world/entity/Entity;")};

    /** v9 §3 screening markers for external write gates. */
    private static final byte[][] WRITE_MARKERS = {
            ascii("java/lang/invoke/VarHandle"), ascii("java/lang/reflect/Field")
    };

    private static boolean contains(byte[] hay, byte[] needle) {
        int limit = hay.length - needle.length;
        byte first = needle[0];
        outer:
        for (int i = 0; i <= limit; i++) {
            if (hay[i] != first) {
                continue;
            }
            for (int j = 1; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean shouldSkip(String className) {
        if (className == null) {
            return true;
        }
        for (String prefix : SKIP_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static final String INV_GUARD = "com/hmbre/agent/InvGuard";
    private static final String BODY_GUARD = "com/hmbre/agent/Hooks";
    private static final String GUARDIAN = "hmbguard/Guardian";
    /** v9 ﾂｧ2.1/ﾂｧ2.2: the guarded-collection factory (also hosts the remove gates). */
    private static final String GUARD_FACTORY = "com/hmbre/agent/guard/Guards";
    private static final String GUARD_DESC = "(Ljava/lang/Object;)Z";
    private static final String GUARD_REASON_DESC = "(Ljava/lang/Object;Ljava/lang/Object;)Z";
    private static final String INV = "net/minecraft/world/entity/player/Inventory";
    private static final String ENTITY = "net/minecraft/world/entity/Entity";
    private static final String LIVING = "net/minecraft/world/entity/LivingEntity";
    private static final String PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    private static final String ITEM_STACK = "Lnet/minecraft/world/item/ItemStack;";
    private static final String VEC3 = "Lnet/minecraft/world/phys/Vec3;";
    private static final String DAMAGE_SOURCE = "Lnet/minecraft/world/damagesource/DamageSource;";
    private static final String REMOVAL_REASON = "Lnet/minecraft/world/entity/Entity$RemovalReason;";
    private static final String COMPONENT = "Lnet/minecraft/network/chat/Component;";
    private static final String CONNECTION = "net/minecraft/network/Connection";
    private static final String SERVER_PACKET_LISTENER = "net/minecraft/server/network/ServerGamePacketListenerImpl";
    private static final String CLIENT_PACKET_LISTENER = "net/minecraft/client/multiplayer/ClientPacketListener";
    private static final String CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    /** L6-A present-order observation hooks. */
    private static final String GAME_RENDERER = "net/minecraft/client/renderer/GameRenderer";
    private static final String LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    /** L6-A: ServerEntity.sendChanges(FJZ... ) - the point the tracked position is sent to clients. */
    private static final String SERVER_ENTITY = "net/minecraft/server/level/ServerEntity";
    private static final String SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    private static final String COMBAT_KILL_PACKET = "net/minecraft/network/protocol/game/ClientboundPlayerCombatKillPacket";
    private static final String MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String SYNCED_DATA = "net/minecraft/network/syncher/SynchedEntityData";
    private static final String PERSISTENT_ENTITY_MANAGER =
            "net/minecraft/world/level/entity/PersistentEntitySectionManager";
    private static final String ENTITY_LOOKUP = "net/minecraft/world/level/entity/EntityLookup";
    private static final String ENTITY_SECTION = "net/minecraft/world/level/entity/EntitySection";
    private static final String ENTITY_TICK_LIST = "net/minecraft/world/level/entity/EntityTickList";
    private static final String CHUNK_MAP = "net/minecraft/server/level/ChunkMap";
    private static final String SERVER_CHUNK_CACHE = "net/minecraft/server/level/ServerChunkCache";
    /** v9 ﾂｧ2.2: the section storage cell (a ClassInstanceMultiMap lives here). */
    private static final String CLASS_INSTANCE_MULTIMAP = "net/minecraft/util/ClassInstanceMultiMap";
    private static final String ENTITY_ACCESS = "Lnet/minecraft/world/level/entity/EntityAccess;";
    private static final String ENTITY_DESC = "Lnet/minecraft/world/entity/Entity;";

    /**
     * Vanilla classes a mod may merge a render-cancel HEAD handler into. ArcaneVortex targets all
     * three: {@code EntityRenderMixin} (EntityRenderDispatcher), {@code EntityRendererMixin}
     * (EntityRenderer) and {@code LevelRendererMixin} (LevelRenderer). Patching only the dispatcher
     * left the two earlier cancel points intact, so a blacklisted body was culled before our
     * dispatcher guard ever ran. All are detected by bytecode shape only.
     */
    private static final java.util.Set<String> RENDER_TARGETS = java.util.Set.of(
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
            "net/minecraft/client/renderer/entity/EntityRenderer",
            "net/minecraft/client/renderer/LevelRenderer");
    private static final String CALLBACK_INFO =
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";

    /**
     * One injected guard. A row matches by class + descriptor and (optionally) by the runtime
     * method name (SRG), so state checks can sit exactly on {@code setHealth}/{@code knockback}
     * while every other method with the same descriptor keeps the shape-only stack check.
     */
    private static final class Guard {
        final String target;
        final String desc;
        /** Runtime (SRG) method name when the row is name-locked, null for any name. */
        final String name;
        final String guardOwner;
        final String guardMethod;
        final String guardDesc;
        final boolean returnsBoolean;
        /** Refusal on an object-returning method must return null, not void. */
        final boolean returnsNull;
        final int onRefuseJump;
        /** Argument slots (0 = this, 1..n = arguments) pushed before the guard call, or null. */
        final int[] loadArgs;
        /** True when the guarded method is static (slot 0 is the first argument, no {@code this}). */
        final boolean staticTarget;

        Guard(String target, String desc, String guardOwner, String guardMethod,
              boolean returnsBoolean, int onRefuseJump) {
            this(target, desc, guardOwner, guardMethod, GUARD_DESC, returnsBoolean, onRefuseJump, null);
        }

        Guard(String target, String desc, String guardOwner, String guardMethod,
              String guardDesc, boolean returnsBoolean, int onRefuseJump, int[] loadArgs) {
            this(target, desc, null, guardOwner, guardMethod, guardDesc, returnsBoolean,
                    onRefuseJump, loadArgs, false, false);
        }

        Guard(String target, String desc, String guardOwner, String guardMethod, boolean needsReason,
              boolean returnsBoolean, int onRefuseJump) {
            this(target, desc, null, guardOwner, guardMethod,
                    needsReason ? GUARD_REASON_DESC : GUARD_DESC, returnsBoolean, onRefuseJump,
                    needsReason ? new int[]{0, 1} : null, false, false);
        }

        private Guard(String target, String desc, String name, String guardOwner, String guardMethod,
                      String guardDesc, boolean returnsBoolean, int onRefuseJump, int[] loadArgs,
                      boolean returnsNull, boolean staticTarget) {
            this.target = target;
            this.desc = desc;
            this.name = name;
            this.guardOwner = guardOwner;
            this.guardMethod = guardMethod;
            this.guardDesc = guardDesc;
            this.returnsBoolean = returnsBoolean;
            this.returnsNull = returnsNull;
            this.onRefuseJump = onRefuseJump;
            this.loadArgs = loadArgs;
            this.staticTarget = staticTarget;
        }

        static Guard named(String target, String desc, String name, String guardOwner, String guardMethod,
                           String guardDesc, boolean returnsBoolean, int onRefuseJump, int[] loadArgs) {
            return new Guard(target, desc, name, guardOwner, guardMethod, guardDesc,
                    returnsBoolean, onRefuseJump, loadArgs, false, false);
        }

        /** Row for a method returning a reference: refusal emits {@code ACONST_NULL; ARETURN}. */
        static Guard namedNull(String target, String desc, String name, String guardOwner,
                               String guardMethod, String guardDesc, int onRefuseJump) {
            return new Guard(target, desc, name, guardOwner, guardMethod, guardDesc,
                    false, onRefuseJump, null, true, false);
        }

        /** Row for a static method; {@code loadArgs} indexes arguments (1 = first argument). */
        static Guard namedStatic(String target, String desc, String name, String guardOwner,
                                 String guardMethod, String guardDesc, boolean returnsBoolean,
                                 int onRefuseJump, int[] loadArgs) {
            return new Guard(target, desc, name, guardOwner, guardMethod, guardDesc,
                    returnsBoolean, onRefuseJump, loadArgs, false, true);
        }
    }

    /**
     * Return-value overrides for the local player: while armed, the client must never see itself
     * as dead no matter what an unknown mod does. Anchored on vanilla method identities only (no
     * mod class names): any mod's synced flag, mixin override or direct health write is bypassed
     * because the vanilla getters themselves answer "alive" for the protected local player.
     */
    private static final class AliveRule {
        final String target;
        final String name;
        final String desc;
        /** 1 = health float (clamped >= 1), 2 = false, 3 = true. */
        final int kind;

        AliveRule(String target, String name, String desc, int kind) {
            this.target = target;
            this.name = name;
            this.desc = desc;
            this.kind = kind;
        }
    }

    private static final AliveRule[] OVERRIDES = {
            new AliveRule(LIVING, "m_21223_", "()F", 1),   // getHealth
            new AliveRule(LIVING, "m_21224_", "()Z", 2),   // isDeadOrDying
            new AliveRule(ENTITY, "m_6084_", "()Z", 3),    // isAlive
    };

    /**
     * SRG -> official (Mojang) method name for every method this transformer references.
     *
     * <p>In a production runtime the game classes carry SRG names ({@code m_142467_}); in a
     * ForgeGradle DEV runtime (e.g. the GameTest server) the very same classes carry official
     * names ({@code setRemoved}). Matching only SRG made every guard miss in dev, so the
     * transformer supports both. Taken from {@code srg_to_official_1.20.1.tsrg}.
     */
    private static final String[][] NAME_ALIASES = {
            {"m_21223_", "getHealth"},
            {"m_21224_", "isDeadOrDying"},
            {"m_6084_", "isAlive"},
            {"m_36071_", "dropAll"},
            {"m_6211_", "clearContent"},
            {"m_20334_", "setDeltaMovement"},
            {"m_6034_", "setPos"},
            {"m_20343_", "setPosRaw"},
            {"m_6021_", "teleportTo"},
            {"m_6027_", "moveTo"},
            {"m_20248_", "absMoveTo"},
            {"m_19890_", "absMoveTo"},
            {"m_7678_", "moveTo"},
            {"m_142467_", "setRemoved"},
            {"m_6074_", "kill"},
            {"m_147240_", "knockback"},
            {"m_21153_", "setHealth"},
            {"m_6668_", "dropAllDeathLoot"},
            {"m_6475_", "actuallyHurt"},
            {"m_36176_", "drop"},
            {"m_7197_", "drop"},
            {"m_91152_", "setScreen"},
            {"m_135381_", "set"},
            {"m_276349_", "set"},
            {"m_157538_", "addEntity"},
            {"m_157570_", "stopTicking"},
            {"m_157580_", "stopTracking"},
            {"m_156822_", "remove"},
            {"m_188355_", "remove"},
            {"m_140331_", "removeEntity"},
            {"m_8443_", "removeEntity"},
            {"m_156912_", "remove"},
            {"m_140201_", "broadcast"},
            {"m_140333_", "broadcastAndSend"},
            {"m_171642_", "removeEntity"},
            {"m_109093_", "render"},
            {"m_91398_", "tick"},
            {"m_83938_", "blitToScreen"},
            {"m_83957_", "blitToScreen"},
            {"m_109599_", "renderLevel"},
            {"m_85850_", "last"},
            {"m_252922_", "pose"},
            {"m_8793_", "tick"},
            {"m_114384_", "render"},
            {"m_20185_", "getX"},
            {"m_20186_", "getY"},
            {"m_20189_", "getZ"},
            {"m_8533_", "sendChanges"},
    };

    private static final java.util.Map<String, String> SRG_TO_OFFICIAL = buildAliasMap();

    private static java.util.Map<String, String> buildAliasMap() {
        java.util.Map<String, String> map = new java.util.HashMap<>();
        for (String[] pair : NAME_ALIASES) {
            map.put(pair[0], pair[1]);
        }
        return map;
    }

    /** True when {@code actual} is the SRG name {@code srg} or its official (Mojang) equivalent. */
    private static boolean nameIs(String srg, String actual) {
        if (srg.equals(actual)) {
            return true;
        }
        String official = SRG_TO_OFFICIAL.get(srg);
        return official != null && official.equals(actual);
    }

    /** Rows matched by class + descriptor (+ SRG name for state rows). */
    private static final Guard[] GUARDS = {
            // Inventory: item writes refused while armed (non-interference).
            new Guard(INV, "(I" + ITEM_STACK + ")V", INV_GUARD, "allow", false, Opcodes.IFNE),
            new Guard(INV, "(" + ITEM_STACK + ")Z", INV_GUARD, "allow", true, Opcodes.IFNE),
            new Guard(INV, "(I" + ITEM_STACK + ")Z", INV_GUARD, "allow", true, Opcodes.IFNE),
            // Inventory wipe / death-drop helpers: with deny-by-default these refuse every
            // non-vanilla caller while armed, so a mod cannot empty the inventory directly.
            Guard.named(INV, "()V", "m_36071_", INV_GUARD, "allow",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, null),
            Guard.named(INV, "()V", "m_6211_", INV_GUARD, "allow",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, null),
            // Entity: position, rotation, removal (mod frames refused).
            // m_20334_ (setDeltaMovement(DDD)DDD) gets its own state check: launch impulses beyond
            // legitimate motion are refused even when injected from vanilla-merged coremod frames.
            new Guard(ENTITY, "(DDD)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            Guard.named(ENTITY, "(DDD)V", "m_20334_", BODY_GUARD, "allowVelocity",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            // Position mutators get the same state-based treatment: a mod may hammer the position
            // from its own entity classes (game classloader), which the stack check cannot see.
            // m_6034_ setPos, m_20343_ setPosRaw, m_6021_ teleportTo, m_6027_ moveTo,
            // m_20248_ absMoveTo(DDD)), m_19890_ absMoveTo(DDDFF), m_7678_ moveTo(DDDFF).
            Guard.named(ENTITY, "(DDD)V", "m_6034_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            Guard.named(ENTITY, "(DDD)V", "m_20343_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            Guard.named(ENTITY, "(DDD)V", "m_6021_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            Guard.named(ENTITY, "(DDD)V", "m_6027_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            Guard.named(ENTITY, "(DDD)V", "m_20248_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            new Guard(ENTITY, "(DDDFF)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            Guard.named(ENTITY, "(DDDFF)V", "m_19890_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            Guard.named(ENTITY, "(DDDFF)V", "m_7678_", BODY_GUARD, "allowPos",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            new Guard(ENTITY, "(" + VEC3 + ")V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            new Guard(ENTITY, "(F)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            // Removal is a state-based block for the protected player: vanilla frames may hold
            // mod code injected into vanilla methods by coremods, so the stack check alone is
            // not enough. Rolling/unload removals stay allowed.
                new Guard(ENTITY, "(" + REMOVAL_REASON + ")V", BODY_GUARD, "allowRemove", true, false, Opcodes.IFNE),
                // m_142467_ setRemoved is public *final* and is the real choke point: remove()
                // delegates here, and a hostile mod can call it directly to deregister a healthy
                // client/server body without ever passing the overridable remove() row above.
                // Caller-based (not state-based) on purpose: the vanilla remove-packet path and
                // chunk unload still pass, while a foreign caller is refused and one-strike sealed.
                Guard.named(ENTITY, "(" + REMOVAL_REASON + ")V", "m_142467_",
                        BODY_GUARD, "allow", "(Ljava/lang/Object;)Z", false,
                        Opcodes.IFNE, null),
                // NOTE: Entity.isRemoved() (m_213877_) must NOT be guarded: it is one of the
                // hottest methods in the game (called millions of times per second) and even a
                // ClassValue lookup per call was enough to overload the server. The poisoned
                // removalReason field is instead cleared by the dummy's own tick (repair) and
                // nulled explicitly before any re-add, which fixes the same lie without the
                // per-call cost.
            // Entity.kill() -> remove(KILLED); block it explicitly as a death path.
            Guard.named(ENTITY, "()V", "m_6074_", BODY_GUARD, "blockDeath",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFEQ, new int[]{0}),
            // LivingEntity: stack rows plus name-locked state checks on the direct-kill paths -
            // setHealth (m_21153_), actuallyHurt (m_6475_) and knockback (m_147240_) are called
            // outright by some bosses and skip every Forge damage event.
            new Guard(LIVING, "(DDD)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            Guard.named(LIVING, "(DDD)V", "m_147240_", BODY_GUARD, "allowKnockback",
                    "(Ljava/lang/Object;DDD)Z", false, Opcodes.IFNE, new int[]{0, 1, 2, 3}),
            new Guard(LIVING, "(DDDFF)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            new Guard(LIVING, "(" + VEC3 + ")V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            new Guard(LIVING, "(F)V", BODY_GUARD, "allow", false, Opcodes.IFNE),
            Guard.named(LIVING, "(F)V", "m_21153_", BODY_GUARD, "allowHealth",
                    "(Ljava/lang/Object;F)Z", false, Opcodes.IFNE, new int[]{0, 1}),
            new Guard(LIVING, "(" + DAMAGE_SOURCE + "F)Z", BODY_GUARD, "allow", true, Opcodes.IFNE),
            new Guard(LIVING, "(" + DAMAGE_SOURCE + ")V", BODY_GUARD, "blockDeath", false, Opcodes.IFEQ),
            // Death drops (the heart of the "infinite drops" loop): the protected player's
            // death-loot pipeline never runs while armed.
            Guard.named(LIVING, "(" + DAMAGE_SOURCE + ")V", "m_6668_", BODY_GUARD, "blockDeath",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFEQ, new int[]{0}),
            Guard.named(LIVING, "(" + DAMAGE_SOURCE + "F)V", "m_6475_", BODY_GUARD, "allowActuallyHurt",
                    "(Ljava/lang/Object;Ljava/lang/Object;F)Z", false, Opcodes.IFNE, new int[]{0, 1, 2}),
            // Player / ServerPlayer overrides.
            new Guard(PLAYER, "(" + DAMAGE_SOURCE + "F)Z", BODY_GUARD, "allow", true, Opcodes.IFNE),
            new Guard(PLAYER, "(" + DAMAGE_SOURCE + ")V", BODY_GUARD, "blockDeath", false, Opcodes.IFEQ),
            // Direct item-drop calls (death loot / forced drops). Non-vanilla callers refused.
            Guard.namedNull(PLAYER, "(" + ITEM_STACK + "Z)Lnet/minecraft/world/entity/item/ItemEntity;",
                    "m_36176_", BODY_GUARD, "allow", "(Ljava/lang/Object;)Z", Opcodes.IFNE),
            Guard.namedNull(PLAYER, "(" + ITEM_STACK + "ZZ)Lnet/minecraft/world/entity/item/ItemEntity;",
                    "m_7197_", BODY_GUARD, "allow", "(Ljava/lang/Object;)Z", Opcodes.IFNE),
            Guard.named(PLAYER, "(" + DAMAGE_SOURCE + "F)V", "m_6475_", BODY_GUARD, "allowActuallyHurt",
                    "(Ljava/lang/Object;Ljava/lang/Object;F)Z", false, Opcodes.IFNE, new int[]{0, 1, 2}),
            new Guard(SERVER_PLAYER, "(" + DAMAGE_SOURCE + "F)Z", BODY_GUARD, "allow", true, Opcodes.IFNE),
            new Guard(SERVER_PLAYER, "(" + DAMAGE_SOURCE + ")V", BODY_GUARD, "blockDeath", false, Opcodes.IFEQ),
            Guard.named(SERVER_PLAYER, "(" + DAMAGE_SOURCE + ")V", "m_6668_", BODY_GUARD, "blockDeath",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFEQ, new int[]{0}),
            // The "instant death" is a server kick: guard the disconnect paths so mods cannot
            // kick the protected player (vanilla quit / operator kick stays allowed).
            new Guard(CONNECTION, "(" + COMPONENT + ")V", BODY_GUARD, "allowDisconnect", false, Opcodes.IFNE),
            new Guard(SERVER_PACKET_LISTENER, "(" + COMPONENT + ")V", BODY_GUARD, "allowDisconnect", false, Opcodes.IFNE),
            // Client-side death-screen trigger: while armed the combat-kill packet is dropped
            // for the local player (server-side dies are already refused).
            new Guard(CLIENT_PACKET_LISTENER, "(L" + COMBAT_KILL_PACKET + ";)V", BODY_GUARD, "blockKillPacket",
                    false, Opcodes.IFEQ),
            // Death screen: refuse Minecraft.setScreen(DeathScreen) while armed. Two rows with
            // the same SRG name cover both descriptor spellings (runtime official / SRG jar obf).
            Guard.named(MINECRAFT, "(Lnet/minecraft/client/gui/screens/Screen;)V", "m_91152_",
                    BODY_GUARD, "allowScreen", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false,
                    Opcodes.IFNE, new int[]{0, 1}),
            Guard.named(MINECRAFT, "(Leuq;)V", "m_91152_",
                    BODY_GUARD, "allowScreen", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false,
                    Opcodes.IFNE, new int[]{0, 1}),
            // Generic data-level invariant (vanilla identity only): the synced health slot of the
            // protected player can never be written below 1, whoever writes it (plain mod call,
            // coremod, or mixin-merged vanilla method). Detects the write by the vanilla health
            // accessor instance, not by any mod class name.
            Guard.named(SYNCED_DATA,
                    "(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V",
                    "m_135381_", BODY_GUARD, "allowData",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z", false,
                    Opcodes.IFNE, new int[]{0, 1, 2}),
            Guard.named(SYNCED_DATA,
                    "(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
                    "m_276349_", BODY_GUARD, "allowData",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z", false,
                    Opcodes.IFNE, new int[]{0, 1, 2}),
            // Forge adds this public entry point to bypass EntityJoinLevelEvent. Some boss mods
            // (of other mods) deliberately call it, so a canceled join event is
            // not enough: refuse insertion here for any class the player has erased.
            Guard.named(PERSISTENT_ENTITY_MANAGER,
                    "(Lnet/minecraft/world/level/entity/EntityAccess;)Z",
                    "addNewEntityWithoutEvent", BODY_GUARD, "allowEntityAdd",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z", true, Opcodes.IFNE,
                    new int[]{0, 1}),
            // A respawn may bypass the public Forge entry point and call the
            // private PESM.addEntityWithoutEvent directly (through an accessor
            // mixin -> addEntityWithoutEvent). Guarding only addNewEntityWithoutEvent
            // therefore let an erased boss come back. Same rule, private entry point.
            Guard.named(PERSISTENT_ENTITY_MANAGER,
                    "(Lnet/minecraft/world/level/entity/EntityAccess;Z)Z",
                    "m_157538_", BODY_GUARD, "allowEntityAdd",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z", true, Opcodes.IFNE,
                    new int[]{0, 1}),
            // Structural removal primitives. Mods that cannot go through Entity.remove (it is
            // overridable and vetoable) often deregister the entity from these vanilla structures
            // directly; deny-by-default on the caller makes that impossible for a protected body,
            // while vanilla chunk unload / dimension change still passes. The protected body is
            // the first argument; the receiver is only the storage object.
            Guard.named(PERSISTENT_ENTITY_MANAGER, "(" + ENTITY_ACCESS + ")V",
                    "m_157570_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            Guard.named(PERSISTENT_ENTITY_MANAGER, "(" + ENTITY_ACCESS + ")V",
                    "m_157580_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            Guard.named(ENTITY_LOOKUP, "(" + ENTITY_ACCESS + ")V",
                    "m_156822_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            Guard.named(ENTITY_SECTION, "(" + ENTITY_ACCESS + ")Z",
                    "m_188355_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", true, Opcodes.IFNE, new int[]{1}),
            Guard.named(CHUNK_MAP, "(" + ENTITY_DESC + ")V",
                    "m_140331_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            Guard.named(SERVER_CHUNK_CACHE, "(" + ENTITY_DESC + ")V",
                    "m_8443_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            // Outbound removal packets: never tell a client to erase a body that is still alive
            // (the victim is not actually dead). Dropping the packet is how the dummy "tanks"
            // an instant-erase combo instead of being revived afterwards. Vanilla chunk-unload
            // packets still go through, so no ghosts remain after a real unload.
            Guard.named(CHUNK_MAP,
                    "(" + ENTITY_DESC + "Lnet/minecraft/network/protocol/Packet;)V",
                    "m_140201_", BODY_GUARD, "allowBroadcast",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z", false, Opcodes.IFNE,
                    new int[]{1, 2}),
            Guard.named(CHUNK_MAP,
                    "(" + ENTITY_DESC + "Lnet/minecraft/network/protocol/Packet;)V",
                    "m_140333_", BODY_GUARD, "allowBroadcast",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z", false, Opcodes.IFNE,
                    new int[]{1, 2}),
            // Taking the entity out of the per-level tick list stops its own repair loop; mods
            // call this directly (PESM removal is only one of the paths). Refuse for a protected
            // body unless the caller is genuine vanilla (chunk unload, dimension change).
            Guard.named(ENTITY_TICK_LIST, "(" + ENTITY_DESC + ")V",
                    "m_156912_", BODY_GUARD, "allowStructuralRemove",
                    "(Ljava/lang/Object;)Z", false, Opcodes.IFNE, new int[]{1}),
            // Client-side remove choke point: the vanilla remove-packet handler calls this. An
            // attacker that sends a remove packet for a still-alive body (ArcaneVortex's
            // EntityKillerHelp.removeServerLevelEntity) must not make a living dummy vanish on
            // screen. Refuse KILLED/DISCARDED removals of a protected body; genuine unloads and
            // HMB's own deliberate removals (whitelisted via BodyGuard.allowNextClientRemove) pass.
            Guard.named(CLIENT_LEVEL, "(I" + REMOVAL_REASON + ")V", "m_171642_",
                    BODY_GUARD, "allowClientRemove",
                    "(Ljava/lang/Object;ILjava/lang/Object;)Z", false,
                    Opcodes.IFNE, new int[]{0, 1, 2}),
            // Re-add tracer: EntityLookup.add is the vanilla registration point used by every
            // respawn path, so a probe here names the exact driver that keeps reviving a body
            // even after its drivers were neutralized (patchDrivers).
            Guard.named(ENTITY_LOOKUP, "(" + ENTITY_ACCESS + ")V", "add",
                    BODY_GUARD, "allowEntityAdd", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                    false, Opcodes.IFNE, new int[]{0, 1}),
            Guard.named(ENTITY_LOOKUP, "(" + ENTITY_ACCESS + ")V", "m_156815_",
                    BODY_GUARD, "allowEntityAdd", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                    false, Opcodes.IFNE, new int[]{0, 1}),
            // ChunkMap.addEntity is the OTHER registration path: a mod's own ChunkMap
            // re-adds the body through it every tick, bypassing EntityLookup.add entirely.
            Guard.named(CHUNK_MAP, "(" + ENTITY_DESC + ")V", "m_140199_",
                    BODY_GUARD, "allowEntityAdd", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                    false, Opcodes.IFNE, new int[]{0, 1}),
            // (direct map.put probes were removed: instrumenting fastutil/library classes made
            // BodyGuard unresolvable from the library's classloader and broke startup in dev)
    };

    private static final Guard DRIVER = driver(1);
    private static final Guard DRIVER_IN_LEVEL = driver(2);

    private static Guard driver(int bodyArgument) {
        return Guard.namedStatic("*", null, null, BODY_GUARD, "allowDriver", "(Ljava/lang/Object;)Z",
                false, Opcodes.IFNE, new int[]{bodyArgument});
    }

    /** Every class: a driver of bodies may be in any of them. */
    private static boolean isGuardTarget(String className) {
        return className != null;
    }

    /**
     * Stops what drives a body. A boss whose thread puts the body back every few ms is not ended by
     * clearing the structures of the game alone: whoever does it must do nothing for a kind that was
     * erased for good. Such a driver is known by its shape, whatever it is called: a static method of
     * a mod that is handed a body, maybe with its level before it, and answers nothing. One whose name
     * says that it ends the body is left alone.
     */
    private static int patchDrivers(ClassNode node) {
        if (isVanillaOrTrustedOwner(node.name)) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.desc == null || m.name == null || m.name.startsWith("<") || !m.desc.endsWith(")V")
                    || (m.access & Opcodes.ACC_STATIC) == 0 || (m.access & Opcodes.ACC_NATIVE) != 0
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            Type[] args = Type.getArgumentTypes(m.desc);
            boolean inLevel = args.length == 2 && isLevel(args[0]);
            if (args.length != 1 && !inLevel || !isBody(args[args.length - 1])
                    || Verbs.endsBody(m.name) || hasInjectedGuard(m)) {
                continue;
            }
            injectHeadGuard(node.name, m, inLevel ? DRIVER_IN_LEVEL : DRIVER);
            patched++;
        }
        return patched;
    }

    private static boolean isBody(Type t) {
        return t.getSort() == Type.OBJECT && t.getInternalName().startsWith("net/minecraft/world/entity/")
                && (t.getInternalName().endsWith("Entity") || t.getInternalName().endsWith("/Mob"));
    }

    private static boolean isLevel(Type t) {
        return t.getSort() == Type.OBJECT && t.getInternalName().startsWith("net/minecraft/")
                && t.getInternalName().endsWith("Level");
    }

    /**
     * Injects the head guard of every matching row. The branch target gets an explicit
     * {@code F_FULL} frame identical to the method entry frame (this + arguments), so the
     * original stack-map frames stay untouched and no recomputation is required.
     */
    private static int patchGuards(ClassNode node) {
        if (node.name == null || node.methods == null) {
            return 0;
        }
        int patched = 0;
        // Pass 0: client-side alive-state overrides for the protected local player.
        for (MethodNode m : node.methods) {
            if (m.name == null || m.desc == null) {
                continue;
            }
            for (AliveRule o : OVERRIDES) {
                if (o.target.equals(node.name) && nameIs(o.name, m.name) && o.desc.equals(m.desc)) {
                    injectOverride(node.name, m, o);
                    patched++;
                }
            }
        }
        // Pass 1: name-locked state rows (exact method).
        Set<MethodNode> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (MethodNode m : node.methods) {
            if (m.desc == null || m.name == null || m.name.startsWith("<")
                    || (m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
                    || m.instructions == null || m.instructions.size() == 0
                    || hasInjectedGuard(m)) {
                continue;
            }
            boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
            for (Guard g : GUARDS) {
                if (g.name != null && g.target.equals(node.name)
                        && g.desc.equals(m.desc)
                        && nameIs(g.name, m.name) && g.staticTarget == isStatic) {
                    claimed.add(m);
                    injectHeadGuard(node.name, m, g);
                    patched++;
                    break;
                }
            }
        }
        // Pass 2: shape-only rows, skipping methods a named row already covers.
        for (MethodNode m : node.methods) {
            if (m.desc == null || m.name == null || m.name.startsWith("<")
                    || (m.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
                    || m.instructions == null || m.instructions.size() == 0
                    || claimed.contains(m) || hasInjectedGuard(m)) {
                continue;
            }
            for (Guard g : GUARDS) {
                if (!g.staticTarget && g.name == null && g.target.equals(node.name)
                        && g.desc.equals(m.desc)) {
                    injectHeadGuard(node.name, m, g);
                    patched++;
                }
            }
        }
        return patched + patchDrivers(node);
    }

    /**
     * Client forced-render guard. A mod can keep a body alive on the server yet hide it on the
     * client by cancelling {@code EntityRenderDispatcher.render/renderShadow/renderHitbox/
     * renderFlame} from a mixin HEAD handler (typically keyed on an entity blacklist). The
     * merged handler always has an {@code Entity} argument and calls {@code CallbackInfo.cancel()}.
     * For every such handler we prepend {@code if (BodyGuard.skipRenderCancel(entity)) return;}
     * so a protected body is never hidden, while every other entity keeps the original cancel.
     * Detected by bytecode shape only - no mod class name is referenced.
     */
    private static int patchRenderCancel(ClassNode node) {
        if (!RENDER_TARGETS.contains(node.name) || node.methods == null) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.desc == null || !m.desc.endsWith(")V") || m.instructions == null
                    || m.instructions.size() == 0
                    || (m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                continue;
            }
            boolean cancels = false;
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null;
                 insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call && CALLBACK_INFO.equals(call.owner)
                        && "cancel".equals(call.name) && "()V".equals(call.desc)) {
                    cancels = true;
                    break;
                }
            }
            if (!cancels) {
                continue;
            }
            boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
            Type[] args = Type.getArgumentTypes(m.desc);
            int slot = isStatic ? 0 : 1;
            int entitySlot = -1;
            for (Type arg : args) {
                if (arg.getSort() == Type.OBJECT
                        && "net/minecraft/world/entity/Entity".equals(arg.getInternalName())) {
                    entitySlot = slot;
                    break;
                }
                slot += arg.getSize();
            }
            if (entitySlot < 0) {
                continue;
            }
            LabelNode cont = new LabelNode();
            InsnList il = new InsnList();
            il.add(new VarInsnNode(Opcodes.ALOAD, entitySlot));
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD, "skipRenderCancel",
                    "(Ljava/lang/Object;)Z", false));
            il.add(new JumpInsnNode(Opcodes.IFEQ, cont));
            il.add(new InsnNode(Opcodes.RETURN));
            il.add(cont);
            Object[] locals = frameLocals(node.name, m.desc, !isStatic);
            il.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
            m.instructions.insert(il);
            if (m.maxStack < 1) {
                m.maxStack = 1;
            }
            patched++;
        }
        return patched;
    }

    /**
     * L6-A: inject {@code BodyGuard.runVisualComposite();} before every RETURN of
     * {@code GameRenderer.render(FJZ)V}. That method returns at the very end of a frame (after the
     * GUI is drawn), so the hook runs after every other mod's post-processing - the correct place
     * to composite HMB's own visual layer without competing with the GUI render event.
     */
    private static int patchFrameEnd(ClassNode node) {
        if (node.methods == null || !GAME_RENDERER.equals(node.name)) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.name == null || !nameIs("m_109093_", m.name) || !"(FJZ)V".equals(m.desc)
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            if (alreadyHasFrameHook(m)) {
                continue; // idempotent: a retransform of an already-patched class must not double
            }
            // Before anything of the frame runs: put our classes right if a foreign agent rewrote
            // them since the last frame.
            m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, GUARDIAN,
                    "flush", "()V", false));
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList add = new InsnList();
                    // Draw HMB's Presentation here (end of GameRenderer.render): the main render
                    // target still holds this frame's image and the final present (main->window)
                    // happens afterwards, so the boxes survive every graphics mode - including
                    // Fabulous, where drawing straight into framebuffer 0 after an intermediate
                    // blit was immediately overdrawn by the main->screen blit (nothing visible).
                    add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                            "runVisualComposite", "()V", false));
                    m.instructions.insertBefore(insn, add);
                    patched++;
                }
            }
        }
        return patched;
    }

    /** True when this method already contains our {@code runVisualComposite}. */
    private static boolean alreadyHasFrameHook(MethodNode m) {
        int seen = 0;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null && seen < 64;
             insn = insn.getNext(), seen++) {
            if (insn instanceof MethodInsnNode call && BODY_GUARD.equals(call.owner)
                    && "runVisualComposite".equals(call.name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Presentation independence (L6): at the HEAD of {@code LevelRenderer.renderLevel(...)} - which
     * runs every frame regardless of the Forge event bus - capture vanilla's actual world view
     * matrix (the PoseStack pose it uses for frustum culling, i.e. the camera rotation without
     * translation) and the projection matrix argument. A boss Event Bus Override silences
     * RenderLevelStageEvent during its effect (the proxy froze); this method call cannot be
     * silenced, and the matrices are vanilla's own, so the proxy cannot mirror/roll either.
     */
    private static int patchLevelRendererWorld(ClassNode node) {
        if (!LEVEL_RENDERER.equals(node.name) || node.methods == null) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (!nameIs("m_109599_", m.name) || m.desc == null
                    || !m.desc.startsWith("(Lcom/mojang/blaze3d/vertex/PoseStack;")
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            // The injected member references must use the SAME naming scheme as the class we are
            // transforming (SRG in production, official in a dev/GameTest runtime).
            boolean srg = "m_109599_".equals(m.name);
            String lastName = srg ? "m_85850_" : "last";
            String poseName = srg ? "m_252922_" : "pose";
            InsnList il = new InsnList();
            il.add(new VarInsnNode(Opcodes.ALOAD, 1));
            il.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                    "com/mojang/blaze3d/vertex/PoseStack", lastName,
                    "()Lcom/mojang/blaze3d/vertex/PoseStack$Pose;", false));
            il.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                    "com/mojang/blaze3d/vertex/PoseStack$Pose", poseName,
                    "()Lorg/joml/Matrix4f;", false));
            // Local 9 is the Matrix4f projection argument (this + PoseStack + float + long[2] +
            // boolean + Camera + GameRenderer + LightTexture occupy 0..8).
            il.add(new VarInsnNode(Opcodes.ALOAD, 9));
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                    "captureWorldMatrices", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
            m.instructions.insert(il);
            if (m.maxStack < 2) {
                m.maxStack = 2;
            }
            patched++;
        }
        return patched;
    }

    /**
     * Movement independence (L6): inject {@code BodyGuard.runLevelTickHead/Tail(this)} into
     * {@code ServerLevel.tick(BooleanSupplier)} (SRG {@code m_8793_}). This runs every server tick
     * for every level even while a boss silences {@code LevelTickEvent}, so the canonical ledger
     * keeps advancing and the body is re-asserted (proxy no longer freezes during the attack).
     */
    private static int patchServerLevelTick(ClassNode node) {
        if (!SERVER_LEVEL.equals(node.name) || node.methods == null) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (!nameIs("m_8793_", m.name)
                    || !"(Ljava/util/function/BooleanSupplier;)V".equals(m.desc)
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            InsnList head = new InsnList();
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GUARDIAN,
                    "flush", "()V", false));
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                    "runLevelTickHead", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(head);
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList tail = new InsnList();
                    tail.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                            "runLevelTickTail", "(Ljava/lang/Object;)V", false));
                    m.instructions.insertBefore(insn, tail);
                    patched++;
                }
            }
            if (m.maxStack < 1) {
                m.maxStack = 1;
            }
            patched++;
        }
        return patched;
    }

    /**
     * A static helper of a mod that is given an entity and, going by the everyday words of its name
     * ({@link Verbs}), ends it or writes where it is: for a protected body it returns before it begins.
     */
    private static int patchEntityHelpers(ClassNode node) {
        if (node.methods == null || isVanillaOrTrustedOwner(node.name)) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.name == null || !(Verbs.endsBody(m.name) || Verbs.setsPosition(m.name))
                    || m.desc == null
                    || !m.desc.startsWith("(Lnet/minecraft/world/entity/Entity;")
                    || !m.desc.endsWith(")V")
                    || (m.access & Opcodes.ACC_STATIC) == 0
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            LabelNode cont = new LabelNode();
            InsnList il = new InsnList();
            il.add(new VarInsnNode(Opcodes.ALOAD, 0));
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                    "blockEntityHelper", "(Ljava/lang/Object;)Z", false));
            il.add(new JumpInsnNode(Opcodes.IFEQ, cont));
            il.add(new InsnNode(Opcodes.RETURN));
            il.add(cont);
            Object[] locals = frameLocals(node.name, m.desc, false);
            il.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
            m.instructions.insert(il);
            m.maxStack = Math.max(m.maxStack, 1);
            patched++;
        }
        return patched;
    }

    /**
     * L6-A: at the head of {@code ServerEntity.sendChanges()V} (the point the tracked position is
     * sent to clients) call {@code BodyGuard.runEntityPositionFix(this.entity)}. The mod corrects a
     * poisoned (e.g. 1e9) position to the last sane one BEFORE it is serialised, so a boss that
     * teleports the body to a sentinel cannot make the client lose track of it.
     */
    /**
     * v6-D: enumeration filter. For classes that hand an {@code Iterable} of entities to callers
     * ({@code EntityLookup.getAllEntities()}, {@code LevelEntityGetterAdapter.getAll()}), wrap the
     * returned value: {@code BodyGuard.filterEnumeration(this, original)}. A foreign caller then
     * never sees a protected body, so its "enumerate everything then force-kill" sweep cannot even
     * select it. Vanilla / our own callers get the original iterable unchanged (see the method).
     *
     * <p>Matches by return type only (Iterable) and class identity, never by mod names.
     */
    private static final String[] ENUM_CLASSES = {
            "net/minecraft/world/level/entity/EntityLookup",
            "net/minecraft/world/level/entity/LevelEntityGetterAdapter"
    };

    /**
     * v9 §3/§2.3: rewrite an EXTERNAL (untrusted) class's destructive field writes and collection
     * removes into Guards gates. Applied only to non-vanilla, non-framework classes: vanilla
     * writes must pass anyway (real death/unload), and rewriting core vanilla classes would link
     * {@code Guards} during bootstrap. Detection is by bytecode shape only, never by mod names.
     */
    private static int patchExternalWriteGates(ClassNode node) {
        if (node.name == null || node.methods == null
                || isVanillaOrTrustedOwner(node.name)) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; ) {
                AbstractInsnNode next = insn.getNext();
                patched += gateWriteInstruction(node, m, insn);
                insn = next;
            }
        }
        return patched;
    }

    private static boolean isVanillaOrTrustedOwner(String internalName) {
        return internalName.startsWith("net/minecraft/")
                || internalName.startsWith("net/minecraftforge/")
                || internalName.startsWith("cpw/mods/")
                || internalName.startsWith("com/hmbre/")
                || internalName.startsWith("java/")
                || internalName.startsWith("javax/")
                || internalName.startsWith("jdk/")
                || internalName.startsWith("sun/")
                || internalName.startsWith("org/")
                || internalName.startsWith("com/mojang/")
                || internalName.startsWith("com/google/")
                || internalName.startsWith("it/unimi/")
                || internalName.startsWith("io/netty/");
    }

    /**
     * Rewrite one destructive instruction, returning 1 if changed. Currently targets the
     * VarHandle/Field/MethodHandle sinks (v9 §3-3); PUTFIELD rewriting is left to the guarded
     * containers + E treatment because it would need frame recomputation of huge mod classes.
     */
    private static int gateWriteInstruction(ClassNode node, MethodNode m, AbstractInsnNode insn) {
        if (!(insn instanceof MethodInsnNode call)) {
            return 0;
        }
        String owner = call.owner;
        String name = call.name;
        String desc = call.desc;
        // NOTE: collection.remove(Object) call-site rewriting was tried and REVERTED: the original
        // is INVOKEINTERFACE with a 2-slot stack (receiver,arg) but the guard needs the collection
        // too; a descriptor change to a static method left the constant-pool entry/stack invalid
        // (VerifyError on the probe class). The guarded COLLECTIONS (§2.2) already intercept the
        // remove/clear/removeIf of any wrapped host, which is where such reflections land.
        return 0;
    }

    private static boolean isEnumClass(String name) {
        for (String c : ENUM_CLASSES) {
            if (c.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** v9 ﾂｧ2.2: classes whose private collection fields are wrapped with Guarded*. */
    private static boolean isContainerHost(String name) {
        return CLASS_INSTANCE_MULTIMAP.equals(name)
                || CHUNK_MAP.equals(name)
                || SERVER_LEVEL.equals(name)
                || ENTITY_LOOKUP.equals(name)
                || PERSISTENT_ENTITY_MANAGER.equals(name)
                || ENTITY_TICK_LIST.equals(name);
    }

    private static int patchEnumerationFilter(ClassNode node) {
        if (node.name == null || node.methods == null) {
            return 0;
        }
        boolean target = false;
        for (String c : ENUM_CLASSES) {
            if (c.equals(node.name)) {
                target = true;
                break;
            }
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (m.name == null || m.name.startsWith("<")
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            // Vanilla getter methods, plus ANY class' getAllEntities/entitiesForRendering that
            // hands an entity Iterable to callers (mods that override level enumeration).
            boolean shape = ("getAllEntities".equals(m.name) || "entitiesForRendering".equals(m.name))
                    && m.desc.endsWith(")Ljava/lang/Iterable;");
            if (!target && !shape) {
                continue;
            }
            if (!"()Ljava/lang/Iterable;".equals(m.desc) && !shape) {
                continue;
            }
            boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() != Opcodes.ARETURN) {
                    continue;
                }
                InsnList wrap = new InsnList();
                if (isStatic) {
                    wrap.add(new InsnNode(Opcodes.ACONST_NULL));
                } else {
                    wrap.add(new VarInsnNode(Opcodes.ALOAD, 0));
                }
                // Stack now: [returnValue, source]; we need source first, so swap.
                wrap.add(new InsnNode(Opcodes.SWAP));
                wrap.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                        "filterEnumeration",
                        "(Ljava/lang/Object;Ljava/lang/Iterable;)Ljava/lang/Iterable;", false));
                m.instructions.insertBefore(insn, wrap);
                patched++;
            }
            if (patched > 0 && m.maxStack < 4) {
                m.maxStack = 4;
            }
        }
        return patched;
    }

    /**
     * v9 ﾂｧ2.2: replace the host's private collection fields with Guarded* wrappers at the end of
     * every constructor (RETURN). The ACC_FINAL on those fields is dropped first (v9 ﾂｧ2.2-2).
     * {@code Guards.wrap*} copies the current contents and, when {@code Prot.active} is false,
     * returns the original object (zero cost), so this is safe for worlds with no protected body.
     *
     * <p>Detection is by host class identity + field name (vanilla names only); no mod names.
     */
    private static int patchGuardedContainers(ClassNode node) {
        if (node.name == null || node.methods == null) {
            return 0;
        }
        java.util.List<String[]> specs = new java.util.ArrayList<>();
        switch (node.name) {
            case "net/minecraft/util/ClassInstanceMultiMap" -> {
                // DISABLED after real-machine verification: replacing byClass/allInstances with
                // Guarded* implementations broke vanilla section bookkeeping (EntitySection add/
                // remove no longer agreed, producing "wasn't found in section", a frozen body that
                // never moves, and a client that sees every body as removed). The same attacks are
                // still caught by EntityLookup / PERSISTENT_ENTITY_MANAGER / ChunkMap / EntityTickList
                // substitutions and the E treatment. Keep vanilla's ClassInstanceMultiMap intact.
                return 0;
            }
            case CHUNK_MAP -> {
                specs.add(new String[]{"f_140150_", "entityMap", "wrapIntMap",
                        "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"});
            }
            case SERVER_LEVEL -> {
                specs.add(new String[]{"f_143246_", "navigatingMobs", "wrapSet",
                        "Ljava/util/Set;"});
                specs.add(new String[]{"f_143247_", "dragonParts", "wrapIntMap",
                        "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"});
            }
            case ENTITY_LOOKUP -> {
                specs.add(new String[]{"f_156807_", "byId", "wrapIntMap",
                        "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"});
                specs.add(new String[]{"f_156808_", "byUuid", "wrapMap",
                        "Ljava/util/Map;"});
            }
            case PERSISTENT_ENTITY_MANAGER -> {
                specs.add(new String[]{"f_157491_", "knownUuids", "wrapSet",
                        "Ljava/util/Set;"});
            }
            case ENTITY_TICK_LIST -> {
                return patchEntityTickList(node);
            }
            default -> {
                return 0;
            }
        }
        int patched = 0;
        for (String[] s : specs) {
            patched += wrapFieldInCtors(node, s[0], s[1], s[2], s[3], null);
        }
        return patched;
    }

    /** EntityTickList: active/passive are Int2ObjectLinkedOpenHashMap -> GuardedLinkedIntMap. */
    private static int patchEntityTickList(ClassNode node) {
        int patched = 0;
        // SRG (prod) and official (dev) names for the two iterated maps. `iterated` is intentionally
        // left alone: it is only a transient alias of active/passive during forEach.
        String active = resolveFieldName(node, "f_156903_", "active",
                "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;");
        String passive = resolveFieldName(node, "f_156904_", "passive",
                "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;");
        for (String f : new String[]{active, passive}) {
            if (f != null && dropFinal(node, f)) {
                patched++;
            }
        }
        for (MethodNode m : node.methods) {
            if (!"<init>".equals(m.name) || m.instructions == null) {
                continue;
            }
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() != Opcodes.RETURN) {
                    continue;
                }
                InsnList il = new InsnList();
                for (String f : new String[]{active, passive}) {
                    if (f == null) {
                        continue;
                    }
                    il.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    il.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    il.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETFIELD, node.name, f,
                            "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"));
                    il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GUARD_FACTORY, "wrapIntMap",
                            "(Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;)"
                                    + "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;", false));
                    il.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.PUTFIELD, node.name, f,
                            "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;"));
                }
                m.instructions.insertBefore(insn, il);
                m.maxStack = Math.max(m.maxStack, 3);
                patched++;
            }
        }
        return patched;
    }

    /** Drop ACC_FINAL from a field on this node. @return true if the flag changed. */
    private static boolean dropFinal(ClassNode node, String srgName) {
        if (node.fields == null) {
            return false;
        }
        for (org.objectweb.asm.tree.FieldNode f : node.fields) {
            if (srgName.equals(f.name) && (f.access & Opcodes.ACC_FINAL) != 0) {
                f.access &= ~Opcodes.ACC_FINAL;
                return true;
            }
        }
        return false;
    }

    /**
     * Insert {@code this.<field> = Guards.<wrap>(this.<field>)} before every RETURN of every
     * constructor. Only the runtime field name that exists on the node is used (SRG in prod,
     * official in dev), so we look up by descriptor as a fallback.
     */
    private static int wrapFieldInCtors(ClassNode node, String srgName, String officialName,
                                        String wrapMethod, String fieldDesc, Object extra) {
        String name = resolveFieldName(node, srgName, officialName, fieldDesc);
        if (name == null) {
            return 0;
        }
        int patched = dropFinal(node, name) ? 1 : 0;
        String wrapDesc = "(" + fieldDesc + ")" + fieldDesc;
        for (MethodNode m : node.methods) {
            if (!"<init>".equals(m.name) || m.instructions == null) {
                continue;
            }
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn.getOpcode() != Opcodes.RETURN) {
                    continue;
                }
                InsnList il = new InsnList();
                il.add(new VarInsnNode(Opcodes.ALOAD, 0));
                il.add(new VarInsnNode(Opcodes.ALOAD, 0));
                il.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETFIELD, node.name, name,
                        fieldDesc));
                il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GUARD_FACTORY, wrapMethod, wrapDesc, false));
                il.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.PUTFIELD, node.name, name,
                        fieldDesc));
                m.instructions.insertBefore(insn, il);
                m.maxStack = Math.max(m.maxStack, 3);
                patched++;
            }
        }
        return patched;
    }

    private static String resolveFieldName(ClassNode node, String srg, String official,
                                           String desc) {
        if (node.fields == null) {
            return null;
        }
        String offFound = null;
        for (org.objectweb.asm.tree.FieldNode f : node.fields) {
            if (!desc.equals(f.desc)) {
                continue;
            }
            if (srg.equals(f.name)) {
                return f.name;
            }
            if (official.equals(f.name)) {
                offFound = f.name;
            }
        }
        return offFound;
    }

    private static int patchServerEntity(ClassNode node) {
        if (!SERVER_ENTITY.equals(node.name) || node.methods == null) {
            return 0;
        }
        int patched = 0;
        for (MethodNode m : node.methods) {
            if (!nameIs("m_8533_", m.name) || !"()V".equals(m.desc)
                    || m.instructions == null || m.instructions.size() == 0) {
                continue;
            }
            // Field reference must follow the runtime naming scheme (SRG prod / official dev).
            String entityField = "m_8533_".equals(m.name) ? "f_8510_" : "entity";
            InsnList il = new InsnList();
            il.add(new VarInsnNode(Opcodes.ALOAD, 0));
            il.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETFIELD, SERVER_ENTITY,
                    entityField, "Lnet/minecraft/world/entity/Entity;"));
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD,
                    "runEntityPositionFix", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(il);
            patched++;
        }
        return patched;
    }

    /**
     * Head override: {@code if (BodyGuard.forceClientAlive(this)) return <alive value>;}. Runs before
     * any mixin-inserted HEAD callback (this transformer sees post-ModLauncher bytes), so no mod's
     * own death flag can win.
     */
    private static void injectOverride(String owner, MethodNode m, AliveRule o) {
        LabelNode cont = new LabelNode();
        InsnList il = new InsnList();
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD, "forceClientAlive",
                GUARD_DESC, false));
        il.add(new JumpInsnNode(Opcodes.IFEQ, cont));
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        if (o.kind == 1) {
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BODY_GUARD, "forcedHealth",
                    "(Ljava/lang/Object;)F", false));
            il.add(new InsnNode(Opcodes.FRETURN));
        } else {
            il.add(new InsnNode(o.kind == 3 ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
            il.add(new InsnNode(Opcodes.IRETURN));
        }
        il.add(cont);
        Object[] locals = frameLocals(owner, m.desc, true);
        il.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
        m.instructions.insert(il);
        if (m.maxStack < 2) {
            m.maxStack = 2;
        }
    }

    private static void injectHeadGuard(String owner, MethodNode m, Guard g) {
        LabelNode cont = new LabelNode();
        InsnList il = new InsnList();
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        // loadArgs is the exact argument list of the guard call (0 = this). When a row does
        // not list 0 it wants only that argument (e.g. the entity, not the storage receiver),
        // so the receiver must NOT be pushed on top of it or the descriptor count breaks.
        boolean pushThis = !isStatic && (g.loadArgs == null || containsZero(g.loadArgs));
        int need = 0;
        if (pushThis) {
            il.add(new VarInsnNode(Opcodes.ALOAD, 0));
            need = 1;
        }
        if (g.loadArgs != null) {
            Type[] argTypes = Type.getArgumentTypes(m.desc);
            for (int oneBased : g.loadArgs) {
                if (oneBased == 0) {
                    continue; // this, already loaded above
                }
                int slot = isStatic ? 0 : 1;
                for (int i = 0; i < oneBased - 1; i++) {
                    slot += argTypes[i].getSize();
                }
                Type arg = argTypes[oneBased - 1];
                need += arg.getSize();
                loadArg(il, arg, slot);
            }
        }
        il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, g.guardOwner, g.guardMethod, g.guardDesc, false));
        il.add(new JumpInsnNode(g.onRefuseJump, cont));
        if (g.returnsNull) {
            il.add(new InsnNode(Opcodes.ACONST_NULL));
            il.add(new InsnNode(Opcodes.ARETURN));
        } else if (g.returnsBoolean) {
            il.add(new InsnNode(Opcodes.ICONST_0));
            il.add(new InsnNode(Opcodes.IRETURN));
        } else {
            il.add(new InsnNode(Opcodes.RETURN));
        }
        il.add(cont);
        Object[] locals = frameLocals(owner, m.desc, !isStatic);
        il.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
        m.instructions.insert(il);
        if (m.maxStack < need) {
            m.maxStack = need;
        }
    }

    private static boolean containsZero(int[] values) {
        for (int v : values) {
            if (v == 0) {
                return true;
            }
        }
        return false;
    }

    private static void loadArg(InsnList il, Type t, int slot) {
        switch (t.getSort()) {
            case Type.LONG -> il.add(new VarInsnNode(Opcodes.LLOAD, slot));
            case Type.DOUBLE -> il.add(new VarInsnNode(Opcodes.DLOAD, slot));
            case Type.FLOAT -> il.add(new VarInsnNode(Opcodes.FLOAD, slot));
            case Type.INT, Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT ->
                    il.add(new VarInsnNode(Opcodes.ILOAD, slot));
            default -> il.add(new VarInsnNode(Opcodes.ALOAD, slot));
        }
    }

    /**
     * Verification types for the method entry frame: this + arguments. A {@code long}/{@code double}
     * is a <b>single</b> entry in the StackMapTable local array (it still occupies two local slots);
     * adding a trailing {@code TOP} would inflate the array past {@code max_locals} and fail with
     * "StackMapTable format error: bad type array size".
     */
    private static Object[] frameLocals(String owner, String desc, boolean isInstance) {
        List<Object> out = new ArrayList<>();
        if (isInstance) {
            out.add(owner);
        }
        for (Type t : Type.getArgumentTypes(desc)) {
            switch (t.getSort()) {
                case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> out.add(Opcodes.INTEGER);
                case Type.FLOAT -> out.add(Opcodes.FLOAT);
                case Type.LONG -> out.add(Opcodes.LONG);
                case Type.DOUBLE -> out.add(Opcodes.DOUBLE);
                case Type.ARRAY, Type.OBJECT -> out.add(t.getInternalName());
                default -> out.add(Opcodes.TOP);
            }
        }
        return out.toArray();
    }

    @Override
    @SuppressWarnings("deprecation")
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        return OwnCode.is(className) && !disabled && classfileBuffer != null
                ? own(loader, className, classBeingRedefined, classfileBuffer)
                : patch(loader, className, classBeingRedefined, classfileBuffer);
    }

    /** A class of this mod: as it is in its file, with what this mod does to it when it is loaded. */
    static byte[] own(ClassLoader loader, String className, Class<?> redefined, byte[] now) {
        OwnCode.Restored r = OwnCode.restore(loader, className, now,
                file -> patch(loader, className, null, file));
        if (r.canonical != null) {
            hmbguard.Guardian.good(className, r.canonical);
        }
        return r.response;
    }

    private static byte[] patch(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                byte[] classfileBuffer) {
        if (disabled || classfileBuffer == null || shouldSkip(className)) {
            return null;
        }
        boolean guardTarget = isGuardTarget(className);
        boolean renderTarget = RENDER_TARGETS.contains(className);
        boolean frameTarget = GAME_RENDERER.equals(className) || MINECRAFT.equals(className);
        boolean entityTarget = SERVER_ENTITY.equals(className);
        boolean levelTarget = SERVER_LEVEL.equals(className);
        boolean enumTarget = isEnumClass(className);
        boolean containerTarget = isContainerHost(className);
        // v9 §3: external (non-vanilla) classes that use VarHandle/Field.set may be writing a
        // protected body's removalReason/callback directly. Screen cheaply by byte markers.
        boolean externalTarget = !isVanillaOrTrustedOwner(className)
                && (mentionsAny(classfileBuffer, WRITE_MARKERS)
                || mnemonicPresent(classfileBuffer, "java/lang/invoke/VarHandle")
                || mnemonicPresent(classfileBuffer, "java/lang/reflect/Field"));
        // Parsing every loaded class with ASM is expensive (thousands of classes at world entry).
        // None of the neutralizer rules can match a class whose constant pool lacks these names,
        // so screen the raw bytes first and skip the parse entirely for the vast majority.
        if (!guardTarget && !renderTarget && !frameTarget && !entityTarget
                && !levelTarget && !enumTarget && !containerTarget && !externalTarget
                && !mentionsAny(classfileBuffer, NEUTRALIZE_MARKERS)
                && (isVanillaOrTrustedOwner(className) || !mentionsAny(classfileBuffer, TAKES_ENTITY))) {
            return null;
        }
        try {
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, 0);

            int guardRows = guardTarget ? patchGuards(node) : 0;
            boolean guarded = guardRows > 0;
            int renderPatched = renderTarget ? patchRenderCancel(node) : 0;
            int worldPatched = renderTarget ? patchLevelRendererWorld(node) : 0;
            int framePatched = frameTarget ? patchFrameEnd(node) : 0;
            int entityPatched = entityTarget ? patchServerEntity(node) : 0;
            int levelTickPatched = levelTarget ? patchServerLevelTick(node) : 0;
            int forcePatched = patchEntityHelpers(node);
            int enumPatched = patchEnumerationFilter(node);
            int containerPatched = patchGuardedContainers(node);
            int writeGatePatched = externalTarget ? patchExternalWriteGates(node) : 0;
            // DISABLED: rewriting Entity.getX/getY/getZ made Entity (loaded very early) link against
            // BodyGuard during bootstrap, which crashed startup. Re-enable only with a bootstrap-safe
            // hook (e.g. a method that does not force BodyGuard loading at Entity link time).
            int posPatched = 0;

            UnRemoveRule.Result result = UnRemoveRule.neutralize(node, null);
            if (result.patched == 0 && !guarded && renderPatched == 0 && framePatched == 0
                    && entityPatched == 0 && forcePatched == 0
                    && posPatched == 0
                    && worldPatched == 0 && levelTickPatched == 0 && enumPatched == 0
                    && containerPatched == 0 && writeGatePatched == 0) {
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, 0);
            node.accept(writer);

            return writer.toByteArray();
        } catch (NoClassDefFoundError e) {
            disabled = true;
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Launch-plugin entry point (works WITHOUT {@code -javaagent}).
     *
     * <p>Production runs never get the agent: GDLauncher rewrites the instance's JVM arguments and
     * drops {@code -javaagent}, which silently disabled every guard and the render-hook injection
     * (the GameTest harness always attaches the agent, so it never reproduced this). The ModLauncher
     * launch plugin, by contrast, is INSTALLED by the mod itself and always runs. It passes each
     * class through here so the same bytecode edits are applied agent-free.
     *
     * <p>Idempotent: {@link #patchGuards} skips a method whose head already carries a BodyGuard
     * call, so running the real agent on top never double-injects. ClassNode-based because the
     * launch-plugin API hands us a ClassNode.
     *
     * @return the number of sites modified (0 = untouched)
     */
    public static int patchForLaunchPlugin(ClassNode node) {
        if (node == null || node.name == null || shouldSkip(node.name)) {
            return 0;
        }
        String name = node.name;
        boolean guardTarget = isGuardTarget(name);
        boolean renderTarget = RENDER_TARGETS.contains(name);
        boolean frameTarget = GAME_RENDERER.equals(name) || MINECRAFT.equals(name);
        boolean entityTarget = SERVER_ENTITY.equals(name);
        boolean levelTarget = SERVER_LEVEL.equals(name);
        boolean enumTarget = isEnumClass(name);
        boolean containerTarget = isContainerHost(name);
        boolean externalTarget = !isVanillaOrTrustedOwner(name);
        if (!guardTarget && !renderTarget && !frameTarget && !entityTarget
                && !levelTarget && !enumTarget && !containerTarget && !externalTarget) {
            return 0;
        }
        int total = 0;
        if (guardTarget) {
            total += patchGuards(node);
        }
        if (renderTarget) {
            total += patchRenderCancel(node);
            total += patchLevelRendererWorld(node);
        }
        if (frameTarget) {
            total += patchFrameEnd(node);
        }
        if (entityTarget) {
            total += patchServerEntity(node);
        }
        if (levelTarget) {
            total += patchServerLevelTick(node);
        }
        total += patchEntityHelpers(node);
        if (enumTarget) {
            total += patchEnumerationFilter(node);
        }
        if (containerTarget) {
            total += patchGuardedContainers(node);
        }
        if (externalTarget) {
            total += patchExternalWriteGates(node);
        }
        return total;
    }

    /**
     * Idempotency check used by {@link #patchGuards}: skips any method whose head already calls a
     * BodyGuard/InvGuard gate, so the agent and the launch plugin cannot stack two guards on one
     * method (the agent sees the post-Mixin, post-plugin bytes).
     */
    private static boolean hasInjectedGuard(MethodNode m) {
        if (m.instructions == null || m.instructions.size() == 0) {
            return false;
        }
        int seen = 0;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null && seen < 12;
             insn = insn.getNext(), seen++) {
            if (insn instanceof MethodInsnNode call
                    && call.owner != null && call.owner.startsWith("com/hmbre/agent/")
                    && call.name != null && call.name.toLowerCase().contains("allow")) {
                return true;
            }
        }
        return false;
    }

}

