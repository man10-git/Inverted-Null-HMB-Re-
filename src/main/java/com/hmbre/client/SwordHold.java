package com.hmbre.client;

import com.hmbre.defense.KeptItems;
import com.hmbre.item.OverrideSword;
import com.hmbre.network.ModPackets;
import com.hmbre.network.SwordPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;

/**
 * The OVERRIDE is held as long as the key is. A mod may stop the player using anything, every tick;
 * then the game no longer says so when the key goes up, and it is said here.
 */
public final class SwordHold {

    private static boolean held;

    private SwordHold() {}

    public static void begin() {
        held = true;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            ModPackets.CHANNEL.sendToServer(new SwordPacket(player.getUsedItemHand(), true));
        }
    }

    /** Let go of: the server learns what is to be seen here. */
    public static void end() {
        held = false;
        SeenBodies.tell();
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            ModPackets.CHANNEL.sendToServer(new SwordPacket(player.getUsedItemHand(), false));
        }
    }

    /** The wielder types a command. Only one of two plain words: "name end". */
    public static void say(String command) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && command.matches("[\\w:.+-]+ [a-zA-Z]+")) {
            player.connection.sendCommand(command);
        }
    }

    static void tick(Minecraft mc) {
        SeenBodies.tick(mc);
        LocalPlayer player = mc.player;
        if (player == null) {
            held = false;
            return;
        }
        KeptItems.guard(player);
        if (!held || player.isUsingItem()) {
            return;
        }
        InteractionHand hand = null;
        for (InteractionHand h : InteractionHand.values()) {
            if (hand == null && player.getItemInHand(h).getItem() instanceof OverrideSword) {
                hand = h;
            }
        }
        if (hand == null) {
            held = false; // another slot: the server sees that itself
        } else if (mc.options.keyUse.isDown()) {
            player.startUsingItem(hand);
        } else if (mc.gameMode != null) {
            end();
            mc.gameMode.releaseUsingItem(player);
        }
    }
}
