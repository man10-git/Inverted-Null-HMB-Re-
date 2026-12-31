package com.hmbre.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * Client to server: the bodies this player sees. A mod may show a boss without telling the server's
 * level of it; what is seen here and unknown there is what the search has to look for. The same goes
 * for the boss bars on the screen: one that nothing in the level explains belongs to a boss without
 * a body.
 *
 * @param forNull told because a Null is near, not because of the sword
 */
public record SeenBodiesPacket(List<UUID> ids, List<UUID> bars, List<ResourceLocation> kinds, boolean forNull) {

    private static final int MOST = 256;
    /** Server thread only. */
    private static final long UNKNOWN_AT =
            com.hmbre.agent.Vault.Cell.<Map<ServerPlayer, Set<UUID>>>lay(new WeakHashMap<ServerPlayer, Set<UUID>>());

    private static com.hmbre.agent.Vault.Cell<Map<ServerPlayer, Set<UUID>>> UNKNOWN() {
        return new com.hmbre.agent.Vault.Cell<>(UNKNOWN_AT);
    }

    private static final long BARS_AT =
            com.hmbre.agent.Vault.Cell.<Map<ServerPlayer, Set<UUID>>>lay(new WeakHashMap<ServerPlayer, Set<UUID>>());

    private static com.hmbre.agent.Vault.Cell<Map<ServerPlayer, Set<UUID>>> BARS() {
        return new com.hmbre.agent.Vault.Cell<>(BARS_AT);
    }

    public static void encode(SeenBodiesPacket msg, FriendlyByteBuf buf) {
        write(buf, msg.ids);
        write(buf, msg.bars);
        buf.writeCollection(msg.kinds, FriendlyByteBuf::writeResourceLocation);
        buf.writeBoolean(msg.forNull);
    }

    private static void write(FriendlyByteBuf buf, List<UUID> ids) {
        buf.writeCollection(ids.size() > MOST ? ids.subList(0, MOST) : ids, FriendlyByteBuf::writeUUID);
    }

    public static SeenBodiesPacket decode(FriendlyByteBuf buf) {
        return new SeenBodiesPacket(read(buf), read(buf), kinds(buf), buf.readBoolean());
    }

    private static List<ResourceLocation> kinds(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), MOST);
        List<ResourceLocation> kinds = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            kinds.add(buf.readResourceLocation());
        }
        return kinds;
    }

    private static List<UUID> read(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), MOST);
        List<UUID> ids = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ids.add(buf.readUUID());
        }
        return ids;
    }

    public static void handle(SeenBodiesPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player != null && msg.forNull) {
                com.hmbre.nullboss.NullFoes.seen(player.serverLevel(), player.position(),
                        com.hmbre.verify.BodilessBosses.unexplained(player.serverLevel(), player.blockPosition(), msg.bars));
            } else if (player != null && player.getMainHandItem().getItem() instanceof com.hmbre.item.OverrideSword) {
                com.hmbre.verify.Seams.seen(player, msg.kinds);
                Set<UUID> unknown = new LinkedHashSet<>(msg.ids);
                unknown.removeIf(id -> player.serverLevel().getEntity(id) != null);
                UNKNOWN().get().put(player, unknown);
                // now, while the bodies are still there that explain most of them
                BARS().get().put(player, com.hmbre.verify.BodilessBosses.unexplained(player.serverLevel(),
                        player.blockPosition(), msg.bars));
            }
        });
        ctx.get().setPacketHandled(true);
    }

    /** Boss bars this player saw and nothing known to the game explains. Asked once. */
    public static Set<UUID> barsWithoutBody(ServerPlayer player) {
        Set<UUID> bars = player == null ? null : BARS().get().remove(player);
        return bars == null ? Set.of() : bars;
    }

    /** Bodies this player saw and the level does not know, as far as their mods keep them. Asked once. */
    public static List<Entity> unknownTo(ServerLevel level, ServerPlayer player) {
        List<Entity> out = new ArrayList<>();
        Set<UUID> ids = player == null ? null : UNKNOWN().get().remove(player);
        if (ids == null || ids.isEmpty()) {
            return out;
        }
        com.hmbre.util.StructuralSweep.findInStatics(ids::contains, out);
        // no body behind it anywhere: only the picture is left
        for (UUID id : ids) {
            if (level.getEntity(id) == null && out.stream().noneMatch(e -> id.equals(e.getUUID()))) {
                ModPackets.CHANNEL.sendTo(new EraseNoticePacket(id, ""), player.connection.connection,
                        net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
            }
        }
        out.removeIf(e -> e instanceof Player || e.level() != level || level.getEntity(e.getUUID()) != null);
        return out;
    }
}
