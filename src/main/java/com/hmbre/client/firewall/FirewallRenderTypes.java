package com.hmbre.client.firewall;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

/** Separate opaque, hologram and barrier render paths. Null shaders use vanilla fallbacks. */
final class FirewallRenderTypes extends RenderStateShard {
    @com.hmbre.agent.Firm
    static ShaderInstance hologramShader;
    @com.hmbre.agent.Firm
    static ShaderInstance barrierShader;

    static final RenderType HOLOGRAM = RenderType.create(
            HmbReNames.HOLOGRAM,
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            2048,
            true,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() ->
                            hologramShader != null ? hologramShader
                                    : GameRenderer.getRendertypeEntityTranslucentShader()))
                    .setTextureState(new RenderStateShard.TextureStateShard(
                            FirewallAccessoryModel.TEXTURE, false, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setLightmapState(LIGHTMAP)
                    .setOverlayState(OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(true));

    static final RenderType BARRIER = RenderType.create(
            HmbReNames.BARRIER,
            DefaultVertexFormat.POSITION_COLOR_TEX,
            VertexFormat.Mode.TRIANGLES,
            4096,
            true,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() ->
                            barrierShader != null ? barrierShader
                                    : GameRenderer.getPositionColorShader()))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(true));

    /** Additive variants for the emission (bloom) buffer. */
    static final RenderType GLOW_HOLOGRAM = RenderType.create(
            "hmbre_firewall_hologram_glow",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            2048,
            true,
            false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() ->
                            hologramShader != null ? hologramShader
                                    : GameRenderer.getRendertypeEntityTranslucentShader()))
                    .setTextureState(new RenderStateShard.TextureStateShard(
                            FirewallAccessoryModel.TEXTURE, false, false))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setLightmapState(LIGHTMAP)
                    .setOverlayState(OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    static final RenderType GLOW_BARRIER = RenderType.create(
            "hmbre_firewall_barrier_glow",
            DefaultVertexFormat.POSITION_COLOR_TEX,
            VertexFormat.Mode.TRIANGLES,
            4096,
            false,
            false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() ->
                            barrierShader != null ? barrierShader
                                    : GameRenderer.getPositionColorShader()))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    /** Maps the accessory's render types to their emission variants. */
    static net.minecraft.client.renderer.MultiBufferSource glowSource(
            net.minecraft.client.renderer.MultiBufferSource buffers) {
        return type -> buffers.getBuffer(type == HOLOGRAM ? GLOW_HOLOGRAM : type == BARRIER ? GLOW_BARRIER : type);
    }

    static final RenderType TRAIL = RenderType.create(
            HmbReNames.TRAIL,
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            4096,
            true,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(GameRenderer::getPositionColorShader))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(true));

    private static final class HmbReNames {
        private static final String HOLOGRAM = "hmbre_firewall_hologram";
        private static final String BARRIER = "hmbre_firewall_barrier";
        private static final String TRAIL = "hmbre_firewall_trail";
    }

    private FirewallRenderTypes() {
        super("hmbre_firewall", () -> {}, () -> {});
    }
}
