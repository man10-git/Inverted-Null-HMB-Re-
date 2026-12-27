package com.hmbre.client;

import net.minecraft.client.Minecraft;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Lets the server thread of a single player game work on something the client thread also reads.
 * Both waits are bounded, so neither side can hang on the other.
 */
public final class ClientPause {

    private ClientPause() {}

    /** Whether an id is a player's or an entity's here. */
    public static boolean isSomebody(java.util.UUID id) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() != null && mc.getConnection().getPlayerInfo(id) != null) {
            return true;
        }
        if (mc.level != null) {
            for (var e : mc.level.entitiesForRendering()) {
                if (id.equals(e.getUUID())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** @return false when the client did not stop in time; the work was not done then */
    public static boolean during(Runnable work) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.isSameThread() || !mc.hasSingleplayerServer()) {
            return false;
        }
        CountDownLatch stopped = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        mc.execute(() -> {
            stopped.countDown();
            try {
                done.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            if (!stopped.await(250, TimeUnit.MILLISECONDS)) {
                return false;
            }
            work.run();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            done.countDown();
        }
    }
}
