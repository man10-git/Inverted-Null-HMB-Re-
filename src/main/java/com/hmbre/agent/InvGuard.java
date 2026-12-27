package com.hmbre.agent;

/**
 * Agent-side guard injected into vanilla inventory mutators (see
 * {@link UnRemoveAgentTransformer}).
 *
 * <p>Uses exactly one policy, shared with {@link BodyGuard#walkAllowed}: deny by default. While
 * armed, an inventory write is allowed only when every caller frame is genuine vanilla
 * ({@code net.minecraft.*} on the game layer), framework infrastructure, the JDK or the agent.
 * Every other mod is refused - including normal mods that share Forge's game-layer
 * {@code TransformingClassLoader} with vanilla, which loader-name checks cannot distinguish.
 *
 * <p>Armed only while the ultimate defense is active, signalled cross-classloader through the
 * system property {@code hmbre.defense.inventory} (set by the mod, read here).
 */
public final class InvGuard {

    private static final String PROP = "hmbre.defense.inventory";

    private static volatile boolean armed;

    /** Called by the mod's defense manager (resolves to this agent copy when attached). */
    public static void setArmed(boolean value) {
        armed = value;
    }

    private static boolean isArmed() {
        return armed || System.getProperty(PROP, "false").equals("true");
    }

    /**
     * @param inventory the inventory being written (passed as {@code this})
     * @return true to allow the write, false to reject it (non-interference)
     */
    public static boolean allow(Object inventory) {
        if (!isArmed()) {
            return true;
        }
        ClassLoader game = inventory == null ? null : inventory.getClass().getClassLoader();
        return BodyGuard.walkAllowed(game,
                inventory == null ? "Inventory" : inventory.getClass().getName());
    }

    private InvGuard() {}
}
