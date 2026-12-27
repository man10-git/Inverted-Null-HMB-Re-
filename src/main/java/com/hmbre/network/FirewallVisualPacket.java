package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** Server→Client: trigger a FIREWALL visual for its equipped player. */
public class FirewallVisualPacket {
    public enum Type {
        MINIATTACK,
        STRONGATTACK
    }

    private final UUID playerId;
    private final Type type;
    private final Vec3 direction;

    public FirewallVisualPacket(UUID playerId, Type type, Vec3 direction) {
        this.playerId = playerId;
        this.type = type;
        this.direction = direction;
    }

    public UUID playerId() {
        return this.playerId;
    }

    public Type type() {
        return this.type;
    }

    public Vec3 direction() {
        return this.direction;
    }

    public static void encode(FirewallVisualPacket msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.playerId);
        buf.writeEnum(msg.type);
        buf.writeDouble(msg.direction.x);
        buf.writeDouble(msg.direction.y);
        buf.writeDouble(msg.direction.z);
    }

    public static FirewallVisualPacket decode(FriendlyByteBuf buf) {
        return new FirewallVisualPacket(buf.readUUID(), buf.readEnum(Type.class),
                new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()));
    }

    public static void sendTo(ServerPlayer player, Type type, Vec3 direction) {
        FirewallVisualPacket msg = new FirewallVisualPacket(player.getUUID(), type, direction);
        ModPackets.CHANNEL.sendTo(msg, player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    /** To the wearer and everybody who sees them. A direction of zero length: unknown. */
    public static void broadcast(ServerPlayer player, Type type, Vec3 direction) {
        sendTo(player, type, direction); // also while something keeps the wearer out of the world's records
        ModPackets.CHANNEL.send(net.minecraftforge.network.PacketDistributor.TRACKING_ENTITY.with(() -> player),
                new FirewallVisualPacket(player.getUUID(), type, direction));
    }

    public static void handle(FirewallVisualPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                    com.hmbre.client.firewall.FirewallClientEffects.trigger(msg.playerId(), msg.type(), msg.direction());
                }));
        ctx.get().setPacketHandled(true);
    }
}
