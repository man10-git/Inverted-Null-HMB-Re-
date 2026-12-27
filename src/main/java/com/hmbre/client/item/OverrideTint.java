package com.hmbre.client.item;

import com.hmbre.config.HmbSettings;
import net.minecraft.ChatFormatting;

/**
 * The colours of OVERRIDE. They are written down in green; while the sword is switched to the strongest
 * erase the same colours turn purple, and grey and white stay what they are.
 */
public final class OverrideTint {

    private OverrideTint() {}

    /** Whether the player's own sword is switched to the strongest erase. Killing does not search. */
    public static boolean full() {
        return HmbSettings.overrideFull && !HmbSettings.overrideKill;
    }

    public static int rgb(int green) {
        return rgb(green, full());
    }

    public static int rgb(int green, boolean full) {
        if (!full) {
            return green;
        }
        int r = green >> 16 & 255;
        int g = green >> 8 & 255;
        int b = green & 255;
        return green & 0xFF000000 | Math.round(g * 0.55F + b * 0.45F) << 16 | r << 8 | g;
    }

    public static float[] of(boolean full, float r, float g, float b) {
        return full ? new float[]{g * 0.55F + b * 0.45F, r, g} : new float[]{r, g, b};
    }

    public static ChatFormatting text(ChatFormatting green) {
        return !full() ? green : switch (green) {
            case GREEN -> ChatFormatting.LIGHT_PURPLE;
            case DARK_GREEN -> ChatFormatting.DARK_PURPLE;
            default -> green;
        };
    }
}
