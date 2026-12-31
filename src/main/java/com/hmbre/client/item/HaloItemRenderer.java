package com.hmbre.client.item;

import com.hmbre.HmbRe;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

/**
 * Renderer of the special items: a procedural halo (filled with wireframe) behind them in
 * slots and on the ground, then the item model, then for OVERRIDE a highlight / scanline pass
 * in every context (it replaces the enchantment glint).
 */
public final class HaloItemRenderer extends BlockEntityWithoutLevelRenderer {

    @com.hmbre.agent.Firm
    private static HaloItemRenderer instance;
    @com.hmbre.agent.Firm
    static ShaderInstance haloShader;
    @com.hmbre.agent.Firm
    static ShaderInstance highlightShader;
    @com.hmbre.agent.Firm
    static ShaderInstance silhouetteShader;

    public static final IClientItemExtensions EXTENSIONS = new IClientItemExtensions() {
        @Override
        public BlockEntityWithoutLevelRenderer getCustomRenderer() {
            if (instance == null) {
                instance = new HaloItemRenderer(Minecraft.getInstance());
            }
            return instance;
        }
    };

    @Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Shaders {
        @SubscribeEvent
        public static void onShaders(RegisterShadersEvent event) {
            try {
                event.registerShader(new ShaderInstance(event.getResourceProvider(),
                        new ResourceLocation(HmbRe.MODID, "item_halo"), DefaultVertexFormat.POSITION_COLOR_TEX),
                        s -> haloShader = s);
                event.registerShader(new ShaderInstance(event.getResourceProvider(),
                        new ResourceLocation(HmbRe.MODID, "item_highlight"), DefaultVertexFormat.NEW_ENTITY),
                        s -> highlightShader = s);
                event.registerShader(new ShaderInstance(event.getResourceProvider(),
                        new ResourceLocation(HmbRe.MODID, "item_silhouette"), DefaultVertexFormat.NEW_ENTITY),
                        s -> silhouetteShader = s);
            } catch (Exception e) {
            }
        }

        private Shaders() {}
    }

    private static final class Types extends RenderStateShard {
        static final RenderType HALO = RenderType.create("hmbre_item_halo", DefaultVertexFormat.POSITION_COLOR_TEX,
                VertexFormat.Mode.QUADS, 256, false, true, RenderType.CompositeState.builder()
                        .setShaderState(new ShaderStateShard(() -> haloShader != null ? haloShader
                                : GameRenderer.getPositionColorTexShader()))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false));
        static final RenderType HIGHLIGHT = RenderType.create("hmbre_item_highlight", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 1024, false, true, RenderType.CompositeState.builder()
                        .setShaderState(new ShaderStateShard(() -> highlightShader != null ? highlightShader
                                : GameRenderer.getRendertypeEntityTranslucentShader()))
                        .setTextureState(new TextureStateShard(TextureAtlas.LOCATION_BLOCKS, false, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false));

        private static final java.util.Map<ResourceLocation, RenderType> SILHOUETTE = new java.util.HashMap<>();

        static RenderType silhouette(ResourceLocation texture) {
            return SILHOUETTE.computeIfAbsent(texture, tex -> RenderType.create("hmbre_silhouette_" + tex,
                    DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 2048, false, false,
                    RenderType.CompositeState.builder()
                            .setShaderState(new ShaderStateShard(() -> silhouetteShader != null ? silhouetteShader
                                    : GameRenderer.getPositionColorTexShader()))
                            .setTextureState(new TextureStateShard(tex, false, false))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)));
        }

