package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.event.EventAnchor;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class ClientEvents {

    /**
     * Runs before a mod's own level-render hook: strips erased titans' render-controllers
     * from the mod's static list so they are not drawn as ghosts.
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRenderLevelStageEarly(RenderLevelStageEvent event) {
        RenderControllers.sweep();
    }

    /**
     * While the defense is active the player must never see a death screen (belt and braces;
     * the server-side agent guard already refuses the death path). Respawn keeps working: the
     * cancel only applies to the death screen itself.
     */
    private static void onScreenOpening(ScreenEvent.Opening event) {
        if (DefenseClient.isActive() && event.getNewScreen() instanceof DeathScreen) {
            EventAnchor.cancel(event);
        }
    }

    /** Without an annotation: some mods empty the annotated screen handlers of other mods. */
    public static void install() {
        EventAnchor.anchor(ScreenEvent.Opening.class, EventPriority.NORMAL, ClientEvents::onScreenOpening);
    }

    private ClientEvents() {}
}