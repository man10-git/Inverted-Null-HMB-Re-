package com.hmbre.nullboss.client;

import com.hmbre.nullboss.NullBoss;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;

/**
 * Immediate VFX drawing in camera-relative world space. Two quad batches: ADD (light, additive)
 * and DARK (black / alpha). In the glow pass the same calls feed the emission buffer: light
 * elements glow, dark elements occlude the glow behind them.
 */
public final class NullDraw {
    private static final BufferBuilder ADD = new BufferBuilder(1 << 18);
    private static final BufferBuilder DARK = new BufferBuilder(1 << 16);
    private static final MultiBufferSource.BufferSource TEXT =
            MultiBufferSource.immediate(new BufferBuilder(1 << 16));

    @com.hmbre.agent.Firm
    public static Matrix4f view = new Matrix4f();
    @com.hmbre.agent.Firm
    public static Vec3 cam = Vec3.ZERO;
    public static boolean glowPass;
    /** Global multiplier for light elements (glow pass may boost). */
    public static float lightGain = 1.0F;

    private NullDraw() {}

    public static void begin(Matrix4f viewMatrix, Vec3 camera, boolean glow) {
        view = viewMatrix;
        cam = camera;
        glowPass = glow;
        lightGain = glow ? 1.0F : 1.0F;
        // a pass that was broken off by an exception must not take every later one with it
        drop(ADD);
        drop(DARK);
        ADD.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        DARK.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
    }

    /** {@code discard()} would leave the builder in the middle of its work for good. */
    private static void drop(BufferBuilder b) {
        if (b.building()) {
            b.end().release();
        }
    }

    private static long told;

    /**
     * A pass was broken off by an exception: what it had begun is ended, so that neither the game's
     * next one nor its own next one finds it in the way.
     */
    public static void brokenOff(String what, Throwable t) {
        com.hmbre.verify.Statics.mend();
        drop(com.mojang.blaze3d.vertex.Tesselator.getInstance().getBuilder());
        drop(ADD);
        drop(DARK);
        net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.enableCull();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        long now = System.nanoTime();
        if (told == 0L || now - told > 5_000_000_000L) {
            told = now;
        }
    }

    public static void end() {
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        BufferUploader.drawWithShader(DARK.end());
        RenderSystem.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        BufferUploader.drawWithShader(ADD.end());
        RenderSystem.defaultBlendFunc();
        TEXT.endBatch();
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    // ------------------------------------------------------------------ primitives

    private static void v(BufferBuilder b, double x, double y, double z, float r, float g, float bl, float a) {
        b.vertex(view, (float) (x - cam.x), (float) (y - cam.y), (float) (z - cam.z)).color(r, g, bl, a).endVertex();
    }

    public static void quad(boolean light, Vec3 a, Vec3 b, Vec3 c, Vec3 d, float r, float g, float bl, float al) {
        BufferBuilder buf = light ? ADD : DARK;
        if (light) {
            al = Math.min(1.0F, al * lightGain);
        } else if (glowPass) {
            r = g = bl = 0.0F;
        }
        v(buf, a.x, a.y, a.z, r, g, bl, al);
        v(buf, b.x, b.y, b.z, r, g, bl, al);
        v(buf, c.x, c.y, c.z, r, g, bl, al);
        v(buf, d.x, d.y, d.z, r, g, bl, al);
    }

    /** Quad in an arbitrary model space (e.g. the head of the model), z-facing. */
    public static void quadLocal(boolean light, Matrix4f m, float x0, float y0, float x1, float y1, float z,
                                 float r, float g, float bl, float al) {
        BufferBuilder buf = light ? ADD : DARK;
        if (light) {
            al = Math.min(1.0F, al * lightGain);
        } else if (glowPass) {
            r = g = bl = 0.0F;
        }
        buf.vertex(m, x0, y0, z).color(r, g, bl, al).endVertex();
        buf.vertex(m, x1, y0, z).color(r, g, bl, al).endVertex();
        buf.vertex(m, x1, y1, z).color(r, g, bl, al).endVertex();
        buf.vertex(m, x0, y1, z).color(r, g, bl, al).endVertex();
    }

    /** Camera-facing thick line. */
    public static void line(boolean light, Vec3 a, Vec3 b, float width, float r, float g, float bl, float al) {
        Vec3 dir = b.subtract(a);
        Vec3 mid = a.add(b).scale(0.5).subtract(cam);
        Vec3 side = dir.cross(mid);
        double len = side.length();
        if (len < 1e-6) {
            return;
        }
        side = side.scale(width * 0.5 / len);
        quad(light, a.subtract(side), a.add(side), b.add(side), b.subtract(side), r, g, bl, al);
    }

    /** Line with a soft halo (two widths). */
    public static void glowLine(Vec3 a, Vec3 b, float width, float r, float g, float bl, float al) {
        line(true, a, b, width * 3.5F, r, g, bl, al * 0.18F);
        line(true, a, b, width, r, g, bl, al);
    }

    /** Flat quad lying on the XZ plane. */
    public static void flatQuad(boolean light, double x0, double z0, double x1, double z1, double y,
                                float r, float g, float bl, float al) {
        quad(light, new Vec3(x0, y, z0), new Vec3(x1, y, z0), new Vec3(x1, y, z1), new Vec3(x0, y, z1), r, g, bl, al);
    }

    /** Ground strip between two points (for cracks). */
    public static void groundStrip(boolean light, Vec3 a, Vec3 b, float wa, float wb,
                                   float r, float g, float bl, float al) {
        Vec3 d = b.subtract(a);
        Vec3 side = new Vec3(-d.z, 0, d.x);
        double len = side.length();
        if (len < 1e-6) {
            return;
        }
        side = side.scale(1.0 / len);
        quad(light, a.add(side.scale(-wa * 0.5)), a.add(side.scale(wa * 0.5)),
                b.add(side.scale(wb * 0.5)), b.add(side.scale(-wb * 0.5)), r, g, bl, al);
    }

    /** Circle of line segments in the plane spanned by u, v. */
    public static void ring(boolean light, Vec3 c, Vec3 u, Vec3 v2, double radius, int seg, float width,
                            float r, float g, float bl, float al) {
        Vec3 prev = null;
        for (int i = 0; i <= seg; i++) {
            double a = i * Math.PI * 2.0 / seg;
            Vec3 p = c.add(u.scale(Math.cos(a) * radius)).add(v2.scale(Math.sin(a) * radius));
            if (prev != null) {
                line(light, prev, p, width, r, g, bl, al);
            }
            prev = p;
        }
    }

    /** Wireframe box edges (axis aligned around center with half extents). */
    public static void wireBox(Vec3 c, Quaternionf rot, double hx, double hy, double hz, float width,
                               float r, float g, float bl, float al) {
        Vec3[] p = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            org.joml.Vector3f o = new org.joml.Vector3f(
                    (float) ((i & 1) == 0 ? -hx : hx), (float) ((i & 2) == 0 ? -hy : hy), (float) ((i & 4) == 0 ? -hz : hz));
            if (rot != null) {
                rot.transform(o);
            }
            p[i] = c.add(o.x, o.y, o.z);
        }
        int[][] e = {{0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        for (int[] k : e) {
            line(true, p[k[0]], p[k[1]], width, r, g, bl, al);
        }
    }

    /** Solid dark cube (for fragments). */
    public static void darkBox(Vec3 c, Quaternionf rot, double h, float alpha) {
        Vec3[] p = new Vec3[8];
        for (int i = 0; i < 8; i++) {
            org.joml.Vector3f o = new org.joml.Vector3f(
                    (float) ((i & 1) == 0 ? -h : h), (float) ((i & 2) == 0 ? -h : h), (float) ((i & 4) == 0 ? -h : h));
            if (rot != null) {
                rot.transform(o);
            }
            p[i] = c.add(o.x, o.y, o.z);
        }
        int[][] f = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 3, 7, 5}};
        for (int[] k : f) {
            quad(false, p[k[0]], p[k[1]], p[k[2]], p[k[3]], 0.01F, 0.012F, 0.02F, alpha);
        }
    }

