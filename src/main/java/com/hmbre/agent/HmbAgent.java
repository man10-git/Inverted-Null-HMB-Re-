package com.hmbre.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * HMB-Re JVM agent entry point (L6).
 *
 * <p>Why an agent: a ModLauncher launch plugin only sees classes passing through the
 * ModLauncher pipeline. A mod may define its classes in its own classloader
 * ({@code defineClass}), so those never reach a launch plugin. A JVM agent's
 * {@link ClassFileTransformer} is invoked for every class definition across <b>all</b>
 * classloaders, which is the only way to reach a mod's privately-defined classes.
 *
 * <p>Attach via JVM argument (recommended, runs before the game = outermost):
 * <pre>-javaagent:mods/hmb-1.20.1-1.0.0.jar</pre>
 * or attach to a running JVM using this same jar's {@code Agent-Class} entry point.
 *
 * <p>This class must not reference Minecraft/Forge classes: with {@code -javaagent} it is loaded
 * by the system classloader, separately from the mod's copy on the transforming classloader.
 */
public final class HmbAgent {

    public static final String NAME = "hmbre_agent";

    private static volatile Instrumentation instrumentation;

    public static void premain(String args, Instrumentation inst) {
        init(inst, "premain");
    }

    public static void agentmain(String args, Instrumentation inst) {
        if (instrumentation != null) {
            inst.addTransformer(new LastWord(), true);
            System.setProperty("hmbre.agent.last", "true");
            return;
        }
        init(inst, "agentmain");
        restoreOwn(inst);
        retransformLoaded(inst);
    }

