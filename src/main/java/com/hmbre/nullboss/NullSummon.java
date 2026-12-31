package com.hmbre.nullboss;

import com.hmbre.event.EventAnchor;
import com.hmbre.nullworld.NullWorld;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.eventbus.api.EventPriority;

import java.util.ArrayList;
import java.util.List;

/** Any item with the right name, thrown down by a player, calls the Null to where it comes to rest. */
public final class NullSummon {

    public static final String NAME = "'; SUMMON NULL; --";

    /** It need not reach any ground: water and the void do as well. */
    private static final int LONGEST_FALL = 60;

    /** What is thrown starts at an age of zero, the picture shortly before its end. */
    private static final int FRESH = 1000;

    /** Server thread only. */
    private static final long THROWN_AT =
            com.hmbre.agent.Vault.Cell.<List<ItemEntity>>lay(new ArrayList<>());

    private static com.hmbre.agent.Vault.Cell<List<ItemEntity>> THROWN() {
        return new com.hmbre.agent.Vault.Cell<>(THROWN_AT);
    }

    private static List<ItemEntity> thrown() {
        return THROWN().get();
    }

    private NullSummon() {}

    public static void install() {
        EventAnchor.anchor(ItemTossEvent.class, EventPriority.LOWEST, event -> {
            if (event.getEntity().level() instanceof ServerLevel level && !NullWorld.isNullWorld(level)
                    && isCall(event.getEntity().getItem())) {
                thrown().add(event.getEntity());
            }
        });
        EventAnchor.anchor(TickEvent.ServerTickEvent.class, EventPriority.NORMAL, event -> {
            if (event.phase == TickEvent.Phase.END && !thrown().isEmpty()) {
                thrown().removeIf(NullSummon::landed);
            }
        });
    }

    public static boolean isCall(ItemStack stack) {
        return stack.hasCustomHoverName() && stack.getHoverName().getString().trim().equals(NAME);
    }

    /** @return true when it is done with */
    private static boolean landed(ItemEntity it) {
        if (it.isRemoved() || !isCall(it.getItem()) || it.getAge() > FRESH) {
            return true; // picked up again, burnt, or only the picture that /give shows
        }
        if (!it.onGround() && it.tickCount < LONGEST_FALL) {
            return false;
        }
        ServerLevel level = (ServerLevel) it.level();
        if (NullBoss.INVERTED_NULL.get().spawn(level, it.blockPosition(), MobSpawnType.MOB_SUMMONED) != null) {
            ItemStack rest = it.getItem().copy();
            rest.shrink(1);
            if (rest.isEmpty()) {
                it.discard();
            } else {
                it.setItem(rest);
            }
        }
        return true;
    }

    public static void clear() {
        thrown().clear();
    }
}
