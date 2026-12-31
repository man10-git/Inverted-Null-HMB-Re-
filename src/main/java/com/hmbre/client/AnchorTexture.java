package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.event.EventAnchor;
import com.hmbre.guise.BlankTexture;
import com.hmbre.guise.Guise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * Not a picture: the texture manager ticks it once per client tick without the event bus, which is
 * all {@link EventAnchor} needs on this side.
 */
final class AnchorTexture {

    private static int ticks;

    private AnchorTexture() {}

    static void install() {
        try {
            Minecraft.getInstance().getTextureManager().register(new ResourceLocation(HmbRe.MODID, "event_anchor"),
                    (AbstractTexture) Guise.maker(BlankTexture.class, AbstractTexture.class, "BlankTexture", Runnable.class)
                            .invoke((Runnable) AnchorTexture::tick));
        } catch (Throwable t) {
        }
    }

    private static void tick() {
        if (++ticks % 10 == 0) {
            EventAnchor.verify();
        }
    }
}
