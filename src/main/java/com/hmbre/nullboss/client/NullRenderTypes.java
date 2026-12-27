package com.hmbre.nullboss.client;

import com.hmbre.nullboss.NullBoss;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;

import java.util.function.Supplier;

/**
 * Render types for the Inverted Null body. Per-entity parameters travel in the vertex color
 * (r = phase / 4, g = glitch, b = dissolve, a = alpha) so several bosses never share uniforms.
 */
public final class NullRenderTypes extends RenderStateShard {

    public static final RenderType BODY = entity("hmbre_null_body", () -> NullShaders.body,
            NO_TRANSPARENCY, COLOR_DEPTH_WRITE, true);
    public static final RenderType GHOST = entity("hmbre_null_ghost", () -> NullShaders.body,
            LIGHTNING_TRANSPARENCY, COLOR_WRITE, false);
    public static final RenderType BODY_GLOW = entity("hmbre_null_body_glow", () -> NullShaders.bodyGlow,
            NO_TRANSPARENCY, COLOR_WRITE, true);
    public static final RenderType GHOST_GLOW = entity("hmbre_null_ghost_glow", () -> NullShaders.bodyGlow,
            LIGHTNING_TRANSPARENCY, COLOR_WRITE, false);

    private static RenderType entity(String name, Supplier<ShaderInstance> shader,
                                     TransparencyStateShard transparency, WriteMaskStateShard mask,
                                     boolean cull) {
        return RenderType.create(name, DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 2048,
                true, transparency != NO_TRANSPARENCY,
                RenderType.CompositeState.builder()
                        .setShaderState(new ShaderStateShard(() -> {
                            ShaderInstance s = shader.get();
                            return s != null ? s : GameRenderer.getRendertypeEntityCutoutNoCullShader();
                        }))
                        .setTextureState(new TextureStateShard(NullBoss.SKIN, false, false))
                        .setTransparencyState(transparency)
                        .setCullState(cull ? CULL : NO_CULL)
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .setWriteMaskState(mask)
                        .createCompositeState(false));
    }

    private NullRenderTypes() {
        super("hmbre_null", () -> { }, () -> { });
    }
}
