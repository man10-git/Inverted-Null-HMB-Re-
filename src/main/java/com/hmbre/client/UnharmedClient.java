package com.hmbre.client;

import com.hmbre.defense.DefenseManager;
import com.hmbre.defense.HiddenHealth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * What is done to the protected player on this client only. The server knows nothing of it and cannot
 * correct it, but the client would take the player for dead and ask for a new one.
 */
final class UnharmedClient {

    @com.hmbre.agent.Firm
    private static HiddenHealth hidden = new HiddenHealth();
    private static Player of;
    private static Vec3 pace;
    /** The speed the last tick ended with. */
    private static Vec3 rest;

    private UnharmedClient() {}

    static void tick(Player player, boolean worldTicked) {
        if (!DefenseClient.isActive()) {
            of = null;
            pace = null;
            rest = null;
            return;
        }
        if (of != player) {
            of = player;
            rest = null;
            hidden = new HiddenHealth();
            hidden.remember(player);
        }
        if (!(player.getHealth() >= 1.0F)) {
            player.setHealth(player.getMaxHealth());
            hidden.uncover(player, player.getMaxHealth());
            player.dead = false;
            player.deathTime = 0;
        }
        if (worldTicked && pace != null && DefenseManager.flung(pace, player.getDeltaMovement())) {
            player.setDeltaMovement(pace);
        }
        pace = null;
        // A mod's own message is read between two ticks, where nothing of the player's makes them as fast.
        if (!worldTicked && rest != null && !player.isAutoSpinAttack()
                && DefenseManager.launched(rest, player.getDeltaMovement())) {
            player.setDeltaMovement(rest);
        }
        rest = worldTicked ? player.getDeltaMovement() : null;
    }

    @com.hmbre.agent.Firm
    private static com.hmbre.defense.Pins pins = new com.hmbre.defense.Pins();

    /** Around everything other mods do at the end of the player's own tick. */
    static void pins(Player player, boolean begin) {
        if (!DefenseClient.isActive()) {
            return;
        }
        if (begin) {
            pins.begin(player);
        } else {
            pins.end(player);
        }
    }

    /** The player's own tick is over; the others in the world follow. */
    static void moved(Player player) {
        pace = player.getDeltaMovement();
    }
}
