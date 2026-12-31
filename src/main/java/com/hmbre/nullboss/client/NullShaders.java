package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.NullBoss;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.function.Consumer;

/**
 * Client registration: shaders and the entity renderer.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class NullShaders {
    @com.hmbre.agent.Firm
    public static ShaderInstance cyber;
    @com.hmbre.agent.Firm
    public static ShaderInstance blur;
    @com.hmbre.agent.Firm
    public static ShaderInstance bloom;
    @com.hmbre.agent.Firm
    public static ShaderInstance screen;
    @com.hmbre.agent.Firm
    public static ShaderInstance body;
    @com.hmbre.agent.Firm
    public static ShaderInstance bodyGlow;
    @com.hmbre.agent.Firm
    public static ShaderInstance punch;
    @com.hmbre.agent.Firm
    public static ShaderInstance pit;
    @com.hmbre.agent.Firm
    public static ShaderInstance overrideDebug;

    public static boolean ready() {
        return cyber != null && blur != null && bloom != null && screen != null
                && body != null && bodyGlow != null && punch != null && pit != null;
    }

    @SubscribeEvent
    public static void onRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(NullBoss.INVERTED_NULL.get(), InvertedNullRenderer::new);
        event.registerEntityRenderer(NullBoss.DEBUG_NULL.get(), InvertedNullRenderer::new);
    }

    /**
     * Overworld effects that hide vanilla clouds while the cyber space is deployed (the sky is
     * replaced, so clouds floating in it break the illusion).
     */
    @SubscribeEvent
    public static void onDimensionEffects(net.minecraftforge.client.event.RegisterDimensionSpecialEffectsEvent event) {
        event.register(net.minecraft.world.level.dimension.BuiltinDimensionTypes.OVERWORLD_EFFECTS,
                new net.minecraft.client.renderer.DimensionSpecialEffects.OverworldEffects() {
                    @Override
                    public boolean renderClouds(net.minecraft.client.multiplayer.ClientLevel level, int ticks,
                                                float partialTick, com.mojang.blaze3d.vertex.PoseStack poseStack,
                                                double camX, double camY, double camZ, org.joml.Matrix4f projection) {
                        return NullFx.hidesClouds();
                    }
                });
    }

    @SubscribeEvent
    public static void onShaders(RegisterShadersEvent event) {
        reg(event, "null_cyber", DefaultVertexFormat.POSITION, s -> cyber = s);
        reg(event, "null_blur", DefaultVertexFormat.POSITION, s -> blur = s);
        reg(event, "null_bloom", DefaultVertexFormat.POSITION, s -> bloom = s);
        reg(event, "null_screen", DefaultVertexFormat.POSITION, s -> screen = s);
        reg(event, "null_body", DefaultVertexFormat.NEW_ENTITY, s -> body = s);
        reg(event, "null_body_glow", DefaultVertexFormat.NEW_ENTITY, s -> bodyGlow = s);
        reg(event, "null_punch", DefaultVertexFormat.POSITION, s -> punch = s);
        reg(event, "null_pit", DefaultVertexFormat.POSITION_COLOR_TEX, s -> pit = s);
        reg(event, "override_debug", DefaultVertexFormat.POSITION, s -> overrideDebug = s);
    }

    private static void reg(RegisterShadersEvent event, String name, VertexFormat format,
                            Consumer<ShaderInstance> sink) {
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    new ResourceLocation(HmbRe.MODID, name), format), sink);
        } catch (Exception e) {
        }
    }

    private NullShaders() {}
}
