package com.hmbre.defense;

import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.RawReflect;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The health was set, and still the player says it has less: something else is counted in. A mod that
 * has the question answered its own way keeps that with the player, among the data the client gets too.
 * Whichever of those makes the answer right again when it is as it was in quiet times stays so; all
 * others are left as they are.
 */
public final class HiddenHealth {

    private static final Field FIRST = first();
    private static final Field DATA = data();

    private final Map<Integer, Object> quiet = new HashMap<>();

    /** What an item of the data had before anybody set it. */
    private static Field first() {
        for (Field f : RawReflect.fields(SynchedEntityData.DataItem.class)) {
            if (f.getType() == Object.class && Modifier.isFinal(f.getModifiers())) {
                RawReflect.open(f);
                return f;
            }
        }
        return null;
    }

    public void remember(Player player) {
        quiet.clear();
        for (SynchedEntityData.DataItem<?> item : items(player)) {
            quiet.put(item.getAccessor().getId(), item.getValue());
        }
    }

    private static List<SynchedEntityData.DataItem<?>> items(Player player) {
        return new ArrayList<>(player.getEntityData().itemsById.values());
    }

    private static boolean right(Player player, float wanted) {
        return player.getHealth() >= wanted;
    }

    /**
     * What keeps the player's data may itself have been turned into something that answers in its own
     * way. Then the player gets a plain one again, with everything that was in it.
     */
    private static void plainData(Player player, float wanted) {
        SynchedEntityData now = player.getEntityData();
        if (now.getClass() == SynchedEntityData.class || DATA == null) {
            return;
        }
        SynchedEntityData plain = new SynchedEntityData(player);
        plain.itemsById.putAll(now.itemsById);
        if (!ContainerRewrite.write(DATA, player, plain) || player.getEntityData() != plain) {
            return;
        }
        player.setHealth(wanted);
    }

    private static Field data() {
        for (Field f : RawReflect.fields(Entity.class)) {
            if (f.getType() == SynchedEntityData.class && !Modifier.isStatic(f.getModifiers())) {
                RawReflect.open(f);
                return f;
            }
        }
        return null;
    }

    /** To be called once the health has been set. */
    public void uncover(Player player, float wanted) {
        if (right(player, wanted)) {
            return;
        }
        plainData(player, wanted);
        if (right(player, wanted)) {
            return;
        }
        for (SynchedEntityData.DataItem<?> item : items(player)) {
            if (!(item.getValue() instanceof Number)) {
                continue;
            }
            for (Object then : new Object[]{quiet.get(item.getAccessor().getId()), firstOf(item)}) {
                Object now = item.getValue();
                float before = player.getHealth();
                if (then == null || then.getClass() != now.getClass() || then.equals(now)) {
                    continue;
                }
                set(player, item, then);
                float after = player.getHealth();
                if (!(after > before) && !(Float.isNaN(before) && !Float.isNaN(after))) {
                    set(player, item, now); // has nothing to do with it
                    continue;
                }
                if (right(player, wanted)) {
                    return;
                }
            }
        }
    }

    private static Object firstOf(SynchedEntityData.DataItem<?> item) {
        try {
            return FIRST == null ? null : FIRST.get(item);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static void set(Player player, SynchedEntityData.DataItem<?> item, Object value) {
        player.getEntityData().set((EntityDataAccessor<Object>) item.getAccessor(), value, true);
    }
}
