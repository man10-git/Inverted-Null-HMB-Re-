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
    private static volatile Set<UUID> DEAD = new RemoveProofSet();

    public static boolean add(Entity e) {
        return e != null && DEAD.add(e.getUUID());
    }

    public static boolean contains(Entity e) {
        return e != null && DEAD.contains(e.getUUID());
    }

    public static int size() { return DEAD.size(); }

    public static void clearAdmin() { DEAD = new RemoveProofSet(); }

    private DeathRegistry() {}
}