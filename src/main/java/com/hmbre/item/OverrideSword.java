package com.hmbre.item;

import com.hmbre.HmbRe;
import com.hmbre.override.OverrideTargets;
import com.hmbre.override.OverrideSequence;
import com.hmbre.verify.DeepErase;
import com.hmbre.verify.GenericOps;
import com.hmbre.verify.KillErase;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tier;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * OVERRIDE sword.
 *
 * <p>Left click: end the aimed target (the client also sends a broad-ray N packet so targets
 * without a usable vanilla hitbox still work). A Null is not impressed by it.
 * Right click: held, the debug space unfolds and waits; let go, everything in it is deleted, see
 * {@link com.hmbre.override.OverrideSequence}. {@link EraseMode} says how a body ends.
 */
public class OverrideSword extends SwordItem {

    /** Custom UDEV Gothic font set (assets/hmbre/font/udevgothic.json). */
    private static final ResourceLocation OVERRIDE_FONT =
            new ResourceLocation(HmbRe.MODID, "udevgothic");

    public OverrideSword(Tier tier, int attackDamage, float attackSpeed,
                         Item.Properties properties) {
        super(tier, attackDamage, attackSpeed, properties);
    }

    @Override
    public Component getName(ItemStack stack) {
        return super.getName(stack).copy().withStyle(style -> style
                .withColor(com.hmbre.config.HmbSettings.overrideFull && !com.hmbre.config.HmbSettings.overrideKill
                        ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.GREEN)
                .withFont(OVERRIDE_FONT));
    }

