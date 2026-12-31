package com.hmbre.network;

import com.hmbre.item.OverrideSword;
import com.hmbre.override.OverrideSequence;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Client to server: the OVERRIDE is being held up, or was let go. The game says so as well, but a mod
 * may let nothing a player does get through to the server, for as long as its boss makes its entrance.
 */
public record SwordPacket(InteractionHand hand, boolean up) {

    public static void encode(SwordPacket msg, FriendlyByteBuf buf) {
        buf.writeEnum(msg.hand);
        buf.writeBoolean(msg.up);
    }

    public static SwordPacket decode(FriendlyByteBuf buf) {
        return new SwordPacket(buf.readEnum(InteractionHand.class), buf.readBoolean());
    }

    public static void handle(SwordPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ServerPlayer player = ctx.get().getSender();
        ctx.get().setPacketHandled(true);
        if (player == null || player.isSpectator() || player.isDeadOrDying()) {
            return;
        }
        if (com.hmbre.item.RelicLock.isLocked(player.getItemInHand(msg.hand))) {
            return;
        }
        boolean holds = player.isUsingItem() && player.getUseItem().getItem() instanceof OverrideSword;
        if (msg.up && !player.isUsingItem() && player.getItemInHand(msg.hand).getItem() instanceof OverrideSword) {
            player.startUsingItem(msg.hand);
            OverrideSequence.hold(player);
        } else if (!msg.up && holds) {
            player.releaseUsingItem();
        }
    }
}
