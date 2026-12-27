package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Server→Client: names of what a worn FIREWALL has just nullified. */
public record FirewallNoticePacket(UUID playerId, List<Line> lines) {

    public record Line(String name, int count) {}

    public static void encode(FirewallNoticePacket msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.playerId);
        buf.writeCollection(msg.lines, (b, line) -> {
            b.writeUtf(line.name, 256);
            b.writeVarInt(line.count);
        });
    }

    public static FirewallNoticePacket decode(FriendlyByteBuf buf) {
        return new FirewallNoticePacket(buf.readUUID(), buf.readList(b -> new Line(b.readUtf(256), b.readVarInt())));
    }

    public static void broadcast(ServerPlayer player, List<Line> lines) {
        FirewallNoticePacket msg = new FirewallNoticePacket(player.getUUID(), lines);
        ModPackets.CHANNEL.sendTo(msg, player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        ModPackets.CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> player), msg);
    }

    public static void handle(FirewallNoticePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                com.hmbre.client.firewall.FirewallNotices.add(msg.playerId(), msg.lines())));
        ctx.get().setPacketHandled(true);
    }
}
