package com.hmbre.network;

import com.hmbre.util.EntityResolver;
import com.hmbre.verify.GenericOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** Client to server: a left click of the OVERRIDE sword on what the player aims at. */
public class OverrideClickPacket {

    private final UUID target;
    private final String className;

    public OverrideClickPacket(UUID target, String className) {
        this.target = target;
        this.className = className;
    }

    public static void encode(OverrideClickPacket msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.target);
        buf.writeUtf(msg.className);
    }

    public static OverrideClickPacket decode(FriendlyByteBuf buf) {
        return new OverrideClickPacket(buf.readUUID(), buf.readUtf());
    }

    public static void handle(OverrideClickPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null || !(player.getMainHandItem().getItem() instanceof com.hmbre.item.OverrideSword)
                    || com.hmbre.item.RelicLock.isLocked(player.getMainHandItem())) {
                return;
            }
            ServerLevel level = player.serverLevel();

            if (com.hmbre.item.EraseMode.of(player) == com.hmbre.item.EraseMode.KILL) {
                // the melee hit of the same click may have done it; nobody else dies in its place
                Entity aimed = com.hmbre.verify.KillErase.recentlyKilled(msg.target)
                        ? null : EntityResolver.resolveVerbose(level, msg.target).entity;
                if (aimed != null) {
                    com.hmbre.verify.KillErase.kill(level, aimed, player);
                }
                return;
            }
            EntityResolver.Resolved resolved = EntityResolver.resolveVerbose(level, msg.target);
            Entity target = resolved.entity;

            // Class-name fallback: the client's broad ray can hit a CLIENT-ONLY proxy (an entity
            // the server never owned), in which case the UUID resolves to nothing even though the
            // real server body of the same class is right there. Resolve the nearest non-player
            // entity of that exact class instead of reporting TARGET-MISS.
            if (target == null && !msg.className.isEmpty()) {
                Entity best = null;
                double bestDist = Double.MAX_VALUE;
                // Match by simple name: the client's proxy may be a coremod-injected reference
                // class whose package differs from the server's original class.
                String wanted = msg.className.substring(msg.className.lastIndexOf('.') + 1);
                try {
                    java.util.List<Entity> candidates = new java.util.ArrayList<>();
                    for (Entity e : EntityResolver.allReachable(level)) {
                        candidates.add(e);
                    }
                    // Bodies hidden in private static containers never show up in allReachable,
                    // but they are exactly the ones that make N report TARGET-MISS while a melee
                    // hit works. Include them in the same nearest-by-class pick.
                    java.util.List<Entity> hidden = new java.util.ArrayList<>();
                    com.hmbre.util.StructuralSweep.findInStatics(null, wanted, hidden);
                    for (Entity e : hidden) {
                        if (!candidates.contains(e)) {
                            candidates.add(e);
                        }
                    }
                    for (Entity e : candidates) {
                        if (e == null || e instanceof Player
                                || !wanted.equals(com.hmbre.util.ModClasses.simpleKey(e.getClass()))) {
                            continue;
                        }
                        double d = e.distanceTo(player);
                        if (d < bestDist) {
                            bestDist = d;
                            best = e;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (best != null) {
                    resolved = new EntityResolver.Resolved(best, "class-fallback");
                    target = best;
                }
            }

            if (target == null) {
                // Bosses without any vanilla Entity (a POJO body in a manager's list - a plain
                // Entity shape) never resolve as entities. Sweep controller-shaped objects near
                // the player instead of reporting TARGET-MISS.
                java.util.List<UUID> killed =
                        com.hmbre.util.StructuralSweep.killControllersNear(player.position(), 512.0);
                if (!killed.isEmpty()) {
                    for (UUID cid : killed) {
                        com.hmbre.network.EraseNoticePacket notice =
                                new com.hmbre.network.EraseNoticePacket(cid, "");
                        for (ServerPlayer sp : level.players()) {
                            ModPackets.CHANNEL.sendTo(notice, sp.connection.connection,
                                    net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
                        }
                    }
                }
                return;
            }
            if (target instanceof Player) {
                return;
            }

            if (com.hmbre.override.OverrideTargets.isNull(target)) {
                return; // only the debug space ends a Null
            }
            String cls = target.getClass().getName();
            com.hmbre.item.OverrideSword.erase(level, target, resolved.layer, player);

            // Class-wide erase: a multi-body boss (e.g. a swarm of same-class avatars/clones)
            // still looks alive when only the aimed instance dies, which reads as "N does not
            // work". Eligibility is "not a vanilla entity class", so coremod-injected reference
            // variants (net.minecraft.<random>.* on the game loader) are covered too; matching is
            // by simple name, which survives per-launch package randomization.
            if (!cls.startsWith("net.minecraft.world.entity.") && !cls.startsWith("com.hmbre.")) {
                int classWide = 0;
                try {
                    java.util.List<Entity> siblings = new java.util.ArrayList<>();
                    for (Entity e : EntityResolver.allReachable(level)) {
                        if (e != null && e != target && !(e instanceof Player)
                                && com.hmbre.util.ModClasses.sameSimpleClass(
                                        e.getClass(), target.getClass())) {
                            siblings.add(e);
                        }
                    }
                    java.util.List<Entity> hidden = new java.util.ArrayList<>();
                    com.hmbre.util.StructuralSweep.findInStatics(null,
                            com.hmbre.util.ModClasses.simpleKey(target.getClass()), hidden);
                    for (Entity e : hidden) {
                        if (e != target && !(e instanceof Player) && !siblings.contains(e)) {
                            siblings.add(e);
                        }
                    }
                    for (Entity e : siblings) {
                        try {
                            // Light pass for siblings: a clone/beam swarm must not trigger
                            // hidden-storage exploration per entity (main target gets the heavy
                            // treatment through eraseTargeted above).
                            GenericOps.eraseLight(level, e);
                            if (!e.getClass().getName().startsWith("com.hmbre.")) {
                                com.hmbre.level.SpawnBlocklist.add(e);
                            }
                            // Strip every sibling's render-controller too, but cap the notice
                            // fan-out: a 181-clone swarm must not become a packet storm.
                            if (classWide < 64) {
                                com.hmbre.network.EraseNoticePacket notice =
                                        new com.hmbre.network.EraseNoticePacket(
                                                e.getUUID(), cls);
                                for (ServerPlayer sp : level.players()) {
                                    ModPackets.CHANNEL.sendTo(notice, sp.connection.connection,
                                            net.minecraftforge.network.NetworkDirection
                                                    .PLAY_TO_CLIENT);
                                }
                            }
                            classWide++;
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

        });
        ctx.get().setPacketHandled(true);
    }
}
