package com.hmbre.client;


/**
 * Client-side mirror of the defense state.
 *
 * <p>H (assisted) and M (generic) are <b>independent modes</b> on the server, so the mirror must
 * be too: previously one boolean was shared by both keys, and pressing M after H flipped the
 * mirror OFF - the death-screen suppression and the camera anchoring then stopped, which made M
 * look far weaker than H.
 */
public final class DefenseClient {

    public enum Mode { NONE, ASSISTED, GENERIC }

    @com.hmbre.agent.Firm
    private static volatile Mode mode = Mode.NONE;

    /** Toggles the given mode; returns true when that mode is now active. */
    public static boolean toggle(Mode want) {
        if (want == null || want == Mode.NONE) {
            return isActive();
        }
        boolean nowActive = (mode != want);
        become(nowActive ? want : Mode.NONE);
        return nowActive;
    }

    /** The server's word on it, null for no defense. */
    public static void set(com.hmbre.defense.DefenseState.Mode server) {
        Mode now = server == null ? Mode.NONE : Mode.valueOf(server.name());
        if (now == mode) {
            return;
        }
        become(now);
        if (isActive()) {
            CameraDefense.anchorNow(net.minecraft.client.Minecraft.getInstance().player);
        } else {
            CameraDefense.release();
        }
    }

    private static void become(Mode now) {
        mode = now;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                com.hmbre.agent.BodyGuard.sanitize(mc.player);
                Float raw = com.hmbre.agent.BodyGuard.rawHealth(mc.player);
                if (raw != null && raw < 1.0F) {
                    mc.player.setHealth(mc.player.getMaxHealth());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Legacy single-toggle entry point (H). */
    public static void toggle() {
        toggle(Mode.ASSISTED);
    }

    public static boolean isActive() {
        return mode != Mode.NONE;
    }

    public static Mode mode() {
        return mode;
    }

    /** Clears the mirror (e.g. after the server reports the lock is gone). */
    public static void reset() {
        mode = Mode.NONE;
    }

    private DefenseClient() {}
}
