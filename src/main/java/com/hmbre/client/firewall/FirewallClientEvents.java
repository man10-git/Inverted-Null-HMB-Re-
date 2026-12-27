package com.hmbre.client.firewall;

import com.hmbre.HmbRe;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Client ticks and drawing of the FIREWALL. */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class FirewallClientEvents {

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            FirewallClientEffects.tick(minecraft);
            FirewallNotices.tick(minecraft);
            FirewallMotion.tick(minecraft);
            FirewallParticleSpawner.tick(minecraft);
            FirewallTrailManager.tick(minecraft);
        }
    }

    @SubscribeEvent
    public static void onCaptureView(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            FirewallTrailManager.captureView(event.getPoseStack());
        }
    }

    @SubscribeEvent
    public static void onRenderFirewallTrails(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        com.mojang.blaze3d.vertex.PoseStack poseStack = new com.mojang.blaze3d.vertex.PoseStack();
        FirewallTrailManager.render(poseStack, minecraft.renderBuffers().bufferSource(),
                net.minecraft.world.phys.Vec3.ZERO);
        minecraft.renderBuffers().bufferSource().endBatch(FirewallRenderTypes.TRAIL);
    }

    private FirewallClientEvents() {}
}
