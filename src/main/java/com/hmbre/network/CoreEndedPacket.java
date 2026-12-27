package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** Server to client: a boss that is no entity was ended, so nobody will tell its copy here. */
public record CoreEndedPacket(UUID id, String bodyClass) {

    public static void encode(CoreEndedPacket msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.id);
        buf.writeUtf(msg.bodyClass);
    }

    public static CoreEndedPacket decode(FriendlyByteBuf buf) {
        return new CoreEndedPacket(buf.readUUID(), buf.readUtf());
    }

    public static void handle(CoreEndedPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.hmbre.verify.CoreEraser.endOnClient(msg.id, msg.bodyClass)));
        ctx.get().setPacketHandled(true);
    }
}
