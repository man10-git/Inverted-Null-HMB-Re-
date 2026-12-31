package com.hmbre.verify;

import com.hmbre.agent.Vault;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Bosses of this world that were ended although their own mod still has them in its save files.
 * Those files are not touched; when the mod brings one of these individuals back, it is ended again.
 * The list is HMB's own file: without HMB it has no effect.
 *
 * <p>Save data is open to everybody. A boss that goes through that of all mods and strikes out whom it
 * has erased, or puts the files of the whole world back to an earlier day, would make HMB forget what
 * is ended, and the next start of the world would bring it back. So the list itself is in the
 * {@link Vault}; what is filed with the world is only how it gets on the disk, and is written anew
 * whenever it has been exchanged.</p>
 */
public final class EndedCores extends SavedData {

    private static final String NAME = "hmbre_ended_cores";
    private static final int MAX = 512;

    /** The list of the world that is running. */
    private static final class Held {
        final WeakReference<MinecraftServer> server;
        /** With the class of the body they had, which leads to their mod. */
        final Map<UUID, String> ids = new LinkedHashMap<>();
        /** Bodies of mods that had to be cut off from the game; see {@link Seams}. */
        final java.util.Set<String> kinds = new java.util.LinkedHashSet<>();

        Held(MinecraftServer server) {
            this.server = new WeakReference<>(server);
        }
    }

    private static final long DRAWER = Vault.put(Boolean.FALSE);

    /** What the file said, until it is taken over. */
    private Map<UUID, String> read = new LinkedHashMap<>();
    private final java.util.Set<String> readKinds = new java.util.LinkedHashSet<>();
    /** Whether this one is known to say the same as the list. */
    private boolean joined;

    private static Map<UUID, String> held(MinecraftServer server) {
        if (Vault.get(DRAWER) instanceof Held h && h.server.get() == server) {
            return h.ids;
        }
        Held fresh = new Held(server);
        Vault.set(DRAWER, fresh);
        return fresh.ids;
    }

    private static java.util.Set<String> heldKinds() {
        return Vault.get(DRAWER) instanceof Held h ? h.kinds : java.util.Set.of();
    }

    private static Map<UUID, String> held() {
        return Vault.get(DRAWER) instanceof Held h ? h.ids : Map.of();
    }

    public static EndedCores of(MinecraftServer server) {
        EndedCores out = server.overworld().getDataStorage().computeIfAbsent(EndedCores::load, EndedCores::new, NAME);
        Map<UUID, String> ids = held(server);
        if (!out.joined) { // just read, or a new one in the place of ours
            boolean less = !ids.isEmpty();
            if (out.read != null) {
                out.read.forEach(ids::putIfAbsent);
            }
            out.read = null;
            less |= !heldKinds().isEmpty();
            heldKinds().addAll(out.readKinds);
            out.joined = true;
            if (less) {
                out.setDirty();
            }
        }
        return out;
    }

    private static EndedCores load(CompoundTag tag) {
        EndedCores out = new EndedCores();
        ListTag bodies = tag.getList("bodies", Tag.TAG_STRING);
        for (Tag t : tag.getList("ids", Tag.TAG_INT_ARRAY)) {
            out.read.put(NbtUtils.loadUUID(t), bodies.getString(out.read.size()));
        }
        for (Tag t : tag.getList("kinds", Tag.TAG_STRING)) {
            out.readKinds.add(t.getAsString());
        }
        return out;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        ListTag bodies = new ListTag();
        held().forEach((id, body) -> {
            list.add(NbtUtils.createUUID(id));
            bodies.add(net.minecraft.nbt.StringTag.valueOf(body));
        });
        tag.put("ids", list);
        tag.put("bodies", bodies);
        ListTag kinds = new ListTag();
        heldKinds().forEach(k -> kinds.add(net.minecraft.nbt.StringTag.valueOf(k)));
        tag.put("kinds", kinds);
        return tag;
    }

    public boolean contains(UUID id) {
        return held().containsKey(id);
    }

    public java.util.Set<String> kinds() {
        return java.util.Set.copyOf(heldKinds());
    }

    public void addKind(String body) {
        if (heldKinds().add(body)) {
            setDirty();
        }
    }

    public Map<UUID, String> all() {
        return held();
    }

    public void add(UUID id, String body) {
        Map<UUID, String> ids = held();
        if (!body.equals(ids.put(id, body))) {
            while (ids.size() > MAX) {
                ids.remove(ids.keySet().iterator().next());
            }
            setDirty();
        }
    }

    public void clear() {
        Map<UUID, String> ids = held();
        if (!ids.isEmpty() || !heldKinds().isEmpty()) {
            ids.clear();
            heldKinds().clear();
            setDirty();
        }
    }
}
