package com.hmbre.client.firewall;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;

/** Renders the worn FIREWALL accessory (core, rings, idle cores) for the inventory preview. */
public final class FirewallPreview {
    private static FirewallAccessoryModel model;

    /**
     * @param pose centred on the preview, 1 unit = 1 block, y pointing down (model space)
     */
    public static final net.minecraft.resources.ResourceLocation TEXTURE = FirewallAccessoryModel.TEXTURE;

    public static void render(PoseStack pose, MultiBufferSource buffers, float time, boolean highlight) {
        if (model == null) {
            model = new FirewallAccessoryModel(Minecraft.getInstance().getEntityModels()
                    .bakeLayer(FirewallClient.FIREWALL_LAYER));
        }
        model.update(FirewallMotion.PREVIEW_ID, null, time);
        pose.pushPose();
        pose.mulPose(Axis.XP.rotationDegrees(-12.0F));
        // seen from behind, slowly swinging so the depth of the rings reads
        pose.mulPose(Axis.YP.rotationDegrees(180.0F + 35.0F * (float) Math.sin(time * 0.03F)));
        pose.translate(0.0F, -0.45F, -0.62F);
        FirewallBackLayer.draw(model, pose, buffers, 0xF000F0, null, null, time, false);
        if (highlight) {
            // the emissive parts once more, additively
            FirewallBackLayer.draw(model, pose, FirewallRenderTypes.glowSource(buffers), 0xF000F0, null, null, time, true);
        }
        pose.popPose();
    }

    private FirewallPreview() {}
}
