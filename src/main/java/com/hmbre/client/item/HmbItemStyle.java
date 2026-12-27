package com.hmbre.client.item;

import com.hmbre.item.HmbItems;
import com.hmbre.nullboss.NullBoss;
import net.minecraft.world.item.ItemStack;

/** Which special presentation (halo, preview, tooltip background) an item gets. */
public enum HmbItemStyle {
    OVERRIDE, FIREWALL, NULL, HALO;

    public static HmbItemStyle of(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        if (stack.is(HmbItems.OVERRIDE.get())) {
            return OVERRIDE;
        }
        if (stack.is(HmbItems.FIREWALL.get())) {
            return FIREWALL;
        }
        if (stack.is(NullBoss.INVERTED_NULL_EGG.get())) {
            return NULL;
        }
        if (stack.is(NullBoss.NULL_HALO.get())) {
            return HALO;
        }
        return null;
    }

    /** Anything of the Null: white on black. */
    public boolean isNull() {
        return this == NULL || this == HALO;
    }

    /** A green of this item the way it is to be shown now. */
    public int tint(int green) {
        return this == OVERRIDE ? OverrideTint.rgb(green) : green;
    }

    /** Lines / glow colour (ARGB without alpha). */
    public int rgb() {
        return isNull() ? 0xFFFFFF : tint(0x2BFF6B);
    }
}
