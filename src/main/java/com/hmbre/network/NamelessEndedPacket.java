package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Server to client: a boss that is no entity and states no id was ended here. What it is and where it
 * was is all there is to know its copy by.
 */
public record NamelessEndedPacket(String type, double x, double y, double z) {

    public static void encode(NamelessEndedPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.type);
        buf.writeDouble(msg.x);
        buf.writeDouble(msg.y);
        buf.writeDouble(msg.z);
    }

    public static NamelessEndedPacket decode(FriendlyByteBuf buf) {
        return new NamelessEndedPacket(buf.readUtf(), buf.readDouble(), buf.readDouble(), buf.readDouble());
    }

    public static void handle(NamelessEndedPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.hmbre.client.SeenBodies.nameless(msg.type, new Vec3(msg.x, msg.y, msg.z))));
        ctx.get().setPacketHandled(true);
    }
}
