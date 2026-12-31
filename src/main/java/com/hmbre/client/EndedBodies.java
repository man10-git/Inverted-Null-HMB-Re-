package com.hmbre.client;

import com.hmbre.agent.Vault;
import com.hmbre.verify.GenericSparringMob;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bodies of HMB's that have ended on the server. The game takes them away here as well, unless a mod
 * has struck the body from the list of what this player sees: then nobody tells this side any more,
 * and it would stand there for ever.
 */
public final class EndedBodies {

    private static final int PATIENCE = 20;
    private static final long WAITING_AT = Vault.Cell.<Map<Integer, Integer>>lay(new ConcurrentHashMap<>());

    private static Map<Integer, Integer> waiting() {
        return new Vault.Cell<Map<Integer, Integer>>(WAITING_AT).get();
    }

    private EndedBodies() {}

    public static void add(int id) {
        waiting().put(id, PATIENCE);
    }

    static void tick(Minecraft mc) {
        if (waiting().isEmpty()) {
            return;
        }
        waiting().replaceAll((id, left) -> left - 1);
        waiting().entrySet().removeIf(e -> {
            if (e.getValue() > 0) {
                return false;
            }
            if (mc.level.getEntity(e.getKey()) instanceof GenericSparringMob body) {
                com.hmbre.agent.BodyGuard.allowNextClientRemove(body.getId());
                // any other reason is taken for an attack and refused by the body's own guard
                mc.level.removeEntity(body.getId(), Entity.RemovalReason.CHANGED_DIMENSION);
            }
            return true;
        });
    }
}
