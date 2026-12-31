package com.hmbre.client.firewall;

import com.hmbre.firewall.FirewallBarrierTimeline;
import com.hmbre.firewall.FirewallEase;
import com.hmbre.firewall.FirewallGeometry;
import com.hmbre.network.FirewallVisualPacket;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullboss.client.NullParticles;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FIREWALL emission and world VFX. The accessory layer records its body pose every frame; the
 * Null render pipeline then replays the emissive parts into the bloom buffer and draws thick
 * edges, impact ripples, hex rings and data glyphs in world space.
 */
final class FirewallGlow {

    private static final float[] GREEN = {0.25F, 1.0F, 0.5F};
    private static final float[] CYAN = {0.35F, 1.0F, 0.95F};

    private static final class Entry {
        UUID id;
        FirewallAccessoryModel model;
        Matrix4f pose;
        Matrix3f normal;
        FirewallEffect effect;
        float time;
        Vec3 feet;
    }

    private static final long ENTRIES_AT =
            com.hmbre.agent.Vault.Cell.<List<Entry>>lay(new ArrayList<Entry>());

    private static com.hmbre.agent.Vault.Cell<List<Entry>> ENTRIES() {
        return new com.hmbre.agent.Vault.Cell<>(ENTRIES_AT);
    }

    private static final long LAST_TICK_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Integer>>lay(new HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Integer>> LAST_TICK() {
        return new com.hmbre.agent.Vault.Cell<>(LAST_TICK_AT);
    }

    @com.hmbre.agent.Firm
    private static Matrix4f invView = new Matrix4f();

    static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return !ENTRIES().get().isEmpty();
        }