    // ------------------------------------------------------------------ text

    /** GUI text without GuiGraphics' own text methods: a foreign hook there can switch them off. */
    public static void text(net.minecraft.client.gui.GuiGraphics g, net.minecraft.client.gui.Font font,
                            FormattedCharSequence s, int x, int y, int color) {
        font.drawInBatch(s, x, y, color, false, g.pose().last().pose(), g.bufferSource(),
                net.minecraft.client.gui.Font.DisplayMode.NORMAL, 0, 15728880);
        g.flush();
    }

    public static FormattedCharSequence styled(String s) {
        return Component.literal(s).withStyle(Style.EMPTY.withFont(NullBoss.FONT)).getVisualOrderText();
    }

    /**
     * Text at a world position. {@code billboard} faces the camera; otherwise {@code orient}
     * (may be null = flat facing up) is applied.
     */
    public static void text(String s, Vec3 pos, float scale, int rgb, float alpha, boolean billboard,
                            Quaternionf orient, boolean centered) {
        if (alpha <= 0.02F || s.isEmpty()) {
            return;
        }
        Font font = Minecraft.getInstance().font;
        PoseStack ps = new PoseStack();
        ps.mulPoseMatrix(view);
        ps.translate(pos.x - cam.x, pos.y - cam.y, pos.z - cam.z);
        if (billboard) {
            ps.mulPose(Minecraft.getInstance().gameRenderer.getMainCamera().rotation());
        } else if (orient != null) {
            ps.mulPose(orient);
        } else {
            ps.mulPose(Axis.XP.rotationDegrees(90.0F));
        }
        float s2 = scale / 10.0F;
        ps.scale(-s2, -s2, s2);
        FormattedCharSequence seq = styled(s);
        float x = centered ? -font.width(seq) / 2.0F : 0.0F;
        int a = Math.max(5, Math.min(255, (int) (alpha * 255.0F)));
        int color = glowPass ? ((a << 24) | (rgb & 0xFFFFFF)) : ((a << 24) | (rgb & 0xFFFFFF));
        font.drawInBatch(seq, x, -4.0F, color, false, ps.last().pose(), TEXT,
                Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
    }

    public static int rgb(float r, float g, float b) {
        return ((int) (Math.min(1, r) * 255) << 16) | ((int) (Math.min(1, g) * 255) << 8) | (int) (Math.min(1, b) * 255);
    }
}
