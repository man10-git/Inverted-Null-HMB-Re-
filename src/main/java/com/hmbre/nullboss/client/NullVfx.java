package com.hmbre.nullboss.client;

import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAttack;
import com.hmbre.nullboss.NullEase;
import com.hmbre.nullboss.NullFxPacket;
import com.hmbre.nullboss.NullState;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * World-space VFX of the Inverted Null: the rift and the lower layer seen through it,
 * attack effects and phase decorations. Everything is drawn twice per frame: once into the
 * scene and once into the emission buffer for bloom.
 */
public final class NullVfx {

    private NullVfx() {}

    // =====================================================================================
    // Rift (emergence crack network)
    // =====================================================================================

    static final class Seg {
        Vec3 a;
        Vec3 b;
        float wa;
        float wb;
        float t0;
        float t1;
    }

    static final class Rift {
        final Vec3 center;
        final double[] px;
        final double[] pz;
        final double[] py;
        final List<Seg> segs = new ArrayList<>();
        double minX = 1e9, maxX = -1e9, minZ = 1e9, maxZ = -1e9;
        final double y;
        final long seed;
        final String[] glyphs = new String[8];
        final double[][] glyphPos = new double[8][3];

        Rift(ClientLevel level, BlockPos origin, float yaw, long seed) {
            this.seed = seed;
            this.y = origin.getY();
            this.center = new Vec3(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
            Random r = new Random(seed);
            int n = 16;
            this.px = new double[n];
            this.pz = new double[n];
            this.py = new double[n];
            double cy = Math.cos(Math.toRadians(-yaw));
            double sy = Math.sin(Math.toRadians(-yaw));
            for (int i = 0; i < n; i++) {
                double a = i * Math.PI * 2.0 / n;
                double rr = 0.72 + r.nextDouble() * 0.38;
                double lx = Math.cos(a) * 1.05 * rr;
                double lz = Math.sin(a) * 1.75 * rr;
                double wx = lx * cy - lz * sy;
                double wz = lx * sy + lz * cy;
                this.px[i] = wx;
                this.pz[i] = wz;
                this.minX = Math.min(this.minX, this.center.x + wx);
                this.maxX = Math.max(this.maxX, this.center.x + wx);
                this.minZ = Math.min(this.minZ, this.center.z + wz);
                this.maxZ = Math.max(this.maxZ, this.center.z + wz);
            }
            // main cracks start on the rift outline and run outwards
            for (int i = 0; i < 11; i++) {
                int vi = (i * n / 11 + r.nextInt(2)) % n;
                double sx = this.center.x + this.px[vi];
                double sz = this.center.z + this.pz[vi];
                double ang = Math.atan2(this.pz[vi], this.px[vi]) + (r.nextDouble() - 0.5) * 0.5;
                double len = 4.0 + r.nextDouble() * 6.5;
                grow(level, r, sx, sz, ang, len, 0.24F, 0.0F, 0);
            }
            for (int i = 0; i < this.glyphs.length; i++) {
                StringBuilder sb = new StringBuilder();
                int len = 6 + r.nextInt(10);
                for (int k = 0; k < len; k++) {
                    sb.append(r.nextInt(3) == 0 ? "0123456789ABCDEF".charAt(r.nextInt(16)) : (r.nextBoolean() ? '0' : '1'));
                }
                this.glyphs[i] = sb.toString();
                this.glyphPos[i][0] = Mth.lerp(r.nextDouble(), this.minX, this.maxX);
                this.glyphPos[i][1] = this.y - 1.2 - r.nextDouble() * 4.5;
                this.glyphPos[i][2] = Mth.lerp(r.nextDouble(), this.minZ, this.maxZ);
            }
        }

        private void grow(ClientLevel level, Random r, double x, double z, double ang, double len,
                          float w, float dist0, int depth) {
            double travelled = 0;
            double step = 0.55;
            double cx = x;
            double cz = z;
            float width = w;
            while (travelled < len) {
                ang += (r.nextDouble() - 0.5) * 0.7;
                double nx = cx + Math.cos(ang) * step;
                double nz = cz + Math.sin(ang) * step;
                Seg s = new Seg();
                s.a = new Vec3(cx, groundY(level, cx, cz), cz);
                s.b = new Vec3(nx, groundY(level, nx, nz), nz);
                float next = (float) (width * (1.0 - step / Math.max(len - travelled, step) * 0.9));
                s.wa = width;
                s.wb = Math.max(0.02F, next);
                s.t0 = (float) ((dist0 + travelled) / 11.0);
                s.t1 = (float) ((dist0 + travelled + step) / 11.0);
                this.segs.add(s);
                if (depth < 2 && r.nextDouble() < 0.16) {
                    grow(level, r, nx, nz, ang + (r.nextBoolean() ? 0.7 : -0.7), (len - travelled) * 0.55,
                            width * 0.6F, (float) (dist0 + travelled + step), depth + 1);
                }
                width = s.wb;
                travelled += step;
                cx = nx;
                cz = nz;
            }
        }

        private double groundY(ClientLevel level, double x, double z) {
            int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(x), Mth.floor(z));
            return Math.abs(h - this.y) <= 1.5 ? h + 0.015 : this.y + 0.015;
        }
    }

    private static final long RIFTS_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, Rift>>lay(new HashMap<Integer, Rift>());

    private static com.hmbre.agent.Vault.Cell<Map<Integer, Rift>> RIFTS() {
        return new com.hmbre.agent.Vault.Cell<>(RIFTS_AT);
    }

    static Rift rift(InvertedNullEntity e) {
        Rift r = RIFTS().get().get(e.getId());
        BlockPos o = e.getOrigin();
        if (r == null || r.y != o.getY() || Math.abs(r.center.x - (o.getX() + 0.5)) > 0.01) {
            long seed = o.asLong() * 6364136223846793005L + e.getUUID().getLeastSignificantBits();
            r = new Rift((ClientLevel) e.level(), o, e.yBodyRot, seed);
            RIFTS().get().put(e.getId(), r);
        }
        return r;
    }

    static void pruneRifts(java.util.Set<Integer> alive) {
        RIFTS().get().keySet().removeIf(id -> !alive.contains(id));
    }

