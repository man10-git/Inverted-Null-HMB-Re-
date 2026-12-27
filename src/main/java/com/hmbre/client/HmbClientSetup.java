package com.hmbre.client;

import com.hmbre.HmbRe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * クライアント専用の初期化。
 * Forge の Mods 一覧「Config」ボタンから HMB 設定画面を開けるように登録する。
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class HmbClientSetup {

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(AnchorTexture::install);
        event.enqueueWork(com.hmbre.client.item.TooltipSwitch::install);
        event.enqueueWork(KeyBindsScreenButton::install);
        event.enqueueWork(ClientEvents::install);
        event.enqueueWork(RelicLockScreen::install);
        event.enqueueWork(() -> {
            try {
                ModLoadingContext.get().registerExtensionPoint(
                        ConfigScreenHandler.ConfigScreenFactory.class,
                        () -> new ConfigScreenHandler.ConfigScreenFactory(
                                (mc, parent) -> new HmbConfigScreen(parent)));
            } catch (Throwable t) {
            }
        });
    }

    private HmbClientSetup() {}
}
