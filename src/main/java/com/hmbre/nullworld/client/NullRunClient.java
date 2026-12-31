package com.hmbre.nullworld.client;

import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullboss.client.NullParticles;
import com.hmbre.nullworld.NullRunFxPacket;
import com.hmbre.nullworld.NullWorld;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Client side of the Null's interference on the road: its eyes (small in front of the player,
 * huge in the sky), strike warnings and impacts, walls and the moment it lets go.
 */
public final class NullRunClient {

    private static final class Fx {
        byte type;
        Vec3 pos;
        Vec3 aux;
        int dur;
        long start;
        boolean fired;
        /** Fixed offset of the near eyes in the view (x right, y up). */
        float ox;
        float oy;
    }

    private static final long FX_AT = com.hmbre.agent.Vault.Cell.<List<Fx>>lay(new ArrayList<Fx>());

    private static com.hmbre.agent.Vault.Cell<List<Fx>> FX() {
        return new com.hmbre.agent.Vault.Cell<>(FX_AT);
    }

    private NullRunClient() {}

    public static void receive(NullRunFxPacket p) {
        Fx f = new Fx();
        f.type = p.type;
        f.pos = p.pos;
        f.aux = p.aux;
        f.dur = p.dur;
        f.start = NullFx.clientTicks();
        java.util.Random r = new java.util.Random();
        f.ox = (r.nextFloat() - 0.5F) * 0.5F;
        f.oy = (r.nextFloat() - 0.3F) * 0.25F;
        if (p.type == NullRunFxPacket.DISSOLVE) {
            NullParticles.shatter(p.pos.add(0, 0.5, 0), 8, 0.25F, 0.12F, accent(), true);
            return;
        }
        if (p.type == NullRunFxPacket.WALL) {
            NullFx.addShake(0.8F);
            NullFx.addScreenGlitch(0.6F);
        }
        if (p.type == NullRunFxPacket.EYES_NEAR) {
            NullFx.addScreenGlitch(0.35F);
        }
        if (p.type == NullRunFxPacket.HALT) {
            FX().get().removeIf(o -> o.type != NullRunFxPacket.HALT);
            NullFx.addScreenGlitch(0.8F);
        }
        FX().get().add(f);
    }

    static void clear() {
        FX().get().clear();
    }

    static boolean active() {
        return !FX().get().isEmpty();
    }

    private static float[] accent() {
        return NullFx.accent(NullWorldClient.progressPhase());
    }

    private static int life(Fx f) {
        return switch (f.type) {
            case NullRunFxPacket.STRIKE -> f.dur + 12;
            case NullRunFxPacket.BEAM -> f.dur + 12;
            case NullRunFxPacket.GAP -> f.dur + 70;
            default -> f.dur;
        };
    }

    static void draw(float partial) {
        if (FX().get().isEmpty()) {
            return;
        }
        float now = NullFx.clientTicks() + partial;
        FX().get().removeIf(f -> now - f.start > life(f) + 1);
        float[] acc = accent();
        for (Fx f : new ArrayList<>(FX().get())) {
            float t = now - f.start;
            switch (f.type) {
                case NullRunFxPacket.EYES_NEAR -> eyesNear(f, t, acc);
                case NullRunFxPacket.EYES_SKY -> eyesSky(f, t, acc);
                case NullRunFxPacket.STRIKE -> strike(f, t, acc);
                case NullRunFxPacket.WALL -> wall(f, t, acc);
                case NullRunFxPacket.HALT -> halt(f, t, acc);
                case NullRunFxPacket.BEAM -> beam(f, t, acc);
                case NullRunFxPacket.PULL -> pull(f, t, acc);
                case NullRunFxPacket.GAP -> gap(f, t, acc);
                default -> { }
            }
        }
    }

    // ---- eyes --------------------------------------------------------------------------

