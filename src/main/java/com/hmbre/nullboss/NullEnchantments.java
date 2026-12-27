package com.hmbre.nullboss;

import com.hmbre.HmbRe;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentCategory;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * The two enchantments that interact with the Inverted Null.
 * <ul>
 *   <li><b>Bane of Null</b> (weapons): the only thing the Null accepts damage from. Every hit
 *       strips integrity triangles according to the weapon's own attack damage and the level
 *       ({@link #stripPerDamage}).</li>
 *   <li><b>Null Protection</b> (armour): makes a fight of what is a death sentence without it
 *       ({@link NullWrath}).</li>
 * </ul>
 */
public final class NullEnchantments {

    public static final DeferredRegister<Enchantment> ENCHANTMENTS =
            DeferredRegister.create(ForgeRegistries.ENCHANTMENTS, HmbRe.MODID);

    private static final EquipmentSlot[] ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    public static final RegistryObject<Enchantment> BANE_OF_NULL = ENCHANTMENTS.register("bane_of_null",
            () -> new Enchantment(Enchantment.Rarity.VERY_RARE, EnchantmentCategory.WEAPON,
                    new EquipmentSlot[]{EquipmentSlot.MAINHAND}) {
                @Override
                public int getMaxLevel() {
                    return 5;
                }

                @Override
                public int getMinCost(int level) {
                    return 10 + (level - 1) * 9;
                }

                @Override
                public int getMaxCost(int level) {
                    return getMinCost(level) + 25;
                }
            });

    public static final RegistryObject<Enchantment> NULL_PROTECTION = ENCHANTMENTS.register("null_protection",
            () -> new Enchantment(Enchantment.Rarity.VERY_RARE, EnchantmentCategory.ARMOR, ARMOR) {
                @Override
                public int getMaxLevel() {
                    return 4;
                }

                @Override
                public int getMinCost(int level) {
                    return 8 + (level - 1) * 10;
                }

                @Override
                public int getMaxCost(int level) {
                    return getMinCost(level) + 20;
                }
            });

    public static void register(IEventBus modBus) {
        ENCHANTMENTS.register(modBus);
        NullBookLoot.register(modBus);
        MinecraftForge.EVENT_BUS.register(NullEnchantments.class);
    }

    public static ItemStack book(Enchantment type, int level) {
        return net.minecraft.world.item.EnchantedBookItem.createForEnchantment(
                new net.minecraft.world.item.enchantment.EnchantmentInstance(type, level));
    }

    /** Bane of Null level of the attacker's main-hand weapon (0 when none). */
    public static int baneLevel(LivingEntity attacker) {
        return attacker == null ? 0 : attacker.getMainHandItem().getEnchantmentLevel(BANE_OF_NULL.get());
    }

    /**
     * Integrity triangles (of {@link InvertedNullEntity#TRIANGLES}) one point of weapon damage
     * strips. With a fully charged diamond sword level 1 takes one triangle in two hits, and the bar
     * takes about 480, 171, 86, 57 or 43 hits.
     */
    public static float stripPerDamage(int level) {
        return switch (level) {
            case 1 -> 0.0715F;
            case 2 -> 0.2F;
            case 3 -> 0.4F;
            case 4 -> 0.6F;
            default -> level <= 0 ? 0.0F : 0.8F + (level - 5) * 0.2F;
        };
    }

    /** Attack damage of the attacker with its main-hand weapon, before enchantments and cooldown. */
    public static double weaponDamage(LivingEntity attacker) {
        double base = attacker.getAttributeBaseValue(Attributes.ATTACK_DAMAGE);
        ItemStack w = attacker.getMainHandItem();
        double add = 0.0D;
        double mul = 0.0D;
        for (AttributeModifier m : w.getAttributeModifiers(EquipmentSlot.MAINHAND).get(Attributes.ATTACK_DAMAGE)) {
            switch (m.getOperation()) {
                case ADDITION -> add += m.getAmount();
                default -> mul += m.getAmount();
            }
        }
        return Math.max(1.0D, (base + add) * (1.0D + mul));
    }

    /** Levels of Null Protection on all armour pieces together ({@link NullWrath} decides what they do). */
    public static int protection(LivingEntity victim) {
        int total = 0;
        for (EquipmentSlot s : ARMOR) {
            total += victim.getItemBySlot(s).getEnchantmentLevel(NULL_PROTECTION.get());
        }
        return total;
    }

    // ---- where the books come from -----------------------------------------------------------
    // The game already picks among all enchantments wherever it makes a random book, but one of
    // forty is as good as never. What follows comes on top of that.

    /** Mostly low levels: the high ones are put together on an anvil. */
    public static ItemStack randomBook(net.minecraft.util.RandomSource random) {
        Enchantment type = random.nextFloat() < 0.6F ? NULL_PROTECTION.get() : BANE_OF_NULL.get();
        int level = 1;
        while (level < type.getMaxLevel() && random.nextFloat() < 0.45F) {
            level++;
        }
        return book(type, level);
    }

    /** A librarian offers them on the same levels, and at the same prices, as any other book. */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void addTrades(net.minecraftforge.event.village.VillagerTradesEvent event) {
        if (event.getType() != net.minecraft.world.entity.npc.VillagerProfession.LIBRARIAN) {
            return;
        }
        int[] xp = {1, 5, 10, 15};
        for (int step = 1; step <= xp.length; step++) {
            int gain = xp[step - 1];
            event.getTrades().get(step).add((villager, random) -> {
                ItemStack book = randomBook(random);
                int level = net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantments(book)
                        .values().iterator().next();
                int price = 2 + random.nextInt(5 + level * 10) + 3 * level;
                return new net.minecraft.world.item.trading.MerchantOffer(
                        new ItemStack(net.minecraft.world.item.Items.EMERALD, Math.min(64, price)),
                        new ItemStack(net.minecraft.world.item.Items.BOOK), book, 12, gain, 0.2F);
            });
        }
    }

    private NullEnchantments() {}
}
