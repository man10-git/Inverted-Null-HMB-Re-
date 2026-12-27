package com.hmbre.util;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Whom HMB protects, by id. Says so to nobody: no other mod is asked to spare them. */
public final class ProtectedIds {

    private static final Set<UUID> IDS = ConcurrentHashMap.newKeySet();

    private ProtectedIds() {}

    public static void add(UUID id) {
        if (id != null) {
            IDS.add(id);
        }
    }

    public static void remove(UUID id) {
        if (id != null) {
            IDS.remove(id);
        }
    }

    public static boolean contains(UUID id) {
        return id != null && IDS.contains(id);
    }
}
