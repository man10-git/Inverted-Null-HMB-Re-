package com.hmbre.nullboss.client;

import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAttack;
import com.hmbre.nullboss.NullBoss;
import com.hmbre.nullboss.NullState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Inverted Null renderer. The model is the vanilla player model with the provided skin; the
 * effort goes into the shader (phase surfaces), procedural animation and afterimages.
 */
public class InvertedNullRenderer extends EntityRenderer<InvertedNullEntity> {

    /** Per-entity data captured during the entity pass, replayed by the glow pass. */
    public static final class Frame {
        public final Matrix4f pose = new Matrix4f();
        public final Matrix3f normal = new Matrix3f();
        public final Matrix4f head = new Matrix4f();
        public float partial;
        public long frame;
    }

    public static final class Snap {
        final double x;
        final double y;
        final double z;
        final float yaw;

        Snap(double x, double y, double z, float yaw) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
        }
    }

    private static final long FRAMES_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, Frame>>lay(new HashMap<Integer, Frame>());

    public static com.hmbre.agent.Vault.Cell<Map<Integer, Frame>> FRAMES() {
        return new com.hmbre.agent.Vault.Cell<>(FRAMES_AT);
    }

    private static final long HISTORY_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, Deque<Snap>>>lay(new HashMap<Integer, Deque<Snap>>());

    public static com.hmbre.agent.Vault.Cell<Map<Integer, Deque<Snap>>> HISTORY() {
        return new com.hmbre.agent.Vault.Cell<>(HISTORY_AT);
    }

    public static long frameIndex;

    /** The current renderer (replaced by every resource reload). */
    @com.hmbre.agent.Firm
    private static InvertedNullRenderer instance;

    private final PlayerModel<InvertedNullEntity> model;

    public InvertedNullRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
        this.model = new PlayerModel<>(ctx.bakeLayer(ModelLayers.PLAYER), false);
        this.shadowRadius = 0.0F;
        instance = this;
    }

    @Override
    public ResourceLocation getTextureLocation(InvertedNullEntity entity) {
        return NullBoss.SKIN;
    }

    @Override
    public boolean shouldRender(InvertedNullEntity e, Frustum frustum, double x, double y, double z) {
        return true;
    }

    /** Client tick: record positions for afterimages. */
    public static void recordHistory(InvertedNullEntity e) {
        Deque<Snap> d = HISTORY().get().computeIfAbsent(e.getId(), k -> new ArrayDeque<>());
        d.addFirst(new Snap(e.getX(), e.getY(), e.getZ(), e.yBodyRot));
        while (d.size() > 12) {
            d.removeLast();
        }
    }

    public static void prune(java.util.Set<Integer> alive) {
        for (Iterator<Integer> it = HISTORY().get().keySet().iterator(); it.hasNext(); ) {
            if (!alive.contains(it.next())) {
                it.remove();
            }
        }
        FRAMES().get().keySet().removeIf(id -> !alive.contains(id));
    }

    public static InvertedNullRenderer instance() {
        return instance;
    }

    /** The entity pass draws nothing for a Null in the world: {@link NullPresence} draws its body. */
    @Override
    public void render(InvertedNullEntity e, float yaw, float partial, PoseStack ps,
                       MultiBufferSource buffers, int light) {
        hmbguard.Guardian.flush();
        if (!NullPresence.draws(e)) {
            renderBody(e, partial, ps, buffers);
        }
    }

    public void renderBody(InvertedNullEntity e, float partial, PoseStack ps, MultiBufferSource buffers) {
        Frame f = FRAMES().get().computeIfAbsent(e.getId(), k -> new Frame());
        f.pose.set(ps.last().pose());
        f.normal.set(ps.last().normal());
        f.partial = partial;
        f.frame = frameIndex;
        drawBody(e, partial, ps, buffers, false, f);
    }

    /** Replays the body into the emission buffer. */
    public void renderGlow(InvertedNullEntity e, Frame f, MultiBufferSource buffers) {
        PoseStack ps = new PoseStack();
        ps.last().pose().set(f.pose);
        ps.last().normal().set(f.normal);
        drawBody(e, f.partial, ps, buffers, true, null);
    }

    // =====================================================================================

    private void drawBody(InvertedNullEntity e, float partial, PoseStack ps, MultiBufferSource buffers,
                          boolean glow, Frame capture) {
        Anim a = animate(e, partial);
        float phaseVis = NullFx.phaseVis(e, partial);
        float r = Mth.clamp(phaseVis / 4.0F, 0.0F, 1.0F);

        float bodyYaw = Mth.rotLerp(partial, e.yBodyRotO, e.yBodyRot);
        ps.pushPose();
        ps.translate(a.ox, a.sink + a.oy, a.oz);
        ps.mulPose(Axis.YP.rotationDegrees(180.0F - bodyYaw - a.yawJ));
        ps.mulPose(Axis.XP.rotationDegrees(-a.lean));
        ps.mulPose(Axis.ZP.rotationDegrees(a.roll));
        ps.scale(-1.0F, -1.0F, 1.0F);
        ps.translate(0.0D, -1.501D, 0.0D);

        if (a.visible) {
            this.model.renderToBuffer(ps, buffers.getBuffer(glow ? NullRenderTypes.BODY_GLOW : NullRenderTypes.BODY),
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, r, a.glitch, a.dissolve, 1.0F);
        }
        if (capture != null) {
            ps.pushPose();
            this.model.head.translateAndRotate(ps);
            capture.head.set(ps.last().pose());
            ps.popPose();
        }
        ps.popPose();

        // ---- afterimages: short, accent coloured, from recorded positions
        Deque<Snap> hist = HISTORY().get().get(e.getId());
        boolean blinkGhost = e.tickCount - e.clientBlinkTick < 14;
        if (a.visible && hist != null && (phaseVis >= 1.6F || blinkGhost) && e.getState() == NullState.FIGHT) {
            double cx = Mth.lerp(partial, e.xo, e.getX());
            double cy = Mth.lerp(partial, e.yo, e.getY());
            double cz = Mth.lerp(partial, e.zo, e.getZ());
            int i = 0;
            for (Snap s : hist) {
                i++;
                if (i < 2 || (i & 1) == 1) {
                    continue;
                }
                double dx = s.x - cx;
                double dy = s.y - cy;
                double dz = s.z - cz;
                if (dx * dx + dy * dy + dz * dz < 0.02D) {
                    continue;
                }
                float alpha = 0.42F * (1.0F - i / 13.0F);
                ghost(ps, buffers, glow, dx, dy + a.sink, dz, s.yaw, a, r, alpha);
            }
            if (blinkGhost) {
                float u = (e.tickCount - e.clientBlinkTick + partial) / 14.0F;
                ghost(ps, buffers, glow, e.clientBlinkX - cx, e.clientBlinkY - cy, e.clientBlinkZ - cz,
                        bodyYaw, a, r, 0.6F * (1.0F - u));
            }
        }
    }

    private void ghost(PoseStack ps, MultiBufferSource buffers, boolean glow, double dx, double dy, double dz,
                       float yaw, Anim a, float r, float alpha) {
        if (alpha <= 0.01F) {
            return;
        }
        ps.pushPose();
        ps.translate(dx, dy, dz);
        ps.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
        ps.mulPose(Axis.XP.rotationDegrees(-a.lean));
        ps.scale(-1.0F, -1.0F, 1.0F);
        ps.translate(0.0D, -1.501D, 0.0D);
        this.model.renderToBuffer(ps, buffers.getBuffer(glow ? NullRenderTypes.GHOST_GLOW : NullRenderTypes.GHOST),
                LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, r, 0.0F, 0.0F, Math.min(0.98F, alpha));
        ps.popPose();
    }

    // =====================================================================================
    // Procedural animation
    // =====================================================================================

    private static final class Anim {
        float sink;
        float lean;
        float roll;
        float glitch;
        float dissolve;
        /** Whole-body glitch offset (blocks) and yaw snap (degrees). */
        float ox;
        float oy;
        float oz;
        float yawJ;
        boolean visible = true;
    }

    /**
     * Whole-body stutter: the entire figure snaps to a wrong transform for a frame or two,
     * as if its position data were corrupted. Steps every 2 ticks, so the motion is choppy.
     */
    private static void bodyJitter(Anim a, float age, float amount, float chance) {
        if (amount <= 0.0F) {
            return;
        }
        int q = (int) (age * 0.5F);
        if (hash(q, 51) > chance) {
            return;
        }
        a.ox += (hash(q, 52) - 0.5F) * 0.42F * amount;
        a.oy += (hash(q, 53) - 0.5F) * 0.16F * amount;
        a.oz += (hash(q, 54) - 0.5F) * 0.42F * amount;
        a.yawJ += (hash(q, 55) - 0.5F) * 34.0F * amount;
        a.roll += (hash(q, 56) - 0.5F) * 14.0F * amount;
        a.lean += (hash(q, 57) - 0.5F) * 10.0F * amount;
        a.glitch = Math.max(a.glitch, 0.35F + 0.4F * hash(q, 58) * amount);
    }

    private static void resetParts(PlayerModel<InvertedNullEntity> m) {
        // setupAnim does not reset every channel (head/body zRot, offsets): start clean each
        // frame so per-part twitches can never accumulate
        m.head.resetPose();
        m.hat.resetPose();
        m.body.resetPose();
        m.jacket.resetPose();
        m.rightArm.resetPose();
        m.leftArm.resetPose();
        m.rightSleeve.resetPose();
        m.leftSleeve.resetPose();
        m.rightLeg.resetPose();
        m.leftLeg.resetPose();
        m.rightPants.resetPose();
        m.leftPants.resetPose();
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

    private Anim animate(InvertedNullEntity e, float partial) {
        PlayerModel<InvertedNullEntity> m = this.model;
        Anim a = new Anim();
        float age = e.tickCount + partial;
        float headYaw = Mth.rotLerp(partial, e.yHeadRotO, e.yHeadRot) - Mth.rotLerp(partial, e.yBodyRotO, e.yBodyRot);
        float headPitch = Mth.lerp(partial, e.xRotO, e.getXRot());
        float limb = e.walkAnimation.position(partial);
        float limbAmt = Math.min(1.0F, e.walkAnimation.speed(partial));

        resetParts(m);
        m.attackTime = e.getAttackAnim(partial);
        m.riding = false;
        m.young = false;
        m.crouching = false;
        // "動きは静か": walk cycle damped
        m.setupAnim(e, limb, limbAmt * 0.55F, age, headYaw, headPitch);
        // quiet stance: arms slightly away from the body, no swinging when idle
        m.rightArm.zRot += 0.07F;
        m.leftArm.zRot -= 0.07F;
        m.rightArm.xRot *= 0.6F;
        m.leftArm.xRot *= 0.6F;

        NullState state = e.getState();
        float st = e.stateTime(partial);
        // hurt: parts turn into noise briefly
        if (e.hurtTime > 0) {
            a.glitch = Math.max(a.glitch, (e.hurtTime - partial) / 10.0F * 0.8F);
        }

        switch (state) {
            case EMERGE -> emerge(m, a, st, age, headPitch);
            case EXPAND -> {
                bodyJitter(a, age, 1.0F, st < 10 ? 0.7F : 0.4F);
                float k = 1.0F - smooth(4.0F, 26.0F, st);
                float open = smooth(0.0F, 3.0F, st) * k;
                m.rightArm.zRot += 1.45F * open;
                m.leftArm.zRot -= 1.45F * open;
                m.rightArm.xRot -= 0.3F * open;
                m.leftArm.xRot -= 0.3F * open;
                m.head.xRot -= 0.5F * open;
                a.glitch = Math.max(a.glitch, st < 8 ? 0.6F : 0.0F);
            }
            case CORRUPT -> {
                // observing, while its whole existence stutters: the body snaps as a unit
                m.head.zRot = 0.18F * smooth(10.0F, 60.0F, st);
                float build = 0.45F + 0.55F * smooth(NullState.CO_SKY, NullState.CO_GLITCH, st);
                bodyJitter(a, age, build, 0.3F + 0.35F * build);
                if (st > NullState.CO_GLITCH && st < NullState.CO_FULL) {
                    bodyJitter(a, age + 1.0F, 1.2F, 0.75F);
                    a.glitch = Math.max(a.glitch, 0.35F + 0.4F * hash((int) age, 3));
                }
            }
            case FIGHT -> fight(e, m, a, partial, age);
            case DYING -> {
                float d = (e.deathTime + partial) / NullState.DYING.duration;
                m.rightArm.xRot = 0.1F;
                m.leftArm.xRot = 0.1F;
                m.rightArm.zRot = 0.25F + 0.3F * d;
                m.leftArm.zRot = -0.25F - 0.3F * d;
                m.head.xRot = -0.4F * d;
                a.sink = 0.6F * smooth(0.0F, 1.0F, d);
                a.glitch = 0.3F + 0.6F * d;
                a.dissolve = smooth(0.25F, 1.0F, d);
                a.roll = (hash((int) age, 9) - 0.5F) * 6.0F * d;
            }
        }

        // phase 4 contour collapse: occasional twitch of a limb
        float phaseVis = NullFx.phaseVis(e, partial);
        if (phaseVis > 3.3F && state == NullState.FIGHT) {
            int tick = (int) age;
            if (hash(tick / 3, 41) > 0.82F) {
                ModelPart part = switch ((int) (hash(tick / 3, 42) * 4)) {
                    case 0 -> m.head;
                    case 1 -> m.rightArm;
                    case 2 -> m.leftArm;
                    default -> m.body;
                };
                part.xRot += (hash(tick / 3, 43) - 0.5F) * 0.22F;
                part.zRot += (hash(tick / 3, 44) - 0.5F) * 0.22F;
            }
            bodyJitter(a, age, (phaseVis - 3.3F) / 0.7F * 0.8F, 0.22F);
        }

        // being deleted from outside (OVERRIDE): it resists - violent convulsions
        float[] sg = NullFx.struggle(e.getId(), partial);
        if (sg != null && sg[0] > 0.0F) {
            float k = sg[0];
            int q = (int) (age * 2.0F);
            m.head.xRot += (hash(q, 61) - 0.5F) * 1.3F * k;
            m.head.yRot += (hash(q, 62) - 0.5F) * 1.6F * k;
            m.head.zRot += (hash(q, 63) - 0.5F) * 0.9F * k;
            // arms thrash outwards, as if pushing the cage away
            m.rightArm.xRot += -1.2F * k + (hash(q, 64) - 0.5F) * 1.4F * k;
            m.leftArm.xRot += -1.2F * k + (hash(q, 65) - 0.5F) * 1.4F * k;
            m.rightArm.zRot += 0.6F * k + (hash(q, 66) - 0.5F) * 0.8F * k;
            m.leftArm.zRot -= 0.6F * k + (hash(q, 67) - 0.5F) * 0.8F * k;
            m.rightLeg.xRot += (hash(q, 68) - 0.5F) * 0.7F * k;
            m.leftLeg.xRot += (hash(q, 69) - 0.5F) * 0.7F * k;
            m.body.xRot += (hash(q, 70) - 0.5F) * 0.35F * k;
            // stutter every half tick (bodyJitter steps every 2 units of the given age)
            bodyJitter(a, age * 4.0F, 1.6F * k, 0.85F);
            a.glitch = Math.max(a.glitch, 0.5F + 0.5F * k);
            a.dissolve = Math.max(a.dissolve, sg[1]);
        }
        if (sg != null && sg[1] >= 0.999F) {
            a.visible = false;
        }

        // overlays follow their parents
        m.hat.copyFrom(m.head);
        m.jacket.copyFrom(m.body);
        m.leftSleeve.copyFrom(m.leftArm);
        m.rightSleeve.copyFrom(m.rightArm);
        m.leftPants.copyFrom(m.leftLeg);
        m.rightPants.copyFrom(m.rightLeg);
        return a;
    }

    private void emerge(PlayerModel<InvertedNullEntity> m, Anim a, float st, float age, float headPitch) {
        // Phase A: deep in the rift, only the eyes
        if (st < NullState.EM_EYES) {
            a.visible = false;
            a.sink = -4.0F;
            return;
        }
        if (st < NullState.EM_HANDS) {
            a.sink = -3.3F + 0.25F * smooth(NullState.EM_EYES, NullState.EM_HANDS, st);
            a.dissolve = 0.93F;
            a.glitch = 0.2F;
            m.head.xRot = -0.55F;
            return;
        }
        // Phase B: hands grab the edge
        float grab = smooth(NullState.EM_HANDS, NullState.EM_HANDS + 10, st);
        float crawl = Mth.clamp((st - NullState.EM_CRAWL) / (NullState.EM_STAND - NullState.EM_CRAWL), 0.0F, 1.0F);
        // three pulls: hand-over-hand rising
        float steps = 3.0F;
        float k = crawl * steps;
        float pull = (Mth.floor(k) + smooth(0.15F, 0.85F, k - Mth.floor(k))) / steps;
        if (crawl >= 1.0F) {
            pull = 1.0F;
        }
        a.sink = Mth.lerp(grab, -3.05F, -2.25F) * (1.0F - pull);
        a.dissolve = Mth.lerp(grab, 0.9F, 0.0F) * (1.0F - smooth(0.0F, 0.2F, crawl)) * 0.8F;
        // body leans forward over the rim while climbing, straightens when standing
        a.lean = 28.0F * Mth.sin(crawl * Mth.PI) + 10.0F * (1.0F - grab);
        // arms: raised overhead, then pushing down on the ground
        float armUp = -2.9F;
        float armPush = -0.35F;
        float alt = (Mth.floor(k) & 1) == 0 ? 1.0F : -1.0F;
        float armR = Mth.lerp(pull, armUp, armPush) + 0.25F * alt * (crawl < 1 ? 1 : 0);
        float armL = Mth.lerp(pull, armUp, armPush) - 0.25F * alt * (crawl < 1 ? 1 : 0);
        float settle = smooth(NullState.EM_STAND, NullState.EM_STAND + 14, st);
        m.rightArm.xRot = Mth.lerp(settle, armR, 0.0F);
        m.leftArm.xRot = Mth.lerp(settle, armL, 0.0F);
        m.rightArm.zRot = Mth.lerp(settle, 0.35F, 0.07F);
        m.leftArm.zRot = Mth.lerp(settle, -0.35F, -0.07F);
        m.rightLeg.xRot = 0.5F * (1.0F - settle) * Mth.sin(crawl * 9.0F);
        m.leftLeg.xRot = -0.5F * (1.0F - settle) * Mth.sin(crawl * 9.0F);
        m.head.xRot = Mth.lerp(settle, -0.7F, headPitch * Mth.DEG_TO_RAD);
        // unstable existence: parts switch between body and digital noise
        float flick = hash((int) (age * 0.5F), 7);
        a.glitch = (1.0F - settle) * (flick > 0.6F ? 0.75F : 0.12F);
        // standing: the whole figure starts to stutter until the space is deployed
        bodyJitter(a, age, settle * 0.8F, 0.35F + 0.25F * settle);
    }

    private void fight(InvertedNullEntity e, PlayerModel<InvertedNullEntity> m, Anim a, float partial, float age) {
        float pt = e.phaseTime(partial);
        if (pt < 36.0F) {
            // phase shift: limitation released - convulsion
            float u = 1.0F - pt / 36.0F;
            int tick = (int) age;
            m.head.xRot += (hash(tick / 2, 1) - 0.5F) * 0.4F * u;
            m.head.yRot += (hash(tick / 2, 2) - 0.5F) * 0.4F * u;
            m.rightArm.zRot += 0.9F * u + (hash(tick / 2, 3) - 0.5F) * 0.25F * u;
            m.leftArm.zRot -= 0.9F * u + (hash(tick / 2, 4) - 0.5F) * 0.25F * u;
            bodyJitter(a, age, u * 1.2F, 0.75F);
            a.glitch = Math.max(a.glitch, 0.8F * u);
            a.sink = 0.25F * Mth.sin(u * Mth.PI);
        }
        if (e.isNoGravity()) {
            // free flight: legs trail, arms float out, the body leans into its speed
            double vx = e.getX() - e.xo;
            double vz = e.getZ() - e.zo;
            double hs = Math.sqrt(vx * vx + vz * vz);
            float lean = (float) Math.min(1.0D, hs * 2.2D);
            float bob = Mth.sin(age * 0.12F);
            m.rightLeg.xRot = 0.35F * lean + 0.12F + bob * 0.06F;
            m.leftLeg.xRot = 0.55F * lean + 0.22F - bob * 0.06F;
            m.rightLeg.yRot = 0.0F;
            m.leftLeg.yRot = 0.0F;
            m.rightLeg.zRot = 0.06F;
            m.leftLeg.zRot = -0.06F;
            m.rightArm.zRot += 0.25F + bob * 0.05F;
            m.leftArm.zRot -= 0.25F + bob * 0.05F;
            m.rightArm.xRot = 0.3F * lean;
            m.leftArm.xRot = 0.3F * lean;
            a.lean += 22.0F * lean;
        }
        NullAttack atk = e.getAttack();
        if (atk == NullAttack.NONE || e.attacksWithoutMotion()) {
            return;
        }
        float t = e.attackTime(partial);
        float w = e.getAttackWindup();
        float charge = Mth.clamp(t / w, 0.0F, 1.0F);
        float release = smooth(w, w + 4.0F, t);
        float end = 1.0F - smooth(w + atk.active - 8.0F, w + atk.active, t);
        switch (atk) {
            case BINARY_BEAM -> {
                // right arm aims along the beam, left arm braces
                float aim = smooth(0.0F, 10.0F, t) * end;
                m.rightArm.xRot = Mth.lerp(aim, m.rightArm.xRot, -Mth.HALF_PI + m.head.xRot);
                m.rightArm.yRot = Mth.lerp(aim, m.rightArm.yRot, m.head.yRot);
                m.leftArm.xRot = Mth.lerp(aim, m.leftArm.xRot, 0.35F);
                m.leftArm.zRot = Mth.lerp(aim, m.leftArm.zRot, -0.45F);
                a.lean = -6.0F * release * end;
            }
            case GLITCH_BURST -> {
                float in = smooth(0.0F, w, t) * (1.0F - release);
                float out = release * end;
                m.rightArm.xRot = -0.9F * in;
                m.leftArm.xRot = -0.9F * in;
                m.rightArm.yRot = -0.6F * in;
                m.leftArm.yRot = 0.6F * in;
                m.rightArm.zRot += 1.3F * out;
                m.leftArm.zRot -= 1.3F * out;
                m.head.xRot -= 0.35F * out;
            }
            case DATA_PRISON -> {
                float reach = smooth(0.0F, w * 0.7F, t) * end;
                m.rightArm.xRot = Mth.lerp(reach, m.rightArm.xRot, -1.65F + 0.6F * release);
                m.rightArm.yRot = Mth.lerp(reach, m.rightArm.yRot, m.head.yRot);
            }
            case WORLD_CORRUPTION -> {
                float raise = charge * (1.0F - release);
                float slam = release * end;
                m.rightArm.xRot = Mth.lerp(raise, m.rightArm.xRot, -2.9F) + 0.4F * slam;
                m.leftArm.xRot = Mth.lerp(raise, m.leftArm.xRot, -2.9F) + 0.4F * slam;
                a.lean = 22.0F * slam;
                a.sink = -0.25F * slam;
            }
            case DIMENSIONAL_GRID -> {
                float spread = smooth(0.0F, 10.0F, t) * end;
                m.rightArm.zRot = Mth.lerp(spread, m.rightArm.zRot, 1.5F);
                m.leftArm.zRot = Mth.lerp(spread, m.leftArm.zRot, -1.5F);
                m.rightArm.xRot = Mth.lerp(spread, m.rightArm.xRot, 0.0F);
                m.leftArm.xRot = Mth.lerp(spread, m.leftArm.xRot, 0.0F);
                m.head.xRot = Mth.lerp(spread, m.head.xRot, -0.45F);
            }
            case DATA_SPIKE -> {
                // points at the ground under the target, then yanks upward
                float point = smooth(0.0F, w * 0.6F, t) * (1.0F - release) * end;
                float yank = release * end;
                m.rightArm.xRot = Mth.lerp(point, m.rightArm.xRot, -0.6F) - 2.2F * yank;
                m.rightArm.yRot = Mth.lerp(point, m.rightArm.yRot, m.head.yRot);
                m.head.xRot = Mth.lerp(point, m.head.xRot, 0.5F);
                a.lean = 8.0F * point - 6.0F * yank;
            }
            case BINARY_ORBIT -> {
                float spread = smooth(0.0F, w * 0.5F, t) * (1.0F - release);
                float thrust = release * end;
                m.rightArm.zRot = Mth.lerp(spread, m.rightArm.zRot, 1.2F);
                m.leftArm.zRot = Mth.lerp(spread, m.leftArm.zRot, -1.2F);
                m.rightArm.xRot = Mth.lerp(thrust, m.rightArm.xRot, -Mth.HALF_PI + m.head.xRot);
                m.leftArm.xRot = Mth.lerp(thrust, m.leftArm.xRot, -Mth.HALF_PI + m.head.xRot);
                m.rightArm.yRot = Mth.lerp(thrust, m.rightArm.yRot, -0.25F);
                m.leftArm.yRot = Mth.lerp(thrust, m.leftArm.yRot, 0.25F);
            }
            case DATA_RAIN -> {
                float raise = smooth(0.0F, w * 0.7F, t) * end;
                m.rightArm.xRot = Mth.lerp(raise, m.rightArm.xRot, -3.0F);
                m.leftArm.xRot = Mth.lerp(raise, m.leftArm.xRot, -3.0F);
                m.rightArm.zRot = Mth.lerp(raise, m.rightArm.zRot, 0.35F);
                m.leftArm.zRot = Mth.lerp(raise, m.leftArm.zRot, -0.35F);
                m.head.xRot = Mth.lerp(raise, m.head.xRot, -0.7F);
            }
            case REALITY_OVERWRITE -> {
                // rises into the air with arms open while the structure unfolds
                float rise = com.hmbre.nullboss.NullEase.outCubic(t / w) * end;
                m.rightArm.zRot = Mth.lerp(rise, m.rightArm.zRot, 1.35F);
                m.leftArm.zRot = Mth.lerp(rise, m.leftArm.zRot, -1.35F);
                m.rightArm.xRot = Mth.lerp(rise, m.rightArm.xRot, -0.25F);
                m.leftArm.xRot = Mth.lerp(rise, m.leftArm.xRot, -0.25F);
                m.head.xRot = Mth.lerp(rise, m.head.xRot, -0.35F);
                m.rightLeg.xRot = 0.15F * rise;
                m.leftLeg.xRot = 0.05F * rise;
                a.sink = 2.2F * rise + 0.08F * Mth.sin(age * 0.12F) * rise;
            }
            case NULL_FIELD -> {
                float k = smooth(0.0F, 14.0F, t) * end;
                m.rightArm.zRot = Mth.lerp(k, m.rightArm.zRot, 0.5F);
                m.leftArm.zRot = Mth.lerp(k, m.leftArm.zRot, -0.5F);
                m.head.xRot = Mth.lerp(k, m.head.xRot, 0.45F);
                a.sink = 0.45F * k + 0.05F * Mth.sin(age * 0.15F) * k;
            }
            default -> { }
        }
    }
}
