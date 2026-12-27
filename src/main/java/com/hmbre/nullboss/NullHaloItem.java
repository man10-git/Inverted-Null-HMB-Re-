package com.hmbre.nullboss;

import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * The halo the Null carries in Phase 4, left behind when it is defeated with Bane of Null.
 * Worn on the head. Wearing it while a Null crawls out lets the wearer drop into its rift.
 */
public class NullHaloItem extends Item implements Equipable {

    public NullHaloItem(Properties properties) {
        super(properties);
    }

    @Override
    public Component getName(net.minecraft.world.item.ItemStack stack) {
        return super.getName(stack).copy().withStyle(st -> st.withFont(NullBoss.FONT));
    }

    /** Slot / ground halo drawn by the shared special-item renderer. */
    @Override
    public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.extensions.common.IClientItemExtensions> consumer) {
        consumer.accept(com.hmbre.client.item.HaloItemRenderer.EXTENSIONS);
    }

    @Override
    public EquipmentSlot getEquipmentSlot() {
        return EquipmentSlot.HEAD;
    }

    @Override
    public SoundEvent getEquipSound() {
        return SoundEvents.AMETHYST_BLOCK_CHIME;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        return this.swapWithEquipmentSlot(this, level, player, hand);
    }

    /**
     * A dropped halo does not fall like an item: it sinks slowly and settles on the ground
     * (runs on both sides before the vanilla item physics).
     */
    @Override
    public boolean onEntityItemUpdate(ItemStack stack, net.minecraft.world.entity.item.ItemEntity entity) {
        if (entity.isInWater() || entity.isInLava()) {
            entity.setNoGravity(false);
            return false;
        }
        entity.setNoGravity(true);
        net.minecraft.world.phys.Vec3 v = entity.getDeltaMovement();
        double vy = entity.onGround() ? 0.0D : Math.max(v.y - 0.003D, -0.045D);
        entity.setDeltaMovement(v.x * 0.9D, vy, v.z * 0.9D);
        return false;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tips, TooltipFlag flag) {
        tips.add(Component.translatable("item.hmbre.null_halo.desc"));
    }
}
