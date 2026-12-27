package com.hmbre.level;

import net.minecraft.world.entity.Entity;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * v0.1.1: EntityType-based blocking FROZE a mod's progression
 * gates (a defeated boss type could never spawn again, breaking the
 * summoning chain). Now scoped to the erased INSTANCE by UUID only:
 *   - the erased individual can never re-enter the level (anti-revive)
 *   - fresh instances of the same type spawn normally (progression intact)
 */
public final class SpawnBlocklist {

    private static final Set<UUID> BLOCKED = Collections.synchronizedSet(new HashSet<>());

    public static void add(Entity target) {
        if (target != null) BLOCKED.add(target.getUUID());
    }

    public static boolean isBlocked(Entity target) {
        return target != null && BLOCKED.contains(target.getUUID());
    }

    public static int size() { return BLOCKED.size(); }

    public static void clearAdmin() { BLOCKED.clear(); }

    private SpawnBlocklist() {}
}