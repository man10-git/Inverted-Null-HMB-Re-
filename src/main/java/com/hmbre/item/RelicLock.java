package com.hmbre.item;

import com.hmbre.event.EventAnchor;
import com.hmbre.network.ModPackets;
import com.hmbre.network.RelicLockPacket;
import com.hmbre.nullworld.NullWorld;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.util.thread.EffectiveSide;
import net.minecraftforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * OVERRIDE and FIREWALL have to be found once. Until one of them was picked up at the end of the road
 * through the Null world, no copy of it lasts: neither from the creative screen nor from a command.
 * After that it is free to take in every world of this game folder. The server decides; its players
 * are told.
 */
public final class RelicLock {

    private static final int OVERRIDE = 1;
    private static final int FIREWALL = 2;
    private static final int ALL = OVERRIDE | FIREWALL;

    /** Which ones were found, as kept in the game folder. */
    private static volatile int found = load();
    /** The same as told by the server this client plays on; -1 without one. */
    private static volatile int told = -1;

    private RelicLock() {}

    public static void install() {
        EventAnchor.anchor(TickEvent.PlayerTickEvent.class, EventPriority.HIGHEST, RelicLock::onPlayerTick);
        EventAnchor.anchor(EntityJoinLevelEvent.class, EventPriority.HIGHEST, RelicLock::onJoin);
        EventAnchor.anchor(PlayerEvent.ItemPickupEvent.class, EventPriority.HIGHEST, RelicLock::onPickedUp);
        EventAnchor.anchor(PlayerEvent.PlayerLoggedInEvent.class, EventPriority.NORMAL, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                ModPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new RelicLockPacket(found));
            }
        });
    }

    private static int bit(ItemStack stack) {
        return stack.isEmpty() ? 0
                : stack.getItem() instanceof OverrideSword ? OVERRIDE
                : stack.getItem() instanceof FirewallItem ? FIREWALL : 0;
    }

    /** Whether this item was not found yet, on whichever side asks. */
    public static boolean isLocked(ItemStack stack) {
        int bit = bit(stack);
        return bit != 0 && (EffectiveSide.get().isClient() ? isLockedHere(stack) : (found & bit) == 0);
    }

    /** The same for what the client shows. */
    public static boolean isLockedHere(ItemStack stack) {
        int bit = bit(stack);
        int known = told;
        return bit != 0 && ((known >= 0 ? known : found) & bit) == 0;
    }

    /** From the server; -1 when it was left. */
    public static void tell(int mask) {
        told = mask;
    }

    /** Whether this player can take a relic from where it lies. Says so if not. */
    public static boolean mayTake(Player player, ItemStack relic) {
        if (!isLocked(relic) || !player.isCreative() && !player.isSpectator()) {
            return true;
        }
        player.displayClientMessage(
                Component.translatable("chat.hmbre.locked.creative").withStyle(ChatFormatting.RED), true);
        return false;
    }

    // ---- found ----

    private static void onPickedUp(PlayerEvent.ItemPickupEvent event) {
        int bit = bit(event.getStack());
        if (bit != 0 && (found & bit) == 0 && event.getEntity() instanceof ServerPlayer player
                && !player.isCreative() && NullWorld.isRelic(event.getOriginalEntity(), player)) {
            found |= bit;
            save();
            ModPackets.CHANNEL.send(PacketDistributor.ALL.noArg(), new RelicLockPacket(found));
        }
    }

    private static Path file() {
        return FMLPaths.GAMEDIR.get().resolve("hmbre").resolve("relics");
    }

    private static int load() {
        int mask = 0;
        try {
            if (Files.isRegularFile(file())) {
                for (String line : Files.readAllLines(file())) {
                    mask |= switch (line.trim()) {
                        case "override" -> OVERRIDE;
                        case "firewall" -> FIREWALL;
                        default -> 0;
                    };
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return mask;
    }

    private static void save() {
        List<String> lines = new java.util.ArrayList<>();
        if ((found & OVERRIDE) != 0) {
            lines.add("override");
        }
        if ((found & FIREWALL) != 0) {
            lines.add("firewall");
        }
        try {
            Files.createDirectories(file().getParent());
            Files.write(file(), lines);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    // ---- not found ----

    private static void onJoin(EntityJoinLevelEvent event) {
        if (found != ALL && event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof ItemEntity it
                && isLocked(it.getItem()) && !NullWorld.isLaidOut(it, level)) {
            EventAnchor.cancel(event);
        }
    }

    private static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (found == ALL || event.phase != TickEvent.Phase.START || !(event.player instanceof ServerPlayer player)) {
            return;
        }
        ItemStack gone = clear(player.getInventory());
        gone = either(gone, clear(player.getEnderChestInventory()));
        for (Slot slot : player.containerMenu.slots) {
            if (isLocked(slot.getItem())) {
                gone = slot.getItem().copy();
                slot.set(ItemStack.EMPTY);
            }
        }
        if (isLocked(player.containerMenu.getCarried())) {
            gone = player.containerMenu.getCarried().copy();
            player.containerMenu.setCarried(ItemStack.EMPTY);
        }
        if (!gone.isEmpty()) {
            player.displayClientMessage(Component.translatable("chat.hmbre.locked.cleared", gone.getHoverName())
                    .withStyle(ChatFormatting.RED), true);
        }
    }

    private static ItemStack either(ItemStack a, ItemStack b) {
        return a.isEmpty() ? b : a;
    }

    /** @return one of those that were taken out */
    private static ItemStack clear(Container in) {
        ItemStack gone = ItemStack.EMPTY;
        for (int i = 0; i < in.getContainerSize(); i++) {
            if (isLocked(in.getItem(i))) {
                gone = in.getItem(i).copy();
                in.setItem(i, ItemStack.EMPTY);
            }
        }
        return gone;
    }
}
