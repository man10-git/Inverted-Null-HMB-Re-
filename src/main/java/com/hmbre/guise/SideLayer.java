package com.hmbre.guise;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.Entity;

/** Something worn that is drawn by whom it was made with. A pattern: {@link Guise}. */
public final class SideLayer<T extends Entity, M extends EntityModel<T>> extends RenderLayer<T, M> {

    private final RenderLayer<T, M> to;

    public SideLayer(RenderLayerParent<T, M> parent, RenderLayer<T, M> to) {
        super(parent);
        this.to = to;
    }

    @Override
    public void render(PoseStack pose, MultiBufferSource buffers, int light, T entity, float limbSwing,
                       float limbSwingAmount, float partial, float age, float yaw, float pitch) {
        this.to.render(pose, buffers, light, entity, limbSwing, limbSwingAmount, partial, age, yaw, pitch);
    }
}
