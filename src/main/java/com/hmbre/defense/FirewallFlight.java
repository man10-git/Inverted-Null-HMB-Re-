package com.hmbre.defense;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Whoever wears the FIREWALL may fly, in every game mode. Taken off, only what it gave goes with it. */
public final class FirewallFlight {

    private static final class Wings {
        /** Something else than the game mode let them fly before. */
        boolean before;
        /** Was flying when the world began to tick. */
        boolean flying;
    }

    /** Server thread only. */
    private static final long WINGS_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Wings>>lay(new HashMap<UUID, Wings>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Wings>> WINGS() {
        return new com.hmbre.agent.Vault.Cell<>(WINGS_AT);
    }

    private FirewallFlight() {}

    public static void sync(ServerPlayer player, boolean worn) {
        Abilities can = player.getAbilities();
        if (worn) {
            Wings wings = WINGS().get().get(player.getUUID());
            if (wings == null) {
                wings = new Wings();
                wings.before = can.mayfly && player.gameMode.isSurvival();
                WINGS().get().put(player.getUUID(), wings);
            }
            if (!can.mayfly) {
                can.mayfly = true; // also after a change of the game mode, or in a new body
                can.flying |= wings.flying;
                player.onUpdateAbilities();
            }
            return;
        }
        Wings wings = WINGS().get().remove(player.getUUID());
        if (wings == null) {
            return;
        }
        DefenseState st = DefenseManager.get(player);
        if (wings.before || !player.gameMode.isSurvival()) {
            return;
        }
        if (st != null) {
            st.mayfly = false; // remembered while it was worn
        }
        can.mayfly = false;
        can.flying = false;
        player.onUpdateAbilities();
    }

    /** The world starts to tick: from here on nothing the player decides. */
    static void begin(ServerPlayer player) {
        Wings wings = WINGS().get().get(player.getUUID());
        if (wings != null) {
            wings.flying = player.getAbilities().flying;
        }
    }

    /** The world has ticked: nobody else brings them down. */
    static void end(ServerPlayer player) {
        Wings wings = WINGS().get().get(player.getUUID());
        if (wings != null && wings.flying && !player.getAbilities().flying) {
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        }
        if (wings != null) {
            wings.flying = false;
        }
    }

    static void forget(UUID player) {
        WINGS().get().remove(player);
    }
}
