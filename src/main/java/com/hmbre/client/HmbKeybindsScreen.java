package com.hmbre.client;

import com.hmbre.client.HmbKeybinds.Binding;
import com.hmbre.config.HmbSettings;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * キー設定防御の割り当て画面。バニラのキー設定画面と同じ構成・同じ操作:
 * カテゴリー見出し付きのスクロールリスト、キーのボタンを押してから割り当てたいキーを押す、
 * Esc で割り当てなし、行ごとのリセットと全体のリセット。
 *
 * <p>変更はその場で {@link HmbKeybinds#assign} が保存する。バニラの画面と違い、キー入力を
 * 待っている間は KeyMapping に触らない（防御が毎フレーム元に戻すため）。
 */
public final class HmbKeybindsScreen extends Screen {

    private static final int HEADER = 32;
    private static final int FOOTER = 32;

    private final Screen parent;
    private KeyList keyList;
    private Button resetAll;
    /** 入力待ちのキー。 */
    private KeyMapping selected;
    /** 入力待ちの間に押されている修飾キー（離せば単独で、次のキーを押せば組み合わせで確定）。 */
    private InputConstants.Key heldModifier;
    private List<KeyMapping> dropped = List.of();

    public HmbKeybindsScreen(Screen parent) {
        super(Component.translatable("screen.hmbre.keybinds.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        double scroll = keyList == null ? 0 : keyList.getScrollAmount();
        keyList = new KeyList(minecraft);
        keyList.setScrollAmount(scroll);
        addWidget(keyList);
        resetAll = addRenderableWidget(Button.builder(Component.translatable("controls.resetAll"), b -> {
            Map<KeyMapping, Binding> changes = new LinkedHashMap<>();
            for (KeyMapping km : HmbKeybinds.all()) {
                changes.put(km, HmbKeybinds.defaultOf(km));
            }
            assign(changes);
        }).bounds(width / 2 - 155, height - 26, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(width / 2 + 5, height - 26, 150, 20).build());
        keyList.refresh();
    }

    private void assign(Map<KeyMapping, Binding> changes) {
        selected = null;
        heldModifier = null;
        dropped = HmbKeybinds.assign(changes);
        keyList.refresh();
    }

    private void assignSelected(InputConstants.Key key) {
        KeyModifier modifier = heldModifier == null ? null : KeyModifier.getModifier(heldModifier);
        assign(Map.of(selected, new Binding(modifier, key)));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (selected != null) {
            assignSelected(InputConstants.Type.MOUSE.getOrCreate(button));
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (selected == null) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        InputConstants.Key key = InputConstants.getKey(keyCode, scanCode);
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            assign(Map.of(selected, Binding.NONE));
        } else if (KeyModifier.isKeyCodeModifier(key)) {
            heldModifier = key;
            keyList.refresh();
        } else {
            assignSelected(key);
        }
        return true;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (selected != null && InputConstants.getKey(keyCode, scanCode).equals(heldModifier)) {
            assignSelected(heldModifier);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        keyList.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 7, 0xFFFFFF);
        Component status;
        int color;
        if (!dropped.isEmpty()) {
            status = Component.translatable("screen.hmbre.keybinds.dropped", names(dropped));
            color = 0xFFC060;
        } else {
            boolean on = HmbSettings.keybindDefense;
            status = Component.translatable("screen.hmbre.keybinds." + (on ? "on" : "off"));
            color = on ? 0x80E0A0 : 0xFF8080;
        }
        g.drawCenteredString(font, fit(status.getString(), width - 10), width / 2, 19, color);
        resetAll.active = HmbKeybinds.all().stream().anyMatch(km -> !HmbKeybinds.isDefault(km));
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    private String fit(String s, int max) {
        return font.width(s) <= max ? s
                : font.plainSubstrByWidth(s, Math.max(0, max - font.width("..."))) + "...";
    }

    private static Component names(List<KeyMapping> keys) {
        MutableComponent out = Component.empty();
        for (KeyMapping km : keys) {
            if (!out.getSiblings().isEmpty()) {
                out.append(", ");
            }
            out.append(readable(km.getName()));
        }
        return out;
    }

    /** 翻訳名。翻訳を用意していない mod は ID の末尾を読める形に直す。 */
    private static Component readable(String id) {
        if (I18n.exists(id)) {
            return Component.translatable(id);
        }
        String tail = id.substring(id.lastIndexOf('.') + 1)
                .replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').replace('-', ' ').trim();
        return Component.literal(tail.isEmpty() ? id
                : tail.substring(0, 1).toUpperCase(Locale.ROOT) + tail.substring(1));
    }

    /**
     * Minecraft's own name for a key. The extra keys of a Japanese keyboard have none (they would
     * show up as "scancode.115"), so those are named here by their Windows scan code.
     */
    private static Component keyName(InputConstants.Key key) {
        if (key.getType() == InputConstants.Type.SCANCODE
                && key.getDisplayName().getString().equals(key.getName())) {
            return Component.literal(switch (key.getValue()) {
                case 0x73 -> "\\";
                case 0x7D -> "¥";
                case 0x70 -> "かな";
                case 0x79 -> "変換";
                case 0x7B -> "無変換";
                default -> "Key " + key.getValue();
            });
        }
        return key.getDisplayName();
    }

    private final class KeyList extends ContainerObjectSelectionList<Row> {

        private int nameWidth;

        KeyList(Minecraft mc) {
            super(mc, HmbKeybindsScreen.this.width + 45, HmbKeybindsScreen.this.height,
                    HEADER, HmbKeybindsScreen.this.height - FOOTER, 20);
            List<KeyMapping> keys = new ArrayList<>(HmbKeybinds.all());
            keys.sort(null); // vanilla order: category, then translated name
            String category = null;
            for (KeyMapping km : keys) {
                if (!km.getCategory().equals(category)) {
                    category = km.getCategory();
                    addEntry(new CategoryRow(readable(category)));
                }
                KeyRow row = new KeyRow(km);
                nameWidth = Math.max(nameWidth, font.width(row.name));
                addEntry(row);
            }
        }

        void refresh() {
            children().forEach(Row::refresh);
        }

        @Override
        protected int getScrollbarPosition() {
            return super.getScrollbarPosition() + 35;
        }

        @Override
        public int getRowWidth() {
            return super.getRowWidth() + 32;
        }
    }

    private abstract static class Row extends ContainerObjectSelectionList.Entry<Row> {
        void refresh() {}
    }

    private final class CategoryRow extends Row {

        private final Component name;

        CategoryRow(Component name) {
            this.name = name;
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            g.drawString(font, name, (HmbKeybindsScreen.this.width - font.width(name)) / 2,
                    top + rowHeight - 10, 0xFFFFFF, false);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of();
        }
    }

    private final class KeyRow extends Row {

        private final KeyMapping key;
        private final Component name;
        private final Button change;
        private final Button reset;
        private boolean collides;

        KeyRow(KeyMapping key) {
            this.key = key;
            this.name = readable(key.getName());
            this.change = Button.builder(name, b -> {
                selected = key;
                heldModifier = null;
                dropped = List.of();
                keyList.refresh();
            }).bounds(0, 0, 95, 20).createNarration(text -> key.isUnbound()
                    ? Component.translatable("narrator.controls.unbound", name)
                    : Component.translatable("narrator.controls.bound", name, text.get())).build();
            this.reset = Button.builder(Component.translatable("controls.reset"),
                            b -> assign(Map.of(key, HmbKeybinds.defaultOf(key))))
                    .bounds(0, 0, 50, 20)
                    .createNarration(text -> Component.translatable("narrator.controls.reset", name))
                    .build();
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            int right = left + 95;
            int x = Math.max(4, left + 90 - keyList.nameWidth);
            g.drawString(font, fit(name.getString(), right - x), x, top + rowHeight / 2 - 4,
                    0xFFFFFF, false);
            change.setPosition(left + 105, top);
            reset.setPosition(left + 210, top);
            if (collides) {
                g.fill(left + 99, top + 2, left + 102, top + rowHeight + 2, 0xFFFF5555);
            }
            change.render(g, mouseX, mouseY, partialTick);
            reset.render(g, mouseX, mouseY, partialTick);
        }

        @Override
        void refresh() {
            List<KeyMapping> others = new ArrayList<>();
            for (KeyMapping km : HmbKeybinds.all()) {
                if (km != key && HmbKeybinds.overlaps(key, km)) {
                    others.add(km);
                }
            }
            collides = !others.isEmpty();
            reset.active = !HmbKeybinds.isDefault(key);
            change.setTooltip(collides ? Tooltip.create(
                    Component.translatable("controls.keybinds.duplicateKeybinds", names(others))) : null);

            // Minecraft's own key names: what is printed on the key ("\"), not its id.
            MutableComponent text = key.getKeyModifier()
                    .getCombinedName(key.getKey(), () -> keyName(key.getKey())).copy();
            if (selected == key) {
                if (heldModifier != null) {
                    text = keyName(heldModifier).copy();
                }
                change.setMessage(Component.literal("> ")
                        .append(text.withStyle(ChatFormatting.WHITE, ChatFormatting.UNDERLINE))
                        .append(" <").withStyle(ChatFormatting.YELLOW));
            } else if (collides) {
                change.setMessage(Component.literal("[ ").append(text.withStyle(ChatFormatting.WHITE))
                        .append(" ]").withStyle(ChatFormatting.RED));
            } else {
                change.setMessage(text);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of(change, reset);
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of(change, reset);
        }
    }
}
