package com.hmbre.nullworld;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/** Persistent state of the Null world sectors. */
public final class NullWorldData extends SavedData {
    private static final String NAME = "hmbre_null_world";

    /** Sectors whose relics were placed. */
    final LongSet spawned = new LongOpenHashSet();
    /** Sectors whose relics were taken: their return rift is open. */
    final LongSet opened = new LongOpenHashSet();
    /** Guaranteed sectors placed near arrival points. */
    final LongSet bonus = new LongOpenHashSet();
    /** Roads through the Null world (one per arrival point). */
    final java.util.List<NullRun> runs = new java.util.ArrayList<>();

    /** Nulls that are to leave: {@code dim} and {@code pos} of the origin, {@code time} it was decided. */
    private final java.util.List<CompoundTag> letGo = new java.util.ArrayList<>();
    private static final int LET_GO_MOST = 64;

    void letGo(String dim, net.minecraft.core.BlockPos origin, long time) {
        CompoundTag t = new CompoundTag();
        t.putString("dim", dim);
        t.putLong("pos", origin.asLong());
        t.putLong("time", time);
        this.letGo.add(t);
        if (this.letGo.size() > LET_GO_MOST) {
            this.letGo.remove(0);
        }
        setDirty();
    }

    /** Whether the Null that has come up at this place is one of them; one that came later is not. */
    public boolean takeLetGo(String dim, net.minecraft.core.BlockPos origin, long born) {
        boolean due = this.letGo.removeIf(t -> t.getLong("pos") == origin.asLong() && t.getString("dim").equals(dim)
                && t.getLong("time") >= born);
        if (due) {
            setDirty();
        }
        return due;
    }

    private java.lang.ref.WeakReference<ServerLevel> of = new java.lang.ref.WeakReference<>(null);
    private static final long MEMORY_AT = com.hmbre.verify.Shelf.lay();

    private static com.hmbre.verify.Shelf<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, NullWorldData> memory() {
        return new com.hmbre.verify.Shelf<>(MEMORY_AT);
    }

    NullRun runByStart(long startId) {
        for (NullRun r : this.runs) {
            if (r.startId() == startId) {
                return r;
            }
        }
        return null;
    }

    public static NullWorldData get(ServerLevel level) {
        // taken out of the storage it would be read again as it was when the world was last saved
        NullWorldData known = memory().get(level.dimension());
        if (known != null && known.of.get() == level) {
            if (level.getDataStorage().get(NullWorldData::load, NAME) != known) {
                level.getDataStorage().set(NAME, known);
                known.setDirty();
            }
            return known;
        }
        NullWorldData d = level.getDataStorage().computeIfAbsent(NullWorldData::load, NullWorldData::new, NAME);
        d.of = new java.lang.ref.WeakReference<>(level);
        memory().put(level.dimension(), d);
        return d;
    }

    private static NullWorldData load(CompoundTag tag) {
        NullWorldData d = new NullWorldData();
        for (long v : tag.getLongArray("spawned")) {
            d.spawned.add(v);
        }
        for (long v : tag.getLongArray("opened")) {
            d.opened.add(v);
        }
        for (long v : tag.getLongArray("bonus")) {
            d.bonus.add(v);
        }
        for (net.minecraft.nbt.Tag t : tag.getList("runs", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            d.runs.add(NullRun.load((CompoundTag) t));
        }
        for (net.minecraft.nbt.Tag t : tag.getList("letGo", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            d.letGo.add((CompoundTag) t);
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putLongArray("spawned", spawned.toLongArray());
        tag.putLongArray("opened", opened.toLongArray());
        tag.putLongArray("bonus", bonus.toLongArray());
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (NullRun r : this.runs) {
            list.add(r.save());
        }
        tag.put("runs", list);
        net.minecraft.nbt.ListTag gone = new net.minecraft.nbt.ListTag();
        gone.addAll(this.letGo);
        tag.put("letGo", gone);
        return tag;
    }
}
