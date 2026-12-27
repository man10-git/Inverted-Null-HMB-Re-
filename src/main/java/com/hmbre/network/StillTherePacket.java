package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Client to server: bodies of a kind that was just erased are still shown; are they there? For those
 * the level does not know the answer is a notice that only the picture is left.
 */
public record StillTherePacket(List<UUID> ids) {

    public static final int MOST = 128;

    public static void encode(StillTherePacket msg, FriendlyByteBuf buf) {
        buf.writeCollection(msg.ids, FriendlyByteBuf::writeUUID);
    }

    public static StillTherePacket decode(FriendlyByteBuf buf) {
        return new StillTherePacket(buf.readCollection(
                FriendlyByteBuf.limitValue(ArrayList::new, MOST), FriendlyByteBuf::readUUID));
    }

    public static void handle(StillTherePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) {
                return;
            }
            for (UUID id : msg.ids) {
                if (player.serverLevel().getEntity(id) == null) {
                    ModPackets.CHANNEL.sendTo(new EraseNoticePacket(id, "", true), player.connection.connection,
                            NetworkDirection.PLAY_TO_CLIENT);
                }
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
