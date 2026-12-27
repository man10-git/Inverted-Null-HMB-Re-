package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.item.OverrideSword;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * First-person 1.8-style guard pose for the OVERRIDE sword.
 *
 * <p>Vanilla 1.20.1 treats first-person {@code UseAnim.BLOCK} exactly like {@code UseAnim.NONE}
 * (the 1.8 sword-block render was removed in 1.9), so {@code startUsingItem} alone never tilts the
 * sword. While the player is guarding, cancel the vanilla hand render and draw the item with the
 * classic transform: base arm position, ~45 degrees inward tilt, slight raise.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class OverrideGuardRenderer {

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        ItemStack stack = event.getItemStack();
        if (!(stack.getItem() instanceof OverrideSword)) {
            return;
        }
        if (!player.isUsingItem() || player.getUsedItemHand() != event.getHand()) {
            return;
        }
        event.setCanceled(true);
        boolean mainRight = player.getMainArm() == HumanoidArm.RIGHT;
        boolean right = (event.getHand() == InteractionHand.MAIN_HAND) == mainRight;
        int side = right ? 1 : -1;
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        // Vanilla arm base (ItemInHandRenderer.applyItemArmTransform), then the 1.8 block tilt:
        // a ROLL about the view axis tips the blade sideways toward the screen centre (instead of
        // yawing the flat of the blade into the camera), with a small yaw for depth.
        pose.translate(side * 0.56F, -0.52F + event.getEquipProgress() * -0.6F, -0.72F);
        // Roll about the view axis tips the blade sideways toward the screen centre; the yaw 45
        // is kept as requested, with a slight pitch for depth.
        pose.mulPose(Axis.ZP.rotationDegrees(side * 45.0F));
        pose.mulPose(Axis.YP.rotationDegrees(side * 45.0F));
        pose.mulPose(Axis.XP.rotationDegrees(-15.0F));
        pose.translate(0.0F, 0.1F, 0.05F);
        mc.getItemRenderer().renderStatic(player, stack,
                right ? ItemDisplayContext.FIRST_PERSON_RIGHT_HAND
                        : ItemDisplayContext.FIRST_PERSON_LEFT_HAND,
                !right, pose, event.getMultiBufferSource(), mc.level, event.getPackedLight(),
                OverlayTexture.NO_OVERLAY, player.getId());
        pose.popPose();
    }

    private OverrideGuardRenderer() {}
}
