package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAttack;
import com.hmbre.nullboss.NullState;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.CustomizeGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Client controller for the Inverted Null: derives the visual timeline from the synced state
 * and drives the render passes.
 *
 * <pre>
 * AFTER_CUTOUT_BLOCKS : rift depth punch + lower-layer walls, cyber-space pass (writes depth)
 * entities            : body (phase shader), afterimages
 * AFTER_LEVEL         : world VFX -> emission buffer (cyber lines, body, VFX) -> bloom
 *                       -> screen pass (impact frame, radial blur, shockwave, glitch)
 * </pre>
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class NullFx {

    private static final long PHASE_VIS_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, float[]>>lay(new HashMap<Integer, float[]>());

    private static com.hmbre.agent.Vault.Cell<Map<Integer, float[]>> PHASE_VIS() {
        return new com.hmbre.agent.Vault.Cell<>(PHASE_VIS_AT);
    }

    private static final long IMPACTS_AT =
            com.hmbre.agent.Vault.Cell.<List<float[]>>lay(new ArrayList<float[]>());

    private static com.hmbre.agent.Vault.Cell<List<float[]>> IMPACTS() {
        return new com.hmbre.agent.Vault.Cell<>(IMPACTS_AT);
    }

    private static final MultiBufferSource.BufferSource GLOW_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(1 << 17));

    private static final long ACTIVE_AT = com.hmbre.agent.Vault.Cell.<InvertedNullEntity>lay(null);

    private static com.hmbre.agent.Vault.Cell<InvertedNullEntity> ACTIVE() {
        return new com.hmbre.agent.Vault.Cell<>(ACTIVE_AT);
    }

    /** The Null the client effects currently follow (nearest), or null. */
    public static InvertedNullEntity nearestNull() {
        return ACTIVE().get();
    }
    /** Copy on write: other mods take "dead" entities out of any list they find, on their own threads. */
    private static final long ALL_AT = com.hmbre.verify.Roll.lay();

    private static com.hmbre.verify.Roll<InvertedNullEntity> ALL() {
        return new com.hmbre.verify.Roll<>(ALL_AT);
    }

    private static float shake;
    private static float screenGlitch;
    private static long ticks;

    private static final Matrix4f VIEW = new Matrix4f();
    private static final Matrix4f PROJ = new Matrix4f();
    /** Real eye position relative to the camera (the projection carries view bobbing). */
    private static final org.joml.Vector3f EYE = new org.joml.Vector3f();
    private static boolean cyberDrawn;
    private static float bossTrail = 1.0F;
    private static long bossTrailNanos;
    private static float bossLast = 1.0F;
    private static int bossHold;

    // linger after the entity disappears (purge / unload): the space recedes
    private static int linger;
    private static BlockPos lingerOrigin;
    private static float lingerPhase;

    private NullFx() {}

    // =====================================================================================
    // Public hooks
    // =====================================================================================

    public static void addShake(float s) {
        shake = Math.min(3.0F, shake + s);
    }

    public static void addScreenGlitch(float g) {
        screenGlitch = Math.min(1.5F, screenGlitch + g);
    }

    private static final int MAX_IMPACTS = 8;

    private static void pushImpact(Vec3 p, float life, int kind) {
        IMPACTS().get().add(new float[]{(float) p.x, (float) p.y, (float) p.z, ticks, life, kind});
        while (IMPACTS().get().size() > MAX_IMPACTS) {
            IMPACTS().get().remove(0);
        }
    }

    /**
     * Large impact. On the floor it shatters the grid; above the floor (y more than 1.5 above
     * the arena) the space itself bends and breaks in mid-air instead.
     */
    public static void addImpact(Vec3 p) {
        pushImpact(p, 60, 0);
    }

    public static void addImpactSmall(Vec3 p) {
        pushImpact(p, 28, 1);
    }

    /** Square digital ripple on the floor (DATA RAIN landing). */
    public static void addRipple(Vec3 p) {
        pushImpact(p, 30, 2);
    }

    /** True while the cyber sky or the OVERRIDE space replaces the real one: vanilla clouds are hidden. */
    public static boolean hidesClouds() {
        hmbguard.Guardian.flush();
        if (linger > 0 || com.hmbre.override.client.OverrideFx.hidesClouds()) {
            return true;
        }
        InvertedNullEntity e = ACTIVE().get();
        if (e == null) {
            return false;
        }
        return switch (e.getState()) {
            case CORRUPT -> e.stateTime(0) > NullState.CO_SKY + 30;
            case FIGHT, DYING -> true;
            default -> false;
        };
    }

    /** Smoothed phase (0..4) used by every visual so colors and states blend. */
    public static float phaseVis(InvertedNullEntity e, float partial) {
        float[] v = PHASE_VIS().get().get(e.getId());
        if (v == null) {
            return e.getPhase();
        }
        return Mth.lerp(partial, v[0], v[1]);
    }

    // ---------------------------------------------------------------- palette

    @com.hmbre.verify.Loose
    private static final float[][] ACC = {
            {0.92F, 0.95F, 1.00F}, {0.62F, 0.84F, 1.00F}, {0.15F, 0.95F, 1.00F}, {1.00F, 0.18F, 0.86F}, {0.82F, 0.04F, 0.38F}};
    private static final float[][] ACC2 = {
            {0.55F, 0.80F, 1.00F}, {0.20F, 0.90F, 1.00F}, {0.95F, 0.98F, 1.00F}, {0.20F, 1.00F, 1.00F}, {0.60F, 0.00F, 0.90F}};

    public static float[] accent(float phase) {
        return dominate(rainbowNow ? hue(0.0F) : pal(ACC, phase), DOM_ACC);
    }

    public static float[] accent2(float phase) {
        return dominate(rainbowNow ? hue(HUE_ACC2) : pal(ACC2, phase), DOM_ACC2);
    }

    // ---------------------------------------------------------------- rainbow (debug Null)

    /** The followed Null colours everything with a turning rainbow. */
    private static boolean rainbowNow;
    /** Hue offset (turns) of the base colour now. */
    private static float hueNow;
    private static final float HUE_ACC2 = 0.18F;

    /** Muted rainbow: soft channels and a low peak, so it never glares. Same curve in null_cyber. */
    private static float[] hue(float offset) {
        float[] c = new float[3];
        for (int i = 0; i < 3; i++) {
            c[i] = 0.03F + 0.55F * (0.5F + 0.5F * Mth.cos(Mth.TWO_PI * (hueNow + offset - i / 3.0F)));
        }
        return c;
    }

    private static void updateRainbow(float partial) {
        if (ACTIVE().get() != null) {
            rainbowNow = ACTIVE().get().rainbow();
        } else if (linger <= 0) {
            rainbowNow = false;
        }
        hueNow = ((ticks % 400L) + partial) / 400.0F;
        float[] c = hue(0.0F);
        for (ShaderInstance sh : new ShaderInstance[]{NullShaders.body, NullShaders.bodyGlow}) {
            if (sh != null) {
                sh.safeGetUniform("Rainbow").set(c[0], c[1], c[2], rainbowNow ? 1.0F : 0.0F);
            }
        }
    }

    // ---------------------------------------------------------------- external control

    /**
     * Something that takes control of Null from outside (OVERRIDE): recolours every phase
     * (dominance 0..1) and makes a body convulse / dissolve while it is being deleted.
     */
    public interface Controller {
        float dominance(float partial);

        /** x = convulsion 0..1, y = dissolve 0..1 for this entity; null when not affected. */
        default float[] struggle(int entityId, float partial) {
            return null;
        }
    }

    @com.hmbre.agent.Firm
    public static Controller controller;
    private static final float[] DOM_ACC = {0.16F, 1.0F, 0.42F};
    private static final float[] DOM_ACC2 = {0.6F, 1.0F, 0.75F};
    private static float dominanceNow;

    public static float dominance() {
        return dominanceNow;
    }

    public static float[] struggle(int entityId, float partial) {
        Controller c = controller;
        return c == null ? null : c.struggle(entityId, partial);
    }

    private static float[] dominate(float[] c, float[] to) {
        float d = dominanceNow;
        if (d <= 0.0F) {
            return c;
        }
        return new float[]{Mth.lerp(d, c[0], to[0]), Mth.lerp(d, c[1], to[1]), Mth.lerp(d, c[2], to[2])};
    }

    private static void updateDominance(float partial) {
        Controller c = controller;
        dominanceNow = c == null ? 0.0F : Mth.clamp(c.dominance(partial), 0.0F, 1.0F);
        for (ShaderInstance sh : new ShaderInstance[]{NullShaders.body, NullShaders.bodyGlow}) {
            if (sh != null) {
                sh.safeGetUniform("Dominance").set(dominanceNow);
            }
        }
    }

    private static float[] pal(float[][] p, float phase) {
        phase = Mth.clamp(phase, 0, 4);
        int i = Math.min(3, (int) phase);
        float f = phase - i;
        return new float[]{Mth.lerp(f, p[i][0], p[i + 1][0]), Mth.lerp(f, p[i][1], p[i + 1][1]), Mth.lerp(f, p[i][2], p[i + 1][2])};
    }

    private static float smooth(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static float hash(int a, int b) {
        int h = a * 374761393 + b * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFF) / 65535.0F;
    }

    // =====================================================================================
    // Tick
    // =====================================================================================

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            advance();
        }
    }

    private static long advanced = System.nanoTime();

    /** Called by the drawing pass: when the tick event stays away, the picture goes on regardless. */
    static void keepAdvancing() {
        if (System.nanoTime() - advanced > 250_000_000L) {
            advance();
        }
    }

    private static void advance() {
        advanced = System.nanoTime();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) {
            if (mc.level == null) {
                reset();
            }
            return;
        }
        ticks++;
        ALL().clear();
        Set<Integer> alive = new HashSet<>();
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        InvertedNullEntity best = null;
        double bestD = 200.0 * 200.0;
        for (InvertedNullEntity n : NullPresence.tick(mc.level)) {
            if (alive.add(n.getId())) {
                ALL().add(n);
                float[] pv = PHASE_VIS().get().computeIfAbsent(n.getId(), k -> new float[]{n.getPhase(), n.getPhase()});
                pv[0] = pv[1];
                float target = n.getPhase();
                pv[1] += Mth.clamp(target - pv[1], -0.04F, 0.04F);
                InvertedNullRenderer.recordHistory(n);
                float pvis = pv[1];
                NullVfx.tick(n, accent(pvis), accent2(pvis));
                double d = n.position().distanceToSqr(cam);
                if (d < bestD) {
                    bestD = d;
                    best = n;
                }
            }
        }
        PHASE_VIS().get().keySet().removeIf(id -> !alive.contains(id));
        InvertedNullRenderer.prune(alive);
        NullVfx.pruneRifts(alive);

        if (best == null && ACTIVE().get() != null && ACTIVE().get().getState() != NullState.EMERGE
                && ACTIVE().get().getState() != NullState.DYING) {
            // lost the boss without a full death sequence: let the space recede
            linger = 30;
            lingerOrigin = ACTIVE().get().getOrigin();
            lingerPhase = phaseVisRaw(ACTIVE().get());
        }
        ACTIVE().set(best);
        barless = best != null && best.getState() == NullState.FIGHT && !recent(barNanos) ? barless + 1 : 0;
        if (ACTIVE().get() != null) {
            linger = 0;
        } else if (linger > 0) {
            linger--;
        }

        NullParticles.tick();
        NullAnalysisFx.tick();
        shake *= 0.84F;
        screenGlitch *= 0.82F;
        IMPACTS().get().removeIf(i -> ticks - i[3] > i[4]);
    }

    private static float phaseVisRaw(InvertedNullEntity e) {
        float[] v = PHASE_VIS().get().get(e.getId());
        return v == null ? e.getPhase() : v[1];
    }

    private static void reset() {
        ACTIVE().set(null);
        ALL().clear();
        PHASE_VIS().get().clear();
        IMPACTS().get().clear();
        NullParticles.clear();
        NullAnalysisFx.clear();
        linger = 0;
        shake = 0;
        screenGlitch = 0;
    }

    // =====================================================================================
    // Cyber-space parameters
    // =====================================================================================

    private static final class Cyber {
        BlockPos origin;
        float crack;
        float distort;
        float sky;
        float full;
        float collapse;
        float glitch;
        float phase;
        float reveal = 1.0E6F;
        float revealFront;
        /** Terrain is shown (as cyber terrain) only between these distances from the origin. */
        float nearR = 28.0F;
        float farR = 110.0F;
    }

    /**
     * The Null world is Phase 0 Null space everywhere: a fully deployed space that follows the
     * camera (its origin snaps in 16-block steps so the lattice does not crawl).
     */
    private static Cyber nullWorldCyber() {
        Minecraft mc = Minecraft.getInstance();
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        Cyber c = new Cyber();
        c.origin = new BlockPos(Mth.floor(cam.x / 16.0) * 16, com.hmbre.nullworld.NullWorld.FLOOR_Y,
                Mth.floor(cam.z / 16.0) * 16);
        c.crack = 250;
        c.distort = 1;
        c.sky = 1;
        c.full = 1;
        c.phase = com.hmbre.nullworld.client.NullWorldClient.progressPhase();
        // nothing is hidden here: the roads must stay visible
        c.nearR = -1.0F; // < 0: real blocks, everywhere
        c.farR = 600.0F;
        return c;
    }

    private static Cyber cyber(float partial) {
        Cyber c = new Cyber();
        InvertedNullEntity e = ACTIVE().get();
        if (e == null && linger <= 0 && com.hmbre.nullworld.client.NullWorldClient.inNullWorld()) {
            return nullWorldCyber();
        }
        if (e == null) {
            if (linger <= 0 || lingerOrigin == null) {
                return null;
            }
            c.origin = lingerOrigin;
            c.crack = 250;
            c.distort = 1;
            c.sky = 1;
            c.full = 1;
            c.collapse = 1.0F - (linger - partial) / 30.0F;
            c.glitch = 0.5F;
            c.phase = lingerPhase;
            return c;
        }
        c.origin = e.getOrigin();
        c.phase = phaseVis(e, partial);
        float st = e.stateTime(partial);
        switch (e.getState()) {
            case EMERGE -> {
                return null;
            }
            case EXPAND -> {
                c.crack = 6.0F + st * 0.3F;
                c.glitch = st < 6 ? 0.8F : 0.0F;
            }
            case CORRUPT -> {
                c.crack = 18.0F + st * 0.75F;
                c.distort = smooth(NullState.CO_DISTORT, NullState.CO_DISTORT + 40, st);
                c.sky = smooth(NullState.CO_SKY, NullState.CO_SKY + 70, st);
                // the floor is not faded in: a second shockwave carries it out in one sweep
                c.full = st >= NullState.CO_REVEAL ? 1.0F : 0.0F;
                if (st < NullState.CO_FULL + 2) {
                    c.reveal = NullState.revealRadius(st);
                }
                c.revealFront = 1.0F - com.hmbre.nullboss.NullEase.span(NullState.CO_REVEAL, NullState.CO_FULL + 8, st);
                if (st > NullState.CO_GLITCH && st < NullState.CO_REVEAL + 3) {
                    c.glitch = 0.4F + 0.6F * hash((int) st, 77) * smooth(NullState.CO_GLITCH, NullState.CO_REVEAL, st);
                }
            }
            case FIGHT -> {
                c.crack = 250;
                c.distort = 1;
                c.sky = 1;
                c.full = 1;
                float pt = e.phaseTime(partial);
                if (pt < 36) {
                    c.glitch = 0.8F * (1.0F - pt / 36.0F);
                }
            }
            case DYING -> {
                c.crack = 250;
                c.distort = 1;
                c.sky = 1;
                c.full = 1;
                float d = (e.deathTime + partial) / NullState.DYING.duration;
                c.collapse = smooth(0.3F, 1.0F, d);
                c.glitch = 0.3F + 0.5F * d;
            }
        }
        c.glitch = Math.min(1.0F, c.glitch + screenGlitch * 0.5F);
        return c;
    }

    // =====================================================================================
    // Render stages
    // =====================================================================================

    @SubscribeEvent
    public static void onRenderStage(RenderLevelStageEvent event) {
        if (!NullShaders.ready()) {
            return;
        }
        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage == RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS) {
            VIEW.set(event.getPoseStack().last().pose());
            PROJ.set(event.getProjectionMatrix());
            computeEye();
            cyberDrawn = false;
            updateDominance(event.getPartialTick());
            updateRainbow(event.getPartialTick());
            try {
                beforeEntities(event);
            } catch (Throwable t) {
                NullDraw.brokenOff("pre-entity pass", t);
            }
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            waterReady = false;
            if (cyberDrawn || anyWaterEmitter()) {
                try {
                    NullPost.ensure();
                    NullPost.copyDepth(NullPost.main(), NullPost.preTranslucent);
                    NullPost.main().bindWrite(false);
                    waterReady = true;
                } catch (Throwable t) {
                    NullDraw.brokenOff("depth snapshot", t);
                }
            }
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            if (waterReady) {
                try {
                    waterPass(event);
                } catch (Throwable t) {
                    NullDraw.brokenOff("water pass", t);
                }
            }
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            try {
                afterLevel(event);
            } catch (Throwable t) {
                NullDraw.brokenOff("post pass", t);
            }
            InvertedNullRenderer.frameIndex++;
        }
    }

    private static void computeEye() {
        Matrix4f inv = new Matrix4f(PROJ).mul(VIEW).invert();
        Vector4f e = inv.transform(new Vector4f(0.0F, 0.0F, -1.0F, 0.0F));
        if (Math.abs(e.w) > 1.0E-6F) {
            EYE.set(e.x / e.w, e.y / e.w, e.z / e.w);
            if (EYE.lengthSquared() > 4.0F) {
                EYE.set(0.0F);
            }
        } else {
            EYE.set(0.0F);
        }
    }

    private static void beforeEntities(RenderLevelStageEvent event) {
        float partial = event.getPartialTick();
        Vec3 cam = event.getCamera().getPosition();
        // rift: opens the ground before the entity pass so Null is visible inside it
        PoseStack mv = RenderSystem.getModelViewStack();
        mv.pushPose();
        mv.setIdentity();
        RenderSystem.applyModelViewMatrix();
        for (InvertedNullEntity e : ALL()) {
            float pv = phaseVis(e, partial);
            NullVfx.renderPit(e, partial, VIEW, cam, accent(pv), false);
        }
        mv.popPose();
        RenderSystem.applyModelViewMatrix();
        Cyber c = cyber(partial);
        if (c == null) {
            runEmittersBeforeEntities(cam, partial);
            return;
        }
        NullPost.ensure();
        RenderTarget main = NullPost.main();
        NullPost.copy(main, NullPost.scene, true);
        main.bindWrite(false);
        ShaderInstance s = NullShaders.cyber;
        setCyberUniforms(s, c, cam, partial, false, main);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_ALWAYS);
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        NullPost.fullscreen(s);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.enableCull();
        NullPost.resetBlend();
        cyberDrawn = true;
        runEmittersBeforeEntities(cam, partial);
    }

    /** Depth snapshot after the entity pass exists for this frame. */
    private static boolean waterReady;

    private static boolean anyWaterEmitter() {
        for (Emitter em : EMITTERS().get()) {
            if (em.active() && em.wantsWater()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Water / translucent blocks are drawn after the cyber pass, so they used to keep their
     * vanilla look. Re-run the space shaders only where a translucent surface now lies in front
     * of the depth captured after the entity pass.
     */
    private static void waterPass(RenderLevelStageEvent event) {
        float partial = event.getPartialTick();
        Vec3 cam = event.getCamera().getPosition();
        RenderTarget main = NullPost.main();
        if (cyberDrawn) {
            Cyber c = cyber(partial);
            if (c != null) {
                ShaderInstance s = NullShaders.cyber;
                setCyberUniforms(s, c, cam, partial, false, main);
                bindWaterInputs(s);
                drawDepthAlways(s);
                s.safeGetUniform("WaterMode").set(0.0F);
            }
        }
        for (Emitter em : EMITTERS().get()) {
            if (!em.active() || !em.wantsWater()) {
                continue;
            }
            try {
                em.afterTranslucent(cam, partial, main);
            } catch (Throwable t) {
                NullDraw.brokenOff("emitter water pass", t);
            }
            main.bindWrite(false);
        }
    }

    /** Copies the current frame into the water target and points the shader at it (water mode). */
    public static void bindWaterInputs(ShaderInstance s) {
        RenderTarget main = NullPost.main();
        NullPost.copy(main, NullPost.water, true);
        main.bindWrite(false);
        s.setSampler("DiffuseSampler", NullPost.water.getColorTextureId());
        s.setSampler("DepthSampler", NullPost.water.getDepthTextureId());
        s.setSampler("FinalDepthSampler", NullPost.water.getDepthTextureId());
        s.setSampler("PreDepthSampler", NullPost.preTranslucent.getDepthTextureId());
        s.safeGetUniform("WaterMode").set(1.0F);
    }

    /** Full-screen draw that writes depth unconditionally (the shader decides per pixel). */
    public static void drawDepthAlways(ShaderInstance s) {
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_ALWAYS);
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        NullPost.fullscreen(s);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.enableCull();
        NullPost.resetBlend();
    }

    // =====================================================================================
    // Shared emission / bloom pipeline for other systems (OVERRIDE, FIREWALL, ...)
    // =====================================================================================

    /**
     * Anything that wants to use the cyber-space render pipeline (scene replacement before
     * entities, world VFX drawn into scene + emission buffer, bloom) without a Null present.
     */
    public interface Emitter {
        boolean active();

        /** Replaces / overlays the scene before entities are drawn (main target bound). */
        default void beforeEntities(Vec3 cam, float partial, RenderTarget main) {
        }

        /** World VFX through {@link NullDraw}: called once for the scene and once for the glow pass. */
        default void drawVfx(Vec3 cam, float partial, boolean glow) {
        }

        /** True when {@link #afterTranslucent} should run (needs the depth snapshot). */
        default boolean wantsWater() {
            return false;
        }

        /** Applies the space to water / translucent blocks (main target bound). */
        default void afterTranslucent(Vec3 cam, float partial, RenderTarget main) {
        }

        /** Geometry drawn only into the emission buffer (glow target is bound). */
        default void drawGlow(Vec3 cam, float partial, MultiBufferSource.BufferSource buffers, RenderTarget main) {
        }
    }

    private static final long EMITTERS_AT =
            com.hmbre.agent.Vault.Cell.<List<Emitter>>lay(new ArrayList<Emitter>());

    private static com.hmbre.agent.Vault.Cell<List<Emitter>> EMITTERS() {
        return new com.hmbre.agent.Vault.Cell<>(EMITTERS_AT);
    }

    public static void registerEmitter(Emitter emitter) {
        if (!EMITTERS().get().contains(emitter)) {
            EMITTERS().get().add(emitter);
        }
    }

    private static boolean anyEmitter() {
        for (Emitter em : EMITTERS().get()) {
            if (em.active()) {
                return true;
            }
        }
        return false;
    }

    public static Matrix4f view() {
        return VIEW;
    }

    public static Matrix4f proj() {
        return PROJ;
    }

    public static org.joml.Vector3f eye() {
        return EYE;
    }

    public static long clientTicks() {
        return ticks;
    }

    /** True while a Null cyber space is drawn this frame (for collision effects). */
    public static boolean cyberActive() {
        return cyberDrawn;
    }

    private static void runEmittersBeforeEntities(Vec3 cam, float partial) {
        if (EMITTERS().get().isEmpty() || !NullShaders.ready()) {
            return;
        }
        RenderTarget main = NullPost.main();
        for (Emitter em : EMITTERS().get()) {
            if (!em.active()) {
                continue;
            }
            try {
                NullPost.ensure();
                em.beforeEntities(cam, partial, main);
            } catch (Throwable t) {
                NullDraw.brokenOff("emitter pre-entity pass", t);
            }
            main.bindWrite(false);
        }
    }

    private static void setCyberUniforms(ShaderInstance s, Cyber c, Vec3 cam, float partial, boolean glow,
                                         RenderTarget main) {
        Matrix4f vp = new Matrix4f(PROJ).mul(VIEW);
        Matrix4f inv = new Matrix4f(vp).invert();
        s.setSampler("DiffuseSampler", NullPost.scene.getColorTextureId());
        s.setSampler("DepthSampler", NullPost.scene.getDepthTextureId());
        s.setSampler("FinalDepthSampler", glow ? main.getDepthTextureId() : NullPost.scene.getDepthTextureId());
        s.setSampler("PreDepthSampler", NullPost.scene.getDepthTextureId());
        s.safeGetUniform("WaterMode").set(0.0F);
        s.safeGetUniform("InvViewProj").set(inv);
        s.safeGetUniform("ViewProj").set(vp);
        s.safeGetUniform("EyeRel").set(EYE.x, EYE.y, EYE.z);
        s.safeGetUniform("Reveal").set(c.reveal, c.revealFront, 0.0F, 0.0F);
        BlockPos o = c.origin;
        s.safeGetUniform("OriginRel").set((float) (o.getX() - cam.x), (float) (o.getY() - cam.y), (float) (o.getZ() - cam.z));
        NullForceFx.P fp = NullForceFx.params(partial);
        float seconds = NullForceFx.time(((ticks % 24000L) + partial) / 20.0F, fp);
        s.safeGetUniform("Time").set(seconds);
        s.safeGetUniform("Progress").set(c.crack, c.distort, c.sky, c.full);
        float[] a = accent(c.phase).clone();
        float[] a2 = accent2(c.phase).clone();
        NullForceFx.accents(a, a2, fp);
        s.safeGetUniform("ForceA").set(fp.desat, fp.eraseR, fp.black, fp.wire);
        s.safeGetUniform("ForceB").set(fp.hGlow, fp.hWarp, fp.flip, fp.fold);
        s.safeGetUniform("ForceC").set(fp.invert, fp.rebuildR, 0.0F, 0.0F);
        s.safeGetUniform("Rainbow").set(rainbowNow ? (1.0F - dominanceNow) * (1.0F - Mth.clamp(fp.white, 0.0F, 1.0F)) : 0.0F, hueNow);
        s.safeGetUniform("Accent").set(a[0], a[1], a[2]);
        s.safeGetUniform("Accent2").set(a2[0], a2[1], a2[2]);
        s.safeGetUniform("Params").set(c.nearR, c.farR, c.phase, glow ? 1.0F : 0.0F);
        s.safeGetUniform("Collapse").set(c.collapse, c.glitch, 0.0F, 0.0F);

        // impacts: w = kind * 2 + age
        for (int i = 0; i < MAX_IMPACTS; i++) {
            String name = "Impact" + i;
            if (i < IMPACTS().get().size()) {
                float[] im = IMPACTS().get().get(i);
                float age = Mth.clamp((ticks - im[3] + partial) / im[4], 0.001F, 0.999F);
                s.safeGetUniform(name).set(im[0] - o.getX(), im[1] - o.getY(), im[2] - o.getZ(), im[5] * 2.0F + age);
            } else {
                s.safeGetUniform(name).set(0.0F, 0.0F, 0.0F, 0.0F);
            }
        }
        // the space within ~3 blocks of Null is visibly broken
        float[] nullPos = {0, 0, 0, 0};
        if (ACTIVE().get() != null && (ACTIVE().get().getState() == NullState.FIGHT || ACTIVE().get().getState() == NullState.DYING
                || (ACTIVE().get().getState() == NullState.CORRUPT && ACTIVE().get().stateTime(partial) >= NullState.CO_REVEAL))) {
            InvertedNullEntity n = ACTIVE().get();
            float k = n.getState() == NullState.FIGHT ? 0.75F + 0.08F * c.phase : 0.8F;
            nullPos = new float[]{(float) (Mth.lerp(partial, n.xo, n.getX()) - o.getX()),
                    (float) (Mth.lerp(partial, n.yo, n.getY()) - o.getY()),
                    (float) (Mth.lerp(partial, n.zo, n.getZ()) - o.getZ()), Math.min(1.0F, k)};
        }
        s.safeGetUniform("NullPos").set(nullPos[0], nullPos[1], nullPos[2], nullPos[3]);
        float[] rain = {0, 0, 0, 0};
        Matrix4f owRect = new Matrix4f();
        Matrix4f owShift = new Matrix4f();
        float[] ow = {0, 0, 0, 0};
        float[] ring = {0, 0, 0, 0};
        float[] field = {0, 0, 0, 0};
        float[] grid = {0, 0, NullAttack.GRID_CELL, 0};
        float[] mask = {0, 0, 0, 0};
        float[] mask2 = {0, 0, 0, 0};
        InvertedNullEntity e = ACTIVE().get();
        // simultaneous attacks are always of different kinds, so each kind has one set of inputs
        for (int slot = 0; e != null && e.getState() == NullState.FIGHT && slot < e.attackSlots(); slot++) {
            e.selectSlot(slot);
            NullAttack atk = e.getAttack();
            float t = e.attackTime(partial);
            int w = e.getAttackWindup();
            Vec3 p = e.getAttackPos();
            if (atk == NullAttack.WORLD_CORRUPTION && t >= w) {
                float fade = 1.0F - smooth(w + atk.active - 10.0F, w + atk.active, t);
                ring = new float[]{(float) (p.x - o.getX()), (float) (p.z - o.getZ()),
                        InvertedNullEntity.corruptionRadius(t, w), fade};
            } else if (atk == NullAttack.DATA_RAIN) {
                float end = 1.0F - com.hmbre.nullboss.NullEase.inCubic(
                        com.hmbre.nullboss.NullEase.span(w + atk.active - 16.0F, w + atk.active, t));
                float dark = com.hmbre.nullboss.NullEase.outCubic(t / w) * end;
                float region = com.hmbre.nullboss.NullEase.outCubic(t / (w * 0.8F)) * end;
                rain = new float[]{dark, region, (float) (p.x - o.getX()), (float) (p.z - o.getZ())};
            } else if (atk == NullAttack.REALITY_OVERWRITE && Math.abs(p.y - o.getY()) < 1.5D) {
                float[][] regions = NullAttack.overwriteRegions(e.getAttackStart());
                float[] col = new float[16];
                float[] sh = new float[16];
                for (int i = 0; i < 4; i++) {
                    float[] r = regions[i];
                    col[i * 4] = (float) (p.x + r[0] - o.getX());
                    col[i * 4 + 1] = (float) (p.z + r[1] - o.getZ());
                    col[i * 4 + 2] = r[2];
                    col[i * 4 + 3] = r[3];
                    sh[i * 4] = r[4];
                    sh[i * 4 + 1] = r[5];
                    sh[i * 4 + 2] = r[6];
                }
                owRect.set(col);
                owShift.set(sh);
                int shiftStart = w + NullAttack.OW_SHIFT;
                int collapseStart = w + atk.active - NullAttack.OW_COLLAPSE;
                float shift = com.hmbre.nullboss.NullEase.inOutCubic(
                        com.hmbre.nullboss.NullEase.span(shiftStart, shiftStart + NullAttack.OW_SHIFT_LEN, t));
                float lines = com.hmbre.nullboss.NullEase.outCubic(t / w)
                        * (1.0F - com.hmbre.nullboss.NullEase.inCubic(com.hmbre.nullboss.NullEase.span(w + atk.active - 10.0F, w + atk.active, t)));
                float coll = com.hmbre.nullboss.NullEase.inCubic(
                        com.hmbre.nullboss.NullEase.span(collapseStart, collapseStart + NullAttack.OW_COLLAPSE_LEN, t));
                ow = new float[]{shift, lines, coll, 1.0F};
            } else if (atk == NullAttack.NULL_FIELD) {
                float r = InvertedNullEntity.fieldRadius(t, w);
                field = new float[]{(float) (p.x - o.getX()), (float) (p.y + 1.0 - o.getY()), (float) (p.z - o.getZ()), r};
            } else if (atk == NullAttack.DIMENSIONAL_GRID && Math.abs(p.y - o.getY()) < 1.5D) {
                float strength = smooth(0.0F, w * 0.5F, t) * (1.0F - smooth(w + atk.active - 8.0F, w + atk.active, t));
                grid = new float[]{(float) (p.x - o.getX()), (float) (p.z - o.getZ()), NullAttack.GRID_CELL, strength};
                for (int k = 0; k < NullAttack.GRID_WAVES; k++) {
                    int hit = w + k * NullAttack.GRID_WAVE_GAP;
                    long[] bits = NullAttack.gridWave(e.getAttackStart(), k);
                    float[] target = t < hit ? mask : (t < hit + 12 ? mask2 : null);
                    if (target == null) {
                        continue;
                    }
                    for (int cIdx = 0; cIdx < NullAttack.GRID_N * NullAttack.GRID_N; cIdx++) {
                        if (NullAttack.gridHas(bits, cIdx)) {
                            int f = cIdx / 24;
                            int b = cIdx % 24;
                            int cur = (int) target[f];
                            target[f] = cur | (1 << b);
                        }
                    }
                }
            }
        }
        if (e != null) {
            e.selectSlot(0);
        }
        s.safeGetUniform("Ring").set(ring[0], ring[1], ring[2], ring[3]);
        s.safeGetUniform("Field").set(field[0], field[1], field[2], field[3]);
        s.safeGetUniform("GridA").set(grid[0], grid[1], grid[2], grid[3]);
        s.safeGetUniform("GridMask").set(mask[0], mask[1], mask[2], mask[3]);
        s.safeGetUniform("GridMask2").set(mask2[0], mask2[1], mask2[2], mask2[3]);
        s.safeGetUniform("Rain").set(rain[0], rain[1], rain[2], rain[3]);
        s.safeGetUniform("OwRect").set(owRect);
        s.safeGetUniform("OwShift").set(owShift);
        s.safeGetUniform("OwParams").set(ow[0], ow[1], ow[2], ow[3]);
    }

    private static void afterLevel(RenderLevelStageEvent event) {
        boolean any = ALL().size() > 0 || linger > 0 || anyEmitter() || NullParticles.count() > 0
                || com.hmbre.nullworld.client.NullWorldClient.inNullWorld();
        if (!any) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float partial = event.getPartialTick();
        Camera camera = event.getCamera();
        Vec3 cam = camera.getPosition();
        RenderTarget main = NullPost.main();
        NullPost.ensure();

        PoseStack mv = RenderSystem.getModelViewStack();
        mv.pushPose();
        mv.setIdentity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f(PROJ), com.mojang.blaze3d.vertex.VertexSorting.DISTANCE_TO_ORIGIN);
        try {
            passes(cam, partial, main);
        } finally {
            mv.popPose();
            RenderSystem.applyModelViewMatrix();
            main.bindWrite(false);
        }
    }

    private static void passes(Vec3 cam, float partial, RenderTarget main) {
        // ---- 1. world VFX into the scene
        main.bindWrite(false);
        drawVfx(cam, partial, false);

        // ---- 2. emission buffer
        RenderTarget glow = NullPost.glow;
        glow.setClearColor(0, 0, 0, 1);
        glow.clear(Minecraft.ON_OSX);
        glow.copyDepthFrom(main);
        glow.bindWrite(false);
        Cyber c = cyber(partial);
        if (c != null && cyberDrawn) {
            ShaderInstance s = NullShaders.cyber;
            setCyberUniforms(s, c, cam, partial, true, main);
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.disableBlend();
            RenderSystem.disableCull();
            NullPost.fullscreen(s);
            RenderSystem.enableCull();
            RenderSystem.depthMask(true);
            RenderSystem.enableDepthTest();
            NullPost.resetBlend();
        }
        for (InvertedNullEntity e : ALL()) {
            NullVfx.renderPit(e, partial, VIEW, cam, accent(phaseVis(e, partial)), true);
            InvertedNullRenderer.Frame f = InvertedNullRenderer.FRAMES().get().get(e.getId());
            InvertedNullRenderer nr = InvertedNullRenderer.instance();
            if (f != null && f.frame == InvertedNullRenderer.frameIndex && nr != null) {
                nr.renderGlow(e, f, GLOW_BUFFERS);
            }
        }
        GLOW_BUFFERS.endBatch();
        for (Emitter em : EMITTERS().get()) {
            if (em.active()) {
                glow.bindWrite(false);
                em.drawGlow(cam, partial, GLOW_BUFFERS, main);
                GLOW_BUFFERS.endBatch();
            }
        }
        glow.bindWrite(false);
        drawVfx(cam, partial, true);

        // ---- 3. bloom
        float maxPhase = 0;
        for (InvertedNullEntity e : ALL()) {
            maxPhase = Math.max(maxPhase, phaseVis(e, partial));
        }
        // ---- 3. screen effects first, so the shockwave filter never hides the emission
        screenPass(partial, main);

        // ---- 4. bloom on top
        NullPost.bloom(rainbowNow ? 0.7F : 0.9F + maxPhase * 0.08F);
    }

    private static void drawVfx(Vec3 cam, float partial, boolean glow) {
        NullDraw.begin(VIEW, cam, glow);
        for (InvertedNullEntity e : ALL()) {
            float pv = phaseVis(e, partial);
            NullVfx.renderWorld(e, partial, accent(pv), accent2(pv));
        }
        for (Emitter em : EMITTERS().get()) {
            if (em.active()) {
                em.drawVfx(cam, partial, glow);
            }
        }
        NullParticles.render(partial);
        NullAnalysisFx.render(partial);
        NullDraw.end();
    }

    // ---------------------------------------------------------------- screen pass

    private static void screenPass(float partial, RenderTarget main) {
        float impact = 0, invert = 0, radial = 0, burst = 0, shockR = 0, shockS = 0, gray = 0, chroma = 0;
        float gx = 0, gy = 0, vignette = 0, scan = 0;
        // world-space shockwave sphere around Null (radius, strength, shell thickness, grid density)
        float sphR = 0, sphS = 0, sphTh = 0.6F, sphGrid = 12.0F;
        InvertedNullEntity e = ACTIVE().get();
        float phase = 0;
        if (e != null) {
            phase = phaseVis(e, partial);
            float st = e.stateTime(partial);
            switch (e.getState()) {
                case EXPAND -> {
                    if (st < 2) {
                        impact = 1;
                        invert = 1;
                    } else if (st < 4) {
                        impact = 1;
                        invert = 0;
                    } else if (st < 5) {
                        impact = 1;
                        invert = 1;
                    }
                    burst = 1.0F - smooth(0, 18, st);
                    radial = 0.9F * (1.0F - smooth(0, 26, st));
                    sphR = 0.6F + 70.0F * com.hmbre.nullboss.NullEase.outCubic(st / 30.0F);
                    sphS = 1.0F - com.hmbre.nullboss.NullEase.span(0, 30, st);
                    sphTh = 0.5F + sphR * 0.02F;
                    gray = 1.0F - smooth(16, 36, st);
                    chroma = 1.0F - smooth(0, 30, st);
                }
                case CORRUPT -> {
                    if (st > NullState.CO_GLITCH && st < NullState.CO_REVEAL + 4) {
                        float build = smooth(NullState.CO_GLITCH, NullState.CO_REVEAL, st);
                        gx = (0.4F + 0.6F * hash((int) st, 5)) * (0.4F + 0.6F * build);
                        gy = 0.6F * build;
                        chroma = 0.6F;
                    }
                    // second shockwave: impact frame, then the floor is carried out with the wave
                    if (st >= NullState.CO_REVEAL && st < NullState.CO_REVEAL + 2) {
                        impact = 1;
                        invert = 1;
                    } else if (st >= NullState.CO_REVEAL + 2 && st < NullState.CO_REVEAL + 3) {
                        impact = 1;
                    }
                    if (st >= NullState.CO_REVEAL) {
                        float u = com.hmbre.nullboss.NullEase.span(NullState.CO_REVEAL, NullState.CO_FULL + 10, st);
                        sphR = 0.6F + NullState.revealRadius(st);
                        sphS = 1.0F - u;
                        sphTh = 0.6F + sphR * 0.01F;
                        sphGrid = 16.0F;
                        burst = Math.max(burst, 1.0F - smooth(NullState.CO_REVEAL, NullState.CO_REVEAL + 14, st));
                        radial = Math.max(radial, 0.6F * (1.0F - smooth(NullState.CO_REVEAL, NullState.CO_REVEAL + 18, st)));
                        chroma = Math.max(chroma, 1.0F - u);
                    }
                    vignette = 0.35F * smooth(NullState.CO_SKY, NullState.CO_FULL, st);
                }
                case FIGHT -> {
                    float pt = e.phaseTime(partial);
                    if (pt < 36) {
                        float u = 1.0F - pt / 36.0F;
                        gx = 0.7F * u;
                        gy = 0.4F * u;
                        chroma = u;
                        if (pt < 2) {
                            impact = 0.85F;
                            invert = 1;
                        }
                        burst = Math.max(burst, 0.6F * (1.0F - smooth(0, 14, pt)));
                        sphR = 0.6F + 14.0F * com.hmbre.nullboss.NullEase.outCubic(pt / 22.0F);
                        sphS = 0.8F * (1.0F - com.hmbre.nullboss.NullEase.span(0, 26, pt));
                        sphTh = 0.4F;
                    }
                    vignette = 0.35F + 0.1F * phase;
                    if (phase > 3.3F) {
                        scan = (phase - 3.3F) / 0.7F * 0.6F;
                        chroma = Math.max(chroma, 0.15F);
                    }
                    for (int slot = 0; slot < e.attackSlots(); slot++) {
                    e.selectSlot(slot);
                    NullAttack atk = e.getAttack();
                    float t = e.attackTime(partial);
                    int w = e.getAttackWindup();
                    if (atk == NullAttack.BINARY_BEAM && t >= w && t < w + 6) {
                        radial = Math.max(radial, 0.25F * (1.0F - (t - w) / 6.0F));
                        chroma = Math.max(chroma, 0.5F);
                    }
                    if (atk == NullAttack.NULL_FIELD && t >= w) {
                        float r = InvertedNullEntity.fieldRadius(t, w);
                        gray = Math.max(gray, Mth.clamp(r / 11.0F, 0, 1) * 0.55F);
                        vignette = Math.max(vignette, 0.6F * r / 11.0F);
                    }
                    }
                    e.selectSlot(0);
                }
                case DYING -> {
                    float d = (e.deathTime + partial) / NullState.DYING.duration;
                    gx = 0.3F + 0.6F * d;
                    gy = 0.5F * d;
                    gray = d * 0.8F;
                    chroma = 0.5F + d;
                    if (d > 0.97F) {
                        impact = 1;
                        invert = 1;
                    }
                }
                default -> { }
            }
        } else if (linger > 0) {
            gx = 0.6F * linger / 30.0F;
            chroma = linger / 30.0F;
        }
        NullForceFx.P fp = NullForceFx.params(partial);
        if (fp.kind != com.hmbre.nullboss.force.NullForce.NONE) {
            impact = Math.max(impact, fp.impact);
            invert = Math.max(invert, fp.scrInvert);
            gray = Math.max(gray, fp.gray);
            gx = Math.max(gx, fp.glitch * 0.8F);
            gy = Math.max(gy, fp.glitch * 0.5F);
            chroma = Math.max(chroma, fp.glitch);
        }
        NullBreachFx.Screen bs = NullBreachFx.screen(e, partial);
        if (bs != null) {
            if (bs.impact > 0) {
                impact = bs.impact;
                invert = bs.invert;
            }
            gray = Math.max(gray, bs.gray);
            chroma = Math.max(chroma, bs.chroma);
            gx = Math.max(gx, bs.glitch);
            gy = Math.max(gy, bs.glitch * 0.5F);
            burst = Math.max(burst, bs.burst);
            radial = Math.max(radial, bs.burst * 0.8F);
            if (bs.sphS > 0) {
                sphR = bs.sphR;
                sphS = bs.sphS;
                sphTh = 0.6F + sphR * 0.02F;
                sphGrid = 16.0F;
            }
        }
        gx = Math.min(1.2F, gx + screenGlitch * 0.6F);
        gy = Math.min(1.2F, gy + screenGlitch * 0.4F);
        chroma = Math.min(1.5F, chroma + screenGlitch);
        float sum = impact + radial + burst + shockS + gray + chroma + gx + gy + vignette + scan + sphS;
        if (sum < 0.001F) {
            return;
        }

        float cx = 0.5F;
        float cy = 0.5F;
        if (e != null) {
            Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            Vector4f clip = new Vector4f((float) (e.getX() - cam.x), (float) (e.getY() + 1.2 - cam.y), (float) (e.getZ() - cam.z), 1.0F);
            new Matrix4f(PROJ).mul(VIEW).transform(clip);
            if (clip.w > 0.05F) {
                cx = Mth.clamp(clip.x / clip.w * 0.5F + 0.5F, -0.5F, 1.5F);
                cy = Mth.clamp(clip.y / clip.w * 0.5F + 0.5F, -0.5F, 1.5F);
            }
        }

        NullPost.copy(main, NullPost.screenCopy, true);
        main.bindWrite(false);
        ShaderInstance s = NullShaders.screen;
        s.setSampler("DiffuseSampler", NullPost.screenCopy.getColorTextureId());
        s.setSampler("DepthSampler", NullPost.screenCopy.getDepthTextureId());
        Matrix4f vp = new Matrix4f(PROJ).mul(VIEW);
        s.safeGetUniform("ViewProj").set(vp);
        s.safeGetUniform("InvViewProj").set(new Matrix4f(vp).invert());
        s.safeGetUniform("EyeRel").set(EYE.x, EYE.y, EYE.z);
        float scx = 0, scy = 0, scz = 0;
        if (e != null) {
            Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            scx = (float) (Mth.lerp(partial, e.xo, e.getX()) - cam.x);
            scy = (float) (Mth.lerp(partial, e.yo, e.getY()) + 1.0 - cam.y);
            scz = (float) (Mth.lerp(partial, e.zo, e.getZ()) - cam.z);
        }
        s.safeGetUniform("Sphere").set(scx, scy, scz, sphR);
        s.safeGetUniform("AnchorRel").set(scx, scy - 1.0F, scz);
        s.safeGetUniform("SphereP").set(e != null ? sphS : 0.0F, sphTh, sphGrid, 0.0F);
        s.safeGetUniform("Impact").set(impact, invert, radial, burst);
        s.safeGetUniform("Center").set(cx, cy);
        s.safeGetUniform("Shock").set(shockR, shockS, gray, chroma);
        s.safeGetUniform("Glitch").set(gx, gy, vignette, scan);
        float[] a = accent(phase);
        float[] a2 = accent2(phase);
        s.safeGetUniform("Accent").set(a[0], a[1], a[2]);
        s.safeGetUniform("Accent2").set(a2[0], a2[1], a2[2]);
        s.safeGetUniform("Time").set(((ticks % 24000L) + partial) / 20.0F);
        s.safeGetUniform("Aspect").set((float) main.width / Math.max(1, main.height));
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        NullPost.fullscreen(s);
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        NullPost.resetBlend();
    }

    // =====================================================================================
    // Camera shake
    // =====================================================================================

    @SubscribeEvent
    public static void onCamera(ViewportEvent.ComputeCameraAngles event) {
        if (shake < 0.01F) {
            return;
        }
        float t = (float) ((ticks + event.getPartialTick()) * 1.7);
        float amp = Math.min(shake, 2.5F) * 1.1F;
        event.setYaw(event.getYaw() + (Mth.sin(t * 2.3F) + Mth.sin(t * 5.1F) * 0.5F) * amp * 0.6F);
        event.setPitch(event.getPitch() + (Mth.cos(t * 2.9F) + Mth.sin(t * 6.3F) * 0.5F) * amp * 0.6F);
        event.setRoll(event.getRoll() + Mth.sin(t * 3.7F) * amp * 0.4F);
    }

    // =====================================================================================
    // Boss bar
    // =====================================================================================

    @SubscribeEvent
    public static void onBossBar(CustomizeGuiOverlayEvent.BossEventProgress event) {
        if (!(event.getBossEvent().getName().getContents() instanceof TranslatableContents tc)
                || !tc.getKey().equals("entity.hmbre.inverted_null")) {
            otherBarsEnd = event.getY() + event.getIncrement();
            otherBarsNanos = System.nanoTime();
            return;
        }
        event.setCanceled(true);
        barNanos = System.nanoTime();
        drawBar(event.getGuiGraphics(), event.getX(), event.getY(), event.getBossEvent().getProgress());
        event.setIncrement(event.getIncrement() + 18);
    }

    /** When the game last asked for the bar of a Null, and for that of anyone else. */
    private static long barNanos;
    private static long otherBarsNanos;
    private static int otherBarsEnd;
    /** For how many ticks a fighting Null is there without its bar. */
    private static int barless;

    private static boolean recent(long nanos) {
        return System.nanoTime() - nanos < 400_000_000L;
    }

    /** The bar is only a sign that the Null is there: taken away, it is drawn from the Null itself. */
    static void barOfItsOwn(GuiGraphics g) {
        InvertedNullEntity e = ACTIVE().get();
        if (e != null && barless > 10 && !recent(barNanos)) {
            drawBar(g, g.guiWidth() / 2 - 91, recent(otherBarsNanos) ? otherBarsEnd : 12, e.integrity());
        }
    }

    private static void drawBar(GuiGraphics g, int x, int top, float value) {
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        float progress = Mth.clamp(value, 0.0F, 1.0F);
        float partial = mc.getFrameTime();
        float phase = ACTIVE().get() != null ? phaseVis(ACTIVE().get(), partial) : 0;
        int p = ACTIVE().get() != null ? Mth.clamp(ACTIVE().get().getPhase(), 0, 4) : 0;
        float[] a = accent(phase);
        float[] a2 = accent2(phase);
        int acc = 0xFF000000 | NullDraw.rgb(a[0], a[1], a[2]);
        int acc2 = 0xFF000000 | NullDraw.rgb(a2[0], a2[1], a2[2]);
        String[] names = {"RESTRICTED", "ANALYSIS", "ADAPTIVE", "UNRESTRICTED", "NULL"};
        int tick = (int) ticks;
        float time = ticks + partial;

        // damage trail: holds briefly, then drains toward the real value
        long now = System.nanoTime();
        float dt = bossTrailNanos == 0 ? 0.0F : Math.min(0.1F, (now - bossTrailNanos) / 1.0E9F);
        bossTrailNanos = now;
        if (progress < bossLast - 1.0E-4F) {
            bossHold = 12;
        }
        bossLast = progress;
        if (progress > bossTrail) {
            bossTrail = progress;
        } else if (bossHold > 0) {
            bossHold--;
        } else {
            bossTrail = Math.max(progress, bossTrail - dt * 0.35F);
        }

        int W = 240;
        int cx = x + 91;
        int x0 = cx - W / 2;
        int x1 = x0 + W;
        int y = top + 2;

        // ---- header: spaced title | phase pips + name
        String title = "I N V E R T E D   N U L L";
        if (hash(tick / 2, 11) > 0.94F) {
            char[] cs = title.toCharArray();
            for (int i = 0; i < 3; i++) {
                int k = (int) (hash(tick, 20 + i) * cs.length);
                if (cs[k] != ' ') {
                    cs[k] = "#?%01/".charAt((int) (hash(tick, 30 + i) * 6));
                }
            }
            title = new String(cs);
        }
        int tSlip = hash(tick, 12) > 0.96F ? (int) ((hash(tick, 13) - 0.5F) * 6) : 0;
        NullDraw.text(g, font, NullDraw.styled(title), x0 + tSlip, y, 0xFFE8EEFF);
        String ph = names[p];
        int phW = font.width(NullDraw.styled(ph));
        NullDraw.text(g, font, NullDraw.styled(ph), x1 - phW, y, acc);
        // phase pips
        int pipX = x1 - phW - 6 - 5 * 6;
        for (int i = 0; i < 5; i++) {
            int px = pipX + i * 6;
            boolean on = i <= p;
            boolean cur = i == p;
            int c = on ? acc : 0x40FFFFFF;
            if (cur && ((tick / 4) & 1) == 0) {
                c = 0xFFFFFFFF;
            }
            g.fill(px, y + 2, px + 4, y + 6, c);
            if (!on) {
                g.fill(px + 1, y + 3, px + 3, y + 5, 0xC0000000);
            }
        }

        // ---- bar: a mosaic of small triangles, the same broken geometry as the sky cracks.
        // Each Bane of Null hit strips triangles; they crack off and fall away.
        int by = y + 11;
        int bh = 10;
        int bc = (acc & 0x00FFFFFF) | 0xC0000000;
        g.fill(x0 - 3, by - 3, x0 + 5, by - 2, bc);
        g.fill(x0 - 3, by - 3, x0 - 2, by + 2, bc);
        g.fill(x1 - 5, by - 3, x1 + 3, by - 2, bc);
        g.fill(x1 + 2, by - 3, x1 + 3, by + 2, bc);
        g.fill(x0 - 3, by + bh + 2, x0 + 5, by + bh + 3, bc);
        g.fill(x0 - 3, by + bh - 2, x0 - 2, by + bh + 3, bc);
        g.fill(x1 - 5, by + bh + 2, x1 + 3, by + bh + 3, bc);
        g.fill(x1 + 2, by + bh - 2, x1 + 3, by + bh + 3, bc);
        g.fill(x0, by, x1, by + bh, 0xD0020304);
        int alive = Math.round(progress * InvertedNullEntity.TRIANGLES);
        drawMosaic(g, x0, by, W, bh, alive, a, a2, time, tick);
        // phase thresholds (80 / 60 / 40 / 20 %)
        for (int i = 1; i <= 4; i++) {
            int tx = x0 + W * i / 5;
            boolean passed = progress < i / 5.0F;
            int c = passed ? 0x90FFFFFF : acc;
            g.fill(tx, by - 2, tx + 1, by, c);
            g.fill(tx, by + bh, tx + 1, by + bh + 2, c);
        }

        // ---- footer (small text): data stream | integrity readout
        g.pose().pushPose();
        g.pose().scale(0.5F, 0.5F, 1.0F);
        int fy = (by + bh + 4) * 2;
        StringBuilder sb = new StringBuilder("0x");
        int seed = tick / 3;
        for (int i = 0; i < 4; i++) {
            sb.append("0123456789ABCDEF".charAt((int) (hash(seed, 60 + i) * 16)));
        }
        sb.append(" :: NULL_REF :: ");
        for (int i = 0; i < 16; i++) {
            sb.append(hash(seed + i, 80) > 0.5F ? '1' : '0');
            if (i % 4 == 3) {
                sb.append(' ');
            }
        }
        NullDraw.text(g, font, NullDraw.styled(sb.toString()), x0 * 2, fy, (acc & 0x00FFFFFF) | 0xA0000000);
        String hp = String.format(java.util.Locale.ROOT, "INTEGRITY %03d/%d  %05.1f%%", alive,
                InvertedNullEntity.TRIANGLES, progress * 100.0F);
        NullDraw.text(g, font, NullDraw.styled(hp), x1 * 2 - font.width(NullDraw.styled(hp)), fy, 0xFFDDE6F5);
        g.pose().popPose();
    }

    // ---- triangle mosaic ------------------------------------------------------------------

    /** Triangle indices in removal order (right end first, with a ragged, cracked edge). */
    private static int[] mosaicOrder;
    /** Seconds (client clock) when each triangle broke off; NaN while it is still attached. */
    @com.hmbre.verify.Loose
    private static final float[] MOSAIC_BROKE = new float[InvertedNullEntity.TRIANGLES];
    private static int mosaicAlive = -1;

    static {
        java.util.Arrays.fill(MOSAIC_BROKE, Float.NaN);
    }

    /** Unit-space triangles (x 0..1, y 0..1), 6 floats each: an irregular triangulation. */
    private static float[][] mosaicTris;

    private static float[][] mosaicTris() {
        if (mosaicTris == null) {
            int n = InvertedNullEntity.TRIANGLES;
            int rows = 3;
            int cols = n / (rows * 2);
            java.util.Random rnd = new java.util.Random(0x4E554C4CL);
            // column positions with random widths, then every interior vertex jittered in x and y
            float[] colX = new float[cols + 1];
            float acc = 0.0F;
            for (int c = 0; c <= cols; c++) {
                colX[c] = acc;
                acc += 0.35F + rnd.nextFloat() * 1.3F;
            }
            float total = colX[cols];
            float[][] vx = new float[cols + 1][rows + 1];
            float[][] vy = new float[cols + 1][rows + 1];
            for (int c = 0; c <= cols; c++) {
                for (int r = 0; r <= rows; r++) {
                    float x = colX[c] / total;
                    float y = r / (float) rows;
                    if (c > 0 && c < cols) {
                        float wl = (colX[c] - colX[c - 1]) / total;
                        float wr = (colX[c + 1] - colX[c]) / total;
                        x += (rnd.nextFloat() - 0.5F) * 0.9F * Math.min(wl, wr);
                    }
                    if (r > 0 && r < rows) {
                        y += (rnd.nextFloat() - 0.5F) * 0.55F / rows;
                    }
                    vx[c][r] = x;
                    vy[c][r] = y;
                }
            }
            mosaicTris = new float[n][];
            int k = 0;
            for (int c = 0; c < cols; c++) {
                for (int r = 0; r < rows; r++) {
                    float ax = vx[c][r], ay = vy[c][r];
                    float bx = vx[c + 1][r], by = vy[c + 1][r];
                    float cx = vx[c + 1][r + 1], cy = vy[c + 1][r + 1];
                    float dx = vx[c][r + 1], dy = vy[c][r + 1];
                    if (rnd.nextBoolean()) {
                        mosaicTris[k++] = new float[]{ax, ay, bx, by, dx, dy};
                        mosaicTris[k++] = new float[]{bx, by, cx, cy, dx, dy};
                    } else {
                        mosaicTris[k++] = new float[]{ax, ay, bx, by, cx, cy};
                        mosaicTris[k++] = new float[]{ax, ay, cx, cy, dx, dy};
                    }
                }
            }
        }
        return mosaicTris;
    }

    private static int[] mosaicOrder() {
        if (mosaicOrder == null) {
            float[][] tris = mosaicTris();
            Integer[] idx = new Integer[tris.length];
            float[] key = new float[idx.length];
            for (int i = 0; i < idx.length; i++) {
                idx[i] = i;
                float cx = (tris[i][0] + tris[i][2] + tris[i][4]) / 3.0F;
                // ragged, crumbling edge: neighbours break off out of order
                key[i] = cx + (hash(i, 501) - 0.5F) * 0.16F;
            }
            java.util.Arrays.sort(idx, (u, v) -> Float.compare(key[v], key[u]));
            mosaicOrder = new int[idx.length];
            for (int i = 0; i < idx.length; i++) {
                mosaicOrder[i] = idx[i];
            }
        }
        return mosaicOrder;
    }

    private static void mosaicTri(int i, float x0, float y0, float w, float h, float[] out) {
        float[] t = mosaicTris()[i];
        for (int k = 0; k < 3; k++) {
            out[k * 2] = x0 + t[k * 2] * w;
            out[k * 2 + 1] = y0 + t[k * 2 + 1] * h;
        }
    }

    private static void drawMosaic(GuiGraphics g, int x0, int y0, int w, int h, int alive, float[] a, float[] a2,
                                   float time, int tick) {
        int n = InvertedNullEntity.TRIANGLES;
        int[] order = mosaicOrder();
        float sec = time / 20.0F;
        alive = Mth.clamp(alive, 0, n);
        if (mosaicAlive < 0 || alive > mosaicAlive) {
            java.util.Arrays.fill(MOSAIC_BROKE, Float.NaN);
        } else {
            for (int k = n - mosaicAlive; k < n - alive; k++) {
                MOSAIC_BROKE[order[k]] = sec;
            }
        }
        mosaicAlive = alive;
        boolean[] gone = new boolean[n];
        for (int k = 0; k < n - alive; k++) {
            gone[order[k]] = true;
        }
        Matrix4f m = g.pose().last().pose();
        com.mojang.blaze3d.vertex.VertexConsumer vc = g.bufferSource().getBuffer(net.minecraft.client.renderer.RenderType.gui());
        float[] tri = new float[6];
        // front of the remaining bar: triangles near it flicker
        float edge = 0.0F;
        for (int i = 0; i < n; i++) {
            if (!gone[i]) {
                mosaicTri(i, x0, y0, w, h, tri);
                edge = Math.max(edge, Math.max(tri[0], Math.max(tri[2], tri[4])));
            }
        }
        for (int i = 0; i < n; i++) {
            mosaicTri(i, x0, y0, w, h, tri);
            float cx = (tri[0] + tri[2] + tri[4]) / 3.0F;
            float cy = (tri[1] + tri[3] + tri[5]) / 3.0F;
            float shade = 0.62F + hash(i, 811) * 0.38F;
            float rr = Mth.lerp(hash(i, 812) * 0.5F, a[0], a2[0]) * shade;
            float gg = Mth.lerp(hash(i, 812) * 0.5F, a[1], a2[1]) * shade;
            float bb = Mth.lerp(hash(i, 812) * 0.5F, a[2], a2[2]) * shade;
            float alpha = 1.0F;
            float ox = 0.0F;
            float oy = 0.0F;
            float rot = 0.0F;
            float shrink = 0.07F + hash(i, 830) * 0.22F;
            if (gone[i]) {
                float broke = MOSAIC_BROKE[i];
                float u = Float.isNaN(broke) ? 1.0F : (sec - broke) / 0.9F;
                if (u >= 1.0F || u < 0.0F) {
                    // empty socket: faint outline of the missing piece
                    rr = gg = bb = 1.0F;
                    alpha = 0.05F;
                } else {
                    float side = (hash(i, 820) - 0.5F) * 2.0F;
                    ox = side * 10.0F * u;
                    oy = -3.0F * u + 26.0F * u * u;
                    rot = side * 3.0F * u;
                    float flash = Math.max(0.0F, 1.0F - u * 4.0F);
                    rr = Mth.lerp(flash, rr, 1.0F);
                    gg = Mth.lerp(flash, gg, 1.0F);
                    bb = Mth.lerp(flash, bb, 1.0F);
                    alpha = 1.0F - u * u;
                    shrink += u * 0.3F;
                }
            } else {
                // a light band crosses the mosaic, pieces near the broken edge flicker
                float band = Math.max(0.0F, 1.0F - Math.abs(cx - x0 - ((time * 3.0F) % (w + 60) - 30)) / 14.0F);
                float near = Math.max(0.0F, 1.0F - (edge - cx) / 10.0F);
                float flick = near * (hash(tick, i) > 0.6F ? 1.0F : 0.3F);
                float lift = band * 0.45F + flick * 0.6F;
                rr = Mth.lerp(lift, rr, 1.0F);
                gg = Mth.lerp(lift, gg, 1.0F);
                bb = Mth.lerp(lift, bb, 1.0F);
                if (hash(tick / 2, i + 900) > 0.995F) {
                    rr = gg = bb = 0.0F; // rare dead pixel glitch
                }
            }
            float cs = Mth.cos(rot);
            float sn = Mth.sin(rot);
            int col = 0;
            float[] px = new float[3];
            float[] py = new float[3];
            for (int k = 0; k < 3; k++) {
                float vx = (tri[k * 2] - cx) * (1.0F - shrink);
                float vy = (tri[k * 2 + 1] - cy) * (1.0F - shrink);
                px[k] = cx + ox + vx * cs - vy * sn;
                py[k] = cy + oy + vx * sn + vy * cs;
            }
            int ir = (int) (Mth.clamp(rr, 0, 1) * 255);
            int ig = (int) (Mth.clamp(gg, 0, 1) * 255);
            int ib = (int) (Mth.clamp(bb, 0, 1) * 255);
            int ia = (int) (Mth.clamp(alpha, 0, 1) * 255);
            // QUADS: the last corner doubled makes a triangle (counter-clockwise for the GUI)
            int[] ord = signedArea(px, py) > 0 ? new int[]{0, 2, 1, 1} : new int[]{0, 1, 2, 2};
            for (int k : ord) {
                vc.vertex(m, px[k], py[k], 0.0F).color(ir, ig, ib, ia).endVertex();
            }
        }
        g.flush();
    }

    private static float signedArea(float[] x, float[] y) {
        return (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0]);
    }
}
