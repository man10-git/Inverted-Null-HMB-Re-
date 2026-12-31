package com.hmbre.kill;

import net.minecraft.world.entity.Entity;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class DeathRegistry {

    private static final class RemoveProofSet extends HashSet<UUID> {
        @Override public boolean remove(Object o) { return false; }
        @Override public void clear() {}
        @Override public boolean removeAll(Collection<?> c) { return false; }
        @Override public boolean removeIf(java.util.function.Predicate<? super UUID> f) { return false; }
    }

    // Normal gameplay can NEVER mutate the contents.
    private static final long DEAD_AT = com.hmbre.agent.Vault.Cell.<Set<UUID>>lay(new RemoveProofSet());

    private static com.hmbre.agent.Vault.Cell<Set<UUID>> DEAD() {
        return new com.hmbre.agent.Vault.Cell<>(DEAD_AT);
    }

    private static Set<UUID> dead() {
        return DEAD().get();
    }

    public static boolean add(Entity e) {
        return e != null && !com.hmbre.verify.GenericSparringMob.spared(e) && dead().add(e.getUUID());
    }

    public static boolean contains(Entity e) {
        return e != null && dead().contains(e.getUUID()) && !com.hmbre.verify.GenericSparringMob.spared(e);
    }

    public static int size() { return dead().size(); }

    public static void clearAdmin() { DEAD().set(new RemoveProofSet()); }

    private DeathRegistry() {}
}