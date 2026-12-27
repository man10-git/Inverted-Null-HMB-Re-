package com.hmbre.client.firewall;

import com.hmbre.item.HmbItems;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.EquipmentSlot;

/** Chest-slot accessory renderer for every player skin. */
final class FirewallBackLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
    private final FirewallAccessoryModel model;

    FirewallBackLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent,
                      net.minecraft.client.model.geom.ModelPart root) {
        super(parent);
        this.model = new FirewallAccessoryModel(root);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffers, int packedLight,
                       AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
                       float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        if (!player.getItemBySlot(EquipmentSlot.CHEST).is(HmbItems.FIREWALL.get())) return;

        float time = player.level().getGameTime() + partialTick;
        FirewallEffect effect = FirewallClientEffects.get(player.getUUID(), time);
        if (effect != null) {
            effect.aim(net.minecraft.util.Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot),
                    FirewallAnimator.barrierSpin(effect, time));
        }
        this.model.update(player.getUUID(), effect, time);

        poseStack.pushPose();
        this.getParentModel().body.translateAndRotate(poseStack);
        // remembered for the emission (bloom) pass and the world VFX
        FirewallGlow.record(player, this.model, poseStack, effect, time);
        draw(this.model, poseStack, buffers, packedLight, player, effect, time, false);
        poseStack.popPose();
    }

    /**
     * Draws the accessory from the body pose. With {@code glow} only the emissive parts are
     * drawn, brighter, through additive render types into the bloom buffer.
     */
    static void draw(FirewallAccessoryModel model, PoseStack poseStack, MultiBufferSource buffers,
                     int packedLight, AbstractClientPlayer player, FirewallEffect effect, float time,
                     boolean glow) {
        int overlay = OverlayTexture.NO_OVERLAY;
        float gain = glow ? 1.6F : 1.0F;
        // Opaque metal is drawn first. The core never receives independent transforms.
        poseStack.pushPose();
        poseStack.translate(0.0F, 0.45F, 0.30F);
        float pulse = 0.75F + 0.25F * (float) Math.sin(time * 0.18F);
        if (glow) {
            float hit = effect == null ? 0.0F : Math.max(0.0F, 1.0F - effect.elapsed(time) / 10.0F);
            model.renderCoreGlow(poseStack, buffers, overlay, Math.min(1.0F, 0.55F * pulse + hit));
        } else {
            model.renderCore(poseStack, buffers, packedLight, overlay);
        }
        float alpha = effect == null ? 0.58F : 0.76F;
        model.renderRings(poseStack, buffers, overlay, Math.min(1.0F, alpha * gain * (glow ? 0.6F : 1.0F)));
        boolean barrierCoresVisible = effect != null
                && effect.type == com.hmbre.network.FirewallVisualPacket.Type.STRONGATTACK
                && effect.elapsed(time) < FirewallEffect.BARRIER_COLLAPSE_END_TICK;
        if (!barrierCoresVisible) {
            poseStack.pushPose();
            // Idle/projector cores hover behind the metal core instead of intersecting the player.
            poseStack.translate(0.0F, 0.0F, 0.45F);
            if (!glow && player != null) {
                FirewallTrailManager.record(poseStack, player, model);
            }
            for (int index = 0; index < FirewallAccessoryModel.SMALL_CORE_COUNT; index++) {
                model.renderSmallCore(index, poseStack, buffers, overlay, Math.min(1.0F, alpha * gain));
            }
            if (FirewallAnimator.localShieldVisible(effect, time)) {
                model.renderLocalShield(poseStack, buffers, overlay,
                        Math.min(1.0F, FirewallAnimator.localShieldAlpha(effect, time) * (glow ? 1.4F : 1.0F)));
            }
            poseStack.popPose();
        }
        poseStack.popPose();

        float barrierAlpha = FirewallAnimator.barrierAlpha(effect, time);
        if (barrierAlpha > 0.0F) {
            float spin = FirewallAnimator.barrierSpin(effect, time);
            float flash = FirewallAnimator.barrierFlash(effect, time);
            poseStack.pushPose();
            poseStack.translate(0.0F, 0.55F, 0.0F);
            if (spin != 0.0F) {
                poseStack.mulPose(com.mojang.math.Axis.YP.rotation(spin));
            }
            // Cores share the barrier's centre and spin, so their orientation follows the rotation too.
            for (int index = 0; index < FirewallAccessoryModel.SMALL_CORE_COUNT; index++) {
                model.renderSmallCore(index, poseStack, buffers, overlay,
                        Math.min(1.0F, (0.76F + flash * 0.24F) * gain));
            }
            FirewallBarrierRenderer.render(poseStack, buffers, effect, time,
                    glow ? barrierAlpha * 0.7F : barrierAlpha, flash, !glow);
            poseStack.popPose();
        }
    }
}
