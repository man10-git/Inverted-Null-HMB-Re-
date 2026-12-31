package com.hmbre.util;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Whom HMB protects, by id. Says so to nobody: no other mod is asked to spare them. */
public final class ProtectedIds {

    private static final long IDS_AT =
            com.hmbre.agent.Vault.Cell.<Set<UUID>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<UUID>> IDS() {
        return new com.hmbre.agent.Vault.Cell<>(IDS_AT);
    }

    private static Set<UUID> ids() {
        return IDS().get();
    }

    private ProtectedIds() {}

    public static void add(UUID id) {
        if (id != null) {
            ids().add(id);
        }
    }

    public static void remove(UUID id) {
        if (id != null) {
            ids().remove(id);
        }
    }

    public static boolean contains(UUID id) {
        return id != null && ids().contains(id);
    }
}
