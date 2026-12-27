package com.hmbre.client.firewall;

import com.hmbre.HmbRe;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;

/** Client registrations for the FIREWALL model layer and dedicated shaders. */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class FirewallClient {
    static final ModelLayerLocation FIREWALL_LAYER = new ModelLayerLocation(
            new ResourceLocation(HmbRe.MODID, "firewall_accessory"), "main");

    @SubscribeEvent
    public static void registerLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        event.registerLayerDefinition(FIREWALL_LAYER, FirewallAccessoryModel::createBodyLayer);
    }

    @SubscribeEvent
    public static void addLayers(EntityRenderersEvent.AddLayers event) {
        for (String skin : event.getSkins()) {
            PlayerRenderer renderer = event.getSkin(skin);
            if (renderer != null) {
                renderer.addLayer(new FirewallBackLayer(renderer,
                        event.getEntityModels().bakeLayer(FIREWALL_LAYER)));
            }
        }
    }

    @SubscribeEvent
    public static void registerShaders(RegisterShadersEvent event) {
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    new ResourceLocation(HmbRe.MODID, "firewall_hologram"),
                    DefaultVertexFormat.NEW_ENTITY),
                    shader -> FirewallRenderTypes.hologramShader = shader);
        } catch (IOException | RuntimeException exception) {
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    new ResourceLocation(HmbRe.MODID, "firewall_barrier"),
                    DefaultVertexFormat.POSITION_COLOR_TEX),
                    shader -> FirewallRenderTypes.barrierShader = shader);
        } catch (IOException | RuntimeException exception) {
        }
    }

    private FirewallClient() {}
}
