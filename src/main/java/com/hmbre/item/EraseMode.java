package com.hmbre.item;

import net.minecraft.world.entity.Entity;

/** How the OVERRIDE sword ends a body. */
public enum EraseMode {
    /** Taken out of the level, no death. Its mod is not searched, so nothing has to wait for it. */
    REMOVE,
    /** Taken out with everything its mod keeps it alive by, and kept out. */
    DEEP,
    /** The same, and whoever makes it again is traced and ended as well, however long that takes. */
    FULL,
    /** Dies: death event, loot, experience and the bookkeeping that hangs on it. */
    KILL;

    public static EraseMode of(Entity wielder) {
        return ItemModes.kill(wielder) ? KILL : ItemModes.full(wielder) ? FULL : ItemModes.deep(wielder) ? DEEP : REMOVE;
    }

    /** Whether the mod behind a body is searched. */
    public boolean searches() {
        return this == DEEP || this == FULL;
    }
}
