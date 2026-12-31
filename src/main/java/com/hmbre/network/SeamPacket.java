package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** The mod behind this kind of body was cut off from the game on the server; see verify/Seams. */
public record SeamPacket(String body) {

    public static void encode(SeamPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.body, 512);
    }

    public static SeamPacket decode(FriendlyByteBuf buf) {
        return new SeamPacket(buf.readUtf(512));
    }

    public static void handle(SeamPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> com.hmbre.verify.Seams.toldByServer(msg.body));
        ctx.get().setPacketHandled(true);
    }
}
