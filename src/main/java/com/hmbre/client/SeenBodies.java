package com.hmbre.client;

import com.hmbre.network.ModPackets;
import com.hmbre.network.SeenBodiesPacket;
import com.hmbre.verify.Leftovers;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.TransientEntitySectionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Tells the server which bodies are to be seen, for those it does not know of. */
public final class SeenBodies {

    private SeenBodies() {}

    /** Erased on the server: a body still shown here is only a picture of it. */
    public static void drop(java.util.UUID id) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        IN_SECTIONS().get().put(id, Leftovers.WATCH_TICKS);
        for (Entity e : new ArrayList<>(bodies(mc))) {
            if (e.getUUID().equals(id) && !(e instanceof Player)) {
                mc.level.removeEntity(e.getId(), Entity.RemovalReason.DISCARDED);
                if (bodies(mc).contains(e)) {
                    HmbClientTick.purgeOneClient(mc, e, new ArrayList<>());
                }
                if (bodies(mc).contains(e)) { // its mod shows it from a record of its own
                    com.hmbre.verify.BodyRecords.release(e);
                    HmbClientTick.purgeOneClient(mc, e, new ArrayList<>());
                    STUBBORN().get().putIfAbsent(id, WATCH_TICKS);
                }
            }
        }
    }

    /** Ended on the server: this side's copy of it, which has no id to be asked for by. */
    public static void nameless(String type, net.minecraft.world.phys.Vec3 at) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            com.hmbre.verify.CoreEraser.endNamelessOnClient(mc.level, type, at);
        }
    }

    private static final com.hmbre.util.StructuralSweep.UuidPurge NOTES = new com.hmbre.util.StructuralSweep.UuidPurge();
    /** What a tick may spend on the notes; all of them at once would be a visible halt. */
    private static final long NOTES_NANOS = 3_000_000L;

    /** Erased on the server: what mods have noted under its id on this side goes in the next ticks. */
    public static void forget(UUID id) {
        NOTES.add(id);
    }

    private static final int WATCH_TICKS = 100;
    /** Pictures that did not go at once, and how long they are still looked for. Client thread. */
    private static final long STUBBORN_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<UUID, Integer>>lay(new java.util.HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<UUID, Integer>> STUBBORN() {
        return new com.hmbre.agent.Vault.Cell<>(STUBBORN_AT);
    }

    /** Every client tick: a thread of its mod may have been about to put it back. */
    static void tick(Minecraft mc) {
        clearSections(mc);
        askForMore(mc);
        tellNull(mc);
        if (mc.level == null) {
            NOTES.clear();
        } else {
            NOTES.step(NOTES_NANOS);
        }
        if (STUBBORN().get().isEmpty()) {
            return;
        }
        if (mc.level == null) {
            STUBBORN().get().clear();
            return;
        }
        for (UUID id : new ArrayList<>(STUBBORN().get().keySet())) {
            drop(id);
        }
        STUBBORN().get().values().removeIf(left -> left <= 1);
        STUBBORN().get().replaceAll((id, left) -> left - 1);
    }

    /** Kinds of which one was erased, and how long the others are asked for. Client thread. */
    private static final long KINDS_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<String, Integer>>lay(new java.util.HashMap<String, Integer>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<String, Integer>> KINDS() {
        return new com.hmbre.agent.Vault.Cell<>(KINDS_AT);
    }

    private static final int ASK_EVERY = 20;

    /** The others of its kind go with it, and the word of that may have been kept from this side. */
    public static void lookForMore(String kind) {
        if (!kind.isEmpty() && !kind.startsWith("net.minecraft.")) {
            KINDS().get().put(kind, WATCH_TICKS);
        }
    }

    private static void askForMore(Minecraft mc) {
        if (KINDS().get().isEmpty()) {
            return;
        }
        if (mc.level == null || mc.getConnection() == null) {
            KINDS().get().clear();
            return;
        }
        List<UUID> ids = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            Integer left = KINDS().get().get(e.getClass().getName());
            if (left != null && left % ASK_EVERY == 1 && !(e instanceof Player)
                    && ids.size() < com.hmbre.network.StillTherePacket.MOST) {
                ids.add(e.getUUID());
            }
        }
        KINDS().get().values().removeIf(left -> left <= 1);
        KINDS().get().replaceAll((kind, left) -> left - 1);
        if (!ids.isEmpty()) {
            ModPackets.CHANNEL.sendToServer(new com.hmbre.network.StillTherePacket(ids));
        }
    }

    /** Erased ones that may still be in a section, where they would catch every click. Client thread. */
    private static final long IN_SECTIONS_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<UUID, Integer>>lay(new java.util.HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<UUID, Integer>> IN_SECTIONS() {
        return new com.hmbre.agent.Vault.Cell<>(IN_SECTIONS_AT);
    }

    private static void clearSections(Minecraft mc) {
        if (IN_SECTIONS().get().isEmpty()) {
            return;
        }
        if (mc.level == null) {
            IN_SECTIONS().get().clear();
            return;
        }
        java.util.Set<UUID> due = Leftovers.due(IN_SECTIONS().get());
        if (due.isEmpty()) {
            return;
        }
        for (var f : com.hmbre.util.RawReflect.fields(net.minecraft.client.multiplayer.ClientLevel.class)) {
            if (f.getType() != TransientEntitySectionManager.class) {
                continue;
            }
            for (var g : com.hmbre.util.RawReflect.fields(TransientEntitySectionManager.class)) {
                try {
                    if (g.getType() == EntitySectionStorage.class
                            && g.get(f.get(mc.level)) instanceof EntitySectionStorage<?> sections) {
                        java.util.Set<UUID> shown = new java.util.HashSet<>();
                        bodies(mc).forEach(e -> shown.add(e.getUUID()));
                        Leftovers.clear(sections, due, shown::contains);
                    }
                } catch (Throwable ignored) {
                    // looked at again in a few ticks
                }
            }
        }
    }

    private static List<Entity> bodies(Minecraft mc) {
        List<Entity> out = new ArrayList<>();
        mc.level.entitiesForRendering().forEach(out::add);
        return out;
    }

    public static void tell() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.getConnection() == null) {
            return;
        }
        List<UUID> ids = new ArrayList<>();
        java.util.Set<net.minecraft.resources.ResourceLocation> kinds = new java.util.HashSet<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            // the game's own kinds are never kept from the server
            if (!(e instanceof Player) && !e.getClass().getName().startsWith("net.minecraft.world.entity.")
                    && !e.getClass().getName().startsWith("com.hmbre.") && ids.size() < 256) {
                ids.add(e.getUUID());
                kinds.add(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()));
            }
        }
        List<UUID> bars = bars(mc);
        if (!ids.isEmpty() || !bars.isEmpty()) {
            ModPackets.CHANNEL.sendToServer(new SeenBodiesPacket(ids, bars, new ArrayList<>(kinds), false));
        }
    }

    private static final int NULL_EVERY = 40;

    /** A Null near here goes for bosses without a body as well; their bar is all there is of them. */
    private static void tellNull(Minecraft mc) {
        if (mc.level == null || mc.getConnection() == null || mc.level.getGameTime() % NULL_EVERY != 0L
                || com.hmbre.nullboss.client.NullFx.nearestNull() == null) {
            return;
        }
        List<UUID> bars = bars(mc);
        if (!bars.isEmpty()) { // the server knows which of them has a body
            ModPackets.CHANNEL.sendToServer(new SeenBodiesPacket(List.of(), bars, List.of(), true));
        }
    }

    private static List<UUID> bars(Minecraft mc) {
        List<UUID> out = new ArrayList<>();
        var overlay = mc.gui.getBossOverlay();
        for (var f : com.hmbre.util.RawReflect.fields(net.minecraft.client.gui.components.BossHealthOverlay.class)) {
            try {
                if (java.util.Map.class.isAssignableFrom(f.getType()) && f.get(overlay) instanceof java.util.Map<?, ?> m) {
                    m.keySet().forEach(id -> out.add((UUID) id));
                }
            } catch (Throwable ignored) {
                // then the bars are not known
            }
        }
        return out;
    }
}
