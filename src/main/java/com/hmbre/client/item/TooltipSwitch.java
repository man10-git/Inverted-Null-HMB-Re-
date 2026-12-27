package com.hmbre.client.item;

import com.hmbre.client.HmbKeybinds;
import com.hmbre.config.HmbSettings;
import com.hmbre.event.EventAnchor;
import com.hmbre.item.ItemModes;
import com.hmbre.network.ModPackets;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import org.lwjgl.glfw.GLFW;

/**
 * The switches of HMB's items: a key pressed while the item is under the mouse in any container
 * screen. The tooltip shows their state and its frame flashes on each flip.
 *
 * <p>The handlers carry no {@code @SubscribeEvent}: some mods empty the annotated screen handlers of
 * other mods.</p>
 */
public enum TooltipSwitch {
    OVERRIDE_KILL(HmbItemStyle.OVERRIDE, true, "tooltip.hmbre.override.method", "KILL", "REMOVE"),
    OVERRIDE_DEEP(HmbItemStyle.OVERRIDE, false, "tooltip.hmbre.override.deep", "ON", "OFF"),
    FIREWALL_INVENTORY(HmbItemStyle.FIREWALL, true, "tooltip.hmbre.firewall.inventory_defense", "ON", "OFF"),
    FIREWALL_KEYBINDS(HmbItemStyle.FIREWALL, false, "tooltip.hmbre.firewall.keybind_defense", "ON", "OFF");

    /** Flash length in ms. */
    private static final long FLASH_MS = 450L;
    private static long flippedAt = Long.MIN_VALUE / 2;
    private static TooltipSwitch flipped;
    /** Key that is still down since the last flip: holding it repeats the event. */
    private static int down = -1;
    /** The player object the server has been told the modes for. */
    private static LocalPlayer told;

    public final HmbItemStyle item;
    /** Ctrl, otherwise the space bar. */
    public final boolean ctrl;
    public final String label;
    private final String on;
    private final String off;

    TooltipSwitch(HmbItemStyle item, boolean ctrl, String label, String on, String off) {
        this.item = item;
        this.ctrl = ctrl;
        this.label = label;
        this.on = on;
        this.off = off;
    }

    public boolean isOn() {
        return switch (this) {
            case OVERRIDE_KILL -> HmbSettings.overrideKill;
            case OVERRIDE_DEEP -> HmbSettings.overrideDeep || HmbSettings.overrideFull;
            case FIREWALL_INVENTORY -> HmbSettings.firewallInventory;
            case FIREWALL_KEYBINDS -> HmbSettings.keybindDefense;
        };
    }

    public String state() {
        return this == OVERRIDE_DEEP && HmbSettings.overrideFull ? "MAX" : isOn() ? this.on : this.off;
    }

    /** So many presses in a row, none later than this after the one before, switch the strongest one on. */
    public static final int MASH = 5;
    private static final long MASH_GAP_MS = 350L;
    /** What is left of the mashing must not switch it off again. */
    private static final long SETTLE_MS = 600L;
    private static int presses;
    private static long pressedAt;

    /** How far the mashing has got, 0 when nobody is at it. */
    public int mashed() {
        return this == OVERRIDE_DEEP && presses > 1 && System.currentTimeMillis() - pressedAt <= MASH_GAP_MS ? presses : 0;
    }

    /**
     * One press switches the search on and off. The strongest one takes its time, so nobody is to get
     * into it by accident; one press leads from it back to the ordinary search.
     */
    private void mash() {
        long now = System.currentTimeMillis();
        long gap = now - pressedAt;
        pressedAt = now;
        if (OverrideTint.full()) {
            presses = 0;
            if (gap > SETTLE_MS) {
                HmbSettings.overrideFull = false;
                HmbSettings.overrideDeep = true;
                changed(false);
            }
            return;
        }
        presses = gap <= MASH_GAP_MS ? presses + 1 : 1;
        if (presses >= MASH) {
            presses = 0;
            HmbSettings.overrideFull = true;
            HmbSettings.overrideKill = false; // it is a way of removing
            changed(SoundEvents.END_PORTAL_SPAWN, 1.0F);
        } else {
            flip();
        }
    }

