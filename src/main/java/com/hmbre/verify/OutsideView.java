package com.hmbre.verify;

import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Shows a body that is in no list of its level. The chunk map does that for all others; this one
 * talks to the players itself. The player whose game this is needs none of it: there the picture
 * comes from the ledger.
 */
final class OutsideView {

    private static final double RANGE = 256.0D;

    private final GenericSparringMob mob;
    private final ServerEntity packets;
    private final Set<ServerPlayer> seenBy = Collections.newSetFromMap(new IdentityHashMap<>());

    OutsideView(ServerLevel level, GenericSparringMob mob) {
        this.mob = mob;
        this.packets = new ServerEntity(level, mob, 1, true, this::send);
    }

    private void send(Packet<?> packet) {
        for (ServerPlayer p : this.seenBy) {
            p.connection.send(packet);
        }
    }

    void show(List<ServerPlayer> players) {
        try {
            for (ServerPlayer p : new ArrayList<>(this.seenBy)) {
                if (!players.contains(p) || !near(p)) {
                    this.seenBy.remove(p);
                    if (!p.hasDisconnected()) {
                        this.packets.removePairing(p);
                    }
                }
            }
            for (ServerPlayer p : players) {
                if (near(p) && !p.server.isSingleplayerOwner(p.getGameProfile()) && this.seenBy.add(p)) {
                    this.packets.addPairing(p);
                }
            }
            if (!this.seenBy.isEmpty()) {
                this.packets.sendChanges();
            }
        } catch (RuntimeException e) {
        }
    }

    private boolean near(ServerPlayer p) {
        double dx = p.getX() - this.mob.getX();
        double dz = p.getZ() - this.mob.getZ();
        return dx * dx + dz * dz <= RANGE * RANGE;
    }

    void close() {
        for (ServerPlayer p : this.seenBy) {
            if (!p.hasDisconnected()) {
                this.packets.removePairing(p);
            }
        }
        this.seenBy.clear();
    }
}
