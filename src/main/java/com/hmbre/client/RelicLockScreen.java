package com.hmbre.client;

import com.hmbre.event.EventAnchor;
import com.hmbre.item.RelicLock;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ContainerScreenEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;

/** A relic that was not found yet can be seen in the creative screen, but not clicked. */
final class RelicLockScreen {

    static void install() {
        EventAnchor.anchor(ScreenEvent.MouseButtonPressed.Pre.class, EventPriority.HIGHEST, event -> {
            if (onLocked(event.getScreen())) {
                EventAnchor.cancel(event);
            }
        });
        EventAnchor.anchor(ScreenEvent.MouseButtonReleased.Pre.class, EventPriority.HIGHEST, event -> {
            if (onLocked(event.getScreen()) && emptyHanded(event.getScreen())) {
                EventAnchor.cancel(event);
            }
        });
        EventAnchor.anchor(ScreenEvent.KeyPressed.Pre.class, EventPriority.HIGHEST, event -> {
            if (onLocked(event.getScreen()) && takes(event.getKeyCode(), event.getScanCode())) {
                EventAnchor.cancel(event);
            }
        });
        EventAnchor.anchor(ContainerScreenEvent.Render.Foreground.class, EventPriority.NORMAL, RelicLockScreen::dim);
        EventAnchor.anchor(TickEvent.ClientTickEvent.class, EventPriority.HIGHEST, event -> {
            var player = Minecraft.getInstance().player;
            if (player != null && RelicLock.isLockedHere(player.containerMenu.getCarried())) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
            }
        });
        EventAnchor.anchor(ClientPlayerNetworkEvent.LoggingOut.class, EventPriority.NORMAL, event -> RelicLock.tell(-1));
    }

    private static boolean onLocked(Screen screen) {
        if (!(screen instanceof CreativeModeInventoryScreen creative)) {
            return false;
        }
        Slot slot = creative.getSlotUnderMouse();
        return slot != null && RelicLock.isLockedHere(slot.getItem());
    }

    private static boolean emptyHanded(Screen screen) {
        return screen instanceof CreativeModeInventoryScreen creative && creative.getMenu().getCarried().isEmpty();
    }

    /** Keys that take what the mouse points at. */
    private static boolean takes(int key, int scan) {
        Options o = Minecraft.getInstance().options;
        for (KeyMapping hotbar : o.keyHotbarSlots) {
            if (hotbar.matches(key, scan)) {
                return true;
            }
        }
        return o.keyDrop.matches(key, scan) || o.keySwapOffhand.matches(key, scan) || o.keyPickItem.matches(key, scan);
    }

    private static void dim(ContainerScreenEvent.Render.Foreground event) {
        if (!(event.getContainerScreen() instanceof CreativeModeInventoryScreen screen)) {
            return;
        }
        for (Slot slot : screen.getMenu().slots) {
            if (slot.isActive() && RelicLock.isLockedHere(slot.getItem())) {
                event.getGuiGraphics().fill(RenderType.guiOverlay(), slot.x, slot.y, slot.x + 16, slot.y + 16, 0xB0101014);
            }
        }
    }

    private RelicLockScreen() {}
}