    @Override
    public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.extensions.common.IClientItemExtensions> consumer) {
        consumer.accept(com.hmbre.client.item.HaloItemRenderer.EXTENSIONS);
    }

    /** No enchantment glint: the item renderer draws a scanline filter and highlight instead. */
    @Override
    public boolean isFoil(ItemStack stack) {
        return false;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip,
                                net.minecraft.world.item.TooltipFlag flag) {
        tooltip.add(Component.translatable("item.hmbre.override.desc").withStyle(style -> style
                .withColor(com.hmbre.config.HmbSettings.overrideFull && !com.hmbre.config.HmbSettings.overrideKill
                        ? ChatFormatting.DARK_PURPLE : ChatFormatting.DARK_GREEN)
                .withFont(OVERRIDE_FONT)));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        // Vanilla requires the ITEM to start the use action itself (same pattern as ShieldItem):
        // returning consume() alone neither shows the guard pose nor fires releaseUsing().
        if (RelicLock.isLocked(player.getItemInHand(hand))) {
            return InteractionResultHolder.fail(player.getItemInHand(hand));
        }
        player.startUsingItem(hand);
        if (player instanceof ServerPlayer sp) {
            OverrideSequence.hold(sp);
        } else {
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> com.hmbre.client.SwordHold::begin);
        }
        return InteractionResultHolder.consume(player.getItemInHand(hand));
    }

    /** Held since before the last space had folded back: the next one follows it. */
    @Override
    public void onUseTick(Level level, LivingEntity user, ItemStack stack, int remaining) {
        if (user instanceof ServerPlayer sp) {
            OverrideSequence.hold(sp);
        }
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.BLOCK;
    }

    @Override
    public int getUseDuration(ItemStack stack) {
        return 72000;
    }

    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity user, int remaining) {
        if (user instanceof ServerPlayer sp) {
            OverrideSequence.release(sp);
        } else if (level.isClientSide()) {
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> com.hmbre.client.SwordHold::end);
        }
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity user) {
        releaseUsing(stack, level, user, 0);
        return stack;
    }

    @Override
    public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        if (EntityLevels.of(target) instanceof ServerLevel serverLevel
                && !(target instanceof Player) && !RelicLock.isLocked(stack) && !OverrideTargets.isNull(target)) {
            try {
                erase(serverLevel, target, "melee", attacker);
            } catch (Throwable ignored) {
                // A veto from the target must not make the item unusable.
            }
        }
        return false;
    }

    /** One target, the way the wielder has switched to. */
    public static void erase(ServerLevel level, Entity target, String via, Entity wielder) {
        ServerPlayer by = wielder instanceof ServerPlayer sp ? sp : null;
        switch (EraseMode.of(wielder)) {
            case KILL -> KillErase.kill(level, target, by);
            case DEEP -> DeepErase.erase(level, target, via, by);
            case FULL -> DeepErase.eraseFull(level, target, via, by);
            case REMOVE -> GenericOps.eraseQuick(level, target, via);
        }
    }

    /**
     * One body among many. The costly part, against the mod behind it, is done once per class.
     *
     * @param seen the classes that have had it
     */
    public static void eraseBody(ServerLevel level, Entity entity, ServerPlayer by, EraseMode mode,
                                 Set<Class<?>> seen) {
        if (OverrideTargets.isNull(entity)) {
            return; // ended by the sequence itself, or not at all
        }
        if (mode == EraseMode.KILL) {
            KillErase.kill(level, entity, by);
            return;
        }
        if (mode.searches()) {
            DeepErase.noteErased(entity);
        }
        com.hmbre.kill.BodyDrivers.release(entity);
        // LIGHT pass for every body: a boss's beam/projectile spam is swept cheaply, without
        // hidden-storage exploration per entity.
        GenericOps.eraseLight(level, entity);
        String name = entity.getClass().getName();
        if (!name.startsWith("com.hmbre.") && !name.startsWith("net.minecraft.world.entity.")) {
            // the game tells the client of a removal only if the mod lets it
            com.hmbre.network.ModPackets.CHANNEL.send(
                    net.minecraftforge.network.PacketDistributor.DIMENSION.with(level::dimension),
                    new com.hmbre.network.EraseNoticePacket(entity.getUUID(), "", true));
        }
        if (mode.searches() && !name.startsWith("com.hmbre.")) {
            com.hmbre.verify.CoreEraser.endBehind(level, entity, "mass"); // each stands for another boss
        }
        if (name.startsWith("net.minecraft.world.entity.") || name.startsWith("com.hmbre.")
                || !seen.add(entity.getClass())) {
            return;
        }
        // Type-ban the class, so a continuously-summoning boss cannot respawn what was cleared,
        // and run the mod's OWN kill helper (private dead sets only get written by it).
        com.hmbre.kill.KillEngine.noteErasedType(entity);
        com.hmbre.verify.ModKillHooks.invoke(level, entity);
        if (mode == EraseMode.FULL) {
            DeepErase.eraseFull(level, entity, "mass", by);
        } else if (mode == EraseMode.DEEP) {
            DeepErase.erase(level, entity, "mass", by);
        }
    }

    /** Everything that is left in the level. Killing is for the living: their loot stays. */
    public static void sweep(ServerLevel level, net.minecraft.world.phys.Vec3 origin, ServerPlayer by,
                             EraseMode mode, Set<Class<?>> seen) {
        sweep(level, origin, by, mode, seen, e -> true);
    }

    /** @param wanted leaves out what is to stay */
    public static void sweep(ServerLevel level, net.minecraft.world.phys.Vec3 origin, ServerPlayer by,
                             EraseMode mode, Set<Class<?>> seen, java.util.function.Predicate<Entity> wanted) {
        if (mode != EraseMode.KILL) {
            com.hmbre.verify.Seams.swept(level);
        }
        List<Entity> targets = new ArrayList<>();
        // allReachable also covers bodies hidden from getAllEntities() (private tick lists,
        // parallel storage, chunk tracker), so a boss parked outside the standard lookup is
        // still swept.
        for (Entity entity : mode == EraseMode.KILL ? level.getAllEntities()
                : com.hmbre.util.EntityResolver.allReachable(level)) {
            if (entity != null && !(entity instanceof Player) && wanted.test(entity)
                    && (mode != EraseMode.KILL || entity instanceof LivingEntity)) {
                targets.add(entity);
            }
        }
        if (mode != EraseMode.KILL) {
            targets.addAll(com.hmbre.network.SeenBodiesPacket.unknownTo(level, by));
        }
        for (Entity entity : targets) {
            try {
                eraseBody(level, entity, by, mode, seen);
            } catch (Throwable ignored) {
                // One bad target must not stop the sweep.
            }
        }
        com.hmbre.event.EventAnchor.busMayGo();
        if (mode == EraseMode.KILL) {
            return;
        }
        if (mode.searches()) {
            com.hmbre.verify.BodilessBosses.hunt(level, origin, by,
                    com.hmbre.network.SeenBodiesPacket.barsWithoutBody(by));
        } else {
            // a bar that no body stands behind is all there is to see of such a boss, and it was in sight
            Set<java.util.UUID> bars = com.hmbre.network.SeenBodiesPacket.barsWithoutBody(by);
            if (bars.isEmpty()) {
                com.hmbre.verify.BodilessBosses.huntKin(level, origin, by, seen);
            } else {
                com.hmbre.verify.BodilessBosses.huntBars(level, origin, by, bars, seen);
            }
        }
        // Controller-only bosses (no vanilla Entity at all, e.g. a plain object) are swept by
        // shape near the player, not by the entity pass.
        try {
            java.util.List<java.util.UUID> killed =
                    com.hmbre.util.StructuralSweep.killControllersNear(origin, 512.0);
            if (!killed.isEmpty()) {
                for (java.util.UUID cid : killed) {
                    com.hmbre.network.EraseNoticePacket notice =
                            new com.hmbre.network.EraseNoticePacket(cid, "");
                    for (net.minecraft.server.level.ServerPlayer sp : level.players()) {
                        com.hmbre.network.ModPackets.CHANNEL.sendTo(notice, sp.connection.connection,
                                net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
