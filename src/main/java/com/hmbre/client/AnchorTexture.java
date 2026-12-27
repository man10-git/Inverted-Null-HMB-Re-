package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.event.EventAnchor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.Tickable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Not a picture: the texture manager ticks it once per client tick without the event bus, which is
 * all {@link EventAnchor} needs on this side.
 */
final class AnchorTexture extends AbstractTexture implements Tickable {

    private int ticks;

    static void install() {
        Minecraft.getInstance().getTextureManager().register(
                new ResourceLocation(HmbRe.MODID, "event_anchor"), new AnchorTexture());
    }

    @Override
    public void load(ResourceManager manager) {
    }

    @Override
    public void tick() {
        if (++this.ticks % 10 == 0) {
            EventAnchor.verify();
        }
    }
}
