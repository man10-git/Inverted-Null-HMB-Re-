package com.hmbre.defense;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Holds nobody down who is protected. A mod that stops the time, or binds its victim, puts it back on
 * the same spot again and again from within the events of the game. What such an event does is seen
 * by looking before the first and after the last of its handlers: moved to exactly the spot it was
 * moved to the last time, the player is where they were before. The first time it may as well be a jump
 * that is meant, and so it counts.
 */
public final class Pins {

    /** After this long the spot is forgotten. */
    private static final int MEMORY = 20;

    private Vec3 before;
    private Vec3 motion;
    private float yaw;
    private float pitch;
    private Vec3 spot;
    private int seen;

    public void begin(Player player) {
        before = player.position();
        motion = player.getDeltaMovement();
        yaw = player.getYRot();
        pitch = player.getXRot();
    }

    /** @return true when the player was pinned and is free again */
    public boolean end(Player player) {
        Vec3 from = before;
        before = null;
        if (from == null || player.isRemoved() || player.isPassenger() || player.isSleeping()) {
            return false;
        }
        Vec3 now = player.position();
        if (now.equals(from)) {
            return false;
        }
        boolean again = now.equals(spot) && player.tickCount >= seen && player.tickCount - seen <= MEMORY;
        spot = now;
        seen = player.tickCount;
        if (again) {
            player.setPos(from.x, from.y, from.z);
            player.setYRot(yaw);
            player.setXRot(pitch);
            player.setDeltaMovement(motion);
        }
        return again;
    }
}
