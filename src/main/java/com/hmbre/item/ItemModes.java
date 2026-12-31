package com.hmbre.item;

import com.hmbre.defense.DefenseManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** What each player has switched their HMB items to. The client says so with a packet. */
public final class ItemModes {

    private static final Packet NONE = new Packet(false, false, false, false);
    private static final long MODES_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Packet>>lay(new ConcurrentHashMap<UUID, Packet>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Packet>> MODES() {
        return new com.hmbre.agent.Vault.Cell<>(MODES_AT);
    }

    private ItemModes() {}

    private static Packet get(Entity player) {
        return player == null ? NONE : MODES().get().getOrDefault(player.getUUID(), NONE);
    }

    /** OVERRIDE: search the owning mod and keep the body from being revived. */
    public static boolean deep(Entity player) {
        return get(player).deep;
    }

    /** OVERRIDE: search without sparing the time, and trace who brings it back. */
    public static boolean full(Entity player) {
        return get(player).full;
    }

    /** OVERRIDE: kill instead of remove. */
    public static boolean kill(Entity player) {
        return get(player).kill;
    }

    /** FIREWALL: its defense holds the inventory, too. */
    public static boolean inventoryLock(Entity player) {
        return get(player).inventoryLock;
    }

    public static void set(ServerPlayer player, Packet modes) {
        MODES().get().put(player.getUUID(), modes);
        DefenseManager.firewallInventory(player, modes.inventoryLock);
    }

    public record Packet(boolean deep, boolean full, boolean kill, boolean inventoryLock) {

        public static void encode(Packet p, FriendlyByteBuf buf) {
            buf.writeBoolean(p.deep);
            buf.writeBoolean(p.full);
            buf.writeBoolean(p.kill);
            buf.writeBoolean(p.inventoryLock);
        }

        public static Packet decode(FriendlyByteBuf buf) {
            return new Packet(buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean());
        }

        public static void handle(Packet p, Supplier<NetworkEvent.Context> ctx) {
            ServerPlayer player = ctx.get().getSender();
            if (player != null) {
                set(player, p);
            }
            ctx.get().setPacketHandled(true);
        }
    }
}