    private void flip() {
        switch (this) {
            case OVERRIDE_KILL -> HmbSettings.overrideKill = !HmbSettings.overrideKill;
            case OVERRIDE_DEEP -> {
                HmbSettings.overrideDeep = HmbSettings.overrideKill || !HmbSettings.overrideDeep;
                HmbSettings.overrideFull = false;
                HmbSettings.overrideKill = false; // it is a way of removing
            }
            case FIREWALL_INVENTORY -> HmbSettings.firewallInventory = !HmbSettings.firewallInventory;
            case FIREWALL_KEYBINDS -> {
                HmbSettings.keybindDefense = !HmbSettings.keybindDefense;
                if (HmbSettings.keybindDefense) {
                    HmbKeybinds.saveCurrentBindings();
                }
            }
        }
        changed(isOn());
    }

    private void changed(boolean now) {
        changed(now ? SoundEvents.BEACON_ACTIVATE : SoundEvents.BEACON_DEACTIVATE, now ? 1.6F : 1.2F);
    }

    private void changed(SoundEvent sound, float pitch) {
        told = null;
        HmbSettings.save();
        flipped = this;
        flippedAt = System.currentTimeMillis();
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, 0.6F));
    }

    // ------------------------------------------------------------------ screen

    public static void install() {
        EventAnchor.anchor(ScreenEvent.KeyPressed.Pre.class, EventPriority.NORMAL, TooltipSwitch::keyPressed);
        EventAnchor.anchor(ScreenEvent.KeyReleased.Pre.class, EventPriority.NORMAL, TooltipSwitch::keyReleased);
        EventAnchor.anchor(ScreenEvent.CharacterTyped.Pre.class, EventPriority.NORMAL, TooltipSwitch::charTyped);
    }

    /** 1 right after a flip on this item, fading to 0. */
    public static float flash(HmbItemStyle style) {
        long dt = System.currentTimeMillis() - flippedAt;
        return flipped == null || style != flipped.item || dt < 0 || dt > FLASH_MS ? 0.0F : 1.0F - dt / (float) FLASH_MS;
    }

    /** The state the last flip led to. */
    public static boolean flippedOn() {
        return flipped != null && flipped.isOn();
    }

    /** The switch this key works on the item under the mouse, or null. */
    private static TooltipSwitch hovered(Object screen, boolean ctrl) {
        if (!(screen instanceof AbstractContainerScreen<?> s)) {
            return null;
        }
        Slot slot = s.getSlotUnderMouse();
        HmbItemStyle style = slot == null ? null : HmbItemStyle.of(slot.getItem());
        for (TooltipSwitch t : values()) {
            if (t.item == style && t.ctrl == ctrl) {
                return t;
            }
        }
        return null;
    }

    /** Client tick: tells the server the modes after a flip and in every new world. */
    public static void sync(LocalPlayer player) {
        if (down != -1 && !InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), down)) {
            down = -1;
        }
        if (player != told) {
            told = player;
            ModPackets.CHANNEL.sendToServer(new ItemModes.Packet(HmbSettings.overrideDeep, HmbSettings.overrideFull,
                    HmbSettings.overrideKill, HmbSettings.firewallInventory));
        }
    }

    private static void keyPressed(ScreenEvent.KeyPressed.Pre event) {
        int key = event.getKeyCode();
        boolean ctrl = key == GLFW.GLFW_KEY_LEFT_CONTROL || key == GLFW.GLFW_KEY_RIGHT_CONTROL;
        if (!ctrl && key != GLFW.GLFW_KEY_SPACE) {
            return;
        }
        TooltipSwitch hit = hovered(event.getScreen(), ctrl);
        if (hit != null) {
            if (key != down) {
                down = key;
                if (hit == OVERRIDE_DEEP) {
                    hit.mash();
                } else {
                    hit.flip();
                }
            }
            event.setCanceled(true);
        }
    }

    /** Fast fingers let go and press again within one tick. */
    private static void keyReleased(ScreenEvent.KeyReleased.Pre event) {
        if (event.getKeyCode() == down) {
            down = -1;
        }
    }

    /** Keep the space out of text fields (creative search) while flipping. */
    private static void charTyped(ScreenEvent.CharacterTyped.Pre event) {
        if (event.getCodePoint() == ' ' && hovered(event.getScreen(), false) != null) {
            event.setCanceled(true);
        }
    }
}
