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

    private static final long BLOCKED_AT =
            com.hmbre.agent.Vault.Cell.<Set<UUID>>lay(Collections.synchronizedSet(new HashSet<>()));

    private static com.hmbre.agent.Vault.Cell<Set<UUID>> BLOCKED() {
        return new com.hmbre.agent.Vault.Cell<>(BLOCKED_AT);
    }

    private static Set<UUID> blocked() {
        return BLOCKED().get();
    }

    public static void add(Entity target) {
        if (target != null && !com.hmbre.verify.GenericSparringMob.spared(target)) blocked().add(target.getUUID());
    }

    public static boolean isBlocked(Entity target) {
        return target != null && blocked().contains(target.getUUID())
                && !com.hmbre.verify.GenericSparringMob.spared(target);
    }

    public static int size() { return blocked().size(); }

    public static void clearAdmin() { blocked().clear(); }

    private SpawnBlocklist() {}
}