    private static float envelope(float t, float dur, float in, float out) {
        return Mth.clamp(t / in, 0, 1) * Mth.clamp((dur - t) / out, 0, 1);
    }

    private static float hash(int a, int b) {
        int h = a * 374761393 + b * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (float) 0x1000000;
    }

    /**
     * A pair of Null eyes facing the camera: thin horizontal slits with a glow, in a dark smear.
     * {@code s} is the size of one eye (width).
     */
    private static void eyes(Vec3 c, Vec3 right, Vec3 up, double s, float a, float[] acc, int seed, float t) {
        // blink: the slits close for a couple of ticks now and then
        float open = 1.0F;
        int bt = (int) t;
        if (hash(bt / 3, seed) > 0.93F) {
            open = 0.15F;
        }
        double w = s;
        double h = s * 0.38 * open;
        double gap = s * 1.3;
        // the dark around them
        Vec3 dr = right.scale(gap + w * 1.4);
        Vec3 du = up.scale(s * 1.1);
        NullDraw.quad(false, c.subtract(dr).subtract(du), c.add(dr).subtract(du), c.add(dr).add(du), c.subtract(dr).add(du),
                0, 0, 0, 0.75F * a);
        float jit = hash(bt, seed + 5) > 0.85F ? (hash(bt, seed + 6) - 0.5F) : 0.0F;
        Vec3 jc = c.add(right.scale(jit * s * 0.6));
        for (int k = -1; k <= 1; k += 2) {
            Vec3 e = jc.add(right.scale(k * gap * 0.5));
            Vec3 hw = right.scale(w * 0.5);
            Vec3 hh = up.scale(h * 0.5);
            float er = Mth.lerp(0.4F, 1.0F, acc[0]);
            float eg = Mth.lerp(0.4F, 1.0F, acc[1]);
            float eb = Mth.lerp(0.4F, 1.0F, acc[2]);
            NullDraw.quad(true, e.subtract(hw).subtract(hh), e.add(hw).subtract(hh), e.add(hw).add(hh), e.subtract(hw).add(hh),
                    er, eg, eb, a);
            Vec3 pw = right.scale(w * 0.85);
            Vec3 ph = up.scale(h * 1.6 + s * 0.08);
            NullDraw.quad(true, e.subtract(pw).subtract(ph), e.add(pw).subtract(ph), e.add(pw).add(ph), e.subtract(pw).add(ph),
                    acc[0], acc[1], acc[2], 0.3F * a);
        }
    }

    private static Vec3[] billboard(Vec3 at) {
        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 to = cam.getPosition().subtract(at).normalize();
        Vec3 right = new Vec3(0, 1, 0).cross(to);
        if (right.lengthSqr() < 1e-6) {
            right = new Vec3(1, 0, 0);
        }
        right = right.normalize();
        Vec3 up = to.cross(right).normalize();
        return new Vec3[]{right, up};
    }

    private static void eyesNear(Fx f, float t, float[] acc) {
        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vector3f lf = cam.getLookVector();
        Vector3f lu = cam.getUpVector();
        Vector3f ll = cam.getLeftVector();
        Vec3 look = new Vec3(lf.x(), lf.y(), lf.z());
        Vec3 up = new Vec3(lu.x(), lu.y(), lu.z());
        Vec3 right = new Vec3(-ll.x(), -ll.y(), -ll.z());
        float a = envelope(t, f.dur, 3.0F, 6.0F);
        // drifts a little, as if floating
        double dx = f.ox + Mth.sin(t * 0.21F) * 0.04;
        double dy = f.oy + Mth.sin(t * 0.17F + 1.0F) * 0.03;
        Vec3 c = cam.getPosition().add(look.scale(1.6)).add(right.scale(dx)).add(up.scale(dy));
        eyes(c, right, up, 0.07, a, acc, 11, t);
    }

