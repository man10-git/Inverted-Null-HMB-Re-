package com.hmbre.config;

import net.minecraftforge.common.ForgeConfigSpec;

/** Client-only visual settings. */
public final class HmbClientConfig {
    public static final ForgeConfigSpec CLIENT;
    /** Lighter VFX: smaller bloom buffers, fewer particles, no FIREWALL emission replay, simpler shaders. */
    public static final ForgeConfigSpec.BooleanValue PERFORMANCE_MODE;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.comment("HMB visual effects").push("vfx");
        PERFORMANCE_MODE = b
                .comment("Performance mode: lower bloom resolution, fewer particles and simplified effects.")
                .define("performanceMode", false);
        b.pop();
        CLIENT = b.build();
    }

    public static boolean performance() {
        try {
            return PERFORMANCE_MODE.get();
        } catch (IllegalStateException notLoaded) {
            return false;
        }
    }

    private HmbClientConfig() {}
}
