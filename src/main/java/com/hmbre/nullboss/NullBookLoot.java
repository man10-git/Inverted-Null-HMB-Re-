package com.hmbre.nullboss;

import com.hmbre.HmbRe;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraftforge.common.loot.IGlobalLootModifier;
import net.minecraftforge.common.loot.LootModifier;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Null books in generated chests. No list of chests: wherever an enchanted book has just been put
 * into one, a Null book may lie next to it. So they appear in the places, and as often in
 * proportion, as the game (or another mod's structure) has enchanted books at all.
 */
public final class NullBookLoot extends LootModifier {

    private static final DeferredRegister<Codec<? extends IGlobalLootModifier>> MODIFIERS =
            DeferredRegister.create(ForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS, HmbRe.MODID);

    public static final Codec<NullBookLoot> CODEC = RecordCodecBuilder.create(in -> codecStart(in)
            .and(Codec.FLOAT.fieldOf("chance").forGetter(m -> m.chance)).apply(in, NullBookLoot::new));

    private final float chance;

    public NullBookLoot(LootItemCondition[] conditions, float chance) {
        super(conditions);
        this.chance = chance;
    }

    static void register(IEventBus modBus) {
        MODIFIERS.register("null_books", () -> CODEC);
        MODIFIERS.register(modBus);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> loot, LootContext context) {
        if (!context.getQueriedLootTableId().getPath().startsWith("chests/")) {
            return loot;
        }
        int books = 0;
        for (ItemStack stack : loot) {
            if (stack.is(Items.ENCHANTED_BOOK)) {
                books++;
            }
        }
        for (int i = 0; i < books; i++) {
            if (context.getRandom().nextFloat() < this.chance) {
                loot.add(NullEnchantments.randomBook(context.getRandom()));
            }
        }
        return loot;
    }

    @Override
    public Codec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