    /**
     * Attach-time catch-up: classes defined BEFORE the attach never saw our transformer.
     * Retransform every loaded vanilla target so the guards cover them too. Runs right after
     * mod construction, when most game classes are not yet defined; everything defined later
     * is caught by the normal transformer anyway. Keep this name list in sync with
     * {@link UnRemoveAgentTransformer}.
     */
    private static void retransformLoaded(Instrumentation inst) {
        if (!inst.isRetransformClassesSupported()) {
            return;
        }
        Set<String> targets = new HashSet<>(Arrays.asList(
                "net.minecraft.world.entity.Entity",
                "net.minecraft.world.entity.LivingEntity",
                "net.minecraft.world.entity.player.Player",
                "net.minecraft.world.entity.player.Inventory",
                "net.minecraft.server.level.ServerPlayer",
                "net.minecraft.network.Connection",
                "net.minecraft.server.network.ServerGamePacketListenerImpl",
                "net.minecraft.client.multiplayer.ClientPacketListener",
                "net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket",
                "net.minecraft.client.Minecraft",
                "net.minecraft.network.syncher.SynchedEntityData",
                "net.minecraft.world.level.entity.PersistentEntitySectionManager",
                "net.minecraft.world.level.entity.EntityLookup",
                "net.minecraft.world.level.entity.EntitySection",
                "net.minecraft.world.level.entity.EntityTickList",
                "net.minecraft.server.level.ChunkMap",
                "net.minecraft.server.level.ServerChunkCache",
                // Client render path. These are often defined BEFORE the agent transformer is
                // registered (premain ordering / early window init), so the normal defineClass
                // hook never sees them and the frame-end composite hook never runs. Retransform
                // them explicitly so the Presentation composite is installed reliably.
                "net.minecraft.client.renderer.GameRenderer",
                "net.minecraft.client.Minecraft",
                "net.minecraft.client.renderer.LevelRenderer",
                "com.mojang.blaze3d.pipeline.RenderTarget"));
        int transformed = 0;
        int failed = 0;
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (!targets.remove(c.getName())) {
                continue;
            }
            try {
                inst.retransformClasses(c);
                transformed++;
            } catch (Throwable t) {
                failed++;
            }
            if (targets.isEmpty()) {
                break;
            }
        }
    }

    private static synchronized void init(Instrumentation inst, String how) {
        if (instrumentation != null) {
            return;
        }
        instrumentation = inst;
        try {
            // Preload every class the transformer may reference BEFORE registering it.
            // Otherwise the first transform call (triggered while the JVM defines a core
            // class) would lazily load ASM and cause ClassCircularityError during bootstrap.
            preload();
            inst.addTransformer(new UnRemoveAgentTransformer(), true);
            hmbguard.Guardian.install(inst);
            // JVM-global marker readable from any classloader (the mod's copy cannot see this
            // class instance, but it can read a system property). Lets /status prove attachment.
            System.setProperty("hmbre.agent", how);
            System.setProperty("hmbre.agent.retransform", String.valueOf(inst.isRetransformClassesSupported()));
        } catch (Throwable t) {
            System.setProperty("hmbre.agent", "init-failed:" + t);
        }
    }

    /**
     * Public entry for a grabbed Instrumentation (see {@code InstrumentationGrabber}): another
     * transformer host may null out {@code ProcessBuilder.start} to block the attach child,
     * so -javaagent and the child-process attach both die. Whatever JVM already holds an
     * Instrumentation instance (even a foreign boss mod's own self-attach) is equally valid as
     * OUR transformer host: same jar, same agentmain pipeline, registered as "grabbed".
     */
    public static void attachGrabbed(Instrumentation inst) {
        if (inst == null || instrumentation != null) {
            return;
        }
        init(inst, "grabbed");
        if (inst.isRetransformClassesSupported()) {
            restoreOwn(inst);
            retransformLoaded(inst);
        }
    }

    private static void preload() {
        String[] needed = {
                "org.objectweb.asm.ClassReader",
                "org.objectweb.asm.ClassWriter",
                "org.objectweb.asm.tree.ClassNode",
                "org.objectweb.asm.tree.InsnList",
                "org.objectweb.asm.tree.InsnNode",
                "org.objectweb.asm.tree.JumpInsnNode",
                "org.objectweb.asm.tree.LabelNode",
                "org.objectweb.asm.tree.MethodInsnNode",
                "org.objectweb.asm.tree.MethodNode",
                "org.objectweb.asm.tree.VarInsnNode",
                "com.hmbre.transform.UnRemoveRule",
                "com.hmbre.agent.Verbs",
                "com.hmbre.agent.OwnCode",
                "com.hmbre.agent.LastWord",
                "com.hmbre.agent.InvGuard",
                "com.hmbre.agent.BodyGuard",
                "com.hmbre.agent.Vault",
                "com.hmbre.agent.Hooks",
                "com.hmbre.agent.Seam",
                "com.hmbre.agent.AgentBridge",
                "hmbguard.Guardian"
        };
        for (String n : needed) {
            try {
                Class.forName(n, true, HmbAgent.class.getClassLoader());
            } catch (Throwable t) {
            }
        }
    }

    /** The captured Instrumentation, or null when the agent was not attached. */
    public static Instrumentation instrumentation() {
        return instrumentation;
    }

    private static final java.util.concurrent.atomic.AtomicLong LAST_RENDER_RETRANSFORM_NANOS =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * Reliability backstop for agent injection: retransform the client render classes NOW.
     *
     * <p>The Presentation composite is injected at the RETURN of {@code GameRenderer.render}, but a
     * class can be defined before the transformer is registered (early client init), in which case
     * the defineClass hook never fires and the composite never runs (production: compHooks calls=0).
     * {@link #retransformLoaded} only runs on self-attach ({@code agentmain}); with {@code -javaagent}
     * it never runs. The mod calls this from the client tick when {@code visualCompositeAlive()} is
     * false, so the patch is (re)applied to the already-loaded classes. Idempotent at the ASM level
     * ({@code alreadyHasFrameHook}), rate-limited to once per 3 s, and a no-op when no agent.
     *
     * @return number of classes successfully retransformed (0 when the agent is absent)
     */
    public static int retransformClientRender() {
        Instrumentation inst = instrumentation;
        if (inst == null || !inst.isRetransformClassesSupported()) {
            return 0;
        }
        long now = System.nanoTime();
        long prev = LAST_RENDER_RETRANSFORM_NANOS.get();
        if (now - prev < 3_000_000_000L && !LAST_RENDER_RETRANSFORM_NANOS.compareAndSet(prev, now)) {
            return 0;
        }
        LAST_RENDER_RETRANSFORM_NANOS.compareAndSet(prev, now);
        Set<String> wanted = new HashSet<>(Arrays.asList(
                "net.minecraft.client.renderer.GameRenderer",
                "net.minecraft.client.Minecraft",
                "net.minecraft.client.renderer.LevelRenderer",
                "com.mojang.blaze3d.pipeline.RenderTarget"));
        int done = 0;
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (!wanted.remove(c.getName())) {
                    continue;
                }
                try {
                    inst.retransformClasses(c);
                    done++;
                } catch (Throwable t) {
                }
                if (wanted.isEmpty()) {
                    break;
                }
            }
        } catch (Throwable t) {
        }
        return done;
    }

    /** Whatever was written into the classes of this mod before the agent came. */
    private static int restoreOwn(Instrumentation inst) {
        java.util.List<Class<?>> own = new java.util.ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (OwnCode.is(c.getName().replace('.', '/')) && !c.isHidden()) {
                own.add(c);
            }
        }
        return retransform(inst, own.toArray(new Class<?>[0]));
    }

    private static int retransform(Instrumentation inst, Class<?>[] classes) {
        if (inst == null || !inst.isRetransformClassesSupported()) {
            return 0;
        }
        int done = 0;
        for (Class<?> c : classes) {
            try {
                if (inst.isModifiableClass(c)) {
                    hmbguard.Guardian.beginSelf();
                    try {
                        inst.retransformClasses(c);
                    } finally {
                        hmbguard.Guardian.endSelf();
                    }
                    done++;
                }
            } catch (Throwable t) {
            }
        }
        return done;
    }

    private HmbAgent() {}
}
