package com.hmbre.nullboss.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.BlendMode;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * Off-screen targets and full-screen passes: scene copy, glow buffer, bloom chain.
 */
public final class NullPost {
    /** Copy of the main color + depth taken before the cyber pass. */
    public static TextureTarget scene;
    /** Emission buffer (with a depth copy for occlusion). */
    public static TextureTarget glow;
    /** Second scene copy for passes layered on top of the cyber space (OVERRIDE debug space). */
    public static TextureTarget scene2;
    /** Depth right after the entity pass (before water / translucent blocks). */
    public static TextureTarget preTranslucent;
    /** Copy of the frame after the translucent blocks (water pass input). */
    public static TextureTarget water;
    /** Copy used by the screen-effects pass. */
    public static TextureTarget screenCopy;
    /** Bloom chain: [level][0 = horizontal, 1 = vertical]. */
    public static final TextureTarget[][] chain = new TextureTarget[3][2];

    private static final BlendMode OPAQUE = new BlendMode();

    private NullPost() {}

    public static RenderTarget main() {
        return Minecraft.getInstance().getMainRenderTarget();
    }

    public static void ensure() {
        RenderTarget m = main();
        int w = m.width;
        int h = m.height;
        scene = resize(scene, w, h, true, m.isStencilEnabled());
        glow = resize(glow, w, h, true, m.isStencilEnabled());
        scene2 = resize(scene2, w, h, true, m.isStencilEnabled());
        screenCopy = resize(screenCopy, w, h, true, m.isStencilEnabled());
        preTranslucent = resize(preTranslucent, w, h, true, m.isStencilEnabled());
        water = resize(water, w, h, true, m.isStencilEnabled());
        // performance mode: the bloom chain starts at quarter resolution
        int div = com.hmbre.config.HmbClientConfig.performance() ? 2 : 1;
        int cw = Math.max(1, w / div);
        int ch = Math.max(1, h / div);
        for (int i = 0; i < chain.length; i++) {
            cw = Math.max(1, cw / 2);
            ch = Math.max(1, ch / 2);
            for (int j = 0; j < 2; j++) {
                chain[i][j] = resize(chain[i][j], cw, ch, false, false);
            }
        }
    }

    private static TextureTarget resize(TextureTarget t, int w, int h, boolean depth, boolean stencil) {
        if (t != null && t.width == w && t.height == h) {
            return t;
        }
        if (t == null) {
            t = new TextureTarget(w, h, depth, Minecraft.ON_OSX);
            t.setClearColor(0, 0, 0, 0);
            if (stencil) {
                t.enableStencil();
            }
        } else {
            t.resize(w, h, Minecraft.ON_OSX);
        }
        t.setFilterMode(GL11.GL_LINEAR);
        return t;
    }

    /** Blits color (and depth when both have it) from src to dst. Leaves the draw FBO unbound. */
    public static void copy(RenderTarget src, RenderTarget dst, boolean depth) {
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, src.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dst.frameBufferId);
        int mask = GL11.GL_COLOR_BUFFER_BIT | (depth ? GL11.GL_DEPTH_BUFFER_BIT : 0);
        GlStateManager._glBlitFrameBuffer(0, 0, src.width, src.height, 0, 0, dst.width, dst.height,
                mask, GL11.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    /** Copies only the depth buffer. */
    public static void copyDepth(RenderTarget src, RenderTarget dst) {
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, src.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dst.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, src.width, src.height, 0, 0, dst.width, dst.height,
                GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    /** Draws a full-screen triangle pair with the given shader into the bound target. */
    public static void fullscreen(ShaderInstance shader) {
        RenderSystem.setShader(() -> shader);
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        bb.vertex(-1, -1, 0).endVertex();
        bb.vertex(1, -1, 0).endVertex();
        bb.vertex(1, 1, 0).endVertex();
        bb.vertex(-1, 1, 0).endVertex();
        BufferUploader.drawWithShader(bb.end());
    }

    /** Restores the blend bookkeeping so later vanilla shaders are not affected by ours. */
    public static void resetBlend() {
        OPAQUE.apply();
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    }

    /**
     * Blurs {@link #glow} down the chain and adds it to the main target.
     */
    public static void bloom(float strength) {
        ShaderInstance blurS = NullShaders.blur;
        ShaderInstance bloomS = NullShaders.bloom;
        if (blurS == null || bloomS == null) {
            return;
        }
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        RenderTarget src = glow;
        for (TextureTarget[] level : chain) {
            // horizontal (also downsamples through linear filtering)
            level[0].bindWrite(true);
            blurS.setSampler("DiffuseSampler", src.getColorTextureId());
            blurS.safeGetUniform("Dir").set(1.0F / src.width, 0.0F);
            fullscreen(blurS);
            // vertical
            level[1].bindWrite(true);
            blurS.setSampler("DiffuseSampler", level[0].getColorTextureId());
            blurS.safeGetUniform("Dir").set(0.0F, 1.0F / level[0].height);
            fullscreen(blurS);
            src = level[1];
        }
        RenderTarget m = main();
        m.bindWrite(true);
        bloomS.setSampler("Bloom0", glow.getColorTextureId());
        bloomS.setSampler("Bloom1", chain[0][1].getColorTextureId());
        bloomS.setSampler("Bloom2", chain[1][1].getColorTextureId());
        bloomS.setSampler("Bloom3", chain[2][1].getColorTextureId());
        bloomS.safeGetUniform("Intensity").set(0.35F * strength, 0.9F * strength, 1.1F * strength, 1.3F * strength);
        fullscreen(bloomS);
        resetBlend();
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
    }
}
