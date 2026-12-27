package com.hmbre.config;

import net.minecraftforge.common.ForgeConfigSpec;

/** Settings shared by both sides. */
public final class HmbConfig {
    public static final ForgeConfigSpec COMMON;

    /** From this damage on a worn FIREWALL answers with the barrier instead of the small shield. */
    public static final ForgeConfigSpec.DoubleValue FIREWALL_STRONG_DAMAGE;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.comment("What a worn FIREWALL shows while it defends (display only)").push("firewall");
        FIREWALL_STRONG_DAMAGE = b
                .comment("A single blow of at least this damage counts as powerful: barrier instead of the small shield.")
                .defineInRange("strongDamage", 10.0D, 0.0D, 1.0E9D);
        b.pop();

        COMMON = b.build();
    }

    private HmbConfig() {}
}