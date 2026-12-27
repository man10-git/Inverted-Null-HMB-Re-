package com.hmbre.event;

import com.hmbre.HmbRe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * This mod's own items work wherever their holder is. A mod may refuse every use of an item around
 * its boss; the client starts to use it then and the server never hears of it. Such a refusal does
 * not count for items of this mod; for all others it stands.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class OwnTools {

    private OwnTools() {}

    private static boolean own(ItemStack stack) {
        return !stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals(HmbRe.MODID);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onUse(PlayerInteractEvent.RightClickItem event) {
        if (event.isCanceled() && own(event.getItemStack())) {
            event.setCanceled(false);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onUseOn(PlayerInteractEvent.RightClickBlock event) {
        if (event.isCanceled() && own(event.getItemStack())) {
            event.setCanceled(false);
        }
    }

    /** Drawing it, and every tick it is held. */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHold(LivingEntityUseItemEvent event) {
        if (event.isCancelable() && event.isCanceled() && own(event.getItem())) {
            event.setCanceled(false);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onAttack(AttackEntityEvent event) {
        if (event.isCanceled() && own(event.getEntity().getMainHandItem())) {
            event.setCanceled(false);
        }
    }
}
