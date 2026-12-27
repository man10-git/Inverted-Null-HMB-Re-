package com.hmbre.client;

import com.hmbre.event.EventAnchor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.controls.KeyBindsScreen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;

/**
 * バニラのキー設定画面の右上に、{@link HmbKeybindsScreen} を開くボタンを足す。
 *
 * <p>アノテーションは付けない: 他 mod の画面イベント処理を空にする mod がある。
 */
public final class KeyBindsScreenButton {

    public static void install() {
        EventAnchor.anchor(ScreenEvent.Init.Post.class, EventPriority.NORMAL, KeyBindsScreenButton::onInit);
    }

    private static void onInit(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        if (!(screen instanceof KeyBindsScreen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Component label = Component.translatable("screen.hmbre.keybinds.title");
        int w = mc.font.width(label) + 12;
        // The header above the list is only 20 pixels high.
        event.addListener(Button.builder(label, b -> mc.setScreen(new HmbKeybindsScreen(screen)))
                .bounds(screen.width - w - 4, 2, w, 16).build());
    }

    private KeyBindsScreenButton() {}
}