    private static float smooth(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    /** How far the rift is opened (0..1). */
    static float riftOpen(InvertedNullEntity e, float partial) {
        if (e.getState() != NullState.EMERGE) {
            return 0.0F;
        }
        float t = e.stateTime(partial);
        float open = smooth(26.0F, 66.0F, t);
        float close = 1.0F - smooth(NullState.EM_STAND + 4.0F, NullState.EMERGE.duration - 6.0F, t);
        float o = open * close;
        if (t > NullState.EM_STAND && ((int) (t * 1.7F)) % 5 == 0) {
            o *= 0.6F;
        }
        return o;
    }

    /** Crack growth (0..1+) on the surface. */
    static float crackGrowth(InvertedNullEntity e, float partial) {
        NullState s = e.getState();
        float t = e.stateTime(partial);
        return switch (s) {
            case EMERGE -> smooth(0.0F, NullState.EM_CRACK_END, t) + 0.15F * smooth(NullState.EM_CRAWL, NullState.EM_STAND, t);
            case EXPAND, CORRUPT -> 1.15F;
            default -> 0.0F;
        };
    }

    static float crackAlpha(InvertedNullEntity e, float partial) {
        NullState s = e.getState();
        float t = e.stateTime(partial);
        return switch (s) {
            case EMERGE -> 1.0F;
            case EXPAND -> 1.0F;
            case CORRUPT -> 1.0F - smooth(30.0F, 90.0F, t);
            default -> 0.0F;
        };
    }

    // =====================================================================================
    // Pit (rendered at AFTER_CUTOUT_BLOCKS, before entities)
    // =====================================================================================

    /** Opens the ground (depth punch) and draws the lower-layer walls. */
    public static void renderPit(InvertedNullEntity e, float partial, Matrix4f view, Vec3 cam, float[] accent,
                                 boolean glow) {
        float open = riftOpen(e, partial);
        if (open <= 0.01F || NullShaders.punch == null || NullShaders.pit == null) {
            return;
        }
        Rift r = rift(e);
        Matrix4f m = view;
        float ox = (float) (r.center.x - cam.x);
        float oy = (float) (r.y - cam.y);
        float oz = (float) (r.center.z - cam.z);

        RenderSystem.disableCull();
        if (!glow) {
            // 1. punch: the rift outline is pushed to the far plane
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_ALWAYS);
            RenderSystem.depthMask(true);
            RenderSystem.colorMask(false, false, false, false);
            RenderSystem.setShader(() -> NullShaders.punch);
            BufferBuilder bb = Tesselator.getInstance().getBuilder();
            bb.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION);
            int n = r.px.length;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                bb.vertex(m, ox, oy + 0.01F, oz).endVertex();
                bb.vertex(m, ox + (float) (r.px[i] * open), oy + 0.01F, oz + (float) (r.pz[i] * open)).endVertex();
                bb.vertex(m, ox + (float) (r.px[j] * open), oy + 0.01F, oz + (float) (r.pz[j] * open)).endVertex();
            }
            BufferUploader.drawWithShader(bb.end());
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
        } else {
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(false);
        }

        // 2. walls of the lower layer: black with a blue-white grid
        ShaderInstanceHelper.setPitUniforms(glow);
        RenderSystem.setShader(() -> NullShaders.pit);
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR_TEX);
        float x0 = (float) (r.minX - 0.6 - cam.x);
        float x1 = (float) (r.maxX + 0.6 - cam.x);
        float z0 = (float) (r.minZ - 0.6 - cam.z);
        float z1 = (float) (r.maxZ + 0.6 - cam.z);
        float yt = oy + 0.005F;
        float yb = oy - 8.0F;
        float cr = accent[0], cg = accent[1], cbl = accent[2];
        // walls (uv: horizontal, vertical in blocks); color alpha = depth fade
        float cyW = (float) cam.y;
        wall(bb, m, x0, z0, x1, z0, yt, yb, cr, cg, cbl, (float) cam.x, cyW, true);
        wall(bb, m, x1, z1, x0, z1, yt, yb, cr, cg, cbl, (float) cam.x, cyW, true);
        wall(bb, m, x0, z1, x0, z0, yt, yb, cr, cg, cbl, (float) cam.z, cyW, false);
        wall(bb, m, x1, z0, x1, z1, yt, yb, cr, cg, cbl, (float) cam.z, cyW, false);
        // floor
        float fx = (float) cam.x;
        float fz = (float) cam.z;
        bb.vertex(m, x0, yb, z0).color(cr, cg, cbl, 0.12F).uv(x0 + fx, z0 + fz).endVertex();
        bb.vertex(m, x1, yb, z0).color(cr, cg, cbl, 0.12F).uv(x1 + fx, z0 + fz).endVertex();
        bb.vertex(m, x1, yb, z1).color(cr, cg, cbl, 0.12F).uv(x1 + fx, z1 + fz).endVertex();
        bb.vertex(m, x0, yb, z1).color(cr, cg, cbl, 0.12F).uv(x0 + fx, z1 + fz).endVertex();
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
    }

    private static void wall(BufferBuilder bb, Matrix4f m, float xa, float za, float xb, float zb, float yt, float yb,
                             float r, float g, float b, float camA, float camY, boolean alongX) {
        float ua = alongX ? xa + camA : za + camA;
        float ub = alongX ? xb + camA : zb + camA;
        bb.vertex(m, xa, yt, za).color(r, g, b, 1.0F).uv(ua, yt + camY).endVertex();
        bb.vertex(m, xb, yt, zb).color(r, g, b, 1.0F).uv(ub, yt + camY).endVertex();
        bb.vertex(m, xb, yb, zb).color(r, g, b, 0.08F).uv(ub, yb + camY).endVertex();
        bb.vertex(m, xa, yb, za).color(r, g, b, 0.08F).uv(ua, yb + camY).endVertex();
    }

    /** Small helper so the pit shader uniforms are set in one place. */
    static final class ShaderInstanceHelper {
        static void setPitUniforms(boolean glow) {
            if (NullShaders.pit != null) {
                NullShaders.pit.safeGetUniform("GlowMode").set(glow ? 1.0F : 0.0F);
            }
        }
    }

    // =====================================================================================
    // World VFX (AFTER_LEVEL, inside NullDraw.begin/end)
    // =====================================================================================

    public static void renderWorld(InvertedNullEntity e, float partial, float[] acc, float[] acc2) {
        NullState state = e.getState();
        float st = e.stateTime(partial);
        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());

        if (state == NullState.EMERGE || state == NullState.EXPAND || state == NullState.CORRUPT) {
            renderRift(e, partial, acc, acc2, st);
        }
        renderEyes(e, partial, acc);

        if (state == NullState.EXPAND) {
            // deployment shockwave across the ground
            float u = st / NullState.EXPAND.duration;
            double rad = 2.0 + 60.0 * (1.0 - Math.pow(1.0 - u, 3.0));
            Vec3 c = new Vec3(ex, e.getOrigin().getY() + 0.05, ez);
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), rad, 96, 0.35F, 1, 1, 1, 1.0F - u);
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), rad * 0.92, 96, 0.12F, acc[0], acc[1], acc[2], (1.0F - u) * 0.8F);
            // vertical shock column
            if (st < 10) {
                float k = 1.0F - st / 10.0F;
                NullDraw.line(true, new Vec3(ex, ey, ez), new Vec3(ex, ey + 40.0, ez), 1.6F * k, 1, 1, 1, k);
            }
        }

        if (state == NullState.CORRUPT && st >= NullState.CO_REVEAL && st < NullState.CO_FULL + 10) {
            // second shockwave: the floor is overwritten right behind this front
            float u = NullEase.span(NullState.CO_REVEAL, NullState.CO_FULL + 10, st);
            double rad = 0.5 + NullState.revealRadius(st);
            Vec3 c = new Vec3(ex, e.getOrigin().getY() + 0.06, ez);
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), rad, 160, 0.6F + (float) rad * 0.01F, 1, 1, 1, 1.0F - u);
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), rad * 0.96, 160, 0.25F, acc[0], acc[1], acc[2], (1.0F - u) * 0.9F);
            // a low wall of light rides on the front
            int n = 96;
            for (int i = 0; i < n; i++) {
                double a0 = i * Math.PI * 2 / n;
                Vec3 p = c.add(Math.cos(a0) * rad, 0, Math.sin(a0) * rad);
                double hgt = (0.6 + ((i * 37) % 11) / 11.0 * 1.6) * (1.0 - u);
                NullDraw.line(true, p, p.add(0, hgt, 0), 0.08F + (float) rad * 0.004F, acc[0], acc[1], acc[2], 0.7F * (1.0F - u));
            }
            if (st < NullState.CO_REVEAL + 8) {
                float k = 1.0F - (st - NullState.CO_REVEAL) / 8.0F;
                NullDraw.line(true, new Vec3(ex, ey, ez), new Vec3(ex, ey + 60.0, ez), 2.2F * k, 1, 1, 1, k);
            }
        }

        if (state == NullState.FIGHT) {
            renderPhaseDecor(e, partial, acc, acc2, ex, ey, ez);
            for (int i = 0; i < e.attackSlots(); i++) {
                e.selectSlot(i);
                renderAttack(e, partial, acc, acc2, ex, ey, ez);
            }
            e.selectSlot(0);
            renderStrikes(e, partial, acc, acc2, e.tickCount + partial);
        }
        if (state == NullState.DYING) {
            float d = (e.deathTime + partial) / NullState.DYING.duration;
            Random r = new Random(e.getId() * 13L + (long) (d * 30));
            for (int i = 0; i < 6; i++) {
                double yy = ey + r.nextDouble() * 2.0;
                Vec3 a = new Vec3(ex - 1.5 - r.nextDouble(), yy, ez + (r.nextDouble() - 0.5));
                NullDraw.line(true, a, a.add(3.0 + r.nextDouble() * 2, 0, 0), 0.03F, acc2[0], acc2[1], acc2[2], 0.8F * (1 - d));
            }
            NullDraw.text("NULL_REFERENCE", new Vec3(ex, ey + 2.6, ez), 0.3F,
                    NullDraw.rgb(acc[0], acc[1], acc[2]), (1 - d) * (r.nextFloat() < 0.2F ? 0.2F : 1.0F), true, null, true);
        }
    }

    private static void renderRift(InvertedNullEntity e, float partial, float[] acc, float[] acc2, float st) {
        Rift r = rift(e);
        float grow = crackGrowth(e, partial);
        float alpha = crackAlpha(e, partial);
        if (alpha <= 0.01F) {
            return;
        }
        // crack network on the surface: black inside, pale rim, thin bright seam
        for (Seg s : r.segs) {
            if (s.t0 >= grow) {
                continue;
            }
            float u = Mth.clamp((grow - s.t0) / Math.max(1e-4F, s.t1 - s.t0), 0.0F, 1.0F);
            Vec3 b = s.a.add(s.b.subtract(s.a).scale(u));
            float wb = Mth.lerp(u, s.wa, s.wb);
            NullDraw.groundStrip(true, s.a.add(0, 0.002, 0), b.add(0, 0.002, 0), s.wa * 2.6F, wb * 2.6F,
                    acc[0], acc[1], acc[2], 0.22F * alpha);
            NullDraw.groundStrip(false, s.a.add(0, 0.004, 0), b.add(0, 0.004, 0), s.wa, wb, 0, 0, 0, alpha);
            NullDraw.groundStrip(true, s.a.add(0, 0.006, 0), b.add(0, 0.006, 0), s.wa * 0.22F, wb * 0.22F,
                    acc2[0], acc2[1], acc2[2], 0.75F * alpha);
        }

        float open = riftOpen(e, partial);
        if (open > 0.01F) {
            // glowing rim around the opening
            int n = r.px.length;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                Vec3 a = new Vec3(r.center.x + r.px[i] * open, r.y + 0.02, r.center.z + r.pz[i] * open);
                Vec3 b = new Vec3(r.center.x + r.px[j] * open, r.y + 0.02, r.center.z + r.pz[j] * open);
                NullDraw.glowLine(a, b, 0.04F, acc[0], acc[1], acc[2], 0.9F);
            }
            // floating, fragmented blocks of the lower layer
            Random rr = new Random(r.seed ^ 0x5DEECE66DL);
            float time = e.tickCount + partial;
            for (int i = 0; i < 18; i++) {
                double fx = Mth.lerp(rr.nextDouble(), r.minX, r.maxX);
                double fz = Mth.lerp(rr.nextDouble(), r.minZ, r.maxZ);
                double speed = 0.004 + rr.nextDouble() * 0.006;
                double phase = rr.nextDouble();
                double fy = r.y - 7.0 + ((phase + time * speed) % 1.0) * 6.5;
                float size = 0.05F + rr.nextFloat() * 0.16F;
                Quaternionf q = new Quaternionf().rotateXYZ(time * 0.013F * (i % 3 + 1), time * 0.01F, i);
                NullDraw.darkBox(new Vec3(fx, fy, fz), q, size, 1.0F);
                NullDraw.wireBox(new Vec3(fx, fy, fz), q, size, size, size, 0.012F, acc[0], acc[1], acc[2], 0.9F);
            }
            // character strings drifting in the dark
            for (int i = 0; i < r.glyphs.length; i++) {
                String g = r.glyphs[i];
                int flick = (int) (time * 0.25F + i * 7) % 11;
                if (flick == 0) {
                    continue;
                }
                double gy = r.glyphPos[i][1] + Math.sin(time * 0.02 + i) * 0.15;
                char[] cs = g.toCharArray();
                int k = (int) (time * 0.5F + i) % cs.length;
                cs[k] = (cs[k] == '0') ? '1' : '0';
                NullDraw.text(new String(cs), new Vec3(r.glyphPos[i][0], gy, r.glyphPos[i][2]), 0.22F,
                        NullDraw.rgb(acc[0], acc[1], acc[2]), 0.85F, true, null, true);
            }
        }
    }

    private static void renderEyes(InvertedNullEntity e, float partial, float[] acc) {
        InvertedNullRenderer.Frame f = InvertedNullRenderer.FRAMES().get().get(e.getId());
        if (f == null || f.frame != InvertedNullRenderer.frameIndex) {
            return;
        }
        NullState s = e.getState();
        float st = e.stateTime(partial);
        float a = 1.0F;
        if (s == NullState.EMERGE) {
            if (st < NullState.EM_EYES) {
                return;
            }
            a = smooth(NullState.EM_EYES, NullState.EM_EYES + 6, st);
            // blink once while staring out of the dark
            if (st > NullState.EM_EYES + 16 && st < NullState.EM_EYES + 19) {
                a = 0.0F;
            }
        }
        if (s == NullState.DYING) {
            a = 1.0F - (e.deathTime + partial) / NullState.DYING.duration;
        }
        float phaseVis = NullFx.phaseVis(e, partial);
        float intensity = 0.55F + 0.15F * phaseVis;
        Matrix4f m = f.head;
        float z = -4.62F / 16.0F;
        float y0 = -3.0F / 16.0F;
        float y1 = -2.0F / 16.0F;
        float[][] eyes = {{1.0F / 16.0F, 3.0F / 16.0F}, {-3.0F / 16.0F, -1.0F / 16.0F}};
        float er = Mth.lerp(Math.min(1, phaseVis / 2), 1.0F, acc[0]);
        float eg = Mth.lerp(Math.min(1, phaseVis / 2), 1.0F, acc[1]);
        float eb = Mth.lerp(Math.min(1, phaseVis / 2), 1.0F, acc[2]);
        for (float[] ex : eyes) {
            NullDraw.quadLocal(true, m, ex[0], y0, ex[1], y1, z, er, eg, eb, a * intensity * 1.6F);
            // halo
            float pad = 0.05F + 0.02F * phaseVis;
            NullDraw.quadLocal(true, m, ex[0] - pad, y0 - pad * 0.6F, ex[1] + pad, y1 + pad * 0.6F, z - 0.01F,
                    er, eg, eb, a * intensity * 0.35F);
        }
    }

    // ------------------------------------------------------------------ phase decorations

    private static void renderPhaseDecor(InvertedNullEntity e, float partial, float[] acc, float[] acc2,
                                         double ex, double ey, double ez) {
        float phaseVis = NullFx.phaseVis(e, partial);
        float time = e.tickCount + partial;
        int phase = e.getPhase();

        // phase 1: a string flashes for an instant
        if (phase >= 1) {
            int cycle = (int) (time / 50.0F);
            float local = time - cycle * 50.0F;
            if (local < 7.0F) {
                String[] msgs = {"ANALYZING...", "SAMPLE_RATE 0." + (cycle * 37 % 90 + 10), "INPUT PROFILE UPDATED",
                        "REACTION -" + (cycle % 7 + 2) + "ms", "PATTERN MATCH " + (60 + cycle * 13 % 39) + "%"};
                String msg = msgs[Math.floorMod(cycle, msgs.length)];
                NullDraw.text(msg, new Vec3(ex, ey + 2.25, ez), 0.2F, NullDraw.rgb(acc[0], acc[1], acc[2]),
                        local < 1 || local > 6 ? 0.4F : 0.9F, true, null, true);
            }
        }

        // phase shift banner
        float pt = e.phaseTime(partial);
        if (pt < 40.0F) {
            String[] names = {"RESTRICTED", "ANALYSIS", "ADAPTIVE", "UNRESTRICTED", "NULL"};
            String s = "PHASE " + phase + " : " + names[Mth.clamp(phase, 0, 4)];
            float a = pt < 3 ? pt / 3 : 1.0F - Mth.clamp((pt - 28) / 12, 0, 1);
            boolean flick = ((int) (pt * 2)) % 4 == 0;
            NullDraw.text(s, new Vec3(ex, ey + 2.7, ez), 0.42F, NullDraw.rgb(acc[0], acc[1], acc[2]), flick ? a * 0.3F : a, true, null, true);
            float rr = 0.5F + pt * 0.35F;
            NullDraw.ring(true, new Vec3(ex, ey + 1.0, ez), new Vec3(1, 0, 0), new Vec3(0, 0, 1), rr, 64, 0.06F,
                    acc[0], acc[1], acc[2], 1.0F - pt / 40.0F);
            if (pt < 2) {
                NullParticles.shatter(new Vec3(ex, ey + 1.0, ez), 4, 0.5F, 0.08F, acc, true);
            }
        }

        // phase 4: giant geometric structure behind Null
        float big = Mth.clamp(phaseVis - 3.2F, 0.0F, 0.8F) / 0.8F;
        if (big > 0.0F) {
            float yaw = Mth.rotLerp(partial, e.yBodyRotO, e.yBodyRot) * Mth.DEG_TO_RAD;
            Vec3 back = new Vec3(Mth.sin(yaw), 0, -Mth.cos(yaw)).scale(1.8);
            Vec3 c = new Vec3(ex, ey + 1.6, ez).add(back);
            float rot = time * 0.006F;
            Quaternionf q = new Quaternionf().rotateY(rot).rotateX(0.35F);
            icosahedron(c, 2.6 * big, q, 0.035F, acc[0], acc[1], acc[2], 0.85F * big);
            Quaternionf q2 = new Quaternionf().rotateY(-rot * 1.7F).rotateZ(0.6F);
            icosahedron(c, 1.4 * big, q2, 0.025F, acc2[0], acc2[1], acc2[2], 0.7F * big);
            Vec3 axisU = new Vec3(Mth.cos(yaw), 0, Mth.sin(yaw));
            NullDraw.ring(true, c, axisU, new Vec3(0, 1, 0), 3.4 * big, 72, 0.03F, acc[0], acc[1], acc[2], 0.6F * big);
            NullDraw.ring(true, c, axisU, new Vec3(0, 1, 0), 3.9 * big, 72, 0.015F, acc2[0], acc2[1], acc2[2], 0.5F * big);
            // radial tick marks
            for (int i = 0; i < 24; i++) {
                double a = i * Math.PI / 12 + rot * 2;
                Vec3 dir = axisU.scale(Math.cos(a)).add(0, Math.sin(a), 0);
                NullDraw.line(true, c.add(dir.scale(3.45 * big)), c.add(dir.scale((i % 3 == 0 ? 3.85 : 3.65) * big)),
                        0.025F, acc[0], acc[1], acc[2], 0.7F * big);
            }
        }
    }

    private static final double PHI = (1.0 + Math.sqrt(5.0)) / 2.0;
    private static final double[][] ICO_V = {
            {-1, PHI, 0}, {1, PHI, 0}, {-1, -PHI, 0}, {1, -PHI, 0},
            {0, -1, PHI}, {0, 1, PHI}, {0, -1, -PHI}, {0, 1, -PHI},
            {PHI, 0, -1}, {PHI, 0, 1}, {-PHI, 0, -1}, {-PHI, 0, 1}};

    public static void icosahedron(Vec3 c, double radius, Quaternionf q, float w, float r, float g, float b, float a) {
        double norm = Math.sqrt(1 + PHI * PHI);
        Vec3[] p = new Vec3[12];
        for (int i = 0; i < 12; i++) {
            org.joml.Vector3f v = new org.joml.Vector3f((float) (ICO_V[i][0] / norm), (float) (ICO_V[i][1] / norm),
                    (float) (ICO_V[i][2] / norm));
            q.transform(v);
            p[i] = c.add(v.x * radius, v.y * radius, v.z * radius);
        }
        double edge = 2.0 / norm * radius;
        for (int i = 0; i < 12; i++) {
            for (int j = i + 1; j < 12; j++) {
                if (Math.abs(p[i].distanceTo(p[j]) - edge) < edge * 0.05) {
                    NullDraw.line(true, p[i], p[j], w, r, g, b, a);
                }
            }
        }
    }

    // ------------------------------------------------------------------ attacks

    private static void renderAttack(InvertedNullEntity e, float partial, float[] acc, float[] acc2,
                                     double ex, double ey, double ez) {
        NullAttack atk = e.getAttack();
        if (atk == NullAttack.NONE) {
            return;
        }
        float t = e.attackTime(partial);
        int w = e.getAttackWindup();
        Vec3 pos = e.getAttackPos();
        float time = e.tickCount + partial;
        switch (atk) {
            case BINARY_BEAM -> beam(e, t, w, acc, acc2, time, partial);
            case GLITCH_BURST -> glitchBurst(t, w, pos, acc, acc2, time);
            case DATA_PRISON -> prison(e, t, w, pos, acc, acc2, time);
            case WORLD_CORRUPTION -> corruption(e, t, w, pos, acc, acc2);
            case DIMENSIONAL_GRID -> grid(e, t, w, pos, acc, acc2, time);
            case NULL_FIELD -> field(e, t, w, pos, acc, acc2, time);
            case DATA_SPIKE -> spikes(e, t, w, pos, acc, acc2, time);
            case BINARY_ORBIT -> orbit(e, t, w, acc, acc2, time, partial);
            case DATA_RAIN -> rainSky(e, t, w, pos, acc, acc2, time);
            case REALITY_OVERWRITE -> overwrite(e, t, w, pos, acc, acc2, time);
            default -> { }
        }
    }

    private static Vec3[] basis(Vec3 dir) {
        Vec3 up = Math.abs(dir.y) > 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 u = dir.cross(up).normalize();
        Vec3 v = u.cross(dir).normalize();
        return new Vec3[]{u, v};
    }

    private static void beam(InvertedNullEntity e, float t, int w, float[] acc, float[] acc2, float time, float partial) {
        Vec3 eye = e.getEyePosition(partial);
        Vec3 dir = e.getAttackDir().normalize();
        Vec3[] uv = basis(dir);
        Vec3 u = uv[0];
        Vec3 v = uv[1];
        Vec3 c = eye.add(dir.scale(1.4));
        float charge = Mth.clamp(t / w, 0.0F, 1.0F);
        float firing = t >= w ? 1.0F : 0.0F;
        float endFade = 1.0F - smooth(w + 24.0F, w + 30.0F, t);
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);

        // computation domain: concentric rings with rotating tick marks
        float appear = NullEase.outBack(t / 8.0F) * endFade;
        double[] radii = {0.9, 1.5, 2.3, 3.0};
        for (int k = 0; k < radii.length; k++) {
            double rad = radii[k] * (0.6 + 0.4 * appear);
            float a = appear * (k == 3 ? 0.4F : 0.85F);
            NullDraw.ring(true, c.add(dir.scale(k * 0.12)), u, v, rad, 64, 0.03F, acc[0], acc[1], acc[2], a);
            int ticks = 12 + k * 6;
            double spin = (k % 2 == 0 ? 1 : -1) * time * 0.02 * (1 + charge * 3);
            for (int i = 0; i < ticks; i++) {
                double ang = i * Math.PI * 2 / ticks + spin;
                Vec3 d = u.scale(Math.cos(ang)).add(v.scale(Math.sin(ang)));
                Vec3 p0 = c.add(dir.scale(k * 0.12)).add(d.scale(rad));
                Vec3 p1 = p0.add(d.scale(i % 4 == 0 ? 0.22 : 0.1));
                NullDraw.line(true, p0, p1, 0.025F, acc[0], acc[1], acc[2], a);
            }
        }
        // hex-ish lattice disc
        for (int i = 0; i < 6; i++) {
            double ang = i * Math.PI / 3 + time * 0.01;
            Vec3 d = u.scale(Math.cos(ang)).add(v.scale(Math.sin(ang)));
            NullDraw.line(true, c.add(d.scale(0.9)), c.add(d.scale(2.3)), 0.015F, acc2[0], acc2[1], acc2[2], appear * 0.6F);
        }
        // the firing axis forms
        float axis = smooth(w * 0.3F, w, t) * endFade;
        NullDraw.glowLine(eye.add(dir.scale(0.5)), eye.add(dir.scale(0.5 + 3.5 * axis)), 0.08F + 0.1F * axis,
                1, 1, 1, axis);

        // 0 and 1 gather into a spiral, getting denser and faster
        int count = (int) (10 + 60 * charge);
        if (t < w) {
            for (int i = 0; i < count; i++) {
                float s = (float) ((i / (double) count + time * (0.01 + 0.04 * charge)) % 1.0);
                double rad = 3.4 * (1.0 - s) + 0.25;
                double ang = s * Math.PI * 6 + i * 2.39996;
                Vec3 p = c.add(dir.scale(-1.2 + s * 1.6)).add(u.scale(Math.cos(ang) * rad)).add(v.scale(Math.sin(ang) * rad));
                NullDraw.text((i * 7 + (int) (time * 0.3F)) % 3 == 0 ? "1" : "0", p, 0.22F, col, 0.4F + 0.6F * s, true, null, true);
            }
        }

        if (firing > 0) {
            Vec3 end = e.getAttackPos();
            Vec3 full = end.subtract(eye);
            double len = full.length();
            float grow = Mth.clamp((t - w) / 4.0F, 0.0F, 1.0F);
            Vec3 tip = eye.add(full.scale(grow));
            float pulse = 0.85F + 0.15F * Mth.sin(time * 2.1F);
            NullDraw.line(true, eye, tip, 2.4F * pulse * endFade, acc[0], acc[1], acc[2], 0.22F * endFade);
            NullDraw.line(true, eye, tip, 1.05F * pulse * endFade, acc[0], acc[1], acc[2], 0.6F * endFade);
            NullDraw.line(true, eye, tip, 0.45F * pulse * endFade, 1, 1, 1, endFade);
            // spiral numbers travel with the beam
            int m = 70;
            Vec3 fdir = full.normalize();
            for (int i = 0; i < m; i++) {
                double s = (i / (double) m + time * 0.035) % 1.0;
                if (s > grow) {
                    continue;
                }
                double ang = s * len * 1.4 + i * 0.9;
                double rad = 0.75 + 0.1 * Math.sin(i);
                Vec3 p = eye.add(fdir.scale(s * len)).add(u.scale(Math.cos(ang) * rad)).add(v.scale(Math.sin(ang) * rad));
                NullDraw.text(i % 2 == 0 ? "0" : "1", p, 0.26F, col, 0.9F * endFade, true, null, true);
            }
            // impact flash
            if (t >= w + 22) {
                float k = NullEase.outCubic((t - (w + 22)) / 10.0F);
                if (isAirburst(e, end)) {
                    airBurst(end, k, 6.5, acc, acc2);
                } else {
                    Vec3 g = new Vec3(end.x, e.getOrigin().getY() + 0.06, end.z);
                    NullDraw.ring(true, g, new Vec3(1, 0, 0), new Vec3(0, 0, 1), 0.5 + 6.5 * k, 64, 0.35F * (1 - k), 1, 1, 1, 1 - k);
                    if (k < 0.5F) {
                        NullDraw.flatQuad(false, g.x - 1.4, g.z - 1.4, g.x + 1.4, g.z + 1.4, g.y + 0.01, 0, 0, 0, 1 - k * 2);
                    }
                }
            }
        }
    }

    private static void glitchBurst(float t, int w, Vec3 pos, float[] acc, float[] acc2, float time) {
        Vec3 c = pos.add(0, 1.0, 0);
        if (t < w) {
            float k = t / w;
            Random r = new Random((long) (time * 1.0F) * 31L);
            int n = 6 + (int) (14 * k);
            for (int i = 0; i < n; i++) {
                double s = (0.05 + r.nextDouble() * 0.25) * (0.4 + k);
                Vec3 p = c.add(r.nextGaussian() * 0.35 * k, r.nextGaussian() * 0.35 * k, r.nextGaussian() * 0.35 * k);
                NullDraw.darkBox(p, null, s, 1.0F);
                if (r.nextFloat() < 0.4F) {
                    NullDraw.wireBox(p.add(0.04, 0, 0), null, s, s, s, 0.012F, 0.1F, 1.0F, 1.0F, 0.8F);
                    NullDraw.wireBox(p.add(-0.04, 0, 0), null, s, s, s, 0.012F, 1.0F, 0.1F, 0.85F, 0.8F);
                }
            }
        } else {
            float k = NullEase.outCubic((t - w) / 10.0F);
            NullDraw.ring(true, pos.add(0, 0.05, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1), 0.4 + 5.0 * k, 48, 0.25F * (1 - k),
                    1, 1, 1, 1 - k);
            NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 1, 0), 0.4 + 4.0 * k, 48, 0.12F * (1 - k),
                    acc[0], acc[1], acc[2], 1 - k);
        }
    }

    private static void prison(InvertedNullEntity e, float t, int w, Vec3 pos, float[] acc, float[] acc2, float time) {
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        int active = NullAttack.DATA_PRISON.active;
        // expansion eases out, the final crush eases in
        float contract = NullEase.inCubic(NullEase.span(w + active - 14.0F, w + active - 4.0F, t));
        float scale = (0.45F + 0.55F * NullEase.outCubic(t / (w * 0.7F))) * (1.0F - 0.65F * contract);
        float fade = 1.0F - smooth(w + active - 4.0F, w + active, t);
        double hx = 1.35 * scale;
        double hy = 1.55 * scale;
        Vec3 c = pos.add(0, 1.4, 0);
        Vec3[] corners = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            corners[i] = c.add((i & 1) == 0 ? -hx : hx, (i & 2) == 0 ? -hy : hy, (i & 4) == 0 ? -hx : hx);
        }
        // coordinate points appear one by one
        for (int i = 0; i < 8; i++) {
            float appear = smooth(i * w / 10.0F, i * w / 10.0F + 3.0F, t) * fade;
            if (appear <= 0) {
                continue;
            }
            Vec3 p = corners[i];
            NullDraw.line(true, p.add(-0.18, 0, 0), p.add(0.18, 0, 0), 0.03F, 1, 1, 1, appear);
            NullDraw.line(true, p.add(0, -0.18, 0), p.add(0, 0.18, 0), 0.03F, 1, 1, 1, appear);
            NullDraw.line(true, p.add(0, 0, -0.18), p.add(0, 0, 0.18), 0.03F, 1, 1, 1, appear);
            if (t < w + 10) {
                NullDraw.text(String.format(java.util.Locale.ROOT, "[%d,%d,%d]", Mth.floor(p.x), Mth.floor(p.y), Mth.floor(p.z)),
                        p.add(0, 0.25, 0), 0.14F, col, appear * 0.9F, true, null, true);
            }
        }
        // points connect into a cage
        int[][] edges = {{0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        float link = NullEase.outCubic(NullEase.span(w * 0.55F, w, t));
        for (int i = 0; i < edges.length; i++) {
            float le = Mth.clamp(link * 1.6F - i * 0.05F, 0.0F, 1.0F) * fade;
            if (le <= 0) {
                continue;
            }
            Vec3 a = corners[edges[i][0]];
            Vec3 b = corners[edges[i][1]];
            Vec3 mid = a.add(b.subtract(a).scale(le));
            NullDraw.glowLine(a, mid, 0.035F, acc[0], acc[1], acc[2], 0.95F);
            // 0 and 1 stream along the bars
            if (t > w) {
                for (int k = 0; k < 4; k++) {
                    double s = (k / 4.0 + time * 0.05 + i * 0.13) % 1.0;
                    Vec3 p = a.add(b.subtract(a).scale(s));
                    NullDraw.text((k + i) % 2 == 0 ? "0" : "1", p, 0.16F, col, 0.85F * fade, true, null, true);
                }
            }
        }
        // faint faces once closed
        if (t > w) {
            float fa = 0.07F * fade;
            int[][] faces = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 3, 7, 5}};
            for (int[] f : faces) {
                NullDraw.quad(true, corners[f[0]], corners[f[1]], corners[f[2]], corners[f[3]], acc[0], acc[1], acc[2], fa);
            }
        }
    }

    private static void corruption(InvertedNullEntity e, float t, int w, Vec3 pos, float[] acc, float[] acc2) {
        double y = e.getOrigin().getY() + 0.05;
        Vec3 c = new Vec3(pos.x, y, pos.z);
        Vec3 ux = new Vec3(1, 0, 0);
        Vec3 uz = new Vec3(0, 0, 1);
        if (t < w) {
            float k = t / w;
            NullDraw.ring(true, c, ux, uz, 1.0 + k * 1.2, 48, 0.05F + 0.08F * k, acc[0], acc[1], acc[2], 0.5F + 0.5F * k);
            NullDraw.ring(true, c, ux, uz, 2.6 - k * 1.0, 48, 0.03F, acc2[0], acc2[1], acc2[2], k);
        } else {
            double r = InvertedNullEntity.corruptionRadius(t, w);
            float fade = 1.0F - NullEase.inCubic(NullEase.span(w + NullAttack.WORLD_CORRUPTION.active - 10.0F, w + NullAttack.WORLD_CORRUPTION.active, t));
            NullDraw.ring(true, c, ux, uz, r, 160, 0.55F, 1, 1, 1, 0.9F * fade);
            NullDraw.ring(true, c, ux, uz, Math.max(0, r - 0.7), 160, 0.25F, acc[0], acc[1], acc[2], 0.7F * fade);
            NullDraw.ring(true, c, ux, uz, Math.max(0, r - 1.6), 160, 0.15F, acc2[0], acc2[1], acc2[2], 0.5F * fade);
            // vertical data curtain on the wave front
            for (int i = 0; i < 48; i++) {
                double a = i * Math.PI * 2 / 48;
                Vec3 p = c.add(Math.cos(a) * r, 0, Math.sin(a) * r);
                double h = 0.4 + ((i * 37) % 11) / 11.0 * 1.2;
                NullDraw.line(true, p, p.add(0, h, 0), 0.05F, acc[0], acc[1], acc[2], 0.6F * fade);
            }
        }
    }

    private static void grid(InvertedNullEntity e, float t, int w, Vec3 corner, float[] acc, float[] acc2, float time) {
        int n = NullAttack.GRID_N;
        float cell = NullAttack.GRID_CELL;
        double y = corner.y + 0.03;
        float rise = NullEase.outCubic(t / (w * 0.6F));
        float fade = 1.0F - NullEase.inCubic(NullEase.span(w + NullAttack.DIMENSIONAL_GRID.active - 8.0F, w + NullAttack.DIMENSIONAL_GRID.active, t));
        double height = 10.0 * rise;
        // giant lattice in the air: vertical planes on every cell border
        for (int i = 0; i <= n; i++) {
            double x = corner.x + i * cell;
            double z = corner.z + i * cell;
            NullDraw.line(true, new Vec3(x, y, corner.z), new Vec3(x, y, corner.z + n * cell), 0.08F, 1, 1, 1, 0.8F * fade);
            NullDraw.line(true, new Vec3(corner.x, y, z), new Vec3(corner.x + n * cell, y, z), 0.08F, 1, 1, 1, 0.8F * fade);
            NullDraw.line(true, new Vec3(x, y + height, corner.z), new Vec3(x, y + height, corner.z + n * cell), 0.04F,
                    acc[0], acc[1], acc[2], 0.5F * fade);
            NullDraw.line(true, new Vec3(corner.x, y + height, z), new Vec3(corner.x + n * cell, y + height, z), 0.04F,
                    acc[0], acc[1], acc[2], 0.5F * fade);
            for (int j = 0; j <= n; j += 3) {
                double zz = corner.z + j * cell;
                NullDraw.line(true, new Vec3(x, y, zz), new Vec3(x, y + height, zz), 0.035F, acc[0], acc[1], acc[2], 0.45F * fade);
            }
        }
        // danger cells per wave
        for (int k = 0; k < NullAttack.GRID_WAVES; k++) {
            int hit = w + k * NullAttack.GRID_WAVE_GAP;
            long[] bits = NullAttack.gridWave(e.getAttackStart(), k);
            float warn = smooth(hit - 22.0F, hit - 4.0F, t);
            float after = t - hit;
            for (int cz = 0; cz < n; cz++) {
                for (int cx = 0; cx < n; cx++) {
                    if (!NullAttack.gridHas(bits, cz * n + cx)) {
                        continue;
                    }
                    double x0 = corner.x + cx * cell;
                    double z0 = corner.z + cz * cell;
                    if (after < 0) {
                        float pulse = 0.5F + 0.5F * Mth.sin(time * 1.2F);
                        NullDraw.flatQuad(true, x0 + 0.15, z0 + 0.15, x0 + cell - 0.15, z0 + cell - 0.15, y + 0.02,
                                1.0F, 0.22F, 0.4F, 0.12F * warn * (0.5F + 0.5F * pulse));
                        if (warn > 0.5F && ((int) (time * 0.5F) + cx + cz) % 4 != 0) {
                            NullDraw.text("DELETE", new Vec3(x0 + cell / 2, y + 0.06, z0 + cell / 2), 0.5F, 0xFF3A6A,
                                    0.7F * warn, false, null, true);
                        }
                    } else if (after < 10) {
                        // the sector flips over and collapses
                        float u = after / 10.0F;
                        double h = cell * 0.5 * Math.sin(u * Math.PI);
                        Vec3 a = new Vec3(x0, y + h, z0);
                        NullDraw.quad(false, a, new Vec3(x0 + cell, y + h * 0.3, z0), new Vec3(x0 + cell, y + h * 0.3, z0 + cell),
                                new Vec3(x0, y + h, z0 + cell), 0, 0, 0, 1 - u);
                        NullDraw.wireBox(new Vec3(x0 + cell / 2, y + h * 0.6, z0 + cell / 2), new Quaternionf().rotateX(u * 3.14F),
                                cell / 2, 0.05, cell / 2, 0.06F, acc2[0], acc2[1], acc2[2], 1 - u);
                    }
                }
            }
        }
    }

    private static void field(InvertedNullEntity e, float t, int w, Vec3 pos, float[] acc, float[] acc2, float time) {
        float r = InvertedNullEntity.fieldRadius(t, w);
        Vec3 c = pos.add(0, 1.0, 0);
        if (t < w) {
            // the void gathers: a black point with inward streaks
            float k = t / w;
            NullDraw.darkBox(c, new Quaternionf().rotateXYZ(time * 0.1F, time * 0.07F, 0), 0.1 + 0.25 * k, 1.0F);
            return;
        }
        if (r <= 0.05F) {
            return;
        }
        // black sphere
        int la = 14;
        int lo = 24;
        for (int i = 0; i < la; i++) {
            double t0 = Math.PI * i / la - Math.PI / 2;
            double t1 = Math.PI * (i + 1) / la - Math.PI / 2;
            for (int j = 0; j < lo; j++) {
                double p0 = Math.PI * 2 * j / lo;
                double p1 = Math.PI * 2 * (j + 1) / lo;
                NullDraw.quad(false, sph(c, r, t0, p0), sph(c, r, t0, p1), sph(c, r, t1, p1), sph(c, r, t1, p0), 0, 0, 0, 0.97F);
            }
        }
        // silhouette noise: white / cyan static along the boundary
        Vec3 view = c.subtract(NullDraw.cam).normalize();
        Vec3[] uv = basis(view);
        Random rr = new Random((long) (time * 0.75F) * 977L);
        for (int i = 0; i < 90; i++) {
            double a = rr.nextDouble() * Math.PI * 2;
            double len = 0.1 + rr.nextDouble() * 0.5;
            Vec3 d = uv[0].scale(Math.cos(a)).add(uv[1].scale(Math.sin(a)));
            Vec3 tng = uv[0].scale(-Math.sin(a)).add(uv[1].scale(Math.cos(a)));
            Vec3 p = c.add(d.scale(r * (1.0 + (rr.nextDouble() - 0.3) * 0.04)));
            boolean cyan = rr.nextBoolean();
            NullDraw.line(true, p, p.add(tng.scale(len)), 0.04F, cyan ? 0.2F : 1, 1, 1, 0.9F);
        }
        NullDraw.ring(true, c, uv[0], uv[1], r * 1.02, 96, 0.05F, acc[0], acc[1], acc[2], 0.7F);
    }

    // =====================================================================================
    // Shared helpers for the newer attacks
    // =====================================================================================

    /** A burst counts as mid-air when it happens clearly above the arena floor. */
    static boolean isAirburst(InvertedNullEntity e, Vec3 p) {
        return p.y > e.getOrigin().getY() + 1.5;
    }

    /** Spherical burst in the air: three great circles, a camera-facing ring and spokes. */
    private static void airBurst(Vec3 c, float k, double radius, float[] acc, float[] acc2) {
        float a = 1.0F - k;
        if (a <= 0.01F) {
            return;
        }
        double r = 0.3 + radius * k;
        NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), r, 64, 0.18F * a, 1, 1, 1, a);
        NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 1, 0), r * 0.97, 64, 0.12F * a, acc[0], acc[1], acc[2], a);
        NullDraw.ring(true, c, new Vec3(0, 0, 1), new Vec3(0, 1, 0), r * 0.94, 64, 0.12F * a, acc[0], acc[1], acc[2], a);
        Vec3[] uv = basis(c.subtract(NullDraw.cam).normalize());
        NullDraw.ring(true, c, uv[0], uv[1], r * 1.04, 64, 0.3F * a, acc2[0], acc2[1], acc2[2], a * 0.7F);
        for (int i = 0; i < 14; i++) {
            double ang = i * Math.PI * 2 / 14 + i * 0.37;
            Vec3 d = uv[0].scale(Math.cos(ang)).add(uv[1].scale(Math.sin(ang)));
            NullDraw.line(true, c.add(d.scale(r * 0.4)), c.add(d.scale(r * (0.9 + (i % 3) * 0.15))), 0.05F * a, 1, 1, 1, a * 0.8F);
        }
        if (k < 0.35F) {
            NullDraw.darkBox(c, new Quaternionf().rotateXYZ(k * 6, k * 4, 0), 0.6 * (1 - k / 0.35F), 1.0F);
        }
    }

    private static void tri(boolean light, Vec3 a, Vec3 b, Vec3 c, float r, float g, float bl, float al) {
        NullDraw.quad(light, a, b, c, c, r, g, bl, al);
    }

    // =====================================================================================
    // DATA SPIKE
    // =====================================================================================

    private static void spikes(InvertedNullEntity e, float t, int w, Vec3 base, float[] acc, float[] acc2, float time) {
        float[][] lay = NullAttack.spikeLayout(e.getAttackStart());
        float mainH = (float) e.getAttackDir().x;
        double gy = base.y + 0.03;
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        int life = NullAttack.SPIKE_RISE + NullAttack.SPIKE_HOLD + NullAttack.SPIKE_BREAK;
        for (int k = 0; k < lay.length; k++) {
            double x = base.x + lay[k][0];
            double z = base.z + lay[k][1];
            float erupt = w + lay[k][2];
            // coordinate marker: locks on (shrinks with ease-out), blinks just before eruption
            float mk = NullEase.outCubic((t - lay[k][2] * 0.6F) / 6.0F);
            float markFade = 1.0F - NullEase.span(erupt, erupt + 3.0F, t);
            if (mk > 0.0F && markFade > 0.0F) {
                float blink = t > erupt - 6 && ((int) (t * 2.0F)) % 2 == 0 ? 0.35F : 1.0F;
                float a = mk * markFade * blink;
                double rr = 0.55 * (2.2 - 1.2 * mk);
                double c = rr * 0.45;
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        Vec3 corner = new Vec3(x + sx * rr, gy, z + sz * rr);
                        NullDraw.line(true, corner, corner.add(-sx * c, 0, 0), 0.04F, acc[0], acc[1], acc[2], a);
                        NullDraw.line(true, corner, corner.add(0, 0, -sz * c), 0.04F, acc[0], acc[1], acc[2], a);
                    }
                }
                NullDraw.line(true, new Vec3(x - 0.2, gy, z), new Vec3(x + 0.2, gy, z), 0.03F, 1, 1, 1, a);
                NullDraw.line(true, new Vec3(x, gy, z - 0.2), new Vec3(x, gy, z + 0.2), 0.03F, 1, 1, 1, a);
                NullDraw.flatQuad(true, x - rr, z - rr, x + rr, z + rr, gy - 0.01, acc[0], acc[1], acc[2], 0.08F * a);
                if (k == 0) {
                    NullDraw.text(String.format(java.util.Locale.ROOT, "[%d, %d]", Mth.floor(x), Mth.floor(z)),
                            new Vec3(x, gy + 0.35, z), 0.16F, col, a * 0.9F, true, null, true);
                }
            }
            float since = t - erupt;
            if (since < 0 || since > life) {
                continue;
            }
            float rise = NullEase.outExpo(since / NullAttack.SPIKE_RISE);
            float brk = NullEase.span(NullAttack.SPIKE_RISE + NullAttack.SPIKE_HOLD, life, since);
            double h = mainH * lay[k][3] * rise;
            double br = 0.32 + 0.14 * lay[k][3];
            double a0 = k * 2.1 + lay[k][3] * 3.0;
            Vec3 apex = new Vec3(x + Math.sin(a0) * 0.12 * h / 3, gy + h, z + Math.cos(a0) * 0.12 * h / 3);
            Vec3[] bv = new Vec3[3];
            for (int i = 0; i < 3; i++) {
                double a = a0 + i * Math.PI * 2 / 3;
                bv[i] = new Vec3(x + Math.cos(a) * br, gy, z + Math.sin(a) * br);
            }
            if (brk <= 0.0F) {
                // solid for an instant
                for (int i = 0; i < 3; i++) {
                    Vec3 b0 = bv[i];
                    Vec3 b1 = bv[(i + 1) % 3];
                    tri(false, b0, b1, apex, 0, 0, 0, 1.0F);
                    tri(true, b0, b1, apex, acc[0], acc[1], acc[2], 0.12F);
                    NullDraw.glowLine(b0, apex, 0.035F, acc[0], acc[1], acc[2], 1.0F);
                    NullDraw.line(true, b0, b1, 0.03F, acc[0], acc[1], acc[2], 0.9F);
                }
                NullDraw.line(true, new Vec3(x, gy, z), apex, 0.06F, 1, 1, 1, 0.9F);
                for (int g = 0; g < 4; g++) {
                    double s = ((g / 4.0) + time * 0.15) % 1.0;
                    NullDraw.text(((g + k) & 1) == 0 ? "1" : "0", new Vec3(x, gy + h * s, z), 0.18F, col, 0.9F, true, null, true);
                }
            } else {
                // decomposed into polygons drifting apart
                float a = 1.0F - brk;
                for (int i = 0; i < 3; i++) {
                    Vec3 b0 = bv[i];
                    Vec3 b1 = bv[(i + 1) % 3];
                    Vec3 mid = b0.add(b1).scale(0.5);
                    Vec3 out = new Vec3(mid.x - x, 0.15, mid.z - z).normalize();
                    for (int seg = 0; seg < 3; seg++) {
                        double f0 = seg / 3.0;
                        double f1 = (seg + 1) / 3.0;
                        Vec3 drift = out.scale(brk * (0.6 + seg * 0.5)).add(0, brk * 0.4 * seg, 0);
                        Vec3 p0 = b0.add(apex.subtract(b0).scale(f0)).add(drift);
                        Vec3 p1 = b1.add(apex.subtract(b1).scale(f0)).add(drift);
                        Vec3 p2 = b0.add(apex.subtract(b0).scale(f1)).add(drift);
                        tri(true, p0, p1, p2, acc[0], acc[1], acc[2], 0.25F * a);
                        NullDraw.line(true, p0, p2, 0.025F, acc[0], acc[1], acc[2], a);
                        NullDraw.line(true, p0, p1, 0.02F, acc2[0], acc2[1], acc2[2], a * 0.7F);
                    }
                }
            }
        }
    }

    private static void spikeTick(InvertedNullEntity e, int t, int w, Vec3 base, float[] acc, Random r) {
        float[][] lay = NullAttack.spikeLayout(e.getAttackStart());
        float mainH = (float) e.getAttackDir().x;
        for (int k = 0; k < lay.length; k++) {
            int erupt = w + (int) lay[k][2];
            Vec3 p = new Vec3(base.x + lay[k][0], base.y + 0.05, base.z + lay[k][1]);
            if (t == erupt) {
                NullFx.addShake(k == 0 ? 0.45F : 0.15F);
                for (int i = 0; i < 8; i++) {
                    NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.SQUARE, p,
                            new Vec3(r.nextGaussian() * 0.08, 0.1 + r.nextDouble() * 0.15, r.nextGaussian() * 0.08),
                            0.06F, acc[0], acc[1], acc[2], 14 + r.nextInt(8));
                    pp.gravity = 0.01F;
                }
            }
            if (t == erupt + NullAttack.SPIKE_RISE + NullAttack.SPIKE_HOLD) {
                double h = mainH * lay[k][3];
                for (int i = 0; i < 10; i++) {
                    Vec3 q = p.add(0, r.nextDouble() * h, 0);
                    NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.TRIANGLE, q,
                            new Vec3(r.nextGaussian() * 0.07, 0.02 + r.nextDouble() * 0.05, r.nextGaussian() * 0.07),
                            0.08F + r.nextFloat() * 0.1F, acc[0], acc[1], acc[2], 16 + r.nextInt(12));
                    pp.drag = 0.93F;
                    pp.dark = r.nextFloat() < 0.3F;
                }
            }
        }
    }

    // =====================================================================================
    // BINARY ORBIT
    // =====================================================================================

    private static int orbCount(InvertedNullEntity e) {
        return Mth.clamp((int) Math.round(e.getAttackDir().x), 3, 10);
    }

    private static Vec3 orbDir(int k, int n, float spin) {
        double ang = k * Math.PI * 2 / n + spin;
        double elev = ((k % 3) - 1) * 0.5 + (k % 2 == 0 ? 0.12 : -0.08);
        return new Vec3(Math.cos(ang) * Math.cos(elev), Math.sin(elev), Math.sin(ang) * Math.cos(elev));
    }

    /** Orb position: born at Null, surrounds the target, then charges it from its own direction. */
    private static Vec3 orbPos(InvertedNullEntity e, int k, int n, float t, int w, float partial) {
        Vec3 eye = e.getEyePosition(partial);
        Vec3 tgt = e.getAttackPos();
        float spin = Math.min(t, w) * 0.11F;
        Vec3 d = orbDir(k, n, spin);
        float birth = NullEase.outBack(t / 8.0F);
        Vec3 nearNull = eye.add(d.scale(1.5 * birth));
        Vec3 around = tgt.add(d.scale(3.4));
        float move = NullEase.inOutCubic(NullEase.span(8.0F, w * 0.75F, t));
        Vec3 p = nearNull.add(around.subtract(nearNull).scale(move));
        if (t >= w) {
            float u = NullEase.inCubic(NullEase.span(w, w + NullAttack.ORBIT_TRAVEL, t));
            p = around.add(tgt.subtract(around).scale(u));
        }
        return p;
    }

    private static void orbit(InvertedNullEntity e, float t, int w, float[] acc, float[] acc2, float time, float partial) {
        int n = orbCount(e);
        Vec3 tgt = e.getAttackPos();
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        float hitT = w + NullAttack.ORBIT_TRAVEL;
        if (t < hitT) {
            Vec3 prev = null;
            Vec3 first = null;
            for (int k = 0; k < n; k++) {
                Vec3 p = orbPos(e, k, n, t, w, partial);
                // data sphere: three rotating rings + core
                float sp = time * (0.25F + k * 0.03F);
                Quaternionf q = new Quaternionf().rotateXYZ(sp, sp * 0.7F, k);
                org.joml.Vector3f ax = q.transform(new org.joml.Vector3f(1, 0, 0));
                org.joml.Vector3f ay = q.transform(new org.joml.Vector3f(0, 1, 0));
                org.joml.Vector3f az = q.transform(new org.joml.Vector3f(0, 0, 1));
                Vec3 X = new Vec3(ax.x, ax.y, ax.z);
                Vec3 Y = new Vec3(ay.x, ay.y, ay.z);
                Vec3 Z = new Vec3(az.x, az.y, az.z);
                NullDraw.ring(true, p, X, Y, 0.24, 20, 0.025F, acc[0], acc[1], acc[2], 0.95F);
                NullDraw.ring(true, p, Y, Z, 0.24, 20, 0.02F, acc2[0], acc2[1], acc2[2], 0.8F);
                NullDraw.ring(true, p, Z, X, 0.24, 20, 0.02F, acc[0], acc[1], acc[2], 0.7F);
                NullDraw.darkBox(p, q, 0.09, 1.0F);
                Vec3[] uv = basis(p.subtract(NullDraw.cam).normalize());
                NullDraw.ring(true, p, uv[0], uv[1], 0.12, 12, 0.12F, 1, 1, 1, 0.9F);
                // 0 / 1 circling each orb
                for (int g = 0; g < 4; g++) {
                    double ang = time * 0.35 + g * Math.PI / 2 + k;
                    Vec3 gp = p.add(uv[0].scale(Math.cos(ang) * 0.45)).add(Y.scale(Math.sin(ang) * 0.45));
                    NullDraw.text(((g + k) & 1) == 0 ? "0" : "1", gp, 0.16F, col, 0.95F, true, null, true);
                }
                // charge trail
                if (t >= w) {
                    Vec3 dir = tgt.subtract(p);
                    double len = Math.min(2.5, dir.length());
                    if (len > 1e-3) {
                        Vec3 tail = p.subtract(dir.normalize().scale(len));
                        NullDraw.line(true, tail, p, 0.16F, acc[0], acc[1], acc[2], 0.5F);
                        NullDraw.line(true, tail, p, 0.05F, 1, 1, 1, 0.9F);
                    }
                }
                if (prev != null && t > w * 0.6F && t < w) {
                    NullDraw.line(true, prev, p, 0.015F, acc[0], acc[1], acc[2], 0.35F);
                }
                if (first == null) {
                    first = p;
                }
                prev = p;
            }
            if (first != null && prev != null && t > w * 0.6F && t < w) {
                NullDraw.line(true, prev, first, 0.015F, acc[0], acc[1], acc[2], 0.35F);
            }
            // lock-on reticle on the target (contracts with ease-in)
            float lock = NullEase.span(w * 0.5F, w, t);
            if (lock > 0.0F) {
                Vec3[] uv = basis(tgt.subtract(NullDraw.cam).normalize());
                double rr = 1.6 - 1.0 * NullEase.inCubic(lock);
                NullDraw.ring(true, tgt, uv[0], uv[1], rr, 40, 0.035F, 1, 0.3F, 0.45F, 0.8F * lock);
                for (int i = 0; i < 4; i++) {
                    double ang = i * Math.PI / 2 + time * 0.05;
                    Vec3 d = uv[0].scale(Math.cos(ang)).add(uv[1].scale(Math.sin(ang)));
                    NullDraw.line(true, tgt.add(d.scale(rr + 0.1)), tgt.add(d.scale(rr + 0.4)), 0.03F, 1, 0.3F, 0.45F, lock);
                }
            }
        } else {
            float k = NullEase.outCubic((t - hitT) / 10.0F);
            airBurst(tgt, k, 3.0, acc, acc2);
        }
    }

    private static void orbitTick(InvertedNullEntity e, int t, int w, float[] acc, float[] acc2, Random r) {
        int n = orbCount(e);
        if (t == 0) {
            NullParticles.shatter(e.getEyePosition(), 12, 0.15F, 0.05F, acc, false);
        }
        if (t == w) {
            NullFx.addShake(0.3F);
        }
        if (t == w + NullAttack.ORBIT_TRAVEL) {
            Vec3 tgt = e.getAttackPos();
            NullFx.addShake(0.7F);
            NullFx.addScreenGlitch(0.2F);
            NullFx.addImpactSmall(isAirburst(e, tgt) ? tgt : new Vec3(tgt.x, e.getOrigin().getY(), tgt.z));
            for (int k = 0; k < n; k++) {
                Vec3 d = orbDir(k, n, w * 0.11F);
                for (int i = 0; i < 6; i++) {
                    Vec3 vel = d.scale(-0.12).add(r.nextGaussian() * 0.12, r.nextGaussian() * 0.12, r.nextGaussian() * 0.12);
                    NullParticles.P pp = NullParticles.spawn(i % 3 == 0 ? NullParticles.Kind.GLYPH : NullParticles.Kind.SQUARE,
                            tgt, vel, 0.07F + r.nextFloat() * 0.06F, acc[0], acc[1], acc[2], 16 + r.nextInt(10));
                    pp.drag = 0.9F;
                    pp.dark = i % 4 == 1;
                }
            }
        }
    }

    // =====================================================================================
    // DATA RAIN
    // =====================================================================================

    private static final long STRIKES_AT =
            com.hmbre.agent.Vault.Cell.<List<float[]>>lay(new ArrayList<float[]>());

    private static com.hmbre.agent.Vault.Cell<List<float[]>> STRIKES() {
        return new com.hmbre.agent.Vault.Cell<>(STRIKES_AT);
    }

    /** Server-decided rain strike positions. {entityId, x, y, z, landGameTime}. */
    public static void receive(NullFxPacket p) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null || p.type != NullFxPacket.RAIN_STRIKE) {
            return;
        }
        STRIKES().get().add(new float[]{p.entityId, p.x, p.y, p.z, mc.level.getGameTime() + p.delay});
        while (STRIKES().get().size() > 40) {
            STRIKES().get().remove(0);
        }
    }

    private static void tickStrikes(InvertedNullEntity e, float[] acc, Random r) {
        long now = e.level().getGameTime();
        for (float[] st : STRIKES().get()) {
            if ((int) st[0] != e.getId()) {
                continue;
            }
            long land = (long) st[4];
            if (now == land) {
                Vec3 p = new Vec3(st[1], st[2] + 0.05, st[3]);
                NullFx.addRipple(p);
                NullFx.addShake(0.25F);
                for (int i = 0; i < 14; i++) {
                    NullParticles.P pp = NullParticles.spawn(i % 3 == 0 ? NullParticles.Kind.GLYPH : NullParticles.Kind.SQUARE, p,
                            new Vec3(r.nextGaussian() * 0.12, 0.08 + r.nextDouble() * 0.2, r.nextGaussian() * 0.12),
                            0.07F + r.nextFloat() * 0.06F, acc[0], acc[1], acc[2], 14 + r.nextInt(10));
                    pp.gravity = 0.012F;
                }
            }
        }
        STRIKES().get().removeIf(st -> now > (long) st[4] + 12);
    }

    private static void renderStrikes(InvertedNullEntity e, float partial, float[] acc, float[] acc2, float time) {
        float now = e.level().getGameTime() + partial;
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        for (float[] st : STRIKES().get()) {
            if ((int) st[0] != e.getId()) {
                continue;
            }
            float dt = st[4] - now;
            double x = st[1];
            double y = st[2] + 0.04;
            double z = st[3];
            float R = NullAttack.RAIN_RADIUS;
            if (dt > 0) {
                // warning: a square target that contracts onto the landing point (ease-in)
                float u = 1.0F - dt / NullAttack.RAIN_WARN;
                float a = NullEase.outCubic(u * 3.0F);
                double rr = R * (1.0 + 0.8 * (1.0 - NullEase.inCubic(u)));
                Vec3 c0 = new Vec3(x - rr, y, z - rr);
                Vec3 c1 = new Vec3(x + rr, y, z - rr);
                Vec3 c2 = new Vec3(x + rr, y, z + rr);
                Vec3 c3 = new Vec3(x - rr, y, z + rr);
                NullDraw.line(true, c0, c1, 0.05F, acc[0], acc[1], acc[2], a);
                NullDraw.line(true, c1, c2, 0.05F, acc[0], acc[1], acc[2], a);
                NullDraw.line(true, c2, c3, 0.05F, acc[0], acc[1], acc[2], a);
                NullDraw.line(true, c3, c0, 0.05F, acc[0], acc[1], acc[2], a);
                NullDraw.flatQuad(true, x - R, z - R, x + R, z + R, y, 1.0F, 0.25F, 0.4F, 0.1F * a * (0.6F + 0.4F * Mth.sin(time * 1.5F)));
                NullDraw.line(true, new Vec3(x, y, z), new Vec3(x, y + 0.6 + 2.0 * u, z), 0.04F, 1, 1, 1, a * 0.6F);
                // the pillar falls (accelerating) during the last ticks
                if (dt < 4) {
                    float f = NullEase.inCubic(1.0F - dt / 4.0F);
                    double bottom = y + 42.0 * (1.0 - f);
                    Vec3 b = new Vec3(x, bottom, z);
                    Vec3 tp = new Vec3(x, bottom + 14.0, z);
                    NullDraw.line(true, b, tp, 2.2F, acc[0], acc[1], acc[2], 0.35F);
                    NullDraw.line(true, b, tp, 0.9F, 1, 1, 1, 0.9F);
                }
            } else {
                // landed: the column of data thins out and vanishes
                float k = NullEase.outCubic(-dt / 10.0F);
                float a = 1.0F - k;
                if (a <= 0.01F) {
                    continue;
                }
                double top = y + 30.0 * (1.0 - k * 0.6);
                NullDraw.line(true, new Vec3(x, y, z), new Vec3(x, top, z), 2.4F * a, acc[0], acc[1], acc[2], 0.35F * a);
                NullDraw.line(true, new Vec3(x, y, z), new Vec3(x, top, z), 0.9F * a, 1, 1, 1, a);
                for (int g = 0; g < 6; g++) {
                    double s2 = ((g / 6.0) + time * 0.4) % 1.0;
                    NullDraw.text((g & 1) == 0 ? "1" : "0", new Vec3(x, y + s2 * (top - y), z), 0.35F, col, a, true, null, true);
                }
                NullDraw.ring(true, new Vec3(x, y, z), new Vec3(1, 0, 0), new Vec3(0, 0, 1), 0.4 + R * 1.6 * k, 4, 0.12F * a, 1, 1, 1, a);
            }
        }
    }

    private static void rainSky(InvertedNullEntity e, float t, int w, Vec3 center, float[] acc, float[] acc2, float time) {
        int active = NullAttack.DATA_RAIN.active;
        float end = 1.0F - NullEase.inCubic(NullEase.span(w + active - 16.0F, w + active, t));
        float region = NullEase.outCubic(t / (w * 0.8F)) * end;
        if (region <= 0.01F) {
            return;
        }
        double y = e.getOrigin().getY() + 34.0;
        Vec3 c = new Vec3(center.x, y, center.z);
        double R = 48.0 * region;
        NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), R, 96, 0.6F, 1, 1, 1, 0.8F * region);
        NullDraw.ring(true, c, new Vec3(1, 0, 0), new Vec3(0, 0, 1), R * 0.7, 96, 0.3F, acc[0], acc[1], acc[2], 0.6F * region);
        // a slowly turning data disc with strings written on it
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        for (int i = 0; i < 10; i++) {
            double a = i * Math.PI * 2 / 10 + time * 0.01;
            Vec3 p = c.add(Math.cos(a) * R * 0.5, -0.5, Math.sin(a) * R * 0.5);
            Quaternionf q = new Quaternionf().rotateX(Mth.HALF_PI).rotateZ((float) -a);
            NullDraw.text("0x" + Integer.toHexString((i * 7919 + (int) time / 4) & 0xFFFF).toUpperCase(java.util.Locale.ROOT),
                    p, 2.4F, col, 0.6F * region, false, q, true);
        }
    }

    // =====================================================================================
    // REALITY OVERWRITE
    // =====================================================================================

    private static void overwrite(InvertedNullEntity e, float t, int w, Vec3 center, float[] acc, float[] acc2, float time) {
        float[][] regions = NullAttack.overwriteRegions(e.getAttackStart());
        int act = NullAttack.REALITY_OVERWRITE.active;
        float unfold = NullEase.outCubic(t / w);
        float endF = 1.0F - NullEase.inCubic(NullEase.span(w + act - 8.0F, w + act, t));
        int shiftStart = w + NullAttack.OW_SHIFT;
        float shift = NullEase.inOutCubic(NullEase.span(shiftStart, shiftStart + NullAttack.OW_SHIFT_LEN, t));
        int collStart = w + act - NullAttack.OW_COLLAPSE;
        float coll = NullEase.inCubic(NullEase.span(collStart, collStart + NullAttack.OW_COLLAPSE_LEN, t));
        double gy = center.y + 0.05;
        int col = NullDraw.rgb(acc[0], acc[1], acc[2]);
        float a = unfold * endF;
        if (a <= 0.01F) {
            return;
        }

        // 1. a huge data structure unfolds above Null
        Vec3 hub = new Vec3(e.getX(), Math.max(center.y, e.getY()) + 9.0, e.getZ());
        double S = 6.5 * unfold;
        Quaternionf q0 = new Quaternionf().rotateY(time * 0.01F).rotateX(0.3F);
        Quaternionf q1 = new Quaternionf().rotateY(-time * 0.017F).rotateZ(0.5F);
        NullDraw.wireBox(hub, q0, S, S, S, 0.09F, acc[0], acc[1], acc[2], a * (1 - coll));
        NullDraw.wireBox(hub, q1, S * 0.62, S * 0.62, S * 0.62, 0.07F, acc2[0], acc2[1], acc2[2], a * (1 - coll));
        NullDraw.wireBox(hub, q0, S * 0.3, S * 0.3, S * 0.3, 0.06F, 1, 1, 1, a * (1 - coll));
        // lattice cells around it: fragmented and re-placed in different directions
        java.util.Random rr = new java.util.Random(e.getAttackStart() * 31L);
        for (int i = 0; i < 18; i++) {
            double ang = i * Math.PI * 2 / 18;
            double ring = S * (1.6 + (i % 3) * 0.35);
            Vec3 home = hub.add(Math.cos(ang) * ring, (i % 3 - 1) * S * 0.5, Math.sin(ang) * ring);
            Vec3 away = new Vec3(rr.nextGaussian(), rr.nextGaussian() * 0.5, rr.nextGaussian()).normalize().scale(4 + rr.nextDouble() * 9);
            Vec3 p = home.add(away.scale(shift));
            float spin = (float) (shift * Math.PI * (rr.nextBoolean() ? 1 : -1) * 0.5);
            Quaternionf q = new Quaternionf().rotateY((float) ang + spin).rotateX(spin);
            double sz = 0.6 + rr.nextDouble() * 1.1;
            boolean flick = coll > 0 && ((int) (time * 3) + i) % 3 == 0;
            if (!flick) {
                NullDraw.wireBox(p, q, sz, sz, sz, 0.05F, acc[0], acc[1], acc[2], a * (1 - coll));
                if (i % 2 == 0) {
                    NullDraw.darkBox(p, q, sz * 0.8, (1 - coll));
                }
            }
            if (shift > 0.0F && shift < 1.0F) {
                NullDraw.line(true, home, p, 0.02F, acc2[0], acc2[1], acc2[2], 0.5F * a);
            }
        }

        // 2. coordinate lines across the space + labels
        float lines = a * (1 - coll * 0.6F);
        for (int i = -6; i <= 6; i++) {
            double off = i * 6.0;
            for (int lv = 0; lv < 3; lv++) {
                double ly = gy + lv * 5.0;
                float la = lines * (lv == 0 ? 0.45F : 0.22F);
                NullDraw.line(true, new Vec3(center.x - 40, ly, center.z + off), new Vec3(center.x + 40, ly, center.z + off), 0.03F, acc2[0], acc2[1], acc2[2], la);
                NullDraw.line(true, new Vec3(center.x + off, ly, center.z - 40), new Vec3(center.x + off, ly, center.z + 40), 0.03F, acc2[0], acc2[1], acc2[2], la);
            }
            if (i % 2 == 0) {
                NullDraw.text("X:" + Mth.floor(center.x + off), new Vec3(center.x + off, gy + 0.3, center.z - 40), 0.4F, col, lines * 0.7F, true, null, true);
                NullDraw.text("Z:" + Mth.floor(center.z + off), new Vec3(center.x - 40, gy + 0.3, center.z + off), 0.4F, col, lines * 0.7F, true, null, true);
            }
        }

        // 3. the regions: outlined on the ground, then cut out and moved (rotated) elsewhere
        for (int i = 0; i < regions.length; i++) {
            float[] r = regions[i];
            double cx = center.x + r[0] + r[4] * shift;
            double cz = center.z + r[1] + r[5] * shift;
            double ang = r[6] * Mth.HALF_PI * shift;
            double ca = Math.cos(ang);
            double sa = Math.sin(ang);
            Vec3[] corner = new Vec3[4];
            double[][] l = {{-r[2], -r[3]}, {r[2], -r[3]}, {r[2], r[3]}, {-r[2], r[3]}};
            for (int k = 0; k < 4; k++) {
                double X = ca * l[k][0] - sa * l[k][1];
                double Z = sa * l[k][0] + ca * l[k][1];
                corner[k] = new Vec3(cx + X, gy + 0.02, cz + Z);
            }
            float pulse = t < shiftStart ? 0.6F + 0.4F * Mth.sin(time * 1.4F + i) : 1.0F;
            float ra = a * pulse * (1 - coll);
            for (int k = 0; k < 4; k++) {
                Vec3 p0 = corner[k];
                Vec3 p1 = corner[(k + 1) % 4];
                NullDraw.line(true, p0, p1, 0.12F, 1, 1, 1, ra);
                if (shift > 0.0F) {
                    // the cut wall travelling with the region
                    NullDraw.quad(true, p0, p1, p1.add(0, 1.2 * (1 - shift * 0.5), 0), p0.add(0, 1.2 * (1 - shift * 0.5), 0),
                            acc[0], acc[1], acc[2], 0.18F * ra);
                }
            }
            if (t < shiftStart + 4) {
                NullDraw.text(String.format(java.util.Locale.ROOT, "SECTOR 0x%02X", (i * 37 + e.getAttackStart()) & 0xFF),
                        new Vec3(cx, gy + 0.6, cz), 0.4F, col, a * 0.9F, true, null, true);
            }
            // 4. final data collapse: the region erupts into black blocks and light columns
            if (coll > 0.0F) {
                java.util.Random cr = new java.util.Random(i * 131L + (long) (time / 2));
                for (int k = 0; k < 6; k++) {
                    double lx = (cr.nextDouble() - 0.5) * 2 * r[2];
                    double lz = (cr.nextDouble() - 0.5) * 2 * r[3];
                    Vec3 p = new Vec3(cx + ca * lx - sa * lz, gy, cz + sa * lx + ca * lz);
                    double h = 1.0 + cr.nextDouble() * 6.0 * coll;
                    NullDraw.line(true, p, p.add(0, h, 0), 0.12F, acc2[0], acc2[1], acc2[2], 0.8F * endF);
                    NullDraw.darkBox(p.add(0, h * cr.nextDouble(), 0), null, 0.2 + cr.nextDouble() * 0.4, endF);
                }
            }
        }
    }

    private static void overwriteTick(InvertedNullEntity e, int t, int w, Vec3 center, float[] acc, float[] acc2, Random r) {
        int act = NullAttack.REALITY_OVERWRITE.active;
        int shiftStart = w + NullAttack.OW_SHIFT;
        int collStart = w + act - NullAttack.OW_COLLAPSE;
        if (t == 0) {
            NullFx.addScreenGlitch(0.5F);
            NullFx.addShake(0.4F);
        }
        if (t == shiftStart) {
            NullFx.addShake(0.9F);
            NullFx.addScreenGlitch(0.6F);
        }
        if (t == collStart || t == collStart + 6) {
            NullFx.addShake(t == collStart ? 0.8F : 1.8F);
            NullFx.addScreenGlitch(0.9F);
            float[][] regions = NullAttack.overwriteRegions(e.getAttackStart());
            for (float[] rg : regions) {
                Vec3 c = new Vec3(center.x + rg[0] + rg[4], center.y + 0.3, center.z + rg[1] + rg[5]);
                for (int i = 0; i < 18; i++) {
                    Vec3 p = c.add((r.nextFloat() - 0.5) * rg[2] * 2, 0, (r.nextFloat() - 0.5) * rg[3] * 2);
                    NullParticles.P pp = NullParticles.spawn(r.nextBoolean() ? NullParticles.Kind.CUBE : NullParticles.Kind.SQUARE, p,
                            new Vec3(r.nextGaussian() * 0.05, 0.1 + r.nextDouble() * 0.3, r.nextGaussian() * 0.05),
                            0.1F + r.nextFloat() * 0.2F, acc[0], acc[1], acc[2], 24 + r.nextInt(20));
                    pp.dark = r.nextFloat() < 0.5F;
                    pp.gravity = 0.006F;
                }
            }
        }
    }

    private static Vec3 sph(Vec3 c, double r, double lat, double lon) {
        return c.add(Math.cos(lat) * Math.cos(lon) * r, Math.sin(lat) * r, Math.cos(lat) * Math.sin(lon) * r);
    }

    // =====================================================================================
    // Per-tick particle emission and gameplay-synced events
    // =====================================================================================

    public static void tick(InvertedNullEntity e, float[] acc, float[] acc2) {
        Random r = new Random();
        NullState s = e.getState();
        int st = (int) e.stateTime(0);
        if (s == NullState.EMERGE) {
            Rift rift = rift(e);
            float grow = crackGrowth(e, 0);
            if (st < NullState.EM_CRACK_END) {
                NullFx.addShake(0.12F);
                // debris pops from the advancing crack tips
                for (Seg seg : rift.segs) {
                    if (seg.t1 > grow && seg.t0 <= grow && r.nextFloat() < 0.25F) {
                        NullParticles.P p = NullParticles.spawn(NullParticles.Kind.CUBE, seg.b.add(0, 0.05, 0),
                                new Vec3((r.nextFloat() - 0.5) * 0.05, 0.08 + r.nextFloat() * 0.08, (r.nextFloat() - 0.5) * 0.05),
                                0.04F + r.nextFloat() * 0.05F, acc[0], acc[1], acc[2], 20 + r.nextInt(15));
                        p.gravity = 0.006F;
                    }
                }
            }
            if (st >= NullState.EM_CRAWL && st < NullState.EM_STAND && st % 19 == 0) {
                NullFx.addShake(0.35F);
                NullParticles.shatter(new Vec3(e.getX(), e.getOrigin().getY() + 0.1, e.getZ()), 10, 0.25F, 0.06F, acc, true);
            }
        }
        if (s == NullState.EXPAND && st == 0) {
            NullFx.addShake(1.6F);
            NullParticles.shatter(e.position().add(0, 1, 0), 60, 0.9F, 0.1F, acc, true);
        }
        if (s == NullState.CORRUPT && st == NullState.CO_GLITCH) {
            NullFx.addShake(0.8F);
        }
        if (s == NullState.CORRUPT && st == NullState.CO_REVEAL) {
            NullFx.addShake(2.0F);
            NullFx.addScreenGlitch(0.6F);
            NullParticles.shatter(e.position().add(0, 1, 0), 70, 1.1F, 0.1F, acc, true);
        }
        tickStrikes(e, acc, r);
        if (s == NullState.DYING) {
            for (int i = 0; i < 4; i++) {
                NullParticles.P p = NullParticles.spawn(NullParticles.Kind.SQUARE,
                        e.position().add((r.nextFloat() - 0.5) * 0.8, r.nextFloat() * 2.0, (r.nextFloat() - 0.5) * 0.8),
                        new Vec3((r.nextFloat() - 0.5) * 0.05, 0.03 + r.nextFloat() * 0.05, (r.nextFloat() - 0.5) * 0.05),
                        0.05F, acc[0], acc[1], acc[2], 30);
                p.dark = r.nextBoolean();
            }
        }
        if (s != NullState.FIGHT) {
            return;
        }
        for (int i = 0; i < e.attackSlots(); i++) {
            e.selectSlot(i);
            attackTick(e, acc, acc2, r);
        }
        e.selectSlot(0);
    }

    private static void attackTick(InvertedNullEntity e, float[] acc, float[] acc2, Random r) {
        NullAttack atk = e.getAttack();
        if (atk == NullAttack.NONE) {
            return;
        }
        int t = (int) e.attackTime(0);
        int w = e.getAttackWindup();
        Vec3 pos = e.getAttackPos();
        switch (atk) {
            case BINARY_BEAM -> {
                if (t == w) {
                    NullFx.addShake(0.5F);
                    NullFx.addScreenGlitch(0.25F);
                }
                if (t >= w && t < w + 26) {
                    Vec3 eye = e.getEyePosition();
                    Vec3 seg = pos.subtract(eye);
                    for (int i = 0; i < 6; i++) {
                        Vec3 p = eye.add(seg.scale(r.nextDouble()));
                        Vec3 vel = new Vec3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).scale(0.12);
                        NullParticles.P pp = NullParticles.spawn(r.nextBoolean() ? NullParticles.Kind.SQUARE : NullParticles.Kind.SPARK,
                                p, vel, 0.05F, acc[0], acc[1], acc[2], 10 + r.nextInt(10));
                        pp.dark = r.nextFloat() < 0.2F;
                    }
                    // the ground beneath the beam crumbles (only where the beam is close to it)
                    if (t % 2 == 0 && !isAirburst(e, pos)) {
                        Vec3 g = eye.add(seg.scale(r.nextDouble()));
                        Vec3 gp = new Vec3(g.x, e.getOrigin().getY() + 0.05, g.z);
                        NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.TRIANGLE, gp,
                                new Vec3(0, 0.05 + r.nextDouble() * 0.08, 0), 0.15F, acc[0], acc[1], acc[2], 30);
                        pp.drag = 0.97F;
                    }
                }
                if (t == w + 22) {
                    NullFx.addShake(0.9F);
                    boolean air = isAirburst(e, pos);
                    // mid-air: the burst bends the space where it happens, the floor stays intact
                    NullFx.addImpact(air ? pos : new Vec3(pos.x, e.getOrigin().getY(), pos.z));
                    Vec3 g = air ? pos : new Vec3(pos.x, e.getOrigin().getY() + 0.1, pos.z);
                    for (int i = 0; i < 40; i++) {
                        Vec3 vel = air
                                ? new Vec3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).normalize().scale(0.15 + r.nextDouble() * 0.3)
                                : new Vec3(r.nextGaussian() * 0.15, 0.15 + r.nextDouble() * 0.35, r.nextGaussian() * 0.15);
                        NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.TRIANGLE, g, vel,
                                0.12F + r.nextFloat() * 0.2F, acc[0], acc[1], acc[2], 30 + r.nextInt(30));
                        pp.gravity = 0.01F;
                        pp.dark = r.nextFloat() < 0.35F;
                    }
                }
            }
            case GLITCH_BURST -> {
                if (t == w) {
                    NullFx.addShake(0.6F);
                    NullParticles.shatter(pos.add(0, 1.0, 0), 50, 0.6F, 0.1F, acc, true);
                    NullFx.addImpactSmall(new Vec3(pos.x, e.getOrigin().getY(), pos.z));
                }
            }
            case DATA_PRISON -> {
                if (t == w + NullAttack.DATA_PRISON.active - 4) {
                    NullParticles.shatter(pos.add(0, 1.4, 0), 40, 0.4F, 0.08F, acc, false);
                    for (int i = 0; i < 16; i++) {
                        NullParticles.P p = NullParticles.spawn(NullParticles.Kind.GLYPH, pos.add(0, 1.4, 0),
                                new Vec3(r.nextGaussian() * 0.1, r.nextGaussian() * 0.1, r.nextGaussian() * 0.1), 0.12F,
                                acc[0], acc[1], acc[2], 20);
                        p.drag = 0.9F;
                    }
                    NullFx.addShake(0.4F);
                }
            }
            case WORLD_CORRUPTION -> {
                if (t >= w) {
                    double rad = (t - w) * 0.6;
                    for (int i = 0; i < 5; i++) {
                        double a = r.nextDouble() * Math.PI * 2;
                        Vec3 p = new Vec3(pos.x + Math.cos(a) * rad, e.getOrigin().getY() + 0.1, pos.z + Math.sin(a) * rad);
                        NullParticles.P pp = NullParticles.spawn(r.nextBoolean() ? NullParticles.Kind.TRIANGLE : NullParticles.Kind.SQUARE,
                                p, new Vec3(0, 0.03 + r.nextDouble() * 0.04, 0), 0.2F + r.nextFloat() * 0.25F,
                                acc[0], acc[1], acc[2], 40 + r.nextInt(30));
                        pp.drag = 0.96F;
                        pp.dark = r.nextFloat() < 0.4F;
                    }
                    if (t == w) {
                        NullFx.addShake(0.7F);
                    }
                }
            }
            case DIMENSIONAL_GRID -> {
                for (int k = 0; k < NullAttack.GRID_WAVES; k++) {
                    if (t == w + k * NullAttack.GRID_WAVE_GAP) {
                        NullFx.addShake(0.5F);
                        long[] bits = NullAttack.gridWave(e.getAttackStart(), k);
                        for (int c = 0; c < NullAttack.GRID_N * NullAttack.GRID_N; c++) {
                            if (!NullAttack.gridHas(bits, c)) {
                                continue;
                            }
                            double cx = pos.x + (c % NullAttack.GRID_N + 0.5) * NullAttack.GRID_CELL;
                            double cz = pos.z + (c / NullAttack.GRID_N + 0.5) * NullAttack.GRID_CELL;
                            NullParticles.shatter(new Vec3(cx, pos.y + 0.3, cz), 6, 0.35F, 0.2F, acc2, true);
                        }
                    }
                }
            }
            case DATA_SPIKE -> spikeTick(e, t, w, pos, acc, r);
            case BINARY_ORBIT -> orbitTick(e, t, w, acc, acc2, r);
            case DATA_RAIN -> {
                if (t < w + NullAttack.DATA_RAIN.active - 10) {
                    // countless 0 / 1 fall through the air around the player
                    Vec3 cam = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                    float dens = NullEase.outCubic(t / (float) w);
                    int n = (int) (10 * dens);
                    for (int i = 0; i < n; i++) {
                        Vec3 p = cam.add((r.nextFloat() - 0.5) * 36, 9 + r.nextFloat() * 10, (r.nextFloat() - 0.5) * 36);
                        NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.GLYPH, p,
                                new Vec3(0, -0.9 - r.nextFloat() * 0.6, 0), 0.22F + r.nextFloat() * 0.18F,
                                acc[0], acc[1], acc[2], 22);
                        pp.drag = 1.0F;
                    }
                }
                if (t == 0) {
                    NullFx.addShake(0.3F);
                }
            }
            case REALITY_OVERWRITE -> overwriteTick(e, t, w, pos, acc, acc2, r);
            case NULL_FIELD -> {
                float rad = InvertedNullEntity.fieldRadius(t, w);
                if (rad > 0.5F) {
                    Vec3 c = pos.add(0, 1.0, 0);
                    for (int i = 0; i < 6; i++) {
                        Vec3 d = new Vec3(r.nextGaussian(), r.nextGaussian() * 0.6, r.nextGaussian()).normalize();
                        NullParticles.P p = NullParticles.spawn(NullParticles.Kind.SPARK, c.add(d.scale(rad * 1.7)), Vec3.ZERO,
                                0.03F, r.nextBoolean() ? 1.0F : acc[0], 1.0F, 1.0F, 40);
                        p.attractor = c;
                        p.attract = 0.02F;
                        p.drag = 0.9F;
                    }
                }
            }
            default -> { }
        }
    }
}
