package com.hmbre.client.item;

import com.hmbre.HmbRe;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.model.BakedModelWrapper;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;

/**
 * Wraps the item models of the special items. In slots (GUI) and on the ground the wrapper
 * switches to the custom item renderer, which draws a halo behind the unchanged item model;
 * every other context renders exactly like before.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class HaloModel extends BakedModelWrapper<BakedModel> {

    /** The transformed inner model handed from {@link #applyTransform} to the renderer. */
    static BakedModel current;
    static ItemDisplayContext currentContext;

    private static final String[] ITEMS = {"override", "firewall", "inverted_null_spawn_egg", "null_halo"};

    /** OVERRIDE: the highlight / scanline pass is wanted in every context (hand included). */
    private final boolean always;
    /** The look of OVERRIDE while it is switched to the thorough erase. */
    private static final ResourceLocation FULL = new ResourceLocation(HmbRe.MODID, "item/override_full");
    private final BakedModel full;

    private HaloModel(BakedModel original, boolean always, BakedModel full) {
        super(original);
        this.full = full;
        this.always = always;
    }

    @SubscribeEvent
    public static void onRegister(ModelEvent.RegisterAdditional event) {
        event.register(FULL);
    }

    @SubscribeEvent
    public static void onBake(ModelEvent.ModifyBakingResult event) {
        Map<ResourceLocation, BakedModel> models = event.getModels();
        for (String name : ITEMS) {
            ModelResourceLocation key = new ModelResourceLocation(new ResourceLocation(HmbRe.MODID, name), "inventory");
            BakedModel m = models.get(key);
            if (m != null && !(com.hmbre.guise.Guise.behind(m) instanceof HaloModel)) {
                models.put(key, com.hmbre.guise.Guise.plain(BakedModel.class, new HaloModel(m, name.equals("override"),
                        name.equals("override") ? models.get(FULL) : null)));
            }
        }
    }

    @Override
    public BakedModel applyTransform(ItemDisplayContext ctx, PoseStack pose, boolean leftHand) {
        BakedModel look = this.full != null && OverrideTint.full() ? this.full : this.originalModel;
        BakedModel inner = look.applyTransform(ctx, pose, leftHand);
        if (this.always || ctx == ItemDisplayContext.GUI || ctx == ItemDisplayContext.GROUND) {
            current = inner;
            currentContext = ctx;
            return new Custom(inner);
        }
        return inner;
    }

    /** Same model, but rendered through the item's custom renderer. */
    private static final class Custom extends BakedModelWrapper<BakedModel> {
        Custom(BakedModel inner) {
            super(inner);
        }

        @Override
        public boolean isCustomRenderer() {
            return true;
        }

        @Override
        public ItemTransforms getTransforms() {
            return this.originalModel.getTransforms();
        }
    }
}