        @Override
        public void drawGlow(Vec3 cam, float partial, MultiBufferSource.BufferSource buffers, RenderTarget main) {
            if (com.hmbre.config.HmbClientConfig.performance()) {
                return; // performance mode: no emission replay of the model
            }
            MultiBufferSource glow = FirewallRenderTypes.glowSource(buffers);
            for (Entry e : ENTRIES().get()) {
                e.model.update(e.id, e.effect, e.time);
                PoseStack ps = new PoseStack();
                ps.last().pose().set(e.pose);
                ps.last().normal().set(e.normal);
                FirewallBackLayer.draw(e.model, ps, glow, 0xF000F0, null, e.effect, e.time, true);
            }
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            invView = new Matrix4f(NullFx.view()).invert();
            for (Entry e : ENTRIES().get()) {
                e.model.update(e.id, e.effect, e.time);
                renderEntry(e, glow);
            }
            if (glow) {
                ENTRIES().get().clear();
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }

    private FirewallGlow() {}

    static void record(AbstractClientPlayer player, FirewallAccessoryModel model, PoseStack bodyPose,
                       FirewallEffect effect, float time) {
        if (FirewallClientEffects.hidden(player.getUUID())) {
            return; // the figure in the inventory
        }
        if (ENTRIES().get().size() > 32) {
            ENTRIES().get().clear();
        }
        Entry e = new Entry();
        e.id = player.getUUID();
        e.model = model;
        e.pose = new Matrix4f(bodyPose.last().pose());
        e.normal = new Matrix3f(bodyPose.last().normal());
        e.effect = effect;
        e.time = time;
        float partial = time - (float) Math.floor(time);
        e.feet = player.getPosition(partial);
        ENTRIES().get().add(e);
    }

    // ---------------------------------------------------------------------------------------

    /** Body pose space -> world. */
    private static Vec3 world(Vec3 cam, Matrix4f pose, float x, float y, float z) {
        Vector4f v = new Vector4f(x, y, z, 1.0F);
        pose.transform(v);
        invView.transform(v);
        return new Vec3(cam.x + v.x, cam.y + v.y, cam.z + v.z);
    }

    private static Matrix4f barrierPose(Entry e) {
        Matrix4f m = new Matrix4f(e.pose).translate(0.0F, 0.55F, 0.0F);
        float spin = FirewallAnimator.barrierSpin(e.effect, e.time);
        if (spin != 0.0F) {
            m.rotateY(spin);
        }
        return m;
    }

    private static void renderEntry(Entry e, boolean glow) {
        Vec3 cam = NullDraw.cam;
        FirewallEffect fx = e.effect;
        // idle: a faint hex ring that breathes around the feet
        float breathe = 0.5F + 0.5F * (float) Math.sin(e.time * 0.12F);
        if (!com.hmbre.config.HmbClientConfig.performance()) hexRing(e.feet.add(0, 0.03, 0), 0.9 + 0.05 * breathe, 0.025F, GREEN, 0.18F + 0.1F * breathe, e.time * 0.02F);
        if (fx == null) {
            LAST_TICK().get().remove(e.id);
            return;
        }
        float t = fx.elapsed(e.time);
        int tick = (int) t;
        Integer last = LAST_TICK().get().get(e.id);
        boolean fresh = !glow && (last == null || last != tick);
        int prev = last == null ? -1 : last;
        if (!glow) {
            LAST_TICK().get().put(e.id, tick);
        }
        if (fx.type == FirewallVisualPacket.Type.STRONGATTACK) {
            renderStrong(e, fx, t, cam, fresh, prev, tick);
        } else {
            renderMini(e, fx, t, cam, fresh, prev, tick);
        }
    }

    private static boolean crossed(int prev, int tick, int at) {
        return prev < at && tick >= at;
    }

    private static void renderMini(Entry e, FirewallEffect fx, float t, Vec3 cam, boolean fresh, int prev, int tick) {
        if (t >= FirewallEffect.MINI_END_TICK) {
            return;
        }
        Matrix4f m = new Matrix4f(e.pose).translate(0.0F, 0.45F, 0.30F).translate(0.0F, 0.0F, 0.45F);
        Vector3f c = e.model.shieldCentre(fx.selectedCore, new Vector3f());
        Vec3 centre = world(cam, m, c.x, c.y, c.z);
        // the shield normal in world space: direction is body-local with y up, pose space is y down
        Vec3 tip = world(cam, m, c.x + fx.direction.x, c.y - fx.direction.y, c.z + fx.direction.z);
        Vec3 n = tip.subtract(centre).normalize();
        Vec3 up = Math.abs(n.y) > 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 u = n.cross(up).normalize();
        Vec3 v = u.cross(n).normalize();
        Vec3 hit = centre.add(n.scale(0.08));
        float life = 1.0F - FirewallEase.smoothStep(t / FirewallEffect.MINI_PANEL_END_TICK);
        // impact ripples: three concentric hexagons expanding from the hit point
        for (int k = 0; k < 3; k++) {
            float u0 = (t - k * 3.0F) / 16.0F;
            if (u0 <= 0.0F || u0 >= 1.0F) {
                continue;
            }
            float r = 0.1F + FirewallEase.easeOutCubic(u0) * (0.9F + k * 0.25F);
            hexPlane(hit, u, v, r, 0.035F, k == 0 ? CYAN : GREEN, (1.0F - u0) * 0.9F, k * 0.3F);
        }
        // flash at the hit
        float flash = Math.max(0.0F, 1.0F - t / 5.0F);
        if (flash > 0.0F) {
            NullDraw.quad(true, hit.add(u.scale(-0.35 * flash)).add(v.scale(-0.35 * flash)),
                    hit.add(u.scale(0.35 * flash)).add(v.scale(-0.35 * flash)),
                    hit.add(u.scale(0.35 * flash)).add(v.scale(0.35 * flash)),
                    hit.add(u.scale(-0.35 * flash)).add(v.scale(0.35 * flash)),
                    CYAN[0], CYAN[1], CYAN[2], flash);
        }
        // the shield outline, drawn thick for the bloom
        if (life > 0.02F) {
            hexPlane(centre, u, v, 0.62F * FirewallAnimator.localShieldScale(fx, e.time) / 1.65F, 0.03F, GREEN, life, 0.0F);
            NullDraw.text("DAMAGE BLOCKED", centre.add(v.scale(0.75)), 0.09F, 0x66FFAA,
                    life * Math.min(1.0F, t / 3.0F), true, null, true);
        }
        if (fresh && crossed(prev, tick, 0)) {
            burst(hit, n, 18, 0.12F, false);
        }
        if (fresh && tick < 10 && tick % 2 == 0 && !com.hmbre.config.HmbClientConfig.performance()) {
            burst(hit, n, 3, 0.05F, true);
        }
    }

    private static void renderStrong(Entry e, FirewallEffect fx, float t, Vec3 cam, boolean fresh, int prev, int tick) {
        float alpha = FirewallAnimator.barrierAlpha(fx, e.time);
        float flash = FirewallAnimator.barrierFlash(fx, e.time);
        Matrix4f bm = barrierPose(e);
        float radius = FirewallAnimator.barrierRadius();
        Vec3 centre = world(cam, bm, 0, 0, 0);
        if (alpha > 0.0F) {
            // thick glowing edges with travelling data pulses
            int index = 0;
            for (FirewallGeometry.Edge edge : FirewallGeometry.edges()) {
                float progress = FirewallBarrierTimeline.edgeProgress(index, t);
                boolean cyan = index % 5 == 0;
                index++;
                if (progress <= 0.0F) {
                    continue;
                }
                FirewallGeometry.Vertex a = FirewallGeometry.vertices().get(edge.a());
                FirewallGeometry.Vertex b = FirewallGeometry.vertices().get(edge.b());
                Vec3 pa = world(cam, bm, a.x() * radius, -a.y() * radius, a.z() * radius);
                Vec3 pb = world(cam, bm, b.x() * radius, -b.y() * radius, b.z() * radius);
                Vec3 pe = pa.add(pb.subtract(pa).scale(progress));
                float[] col = cyan ? CYAN : GREEN;
                NullDraw.glowLine(pa, pe, 0.022F + flash * 0.02F, col[0], col[1], col[2], Math.min(1.0F, 0.75F * alpha + flash));
                float s = ((e.time * 0.05F + index * 0.37F) % 1.0F);
                if (s < progress) {
                    Vec3 p = pa.add(pb.subtract(pa).scale(s));
                    Vec3 p2 = pa.add(pb.subtract(pa).scale(Math.min(progress, s + 0.12F)));
                    NullDraw.line(true, p, p2, 0.05F, 1.0F, 1.0F, 1.0F, 0.8F * alpha);
                }
            }
            // vertex nodes
            for (FirewallGeometry.Vertex vtx : FirewallGeometry.vertices()) {
                Vec3 p = world(cam, bm, vtx.x() * radius, -vtx.y() * radius, vtx.z() * radius);
                float k = FirewallEase.easeOutCubic(t / FirewallBarrierTimeline.CORE_TRAVEL_TICKS);
                NullDraw.ring(true, p, cameraRight(p), cameraUp(p), 0.06 + flash * 0.08, 6, 0.025F,
                        CYAN[0], CYAN[1], CYAN[2], alpha * k);
            }
            // contact point: repeated ripples on the barrier surface
            Vec3 tip = world(cam, bm, fx.direction.x * radius, -fx.direction.y * radius, fx.direction.z * radius);
            Vec3 n = tip.subtract(centre).normalize();
            Vec3 up = Math.abs(n.y) > 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
            Vec3 u = n.cross(up).normalize();
            Vec3 v = u.cross(n).normalize();
            for (int k = 0; k < 4 && fx.known; k++) {
                float u0 = ((t - FirewallBarrierTimeline.completionTick()) - k * 5.0F) / 20.0F;
                if (u0 <= 0.0F || u0 >= 1.0F) {
                    continue;
                }
                float r = 0.1F + FirewallEase.easeOutCubic(u0) * 1.2F;
                // pushed along the normal so the ripple hugs the sphere
                double lift = radius - Math.sqrt(Math.max(0.0, radius * radius - r * r));
                hexPlane(tip.subtract(n.scale(lift)), u, v, r, 0.04F, k % 2 == 0 ? CYAN : GREEN, (1.0F - u0) * alpha, k * 0.5F);
            }
            float hold = Math.min(1.0F, Math.max(0.0F, t - FirewallBarrierTimeline.completionTick()) / 4.0F) * alpha;
            NullDraw.text("OMNIDIRECTIONAL BARRIER", centre.add(0, radius + 0.35, 0), 0.1F, 0x66FFAA, hold, true, null, true);
            if (fx.known) NullDraw.text("THREAT ISOLATED", tip.add(n.scale(0.25)), 0.09F, 0xB0FFF0, hold * (((int) (e.time * 0.5F)) % 2 == 0 ? 1.0F : 0.6F), true, null, true);
        }
        // completion: a hex shockwave at the feet and a sphere flash
        float done = t - FirewallBarrierTimeline.completionTick();
        if (done > 0.0F && done < 18.0F) {
            float u0 = done / 18.0F;
            hexRing(e.feet.add(0, 0.04, 0), 0.6 + FirewallEase.easeOutCubic(u0) * 5.0, 0.12F * (1.0F - u0) + 0.02F,
                    CYAN, 1.0F - u0, 0.0F);
            hexRing(e.feet.add(0, 0.04, 0), 0.4 + FirewallEase.easeOutCubic(u0) * 3.2, 0.05F, GREEN, (1.0F - u0) * 0.8F, 0.5F);
        }
        // collapse: the shell breaks into green voxels
        if (fresh && crossed(prev, tick, FirewallEffect.BARRIER_COLLAPSE_START_TICK)) {
            for (FirewallGeometry.Vertex vtx : FirewallGeometry.vertices()) {
                Vec3 p = world(cam, bm, vtx.x() * radius, -vtx.y() * radius, vtx.z() * radius);
                burst(p, p.subtract(centre).normalize(), 6, 0.08F, true);
            }
        }
        if (fresh && crossed(prev, tick, (int) FirewallBarrierTimeline.completionTick())) {
            NullFx.addShake(0.25F);
            burst(centre, new Vec3(0, 1, 0), 30, 0.2F, false);
        }
    }

    // ---------------------------------------------------------------------------------------

    private static Vec3 cameraRight(Vec3 p) {
        Vec3 dir = p.subtract(NullDraw.cam).normalize();
        Vec3 up = Math.abs(dir.y) > 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        return dir.cross(up).normalize();
    }

    private static Vec3 cameraUp(Vec3 p) {
        Vec3 dir = p.subtract(NullDraw.cam).normalize();
        return cameraRight(p).cross(dir).normalize();
    }

    private static void hexPlane(Vec3 c, Vec3 u, Vec3 v, double r, float width, float[] col, float a, float rot) {
        if (a <= 0.01F) {
            return;
        }
        Vec3 prev = null;
        for (int i = 0; i <= 6; i++) {
            double ang = rot + i * Math.PI / 3.0;
            Vec3 p = c.add(u.scale(Math.cos(ang) * r)).add(v.scale(Math.sin(ang) * r));
            if (prev != null) {
                NullDraw.line(true, prev, p, width, col[0], col[1], col[2], a);
            }
            prev = p;
        }
    }

    private static void hexRing(Vec3 c, double r, float width, float[] col, float a, float rot) {
        hexPlane(c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), r, width, col, a, rot);
    }

    private static void burst(Vec3 at, Vec3 normal, int count, float speed, boolean voxels) {
        var rng = NullParticles.rng();
        for (int i = 0; i < count; i++) {
            Vec3 d = new Vec3(rng.nextGaussian(), rng.nextGaussian(), rng.nextGaussian()).normalize()
                    .add(normal.scale(0.8)).normalize();
            float[] col = rng.nextFloat() < 0.3F ? CYAN : GREEN;
            NullParticles.P p = NullParticles.spawn(voxels ? NullParticles.Kind.CUBE
                            : (i % 3 == 0 ? NullParticles.Kind.GLYPH : NullParticles.Kind.SPARK),
                    at, d.scale(speed * (0.4 + rng.nextFloat())), voxels ? 0.04F + rng.nextFloat() * 0.04F : 0.05F,
                    col[0], col[1], col[2], 12 + rng.nextInt(12));
            p.drag = 0.86F;
        }
    }
}
