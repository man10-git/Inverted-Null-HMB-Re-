package com.hmbre.defense;

import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.RawReflect;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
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
import java.util.Set;

/**
 * The health was set, and still the player says it has less: something else is counted in. A mod that
 * has the question answered its own way keeps that with the player, among the data the client gets too.
 * Whichever of those makes the answer right again when it is as it was in quiet times stays so; all
 * others are left as they are. The same goes for the notes that are saved with the player: there a mod
 * may refuse to have its own changed, so they are changed where they lie.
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
        notes = player.getPersistentData().copy();
    }

    /** What was saved with the player in quiet times. */
    private CompoundTag notes = new CompoundTag();
    private static final int MOST_NOTES = 256;
    private static final int DEEP = 6;

    /** A number that is not what it was, and where it lies. */
    private record Note(Map<String, Tag> in, String key, Tag now, Tag then) {
        void quiet() {
            put(then);
        }

        void put(Tag value) {
            if (value == null) {
                in.remove(key);
            } else {
                in.put(key, value);
            }
        }
    }

    /** The map itself: the ways to it may be watched by the mod whose note it is. */
    @SuppressWarnings("unchecked")
    private static Map<String, Tag> inside(CompoundTag tag) {
        for (Field f : RawReflect.fields(CompoundTag.class)) {
            try {
                if (!Modifier.isStatic(f.getModifiers()) && f.get(tag) instanceof Map<?, ?> map) {
                    return (Map<String, Tag>) map;
                }
            } catch (Throwable ignored) {
                // then it cannot be told
            }
        }
        return Map.of();
    }

    private static void changed(CompoundTag now, CompoundTag then, List<Note> out, int depth) {
        Map<String, Tag> in = inside(now);
        Map<String, Tag> was = then == null ? Map.of() : inside(then);
        for (Map.Entry<String, Tag> e : new ArrayList<>(in.entrySet())) {
            Tag before = was.get(e.getKey());
            if (e.getValue() instanceof CompoundTag deeper) {
                if (depth < DEEP) {
                    changed(deeper, before instanceof CompoundTag c ? c : null, out, depth + 1);
                }
            } else if (e.getValue() instanceof NumericTag && !e.getValue().equals(before) && out.size() < MOST_NOTES) {
                out.add(new Note(in, e.getKey(), e.getValue(), before));
            }
        }
    }

    /** All new numbers away at once, for more than one may weigh on it; the innocent ones come back. */
    private void quietNotes(Player player, float wanted) {
        List<Note> all = new ArrayList<>();
        changed(player.getPersistentData(), notes, all, 0);
        if (all.isEmpty()) {
            return;
        }
        float before = player.getHealth();
        all.forEach(Note::quiet);
        player.setHealth(wanted);
        float free = player.getHealth();
        if (!(free > before) && !(Float.isNaN(before) && !Float.isNaN(free))) {
            all.forEach(n -> n.put(n.now));
            return;
        }
        for (Note n : all) {
            n.put(n.now);
            if (player.getHealth() >= free) {
                continue;
            }
            n.quiet();
            player.setHealth(wanted);
            if (TOLD_NOTES.add(n.key)) {
            }
        }
    }

    private static final Set<String> TOLD_NOTES = java.util.concurrent.ConcurrentHashMap.newKeySet();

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
        quietNotes(player, wanted);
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
