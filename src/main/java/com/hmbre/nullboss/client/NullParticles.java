package com.hmbre.nullboss.client;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Minimal client particle system for data fragments: squares, triangles, cubes, glyphs.
 * No smoke, no fire: everything is geometry that breaks apart and vanishes in the air.
 */
public final class NullParticles {
    public enum Kind { SQUARE, TRIANGLE, CUBE, GLYPH, SPARK }

    public static final class P {
        Kind kind;
        double x, y, z, px, py, pz;
        double vx, vy, vz;
        float size;
        float r, g, b;
        public boolean dark;
        int age;
        int life;
        public float drag = 0.92F;
        public float gravity;
        float spinX, spinY, spinZ;
        char glyph;
        Vec3 attractor;
        float attract;
    }

    private static final long LIST_AT = com.hmbre.agent.Vault.Cell.<List<P>>lay(new ArrayList<P>());

    private static com.hmbre.agent.Vault.Cell<List<P>> LIST() {
        return new com.hmbre.agent.Vault.Cell<>(LIST_AT);
    }

    private static final RandomSource RNG = RandomSource.create();

    private NullParticles() {}

    public static RandomSource rng() {
        return RNG;
    }

    public static P spawn(Kind kind, Vec3 pos, Vec3 vel, float size, float r, float g, float b, int life) {
        P p = new P();
        p.kind = kind;
        p.x = p.px = pos.x;
        p.y = p.py = pos.y;
        p.z = p.pz = pos.z;
        p.vx = vel.x;
        p.vy = vel.y;
        p.vz = vel.z;
        p.size = size;
        p.r = r;
        p.g = g;
        p.b = b;
        p.life = life;
        p.spinX = (RNG.nextFloat() - 0.5F) * 0.5F;
        p.spinY = (RNG.nextFloat() - 0.5F) * 0.5F;
        p.spinZ = (RNG.nextFloat() - 0.5F) * 0.5F;
        p.glyph = RNG.nextBoolean() ? '0' : '1';
        if (LIST().get().size() < (com.hmbre.config.HmbClientConfig.performance() ? 700 : 2500)) {
            LIST().get().add(p);
        }
        return p;
    }

    /** Burst of fragments flying away from a point. */
    public static void shatter(Vec3 c, int count, float speed, float size, float[] accent, boolean withDark) {
        for (int i = 0; i < count; i++) {
            Vec3 d = new Vec3(RNG.nextGaussian(), RNG.nextGaussian() * 0.6 + 0.4, RNG.nextGaussian()).normalize()
                    .scale(speed * (0.4 + RNG.nextFloat()));
            Kind k = RNG.nextFloat() < 0.5F ? Kind.TRIANGLE : Kind.SQUARE;
            P p = spawn(k, c, d, size * (0.5F + RNG.nextFloat()), accent[0], accent[1], accent[2], 14 + RNG.nextInt(18));
            p.dark = withDark && RNG.nextFloat() < 0.4F;
        }
    }

    public static void tick() {
        Iterator<P> it = LIST().get().iterator();
        while (it.hasNext()) {
            P p = it.next();
            p.px = p.x;
            p.py = p.y;
            p.pz = p.z;
            if (p.attractor != null) {
                Vec3 to = p.attractor.subtract(p.x, p.y, p.z);
                double d = to.length();
                if (d < 0.4) {
                    it.remove();
                    continue;
                }
                to = to.scale(p.attract / d);
                p.vx += to.x;
                p.vy += to.y;
                p.vz += to.z;
            }
            p.x += p.vx;
            p.y += p.vy;
            p.z += p.vz;
            p.vx *= p.drag;
            p.vy = p.vy * p.drag - p.gravity;
            p.vz *= p.drag;
            if (++p.age >= p.life) {
                it.remove();
            }
        }
    }

    public static int count() {
        return LIST().get().size();
    }

    public static void clear() {
        LIST().get().clear();
    }

    public static void render(float partial) {
        Vec3 cam = NullDraw.cam;
        for (P p : LIST().get()) {
            float life = (p.age + partial) / p.life;
            if (life >= 1.0F) {
                continue;
            }
            float alpha = life < 0.1F ? life / 0.1F : 1.0F - Mth.clamp((life - 0.55F) / 0.45F, 0, 1);
            double x = Mth.lerp(partial, p.px, p.x);
            double y = Mth.lerp(partial, p.py, p.y);
            double z = Mth.lerp(partial, p.pz, p.z);
            Vec3 c = new Vec3(x, y, z);
            float s = p.size * (p.kind == Kind.SPARK ? 1.0F : (1.0F - life * 0.5F));
            float t = p.age + partial;
            switch (p.kind) {
                case GLYPH -> NullDraw.text(String.valueOf(p.glyph), c, s * 2.0F,
                        NullDraw.rgb(p.r, p.g, p.b), alpha, true, null, true);
                case CUBE -> {
                    Quaternionf q = new Quaternionf().rotateXYZ(p.spinX * t, p.spinY * t, p.spinZ * t);
                    NullDraw.darkBox(c, q, s, alpha);
                    NullDraw.wireBox(c, q, s, s, s, 0.02F, p.r, p.g, p.b, alpha * 0.9F);
                }
                case SPARK -> {
                    Vec3 prev = new Vec3(p.px, p.py, p.pz);
                    Vec3 tail = c.subtract(c.subtract(prev).scale(3.0));
                    NullDraw.line(true, tail, c, s, p.r, p.g, p.b, alpha);
                }
                default -> {
                    Quaternionf q = new Quaternionf().rotateXYZ(p.spinX * t, p.spinY * t, p.spinZ * t);
                    org.joml.Vector3f a = q.transform(new org.joml.Vector3f(-s, -s, 0));
                    org.joml.Vector3f b = q.transform(new org.joml.Vector3f(s, -s, 0));
                    org.joml.Vector3f cc = q.transform(new org.joml.Vector3f(s, s, 0));
                    org.joml.Vector3f d = q.transform(new org.joml.Vector3f(-s, s, 0));
                    Vec3 va = c.add(a.x, a.y, a.z);
                    Vec3 vb = c.add(b.x, b.y, b.z);
                    Vec3 vc = c.add(cc.x, cc.y, cc.z);
                    Vec3 vd = p.kind == Kind.TRIANGLE ? vc : c.add(d.x, d.y, d.z);
                    if (p.dark) {
                        NullDraw.quad(false, va, vb, vc, vd, 0, 0, 0, alpha);
                    } else {
                        NullDraw.quad(true, va, vb, vc, vd, p.r, p.g, p.b, alpha * 0.85F);
                    }
                }
            }
        }
    }
}
