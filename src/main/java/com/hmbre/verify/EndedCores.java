package com.hmbre.verify;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Bosses of this world that were ended although their own mod still has them in its save files.
 * Those files are not touched; when the mod brings one of these individuals back, it is ended again.
 * The list is HMB's own file: without HMB it has no effect.
 */
public final class EndedCores extends SavedData {

    private static final String NAME = "hmbre_ended_cores";
    private static final int MAX = 512;

    /** With the class of the body they had, which leads to their mod. */
    private final Map<UUID, String> ids = new LinkedHashMap<>();

    public static EndedCores of(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(EndedCores::load, EndedCores::new, NAME);
    }

    private static EndedCores load(CompoundTag tag) {
        EndedCores out = new EndedCores();
        ListTag bodies = tag.getList("bodies", Tag.TAG_STRING);
        for (Tag t : tag.getList("ids", Tag.TAG_INT_ARRAY)) {
            out.ids.put(NbtUtils.loadUUID(t), bodies.getString(out.ids.size()));
        }
        return out;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        ListTag bodies = new ListTag();
        ids.forEach((id, body) -> {
            list.add(NbtUtils.createUUID(id));
            bodies.add(net.minecraft.nbt.StringTag.valueOf(body));
        });
        tag.put("ids", list);
        tag.put("bodies", bodies);
        return tag;
    }

    public boolean contains(UUID id) {
        return ids.containsKey(id);
    }

    public Map<UUID, String> all() {
        return ids;
    }

    public void add(UUID id, String body) {
        if (!body.equals(ids.put(id, body))) {
            while (ids.size() > MAX) {
                ids.remove(ids.keySet().iterator().next());
            }
            setDirty();
        }
    }

    public void clear() {
        if (!ids.isEmpty()) {
            ids.clear();
            setDirty();
        }
    }
}