        private Types() {
            super("hmbre_item_fx", () -> { }, () -> { });
        }
    }

    private HaloItemRenderer(Minecraft mc) {
        super(mc.getBlockEntityRenderDispatcher(), mc.getEntityModels());
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext ctx, PoseStack pose, MultiBufferSource buffers,
                             int light, int overlay) {
        BakedModel inner = HaloModel.current;
        HmbItemStyle style = HmbItemStyle.of(stack);
        if (style != null && (ctx == ItemDisplayContext.GUI || ctx == ItemDisplayContext.GROUND)) {
            drawHalo(style, pose.last().pose(), buffers, 0.5F, 0.5F, 0.36F, 1.04F,
                    ctx == ItemDisplayContext.GROUND ? 0.85F : 1.0F);
        }
        if (inner == null) {
            return;
        }
        boolean override = style == HmbItemStyle.OVERRIDE;
        ItemRenderer ir = Minecraft.getInstance().getItemRenderer();
        for (BakedModel m : inner.getRenderPasses(stack, true)) {
            for (RenderType rt : m.getRenderTypes(stack, true)) {
                VertexConsumer vc = ItemRenderer.getFoilBufferDirect(buffers, rt, true, !override && stack.hasFoil());
                ir.renderModelLists(m, stack, light, overlay, pose, vc);
            }
            if (override && ctx != ItemDisplayContext.FIXED) {
                // only the flat front / back faces: the thin side faces of the sprite must not get
                // an outline (that is what stuck out of the blade)
                VertexConsumer hv = buffers.getBuffer(Types.HIGHLIGHT);
                net.minecraft.util.RandomSource rnd = net.minecraft.util.RandomSource.create(42L);
                for (net.minecraft.client.renderer.block.model.BakedQuad q : m.getQuads(null, null, rnd)) {
                    if (q.getDirection() == net.minecraft.core.Direction.NORTH
                            || q.getDirection() == net.minecraft.core.Direction.SOUTH) {
                        putWithSprite(hv, pose, q);
                    }
                }
                for (net.minecraft.core.Direction dir : new net.minecraft.core.Direction[]{
                        net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH}) {
                    rnd.setSeed(42L);
                    for (net.minecraft.client.renderer.block.model.BakedQuad q : m.getQuads(null, dir, rnd)) {
                        putWithSprite(hv, pose, q);
                    }
                }
            }
        }
    }

    /**
     * The outline shader must never sample the atlas neighbours of the sprite, so the sprite's
     * texel rectangle travels in the otherwise unused lightmap (origin) and overlay (size).
     */
    private static void putWithSprite(VertexConsumer vc, PoseStack pose,
                                      net.minecraft.client.renderer.block.model.BakedQuad q) {
        net.minecraft.client.renderer.texture.TextureAtlasSprite sp = q.getSprite();
        int origin = (sp.getX() & 0xFFFF) | ((sp.getY() & 0xFFFF) << 16);
        int size = (sp.contents().width() & 0xFFFF) | ((sp.contents().height() & 0xFFFF) << 16);
        float green = OverrideTint.full() ? 0.0F : 1.0F; // the shader's switch, not a colour
        vc.putBulkData(pose.last(), q, green, 1.0F, 1.0F, origin, size);
    }

    /**
     * One quad carrying the whole procedural halo.
     *
     * @param cx    centre in the pose space
     * @param half  half size of the quad (the halo's outer spikes reach about this far)
     */
    public static void drawHalo(HmbItemStyle style, Matrix4f m, MultiBufferSource buffers, float cx, float cy,
                                float z, float half, float alpha) {
        drawHalo(code(style), m, buffers, cx, cy, z, half, alpha);
    }

    /** Shader code of a style's halo (item_halo.fsh). */
    static float code(HmbItemStyle style) {
        return switch (style) {
            case OVERRIDE -> OverrideTint.full() ? 0.2F : 0.0F;
            case FIREWALL -> 0.5F;
            case HALO -> 0.8F;
            case NULL -> 1.0F;
        };
    }

    /** @param code the shader's style code (see item_halo.fsh) */
    public static void drawHalo(float code, Matrix4f m, MultiBufferSource buffers, float cx, float cy,
                                float z, float half, float alpha) {
        VertexConsumer vc = buffers.getBuffer(Types.HALO);
        // the quad is larger than the shape so glow and rays are never cut by its border
        float u = 1.4F;
        half *= u;
        vc.vertex(m, cx - half, cy - half, z).color(code, 0.0F, 0.0F, alpha).uv(-u, -u).endVertex();
        vc.vertex(m, cx + half, cy - half, z).color(code, 0.0F, 0.0F, alpha).uv(u, -u).endVertex();
        vc.vertex(m, cx + half, cy + half, z).color(code, 0.0F, 0.0F, alpha).uv(u, u).endVertex();
        vc.vertex(m, cx - half, cy + half, z).color(code, 0.0F, 0.0F, alpha).uv(-u, u).endVertex();
    }

    // ---------------------------------------------------------------------------------------
    // Silhouettes (preview outlines)
    // ---------------------------------------------------------------------------------------

    /** Sets the colour of the next silhouette flush. */
    public static void silhouetteColor(float r, float g, float b, float a) {
        if (silhouetteShader != null) {
            silhouetteShader.safeGetUniform("OutlineColor").set(r, g, b, a);
        }
    }

    /**
     * Buffers that turn everything drawn into a flat silhouette using {@code texture}'s alpha.
     * Non-entity vertex formats are dropped.
     */
    public static MultiBufferSource silhouette(MultiBufferSource base, ResourceLocation texture) {
        RenderType sil = Types.silhouette(texture);
        return type -> type.format() == DefaultVertexFormat.NEW_ENTITY ? base.getBuffer(sil) : NOOP;
    }

    private static final VertexConsumer NOOP = new VertexConsumer() {
        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            return this;
        }

        @Override
        public void endVertex() {
        }

        @Override
        public void defaultColor(int r, int g, int b, int a) {
        }

        @Override
        public void unsetDefaultColor() {
        }
    };
}