    private static void eyesSky(Fx f, float t, float[] acc) {
        float a = envelope(t, f.dur, 14.0F, 18.0F);
        Vec3 c = f.pos.add(0, Mth.sin(t * 0.05F) * 0.6, 0);
        Vec3[] b = billboard(c);
        eyes(c, b[0], b[1], 3.2, a, acc, 23, t);
        // the gaze: faint lines down onto the road
        if (a > 0.3F) {
            NullDraw.line(true, c, new Vec3(c.x, NullWorld.PATH_Y, c.z), 0.06F, acc[0], acc[1], acc[2], 0.15F * a);
        }
    }

    // ---- strikes -----------------------------------------------------------------------

    private static void strike(Fx f, float t, float[] acc) {
        double r = 2.0;
        Vec3 g = f.pos.add(0, 0.04, 0);
        if (t < f.dur) {
            float k = t / f.dur;
            float pulse = 0.5F + 0.5F * Mth.sin(t * (0.6F + k * 1.2F));
            NullDraw.ring(true, g, new Vec3(1, 0, 0), new Vec3(0, 0, 1), r, 40, 0.06F,
                    1.0F, 0.25F, 0.4F, (0.4F + 0.5F * pulse) * Math.min(1, t / 4.0F));
            NullDraw.ring(true, g, new Vec3(1, 0, 0), new Vec3(0, 0, 1), r * (1.0 - k), 32, 0.04F,
                    1.0F, 1.0F, 1.0F, 0.7F);
            NullDraw.flatQuad(true, g.x - r * 0.7, g.z - r * 0.7, g.x + r * 0.7, g.z + r * 0.7, g.y,
                    1.0F, 0.2F, 0.35F, 0.08F + 0.1F * pulse);
            if (((int) t / 3) % 2 == 0) {
                NullDraw.text("DELETE", g.add(0, 0.05, 0), 0.35F, 0xFF3A6A, 0.8F, false, null, true);
            }
            // the aim line grows from the source towards the target
            Vec3 tip = f.aux.add(g.subtract(f.aux).scale(k));
            NullDraw.line(true, f.aux, tip, 0.03F, acc[0], acc[1], acc[2], 0.35F);
            return;
        }
        float u = (t - f.dur) / 12.0F;
        if (!f.fired) {
            f.fired = true;
            Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            double d = cam.distanceTo(g);
            NullFx.addShake((float) Math.max(0.0, 0.9 - d * 0.05));
            NullParticles.shatter(g.add(0, 0.3, 0), 14, 0.4F, 0.14F, acc, true);
        }
        float a = 1.0F - u;
        NullDraw.line(true, f.aux, g, 1.4F * a, acc[0], acc[1], acc[2], 0.35F * a);
        NullDraw.line(true, f.aux, g, 0.5F * a, 1, 1, 1, 0.9F * a);
        NullDraw.ring(true, g, new Vec3(1, 0, 0), new Vec3(0, 0, 1), r * (0.6 + u * 1.2), 40, 0.12F * a,
                1, 1, 1, a);
    }

    // ---- side beam / void pull / gap ----------------------------------------------------

