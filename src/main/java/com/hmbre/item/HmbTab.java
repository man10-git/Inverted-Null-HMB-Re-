package com.hmbre.item;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.NullBoss;
import com.hmbre.nullboss.NullEnchantments;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

import java.util.List;

/** The mod's own creative tab. */
public final class HmbTab {

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, HmbRe.MODID);

    static {
        TABS.register("hmbre", () -> CreativeModeTab.builder()
                .title(Component.translatable("itemGroup.hmbre"))
                .icon(() -> HmbItems.OVERRIDE.get().getDefaultInstance())
                .withTabsBefore(CreativeModeTabs.SPAWN_EGGS)
                .displayItems((parameters, out) -> {
                    out.accept(HmbItems.OVERRIDE.get());
                    out.accept(HmbItems.FIREWALL.get());
                    out.accept(NullBoss.NULL_HALO.get());
                    out.accept(NullBoss.INVERTED_NULL_EGG.get());
                    out.accept(NullBoss.DEBUG_NULL_EGG.get());
                    for (RegistryObject<Enchantment> type
                            : List.of(NullEnchantments.BANE_OF_NULL, NullEnchantments.NULL_PROTECTION)) {
                        for (int level = 1; level <= type.get().getMaxLevel(); level++) {
                            out.accept(NullEnchantments.book(type.get(), level));
                        }
                    }
                })
                .build());
    }

    public static void register(IEventBus modBus) {
        TABS.register(modBus);
    }

    private HmbTab() {}
}
