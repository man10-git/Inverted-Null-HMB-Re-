package com.hmbre.nullboss;

import com.hmbre.HmbRe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraftforge.common.ForgeSpawnEggItem;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Registration for the Inverted Null boss (entity type, spawn egg, attributes).
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class NullBoss {

    public static final ResourceLocation SKIN =
            new ResourceLocation(HmbRe.MODID, "textures/entity/null/inverted_null.png");
    public static final ResourceLocation FONT = new ResourceLocation(HmbRe.MODID, "udevgothic");

    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, HmbRe.MODID);
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, HmbRe.MODID);

    public static final RegistryObject<EntityType<InvertedNullEntity>> INVERTED_NULL =
            ENTITIES.register("inverted_null", () -> EntityType.Builder
                    .of(InvertedNullEntity::new, MobCategory.MONSTER)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(InvertedNullEntity.TRACKING)
                    .updateInterval(1)
                    .fireImmune()
                    .build(HmbRe.MODID + ":inverted_null"));

    /** Debug variant: fights at full strength at once, ends only through OVERRIDE. */
    public static final RegistryObject<EntityType<DebugNullEntity>> DEBUG_NULL =
            ENTITIES.register("debug_null", () -> EntityType.Builder
                    .<DebugNullEntity>of(DebugNullEntity::new, MobCategory.MONSTER)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(InvertedNullEntity.TRACKING)
                    .updateInterval(1)
                    .fireImmune()
                    .build(HmbRe.MODID + ":debug_null"));

    public static final RegistryObject<Item> DEBUG_NULL_EGG =
            ITEMS.register("debug_null_spawn_egg", () -> new ForgeSpawnEggItem(
                    DEBUG_NULL, 0x0A0A0E, 0x8A3FA0, new Item.Properties()) {
                @Override
                public void appendHoverText(net.minecraft.world.item.ItemStack stack,
                        @org.jetbrains.annotations.Nullable net.minecraft.world.level.Level level,
                        java.util.List<net.minecraft.network.chat.Component> tips, net.minecraft.world.item.TooltipFlag flag) {
                    tips.add(net.minecraft.network.chat.Component.translatable("item.hmbre.debug_null_spawn_egg.desc")
                            .withStyle(net.minecraft.ChatFormatting.GRAY));
                }
            });

    public static final RegistryObject<Item> INVERTED_NULL_EGG =
            ITEMS.register("inverted_null_spawn_egg", () -> new ForgeSpawnEggItem(
                    INVERTED_NULL, 0xF2F4F8, 0x1A2A3A, new Item.Properties()) {
                @Override
                public net.minecraft.network.chat.Component getName(net.minecraft.world.item.ItemStack stack) {
                    return super.getName(stack).copy().withStyle(st -> st.withFont(NullBoss.FONT));
                }

                @Override
                public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.extensions.common.IClientItemExtensions> consumer) {
                    consumer.accept(com.hmbre.client.item.HaloItemRenderer.EXTENSIONS);
                }
            });

    public static final RegistryObject<Item> NULL_HALO =
            ITEMS.register("null_halo", () -> new NullHaloItem(new Item.Properties().stacksTo(1)
                    .rarity(net.minecraft.world.item.Rarity.EPIC).fireResistant()));

    /** Everything is registered: what makes a Null is noted down where nobody can delete it. */
    public static void remember() {
        com.hmbre.verify.Kinds.remember(INVERTED_NULL.get());
        com.hmbre.verify.Kinds.remember(DEBUG_NULL.get());
    }

    public static void register(IEventBus modBus) {
        ENTITIES.register(modBus);
        ITEMS.register(modBus);
    }

    @SubscribeEvent
    public static void onAttributes(EntityAttributeCreationEvent event) {
        event.put(INVERTED_NULL.get(), InvertedNullEntity.createAttributes().build());
        event.put(DEBUG_NULL.get(), InvertedNullEntity.createAttributes().build());
    }

    private NullBoss() {}
}
