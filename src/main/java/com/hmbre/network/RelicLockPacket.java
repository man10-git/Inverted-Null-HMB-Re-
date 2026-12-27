package com.hmbre.network;

import com.hmbre.item.RelicLock;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server to client: which relics were found on this server. */
public record RelicLockPacket(int found) {

    public static void encode(RelicLockPacket msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.found);
    }

    public static RelicLockPacket decode(FriendlyByteBuf buf) {
        return new RelicLockPacket(buf.readByte());
    }

    public static void handle(RelicLockPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> RelicLock.tell(msg.found));
        ctx.get().setPacketHandled(true);
    }
}