    private static void beam(Fx f, float t, float[] acc) {
        Vec3 from = f.pos;
        Vec3 to = f.aux;
        Vec3 dir = to.subtract(from).normalize();
        // the eyes that fire it, beside the road
        float ea = envelope(t, f.dur + 12, 5.0F, 6.0F);
        Vec3[] b = billboard(from);
        eyes(from.add(0, 0.9, 0), b[0], b[1], 0.55, ea, acc, 37, t);
        if (t < f.dur) {
            float k = t / f.dur;
            // charge: a thin red sight line across the road, tightening
            float blink = ((int) (t * (0.5F + k))) % 2 == 0 ? 1.0F : 0.5F;
            NullDraw.line(true, from, to, 0.025F + 0.04F * k, 1.0F, 0.25F, 0.4F, (0.35F + 0.5F * k) * blink);
            NullDraw.ring(true, from, new Vec3(0, 1, 0), new Vec3(dir.z, 0, -dir.x), 0.9 * (1.0 - k) + 0.15, 24, 0.04F,
                    acc[0], acc[1], acc[2], 0.8F);
            Vec3 mid = from.add(to).scale(0.5);
            boolean low = from.y - NullWorld.PATH_Y < 0.8;
            if (((int) t / 3) % 2 == 0) {
                NullDraw.text(low ? "JUMP" : "AVOID", mid.add(0, low ? 1.2 : 1.0, 0), 0.4F, 0xFF3A6A, 0.9F, true, null, true);
            }
            return;
        }
        float u = (t - f.dur) / 12.0F;
        if (!f.fired) {
            f.fired = true;
            Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            NullFx.addShake((float) Math.max(0.0, 0.8 - cam.distanceTo(from.add(to).scale(0.5)) * 0.04));
            NullParticles.shatter(from, 10, 0.3F, 0.1F, acc, true);
        }
        float a = 1.0F - u * u;
        NullDraw.line(true, from, to, 0.9F * a, acc[0], acc[1], acc[2], 0.3F * a);
        NullDraw.line(true, from, to, 0.35F * a, 1, 1, 1, 0.95F * a);
        NullDraw.line(true, from, to, 0.08F, 1, 1, 1, a);
    }

