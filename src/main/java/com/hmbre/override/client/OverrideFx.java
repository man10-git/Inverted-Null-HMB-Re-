package com.hmbre.override.client;

import com.hmbre.client.item.OverrideTint;
import com.hmbre.HmbRe;
import com.hmbre.nullboss.NullEase;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullboss.client.NullParticles;
import com.hmbre.nullboss.client.NullPost;
import com.hmbre.nullboss.client.NullShaders;
import com.hmbre.nullboss.client.NullPresence;
import com.hmbre.override.OverrideTargets;
import com.hmbre.override.OverrideFxPacket;
import com.hmbre.override.OverrideTimeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Client side of the OVERRIDE debug space: the sword's black / green burst, the regular debug
 * space (a cube), mob isolation with ENTITY_ID / coordinates / axes, REMOVING... and
 * ENTITY DELETED, then the space folds back. Uses the Null render pipeline (scene pass before
 * entities, emission buffer, bloom) through {@link NullFx.Emitter}.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class OverrideFx {

    // green, or purple while the one who uses the sword has it switched to the thorough erase
    private static float[] GREEN;
    private static float[] TEAL;
    private static float[] X_AXIS;
    private static float[] Y_AXIS;
    private static int GREEN_RGB;
    private static int WHITE_RGB;
    private static boolean full;

    static {
        tint(false);
    }

    private static void tint(boolean purple) {
        full = purple;
        GREEN = OverrideTint.of(purple, 0.16F, 1.0F, 0.42F);
        TEAL = OverrideTint.of(purple, 0.15F, 0.85F, 0.75F);
        X_AXIS = OverrideTint.of(purple, 0.6F, 1.0F, 0.3F);
        Y_AXIS = OverrideTint.of(purple, 0.85F, 1.0F, 0.85F);
        GREEN_RGB = OverrideTint.rgb(0x2BFF6B, purple);
        WHITE_RGB = OverrideTint.rgb(0xE8FFF0, purple);
    }

    private static final class Target {
        int id;
        /** Ledger record of a Null: its entity can be replaced while the sequence runs. */
        long record;
        int index;
        String type;
        String hex;
        int deleteAt;
        int hideAt;
        int goneAt;
        boolean isNull;
        /** Last tick a resist burst was emitted (struggle VFX). */
        int lastBurst = -1;
        Vec3 pos;
        float width;
        float height;
    }

    private static final class Session {
        int userId;
        Vec3 origin;
        double floorY;
        float radius;
        long start;
        boolean erase;
        Quaternionf facing;
        OverrideTimeline tl;
        net.minecraft.world.level.Level level;
        boolean cancelled;
        int lastStep = -1;
        final List<Target> targets = new ArrayList<>();
    }

    private static Session session;

    public static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return OverrideFx.active();
        }

        @Override
        public void beforeEntities(Vec3 cam, float partial, RenderTarget main) {
            debugPass(cam, partial, main, false);
        }

        @Override
        public boolean wantsWater() {
            return true;
        }

        @Override
        public void afterTranslucent(Vec3 cam, float partial, RenderTarget main) {
            debugPass(cam, partial, main, false, true);
        }

        @Override
        public void drawGlow(Vec3 cam, float partial, MultiBufferSource.BufferSource buffers, RenderTarget main) {
            NullPost.glow.bindWrite(false);
            debugPass(cam, partial, main, true);
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            renderVfx(cam, partial);
        }
    };

    private OverrideFx() {}

    // =====================================================================================

    public static void receive(OverrideFxPacket p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        boolean goesOn = p.kind == OverrideFxPacket.Kind.RELEASE || p.kind == OverrideFxPacket.Kind.CANCEL;
        Session s = session;
        if (!goesOn || s == null || s.userId != p.userId || s.start != p.startTime) {
            if (p.kind == OverrideFxPacket.Kind.CANCEL) {
                return;
            }
            s = new Session();
            s.level = mc.level;
            s.userId = p.userId;
            s.origin = new Vec3(p.x, p.y, p.z);
            s.floorY = Math.min(p.floorY, p.y);
            s.radius = p.radius;
            s.start = p.startTime;
            s.erase = p.erase;
            s.facing = new Quaternionf(mc.gameRenderer.getMainCamera().rotation());
        }
        tint(p.full);
        List<LivingEntity> found = new ArrayList<>();
        for (int id : p.targets) {
            if (NullPresence.find(mc.level, id) instanceof LivingEntity le) {
                found.add(le);
            }
        }
        boolean anyNull = p.slow && !goesOn;
        for (LivingEntity e : found) {
            anyNull |= OverrideTargets.isNull(e);
        }
        if (s.tl == null) {
            s.tl = new OverrideTimeline(goesOn ? p.slow : anyNull);
        }
        if (p.kind == OverrideFxPacket.Kind.HOLD) {
            s.tl.hold();
        } else if (goesOn) {
            s.cancelled = p.kind == OverrideFxPacket.Kind.CANCEL;
            s.tl.resume(p.resumeAt, anyNull, s.cancelled);
        }
        int i = 0;
        for (LivingEntity e : found) {
            Target t = new Target();
            t.id = e.getId();
            t.index = i;
            t.isNull = OverrideTargets.isNull(e);
            t.record = t.isNull ? NullPresence.recordOf(mc.level, t.id) : 0L;
            ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
            t.type = key != null ? key.toString() : e.getType().toShortString();
            t.hex = String.format(Locale.ROOT, "0x%06X", (e.getId() * 2654435761L) & 0xFFFFFFL);
            t.deleteAt = s.tl.deleteAt(i, t.isNull);
            t.hideAt = s.tl.hideAt(i, t.isNull);
            t.goneAt = s.tl.goneAt(i, t.isNull);
            t.pos = e.position();
            t.width = e.getBbWidth();
            t.height = e.getBbHeight();
            s.targets.add(t);
            i++;
        }
        session = s;
        if (!s.cancelled) {
            NullFx.addShake(0.3F);
        }
    }

    static boolean active() {
        Minecraft mc = Minecraft.getInstance();
        return session != null && mc.level != null && time(0) <= session.tl.end();
    }

    /** True from the moment the debug space unfolds until it has folded back. */
    public static boolean hidesClouds() {
        return active() && time(0) >= OverrideTimeline.CHARGE;
    }

    private static float time(float partial) {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null || session == null ? 0
                : session.tl.at((mc.level.getGameTime() - session.start) + partial);
    }

    // =====================================================================================
    // Tick: particles, bookkeeping
    // =====================================================================================

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Session s = session;
        if (s == null) {
            return;
        }
        if (mc.level != s.level) {
            session = null;
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        int t = (int) time(0);
        if (t > s.tl.end() + 2) {
            session = null;
            return;
        }
        Random r = new Random();
        Vec3 hand = hand(s, 0);
        if (t < OverrideTimeline.CHARGE + 4) {
            // black / green digital burst from the sword
            for (int i = 0; i < 6; i++) {
                Vec3 dir = new Vec3(r.nextGaussian(), r.nextGaussian() * 0.6, r.nextGaussian()).normalize();
                NullParticles.P pp = NullParticles.spawn(i % 3 == 0 ? NullParticles.Kind.GLYPH : NullParticles.Kind.SQUARE,
                        hand, dir.scale(0.08 + r.nextDouble() * 0.12), 0.05F + r.nextFloat() * 0.05F,
                        GREEN[0], GREEN[1], GREEN[2], 14 + r.nextInt(10));
                pp.dark = i % 4 == 1;
                pp.drag = 0.9F;
            }
        }
        if (t == OverrideTimeline.CHARGE) {
            NullFx.addShake(0.6F);
        }
        if (t == s.tl.release()) {
            NullFx.addShake(0.4F);
        }
        boolean perf = com.hmbre.config.HmbClientConfig.performance();
        int density = perf ? 2 : 1;
        // the Null space being torn apart along the advancing front
        if (s.tl.slow && t >= OverrideTimeline.CHARGE && t <= s.tl.expandEnd() + 4) {
            float half = s.tl.spaceHalf(t);
            int step = (int) (half / OverrideTimeline.TILE);
            if (step != s.lastStep) {
                s.lastStep = step;
                NullFx.addShake(0.12F);
            }
            Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
            for (int i = 0; i < 14 / density; i++) {
                int side = r.nextInt(4);
                boolean alongX = side < 2;
                double sign = side % 2 == 0 ? -1 : 1;
                double camAlong = alongX ? cam.x - s.origin.x : cam.z - s.origin.z;
                double along = Mth.clamp(camAlong + r.nextGaussian() * 24.0, -half, half);
                double x = alongX ? along : sign * half;
                double z = alongX ? sign * half : along;
                Vec3 p = s.origin.add(x, r.nextDouble() * r.nextDouble() * 9.0, z);
                if (p.distanceToSqr(cam) > 80 * 80) {
                    continue;
                }
                Vec3 out = alongX ? new Vec3(0, 0, sign) : new Vec3(sign, 0, 0);
                Vec3 vel = out.scale(0.05 + r.nextDouble() * 0.12).add((r.nextDouble() - 0.5) * 0.08, 0.06 + r.nextDouble() * 0.14, (r.nextDouble() - 0.5) * 0.08);
                boolean shard = r.nextFloat() < 0.6F;
                NullParticles.P pp = NullParticles.spawn(shard ? NullParticles.Kind.TRIANGLE : NullParticles.Kind.SQUARE, p, vel,
                        shard ? 0.18F + r.nextFloat() * 0.3F : 0.08F, shard ? 1.0F : GREEN[0], 1.0F, shard ? 1.0F : GREEN[2],
                        22 + r.nextInt(18));
                pp.dark = shard && r.nextFloat() < 0.55F;
                pp.gravity = shard ? 0.012F : 0.0F;
                pp.drag = 0.96F;
            }
        }
        for (Target tg : s.targets) {
            Entity shown = tg.record > 0L ? NullPresence.shown(tg.record) : null;
            if (shown != null) {
                tg.id = shown.getId();
            }
            Entity e = NullPresence.find(mc.level, tg.id);
            if (e != null && t < tg.hideAt) {
                tg.pos = e.position();
            }
            if (tg.isNull) {
                tickNullStruggle(s, tg, t, r, density);
                continue;
            }
            int u = t - tg.deleteAt;
            if (u >= 0 && u <= OverrideTimeline.DELETE_HIDE) {
                // voxels peeled off by the scan line
                peel(tg, NullEase.inCubic(u / (float) OverrideTimeline.DELETE_HIDE), 5 / density, r);
                if (u == OverrideTimeline.DELETE_HIDE) {
                    NullFx.addShake(0.12F);
                }
            }
        }
    }

    private static void peel(Target tg, float k, int count, Random r) {
        double y = tg.pos.y + tg.height * (1.0 - k);
        for (int i = 0; i < count; i++) {
            Vec3 p = new Vec3(tg.pos.x + (r.nextDouble() - 0.5) * tg.width, y,
                    tg.pos.z + (r.nextDouble() - 0.5) * tg.width);
            NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.CUBE, p,
                    new Vec3((r.nextDouble() - 0.5) * 0.03, 0.04 + r.nextDouble() * 0.06, (r.nextDouble() - 0.5) * 0.03),
                    0.04F + r.nextFloat() * 0.05F, GREEN[0], GREEN[1], GREEN[2], 18 + r.nextInt(10));
            pp.dark = r.nextFloat() < 0.4F;
            pp.drag = 0.95F;
        }
    }

    /** Null resists its deletion: convulsions, rejected-access bursts, then forced removal. */
    private static void tickNullStruggle(Session s, Target tg, int t, Random r, int density) {
        Vec3 c = tg.pos.add(0, tg.height * 0.5, 0);
        if (t >= tg.deleteAt && t < tg.hideAt) {
            int u = t - tg.deleteAt;
            float k = struggleAmount(tg, t);
            NullFx.addShake(0.04F + 0.08F * k);
            // fragments of its own (white / red-purple) code thrown off against the green cage
            for (int i = 0; i < 4 / density; i++) {
                Vec3 d = new Vec3(r.nextGaussian(), r.nextGaussian() * 0.7, r.nextGaussian()).normalize();
                boolean red = r.nextFloat() < 0.4F;
                NullParticles.P pp = NullParticles.spawn(i % 2 == 0 ? NullParticles.Kind.GLYPH : NullParticles.Kind.TRIANGLE,
                        c.add(d.scale(0.4)), d.scale(0.1 + 0.2 * k), 0.06F + r.nextFloat() * 0.08F,
                        red ? 0.95F : 1.0F, red ? 0.1F : 1.0F, red ? 0.45F : 1.0F, 10 + r.nextInt(8));
                pp.dark = r.nextFloat() < 0.3F;
                pp.drag = 0.88F;
            }
            // every few ticks it pushes back hard: the cage bulges and the screen tears
            if (u > 4 && u % 9 == 0 && t < tg.hideAt - 10) {
                tg.lastBurst = t;
                NullFx.addShake(0.45F);
                NullFx.addScreenGlitch(0.35F);
                NullParticles.shatter(c, 26 / density, 0.6F, 0.08F, new float[]{1.0F, 0.15F, 0.5F}, true);
            }
            // final scan: forced deletion from the head down
            int scan = tg.hideAt - t;
            if (scan <= 10) {
                peel(tg, NullEase.inCubic(1.0F - scan / 10.0F), 9 / density, r);
            }
        }
        if (t == tg.hideAt) {
            NullFx.addShake(1.3F);
            NullFx.addScreenGlitch(0.8F);
            NullParticles.shatter(c, 90 / density, 1.2F, 0.1F, GREEN, true);
        }
    }

    /** Convulsion strength of a Null target at time t (0 outside its deletion). */
    private static float struggleAmount(Target tg, float t) {
        if (t < tg.deleteAt || t >= tg.hideAt) {
            return 0.0F;
        }
        float u = t - tg.deleteAt;
        float rise = NullEase.span(0, 6, u);
        float burst = tg.lastBurst >= 0 ? Math.max(0.0F, 1.0F - (t - tg.lastBurst) / 5.0F) : 0.0F;
        // fades out in the last ticks as the deletion wins
        float lose = 1.0F - NullEase.span(tg.hideAt - 8, tg.hideAt, t) * 0.7F;
        return Math.min(1.0F, (0.55F + 0.45F * burst) * rise * lose);
    }

    static final NullFx.Controller CONTROLLER = new NullFx.Controller() {
        @Override
        public float dominance(float partial) {
            Session s = session;
            return s == null ? 0.0F : s.tl.dominance(time(partial));
        }

        @Override
        public float[] struggle(int entityId, float partial) {
            Session s = session;
            if (s == null) {
                return null;
            }
            float t = time(partial);
            for (Target tg : s.targets) {
                if (tg.id != entityId || !tg.isNull) {
                    continue;
                }
                if (t >= tg.hideAt && t < s.tl.end()) {
                    return new float[]{0.0F, 1.0F};
                }
                float k = struggleAmount(tg, t);
                // held inside the cage it already twitches a little
                if (k <= 0.0F && t >= s.tl.isolate() && t < tg.deleteAt) {
                    k = 0.12F;
                }
                float dissolve = NullEase.span(tg.hideAt - 10, tg.hideAt, t) * 0.9F;
                return new float[]{k, dissolve};
            }
            return null;
        }
    };

    /** Deleted bodies are not drawn (visual-only mode restores them when the space closes). */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRenderLiving(RenderLivingEvent.Pre<?, ?> event) {
        Session s = session;
        if (s == null) {
            return;
        }
        float t = time(event.getPartialTick());
        if (t >= s.tl.end()) {
            return;
        }
        int id = event.getEntity().getId();
        for (Target tg : s.targets) {
            if (tg.id == id && t >= tg.hideAt) {
                event.setCanceled(true);
                return;
            }
        }
    }

    // =====================================================================================
    // Debug-space pass
    // =====================================================================================

    private static void debugPass(Vec3 cam, float partial, RenderTarget main, boolean glow) {
        debugPass(cam, partial, main, glow, false);
    }

    private static void debugPass(Vec3 cam, float partial, RenderTarget main, boolean glow, boolean water) {
        Session s = session;
        if (s == null) {
            return;
        }
        float t = time(partial);
        float half = s.tl.spaceHalf(t);
        float front = t < s.tl.expandEnd() + 4 ? 1.0F : (t >= s.tl.release() ? 1.0F : 0.35F);
        float flash = 0.0F;
        for (Target tg : s.targets) {
            float u = t - (tg.hideAt);
            if (u >= 0 && u < 6) {
                flash = Math.max(flash, 1.0F - u / 6.0F);
            }
        }
        runDebugShader(cam, partial, main, s.origin, s.floorY, half, front, 20.0F, 96.0F, flash * 0.6F,
                NullFx.cyberActive(), glow, water, full);
    }

    /**
     * One full-screen pass of the OVERRIDE debug space: a cube region of half size {@code half}
     * around {@code center} (horizontally; vertically from {@code floorY} up to above the
     * centre). Shared by the sword sequence and the OVERRIDE sectors of the Null world.
     */
    public static void runDebugShader(Vec3 cam, float partial, RenderTarget main, Vec3 center, double floorY,
                                      float half, float front, float nearR, float farR, float flash,
                                      boolean collide, boolean glow, boolean water, boolean purple) {
        ShaderInstance sh = NullShaders.overrideDebug;
        if (sh == null || half <= 0.01F) {
            return;
        }
        if (!glow && !water) {
            NullPost.copy(main, NullPost.scene2, true);
            main.bindWrite(false);
        }
        Matrix4f vp = new Matrix4f(NullFx.proj()).mul(NullFx.view());
        sh.setSampler("DiffuseSampler", NullPost.scene2.getColorTextureId());
        sh.setSampler("DepthSampler", NullPost.scene2.getDepthTextureId());
        sh.setSampler("FinalDepthSampler", glow ? main.getDepthTextureId() : NullPost.scene2.getDepthTextureId());
        sh.setSampler("PreDepthSampler", NullPost.scene2.getDepthTextureId());
        sh.safeGetUniform("WaterMode").set(0.0F);
        if (water) {
            NullFx.bindWaterInputs(sh);
        }
        sh.safeGetUniform("InvViewProj").set(new Matrix4f(vp).invert());
        sh.safeGetUniform("ViewProj").set(vp);
        org.joml.Vector3f eye = NullFx.eye();
        sh.safeGetUniform("EyeRel").set(eye.x, eye.y, eye.z);
        sh.safeGetUniform("OriginRel").set((float) (center.x - cam.x), (float) (floorY - cam.y), (float) (center.z - cam.z));
        sh.safeGetUniform("Full").set(purple ? 1.0F : 0.0F);
        sh.safeGetUniform("Lift").set((float) (center.y - floorY));
        sh.safeGetUniform("Time").set(((NullFx.clientTicks() % 24000L) + partial) / 20.0F);
        sh.safeGetUniform("Region").set(half, front, nearR, glow ? 1.0F : 0.0F);
        sh.safeGetUniform("Extra").set(collide ? 1.0F : 0.0F, farR, flash,
                com.hmbre.config.HmbClientConfig.performance() ? 1.0F : 0.0F);
        if (glow) {
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
        } else {
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_ALWAYS);
            RenderSystem.depthMask(true);
        }
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        NullPost.fullscreen(sh);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        NullPost.resetBlend();
        sh.safeGetUniform("WaterMode").set(0.0F);
    }

    // =====================================================================================
    // World VFX
    // =====================================================================================

    /** Position of the sword in the user's hand (first person uses the camera). */
    private static Vec3 hand(Session s, float partial) {
        Minecraft mc = Minecraft.getInstance();
        Entity user = mc.level != null && s.userId >= 0 ? mc.level.getEntity(s.userId) : null;
        if (user == null) {
            return s.origin.add(0, 1.2, 0);
        }
        if (user == mc.player && mc.options.getCameraType().isFirstPerson()) {
            Camera cam = mc.gameRenderer.getMainCamera();
            Vec3 look = new Vec3(cam.getLookVector());
            Vec3 up = new Vec3(cam.getUpVector());
            Vec3 left = new Vec3(cam.getLeftVector());
            return cam.getPosition().add(look.scale(0.6)).subtract(left.scale(0.32)).subtract(up.scale(0.26));
        }
        float yaw = (user instanceof LivingEntity le ? Mth.rotLerp(partial, le.yBodyRotO, le.yBodyRot) : user.getYRot())
                * Mth.DEG_TO_RAD;
        Vec3 fwd = new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
        Vec3 right = new Vec3(-Mth.cos(yaw), 0, -Mth.sin(yaw));
        Vec3 base = new Vec3(Mth.lerp(partial, user.xo, user.getX()), Mth.lerp(partial, user.yo, user.getY()),
                Mth.lerp(partial, user.zo, user.getZ()));
        return base.add(0, 1.2, 0).add(fwd.scale(0.45)).add(right.scale(0.38));
    }

    private static Vec3[] screenBasis(Vec3 p) {
        Vec3 dir = p.subtract(NullDraw.cam).normalize();
        Vec3 up = Math.abs(dir.y) > 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 u = dir.cross(up).normalize();
        Vec3 v = u.cross(dir).normalize();
        return new Vec3[]{u, v};
    }

    private static void square(Vec3 c, Vec3 u, Vec3 v, double half, float width, float[] col, float a) {
        Vec3 p0 = c.add(u.scale(-half)).add(v.scale(-half));
        Vec3 p1 = c.add(u.scale(half)).add(v.scale(-half));
        Vec3 p2 = c.add(u.scale(half)).add(v.scale(half));
        Vec3 p3 = c.add(u.scale(-half)).add(v.scale(half));
        NullDraw.line(true, p0, p1, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p1, p2, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p2, p3, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p3, p0, width, col[0], col[1], col[2], a);
    }

    private static void renderVfx(Vec3 cam, float partial) {
        Session s = session;
        if (s == null) {
            return;
        }
        float t = time(partial);
        Vec3 hand = hand(s, partial);
        double gy = s.origin.y + 0.04;

        // ---- 1. sword: black / green digital burst (regular: squares and straight streams)
        if (t < s.tl.expandEnd()) {
            Vec3[] b = screenBasis(hand);
            for (int k = 0; k < 4; k++) {
                float u = NullEase.span(k * 2.0F, k * 2.0F + 12.0F, t);
                if (u <= 0.0F || u >= 1.0F) {
                    continue;
                }
                double half = 0.08 + NullEase.outCubic(u) * (0.4 + k * 0.55);
                square(hand, b[0], b[1], half, 0.03F, k % 2 == 0 ? GREEN : TEAL, 1.0F - u);
            }
            float charge = 1.0F - NullEase.span(OverrideTimeline.CHARGE, s.tl.expandEnd(), t);
            NullDraw.darkBox(hand, new Quaternionf().rotateY(t * 0.2F), 0.06 + 0.04 * charge, charge);
            NullDraw.wireBox(hand, new Quaternionf().rotateY(t * 0.2F), 0.09, 0.09, 0.09, 0.015F,
                    GREEN[0], GREEN[1], GREEN[2], charge);
            // straight data streams in the 8 compass directions
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4;
                Vec3 d = new Vec3(Math.cos(a), 0, Math.sin(a));
                float u = NullEase.outCubic(t / 18.0F);
                Vec3 a0 = hand.add(d.scale(0.2));
                Vec3 a1 = hand.add(d.scale(0.2 + 6.0 * u));
                NullDraw.line(true, a0, a1, 0.025F, GREEN[0], GREEN[1], GREEN[2], 0.8F * charge);
                for (int g = 0; g < 3; g++) {
                    double sPos = ((g / 3.0) + t * 0.08) % 1.0;
                    if (sPos <= u) {
                        NullDraw.text((g + i) % 2 == 0 ? "0" : "1", a0.add(d.scale(6.0 * sPos)), 0.14F, GREEN_RGB,
                                0.9F * charge, true, null, true);
                    }
                }
            }
        }
        // banner
        if (t > 2 && t < s.tl.expandEnd() + 14) {
            float a = Math.min(1.0F, (t - 2) / 3.0F) * (1.0F - NullEase.span(s.tl.expandEnd() + 6, s.tl.expandEnd() + 14, t));
            Vec3 at = s.origin.add(0, 2.6, 0);
            String l1 = "OVERRIDE :: DEBUG MODE";
            int shown = Math.min(l1.length(), (int) ((t - 2) * 2.5F));
            NullDraw.text(l1.substring(0, Math.max(0, shown)), at, 0.32F, GREEN_RGB, a, false, s.facing, true);
            NullDraw.text("SESSION " + Integer.toHexString((int) (s.start & 0xFFFF)).toUpperCase(Locale.ROOT)
                            + " / SCOPE r=" + (int) s.radius + " / TARGETS " + (s.tl.held() ? "-" : s.targets.size()),
                    at.add(0, -0.4, 0), 0.16F, WHITE_RGB, a * 0.85F, false, s.facing, true);
        }

        // ---- 1b. against a Null: progress of the overwrite, then the takeover
        if ((s.tl.slow || s.tl.nullPresent()) && t > OverrideTimeline.CHARGE) {
            Vec3 at = s.origin.add(0, 3.5, 0);
            if (s.tl.slow && t < s.tl.expandEnd() + 6) {
                float pct = s.tl.spaceHalf(Math.min(t, s.tl.expandEnd())) / OverrideTimeline.SPACE_HALF;
                float a = Math.min(1.0F, (t - OverrideTimeline.CHARGE) / 4.0F);
                boolean err = ((int) (t * 3)) % 7 == 0;
                NullDraw.text(err ? "WARNING: FOREIGN SPACE DETECTED" : "NULL_SPACE >> OVERWRITE " + Math.round(pct * 100) + "%",
                        at, 0.24F, err ? 0xFF3A7A : GREEN_RGB, a, false, s.facing, true);
            } else if (s.tl.nullPresent() && t >= s.tl.expandEnd() + 6
                    && t < s.tl.expandEnd() + OverrideTimeline.DOMINATE_LEN + 30) {
                float a = Math.min(1.0F, (t - s.tl.expandEnd() - 6) / 4.0F)
                        * (1.0F - NullEase.span(s.tl.expandEnd() + OverrideTimeline.DOMINATE_LEN + 20,
                        s.tl.expandEnd() + OverrideTimeline.DOMINATE_LEN + 30, t));
                NullDraw.text("NULL :: CONTROL ACQUIRED", at, 0.26F, WHITE_RGB, a, false, s.facing, true);
                NullDraw.text("PHASE COLOR TABLE OVERWRITTEN", at.add(0, -0.36, 0), 0.15F, GREEN_RGB, a, false, s.facing, true);
            }
        }

        // ---- 2. the debug space: square front on the floor (the region is a cube)
        float half = s.tl.spaceHalf(t);
        boolean moving = t < s.tl.expandEnd() + 2 || t >= s.tl.release();
        if (moving && half > 0.05F && half < 120.0F) {
            Vec3 c = new Vec3(s.origin.x, gy, s.origin.z);
            square(c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), half, 0.18F + half * 0.004F, new float[]{1, 1, 1}, 0.9F);
            square(c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), half * 0.97, 0.08F, GREEN, 0.8F);
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    Vec3 corner = c.add(sx * half, 0, sz * half);
                    NullDraw.line(true, corner, corner.add(0, Math.min(12.0, half * 0.4), 0), 0.08F, GREEN[0], GREEN[1], GREEN[2], 0.8F);
                    NullDraw.text(String.format(Locale.ROOT, "(%d, %d)", Mth.floor(corner.x), Mth.floor(corner.z)),
                            corner.add(0, 0.5, 0), 0.3F, GREEN_RGB, 0.8F, true, null, true);
                }
            }
        }
        // release: everything folds back into the sword
        if (t >= s.tl.release()) {
            float u = NullEase.span(s.tl.release(), s.tl.end(), t);
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4;
                double r = 8.0 * (1.0 - NullEase.inCubic(u));
                Vec3 p = hand.add(Math.cos(a) * r, 0, Math.sin(a) * r);
                NullDraw.line(true, p, hand, 0.03F, GREEN[0], GREEN[1], GREEN[2], 1.0F - u);
            }
        }

        // ---- 3. isolation and deletion of every mob
        Minecraft mc = Minecraft.getInstance();
        int deleted = 0;
        for (Target tg : s.targets) {
            if (t >= tg.hideAt) {
                deleted++;
            }
            renderTarget(mc, s, tg, t, partial, gy);
        }

        // ---- 4. summary
        if (t > s.tl.summary() && t < s.tl.end()) {
            float a = Math.min(1.0F, (t - s.tl.summary()) / 4.0F)
                    * (1.0F - NullEase.span(s.tl.end() - 8, s.tl.end(), t));
            Vec3 at = s.origin.add(0, 2.6, 0);
            NullDraw.text(s.cancelled ? "OVERRIDE :: CANCELLED" : deleted + (deleted == 1 ? " ENTITY DELETED" : " ENTITIES DELETED"), at, 0.32F, WHITE_RGB, a,
                    false, s.facing, true);
            String sub = t < s.tl.release() ? "WRITING CHANGES..." : "DEBUG SESSION CLOSED";
            if (!s.erase && t >= s.tl.release()) {
                sub = "DEBUG SESSION CLOSED (SIMULATION)";
            }
            NullDraw.text(sub, at.add(0, -0.4, 0), 0.18F, GREEN_RGB, a * 0.9F, false, s.facing, true);
        }
    }

    private static void renderTarget(Minecraft mc, Session s, Target tg, float t, float partial, double gy) {
        if (t < s.tl.isolate() || t > tg.goneAt) {
            return;
        }
        Entity e = NullPresence.find(mc.level, tg.id);
        Vec3 pos = tg.pos;
        if (e != null && t < tg.hideAt) {
            pos = new Vec3(Mth.lerp(partial, e.xo, e.getX()), Mth.lerp(partial, e.yo, e.getY()), Mth.lerp(partial, e.zo, e.getZ()));
        }
        float hw = tg.width * 0.5F + 0.12F;
        float h = tg.height + 0.12F;
        float snap = NullEase.outCubic((t - s.tl.isolate() - tg.index * 0.6F) / 6.0F);
        if (snap <= 0.0F) {
            return;
        }
        // a Null is only swept by the scan line at the very end, after it has fought back
        float del = tg.isNull ? NullEase.span(tg.hideAt - 10, tg.hideAt, t) : NullEase.span(tg.deleteAt, tg.hideAt, t);
        float fight = tg.isNull ? struggleAmount(tg, t) : 0.0F;
        float burst = tg.isNull && tg.lastBurst >= 0 ? Math.max(0.0F, 1.0F - (t - tg.lastBurst) / 4.0F) : 0.0F;
        float gone = NullEase.inCubic(NullEase.span(tg.hideAt,
                tg.goneAt, t));
        float scale = (1.7F - 0.7F * snap) * (1.0F - gone);
        float a = snap * (1.0F - gone);
        Vec3 c = pos.add(0, h * 0.5, 0);
        double bulge = 1.0 + 0.3 * burst + 0.05 * fight;
        double hx = hw * scale * bulge;
        double hy = h * 0.5 * scale * (1.0 + 0.15 * burst);
        if (fight > 0.0F) {
            // the cage is shoved around from the inside
            int q = (int) (t * 2.0F);
            Random jr = new Random(tg.id * 31L + q);
            c = c.add((jr.nextFloat() - 0.5) * 0.25 * fight, (jr.nextFloat() - 0.5) * 0.1 * fight,
                    (jr.nextFloat() - 0.5) * 0.25 * fight);
        }
        // isolation cage
        float[] cageCol = burst > 0.5F ? new float[]{1.0F, 0.25F, 0.55F} : GREEN;
        NullDraw.wireBox(c, null, hx, hy, hx, 0.03F + 0.03F * fight, cageCol[0], cageCol[1], cageCol[2], a);
        if (tg.isNull && t >= s.tl.isolate() && t < tg.hideAt) {
            // restraints: each corner of the cage is pinned to the lattice
            for (int i = 0; i < 4; i++) {
                double sx = (i & 1) == 0 ? -1 : 1;
                double sz = (i & 2) == 0 ? -1 : 1;
                Vec3 corner = c.add(sx * hx, hy, sz * hx);
                Vec3 anchor = new Vec3(Math.floor(pos.x) + 0.5 + sx * 3.0, gy, Math.floor(pos.z) + 0.5 + sz * 3.0);
                float tension = 0.6F + 0.4F * fight;
                NullDraw.line(true, corner, anchor, 0.035F, GREEN[0], GREEN[1], GREEN[2], a * tension);
                square(anchor, new Vec3(1, 0, 0), new Vec3(0, 0, 1), 0.25, 0.04F, GREEN, a);
            }
            for (int k = 1; k < 4; k++) {
                double yy = c.y - hy + 2 * hy * k / 4.0;
                square(new Vec3(c.x, yy, c.z), new Vec3(1, 0, 0), new Vec3(0, 0, 1), hx, 0.02F, GREEN, a * 0.5F);
            }
        }
        for (int i = 0; i < 8; i++) {
            Vec3 corner = c.add((i & 1) == 0 ? -hx : hx, (i & 2) == 0 ? -hy : hy, (i & 4) == 0 ? -hx : hx);
            NullDraw.line(true, corner.add(-0.06, 0, 0), corner.add(0.06, 0, 0), 0.05F, 1, 1, 1, a);
            NullDraw.line(true, corner.add(0, -0.06, 0), corner.add(0, 0.06, 0), 0.05F, 1, 1, 1, a);
        }
        // the body is held inside a dark cell of the back layer
        if (t < tg.hideAt) {
            NullDraw.flatQuad(true, c.x - hx, c.z - hx, c.x + hx, c.z + hx, pos.y + 0.02, GREEN[0], GREEN[1], GREEN[2], 0.12F * a);
        }
        // projection to the floor + coordinate axes
        Vec3 feet = new Vec3(pos.x, pos.y + 0.02, pos.z);
        if (Math.abs(pos.y - gy) > 0.3) {
            NullDraw.line(true, feet, new Vec3(pos.x, gy, pos.z), 0.02F, GREEN[0], GREEN[1], GREEN[2], 0.6F * a);
        }
        float axis = 0.7F * snap * (1.0F - gone);
        NullDraw.line(true, feet, feet.add(axis, 0, 0), 0.035F, X_AXIS[0], X_AXIS[1], X_AXIS[2], a);
        NullDraw.line(true, feet, feet.add(0, axis, 0), 0.035F, Y_AXIS[0], Y_AXIS[1], Y_AXIS[2], a);
        NullDraw.line(true, feet, feet.add(0, 0, axis), 0.035F, TEAL[0], TEAL[1], TEAL[2], a);
        NullDraw.text("X", feet.add(axis + 0.1, 0, 0), 0.12F, OverrideTint.rgb(0x99FF4C, full), a, true, null, true);
        NullDraw.text("Y", feet.add(0, axis + 0.1, 0), 0.12F, OverrideTint.rgb(0xD9FFD9, full), a, true, null, true);
        NullDraw.text("Z", feet.add(0, 0, axis + 0.1), 0.12F, OverrideTint.rgb(0x26D9BF, full), a, true, null, true);
        // deletion: a scan plane sweeps the body from head to feet
        if (del > 0.0F && del < 1.0F) {
            double y = pos.y + h * (1.0 - NullEase.inCubic(del));
            Vec3 sc = new Vec3(c.x, y, c.z);
            square(sc, new Vec3(1, 0, 0), new Vec3(0, 0, 1), hx * 1.15, 0.06F, new float[]{1, 1, 1}, 1.0F);
            NullDraw.flatQuad(true, c.x - hx, c.z - hx, c.x + hx, c.z + hx, y, GREEN[0], GREEN[1], GREEN[2], 0.35F);
        }
        // labels
        float an = NullEase.span(s.tl.analyze() + tg.index * 0.5F, s.tl.analyze() + tg.index * 0.5F + 6, t);
        if (an <= 0.0F) {
            return;
        }
        Vec3 lab = pos.add(0, h * scale + 0.45, 0);
        String[] lines = {
                "ENTITY_ID " + tg.hex,
                "TYPE " + tg.type,
                String.format(Locale.ROOT, "POS %.1f, %.1f, %.1f", pos.x, pos.y, pos.z)
        };
        float la = (1.0F - gone);
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            int shown = Math.min(l.length(), (int) (an * l.length() * 1.3F));
            NullDraw.text(l.substring(0, shown), lab.add(0, 0.24 * (lines.length - i), 0), 0.13F,
                    i == 0 ? WHITE_RGB : GREEN_RGB, la, true, null, true);
        }
        String status;
        int statusColor = GREEN_RGB;
        if (t < tg.deleteAt) {
            float prog = NullEase.span(s.tl.analyze() + 6, tg.deleteAt, t);
            if (tg.isNull) {
                // the progress stalls halfway on a Null
                prog = Math.min(prog, 0.48F);
            }
            status = bar("REMOVING... ", prog);
        } else if (tg.isNull && t < tg.hideAt) {
            float u = t - tg.deleteAt;
            float left = tg.hideAt - t;
            int flick = (int) (t * 3.0F) % 4;
            if (left <= 14) {
                status = left <= 4 ? "FORCE DELETE ... OK" : bar("FORCE DELETE ", NullEase.span(tg.hideAt - 14, tg.hideAt - 4, t));
                statusColor = WHITE_RGB;
                if (left > 10) {
                    NullDraw.text("OVERRIDE :: ROOT PRIVILEGE", lab.add(0, -0.28, 0), 0.13F, GREEN_RGB, la, true, null, true);
                }
            } else if (u < 6) {
                status = bar("REMOVING... ", 0.48F);
            } else {
                // the deletion is refused and the progress is pushed back
                float back = 0.48F - 0.4F * NullEase.span(6, 20, u) + 0.06F * (float) Math.sin(u * 1.7F);
                status = flick == 0 ? "ACCESS DENIED" : flick == 1 ? "ERR: ENTITY REFUSES TERMINATION"
                        : bar("REMOVING... ", Math.max(0.02F, back));
                statusColor = flick < 2 ? 0xFF3A7A : GREEN_RGB;
            }
        } else {
            status = "ENTITY DELETED";
            statusColor = WHITE_RGB;
        }
        boolean blink = t >= tg.deleteAt && ((int) (t * 2)) % 3 == 0;
        NullDraw.text(status, lab, 0.15F, statusColor, la * (blink ? 0.5F : 1.0F), true, null, true);
    }

    private static String bar(String head, float prog) {
        int bars = Math.round(prog * 10);
        StringBuilder sb = new StringBuilder(head).append('[');
        for (int i = 0; i < 10; i++) {
            sb.append(i < bars ? '#' : '-');
        }
        return sb.append("] ").append(Math.round(prog * 100)).append('%').toString();
    }

    static {
        NullFx.registerEmitter(EMITTER);
        NullFx.controller = CONTROLLER;
    }
}
