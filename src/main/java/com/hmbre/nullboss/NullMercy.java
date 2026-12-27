package com.hmbre.nullboss;

import com.hmbre.nullworld.NullWorld;
import com.hmbre.nullworld.NullWorldData;
import net.minecraft.server.level.ServerLevel;

/**
 * A Null that has beaten a player who fought it fairly leaves, instead of waiting where that player
 * comes back to life. So does the Null a player came from who died in the Null world. One that only
 * OVERRIDE can end never leaves.
 */
public final class NullMercy {

    /** Ticks it stays after the kill, so that the kill is seen. */
    static final int LINGER = 40;

    private NullMercy() {}

    /** One tick. @return true while it is on the way out and does nothing else */
    static boolean leaves(InvertedNullEntity n, NullGrudge grudge, int now, long born) {
        if (n.overrideOnly() || !(n.level() instanceof ServerLevel level)) {
            return false;
        }
        if (grudge.leaveAt == 0) {
            if (grudge.fairlyBeaten(now)) {
                grudge.leaveAt = now + LINGER;
            } else if (n.tickCount % 10 == 0) {
                ServerLevel under = level.getServer().getLevel(NullWorld.KEY);
                if (under != null && NullWorldData.get(under).takeLetGo(
                        level.dimension().location().toString(), n.getOrigin(), born)) {
                    grudge.leaveAt = now;
                }
            }
        }
        return grudge.leaveAt != 0;
    }
}