    private static void pull(Fx f, float t, float[] acc) {
        float a = envelope(t, f.dur, 10.0F, 14.0F);
        Vec3 c = f.pos;
        double r = 1.6 * a + Mth.sin(t * 0.3F) * 0.08;
        Quaternionf q = new Quaternionf().rotateXYZ(t * 0.05F, t * 0.07F, 0);
        NullDraw.darkBox(c, q, r, a);
        NullDraw.darkBox(c, new Quaternionf().rotateXYZ(-t * 0.04F, 0.6F, t * 0.03F), r * 0.8, a);
        for (int i = 0; i < 3; i++) {
            double rr = 2.2 + i * 1.3 - ((t * 0.08 + i * 0.33) % 1.0) * 1.3;
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), rr, 40, 0.05F, acc[0], acc[1], acc[2], 0.6F * a);
        }
        // inward streaks
        java.util.Random rnd = new java.util.Random((long) (t / 2));
        for (int i = 0; i < 14; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2;
            double d0 = 3.0 + rnd.nextDouble() * 6.0;
            Vec3 dir = new Vec3(Math.cos(ang), (rnd.nextDouble() - 0.5) * 0.4, Math.sin(ang));
            NullDraw.line(true, c.add(dir.scale(d0)), c.add(dir.scale(d0 * 0.6)), 0.03F, 1, 1, 1, 0.45F * a);
        }
        Vec3[] b = billboard(c);
        eyes(c.add(0, 0.1, 0), b[0], b[1], 0.35, a, acc, 53, t);
    }

    private static void gap(Fx f, float t, float[] acc) {
        double x0 = Math.min(f.pos.x, f.aux.x) - 1.5;
        double x1 = Math.max(f.pos.x, f.aux.x) + 1.5;
        double z0 = Math.min(f.pos.z, f.aux.z) - 1.5;
        double z1 = Math.max(f.pos.z, f.aux.z) + 1.5;
        double y = NullWorld.PATH_Y + 0.03;
        if (t < f.dur) {
            float pulse = 0.5F + 0.5F * Mth.sin(t * 1.3F);
            NullDraw.flatQuad(true, x0, z0, x1, z1, y, 1.0F, 0.2F, 0.35F, 0.1F + 0.2F * pulse);
            Vec3 a = new Vec3(x0, y, z0);
            Vec3 b = new Vec3(x1, y, z0);
            Vec3 c = new Vec3(x1, y, z1);
            Vec3 d = new Vec3(x0, y, z1);
            NullDraw.line(true, a, b, 0.06F, 1.0F, 0.25F, 0.4F, 0.9F);
            NullDraw.line(true, b, c, 0.06F, 1.0F, 0.25F, 0.4F, 0.9F);
            NullDraw.line(true, c, d, 0.06F, 1.0F, 0.25F, 0.4F, 0.9F);
            NullDraw.line(true, d, a, 0.06F, 1.0F, 0.25F, 0.4F, 0.9F);
            NullDraw.text("DELETE", new Vec3((x0 + x1) / 2, y + 0.6, (z0 + z1) / 2), 0.45F, 0xFF3A6A, 0.9F, true, null, true);
            return;
        }
        if (!f.fired) {
            f.fired = true;
            NullParticles.shatter(new Vec3((x0 + x1) / 2, y, (z0 + z1) / 2), 18, 0.35F, 0.14F, acc, true);
        }
        // the hole's outline, until the road comes back
        float a = 0.5F + 0.3F * Mth.sin(t * 0.4F);
        NullDraw.line(true, new Vec3(x0, y - 1, z0), new Vec3(x1, y - 1, z0), 0.03F, acc[0], acc[1], acc[2], a);
        NullDraw.line(true, new Vec3(x1, y - 1, z0), new Vec3(x1, y - 1, z1), 0.03F, acc[0], acc[1], acc[2], a);
        NullDraw.line(true, new Vec3(x1, y - 1, z1), new Vec3(x0, y - 1, z1), 0.03F, acc[0], acc[1], acc[2], a);
        NullDraw.line(true, new Vec3(x0, y - 1, z1), new Vec3(x0, y - 1, z0), 0.03F, acc[0], acc[1], acc[2], a);
    }

    // ---- wall / halt -------------------------------------------------------------------

    private static void wall(Fx f, float t, float[] acc) {
        float a = envelope(t, f.dur, 2.0F, 20.0F);
        Vec3 d = f.aux;
        Vec3 side = new Vec3(-d.z, 0, d.x);
        Vec3 base = f.pos;
        // scan bands sweeping up the face of the wall (the side facing the road)
        Vec3 face = base.subtract(d.scale(0.52));
        for (int i = 0; i < 3; i++) {
            double y = base.y + ((t * 0.25 + i * 2.3) % 7.0);
            NullDraw.line(true, face.add(side.scale(-3.5)).add(0, y - base.y, 0), face.add(side.scale(3.5)).add(0, y - base.y, 0),
                    0.06F, 1.0F, 0.25F, 0.4F, 0.8F * a);
        }
        NullDraw.wireBox(base.add(0, 2.5, 0), new Quaternionf(), Math.abs(side.x) * 3.0 + 0.55, 3.55, Math.abs(side.z) * 3.0 + 0.55,
                0.05F, acc[0], acc[1], acc[2], a);
        NullDraw.text("ACCESS DENIED", face.add(0, 4.5, 0), 0.55F, 0xFF3A6A, a, true, null, true);
        NullDraw.text("// PATH REWRITTEN", face.add(0, 3.8, 0), 0.3F, NullDraw.rgb(acc[0], acc[1], acc[2]), a, true, null, true);
    }

    private static void halt(Fx f, float t, float[] acc) {
        float a = envelope(t, f.dur, 4.0F, 30.0F);
        Vec3 c = f.pos.add(0, 4.2, 0);
        NullDraw.text("INTERFERENCE HALTED", c, 0.6F, 0xFFFFFF, a, true, null, true);
        NullDraw.text("// NULL_REF RELEASED", c.add(0, -0.7, 0), 0.3F, NullDraw.rgb(acc[0], acc[1], acc[2]), a, true, null, true);
        double r = 2.0 + t * 0.4;
        NullDraw.ring(true, f.pos.add(0, 0.05, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1), r, 64, 0.1F, 1, 1, 1,
                a * Mth.clamp(1.0F - t / 40.0F, 0, 1));
    }
}
