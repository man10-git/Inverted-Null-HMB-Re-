package com.hmbre.item;

import com.hmbre.HmbRe;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Tiers;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * OVERRIDE sword: left click erases the aimed target, right click held
 * unfolds the debug space (with a 1.8-style guard motion) and deletes everything in it on release.
 */
public final class HmbItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, HmbRe.MODID);

    public static final RegistryObject<Item> OVERRIDE =
            ITEMS.register("override", () -> new OverrideSword(
                    Tiers.NETHERITE, 10, -2.4F, new Item.Properties()));

    public static final RegistryObject<Item> FIREWALL =
            ITEMS.register("firewall", () -> new FirewallItem(new Item.Properties().stacksTo(1)));

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
    }

    private HmbItems() {}
}
