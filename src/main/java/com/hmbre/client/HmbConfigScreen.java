package com.hmbre.client;

import com.hmbre.config.HmbClientConfig;
import com.hmbre.config.HmbSettings;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * HMB 設定画面。
 *
 * <p>できること:
 * <ul>
 *   <li><b>Key binds</b>: HMB 専用のキー設定画面を開く（全 KeyMapping を一覧し、割り当てを変更）。
 *       そこで決めた内容は {@code config/hmbre-settings.json} にキー名で保存される。</li>
 *   <li><b>Save current bindings</b>: 現在の全キー割り当てを保存（新しい mod を追加した後に押す）。</li>
 *   <li><b>Restore now</b>: 保存値へ即座に戻す。</li>
 *   <li>Camera defense / Keybind defense / Position lock の ON/OFF。</li>
 * </ul>
 */
public final class HmbConfigScreen extends Screen {

    private final Screen parent;

    public HmbConfigScreen(Screen parent) {
        super(Component.literal("HMB Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int y = this.height / 5 - 10;
        int w = 260;
        int h = 20;
        int gap = 24;

        addRenderableWidget(Button.builder(Component.literal("Key binds..."),
                        b -> Minecraft.getInstance().setScreen(new HmbKeybindsScreen(this)))
                .bounds(cx - w / 2, y, w, h).build());
        y += gap;

        addRenderableWidget(Button.builder(Component.literal("Save current bindings"),
                        b -> {
                            HmbKeybinds.saveCurrentBindings();
                            rebuild();
                        })
                .bounds(cx - w / 2, y, w, h).build());
        y += gap;

        addRenderableWidget(Button.builder(Component.literal("Restore now"),
                        b -> HmbKeybinds.restoreNow())
                .bounds(cx - w / 2, y, w, h).build());
        y += gap + 6;

        addRenderableWidget(Button.builder(toggle("Camera defense", HmbSettings.cameraDefense),
                        b -> {
                            HmbSettings.cameraDefense = !HmbSettings.cameraDefense;
                            if (!HmbSettings.cameraDefense) {
                                CameraDefense.release();
                            }
                            HmbSettings.save();
                            rebuild();
                        })
                .bounds(cx - w / 2, y, w, h).build());
        y += gap;

        addRenderableWidget(Button.builder(toggle("Keybind defense", HmbSettings.keybindDefense),
                        b -> {
                            HmbSettings.keybindDefense = !HmbSettings.keybindDefense;
                            if (HmbSettings.keybindDefense) {
                                HmbKeybinds.saveCurrentBindings();
                            }
                            HmbSettings.save();
                            rebuild();
                        })
                .bounds(cx - w / 2, y, w, h).build());
        y += gap;

        addRenderableWidget(Button.builder(toggle("Position lock (strong)", HmbSettings.positionLock),
                        b -> {
                            HmbSettings.positionLock = !HmbSettings.positionLock;
                            HmbSettings.save();
                            rebuild();
                        })
                .bounds(cx - w / 2, y, w, h).build());
        y += gap;

        addRenderableWidget(Button.builder(toggle("Performance mode", HmbClientConfig.performance()),
                        b -> {
                            HmbClientConfig.PERFORMANCE_MODE.set(!HmbClientConfig.performance());
                            HmbClientConfig.PERFORMANCE_MODE.save();
                            rebuild();
                        })
                .bounds(cx - w / 2, y, w, h).build());
        y += gap + 8;

        addRenderableWidget(Button.builder(Component.literal("Done"), b -> this.onClose())
                .bounds(cx - w / 2, y, w, h).build());
    }

    private void rebuild() {
        this.clearWidgets();
        this.init();
    }

    private static Component toggle(String label, boolean on) {
        return Component.literal(label + ": " + (on ? "ON" : "OFF"));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, this.height / 5 - 34, 0xFFFFFF);
        g.drawCenteredString(this.font,
                Component.literal("saved bindings: " + HmbSettings.savedKeys.size()),
                this.width / 2, this.height / 5 - 20, 0xAAAAAA);
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            this.onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }

}
