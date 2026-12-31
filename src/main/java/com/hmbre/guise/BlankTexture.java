package com.hmbre.guise;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.Tickable;
import net.minecraft.server.packs.resources.ResourceManager;

/** Not a picture: the texture manager passes its ticks on to it. A pattern: {@link Guise}. */
public final class BlankTexture extends AbstractTexture implements Tickable {

    private final Runnable then;

    public BlankTexture(Runnable then) {
        this.then = then;
    }

    @Override
    public void load(ResourceManager manager) {
    }

    @Override
    public void tick() {
        this.then.run();
    }
}
