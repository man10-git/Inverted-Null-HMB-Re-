package com.hmbre.verify;

import com.hmbre.agent.BodyGuard;
import com.hmbre.event.EventAnchor;
import com.hmbre.util.EntityResolver;
import com.hmbre.util.GuardedMaps;
import com.hmbre.util.LevelAccess;
import com.hmbre.util.OwnerClasses;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The thorough mode of the OVERRIDE sword: for a body that its own mod keeps alive.
 *
 * <p>Such a mod guards the body and the containers it is in, and answers a removal by putting in a
 * new copy. Neither is fought here. The two things used belong to the game:</p>
 * <ol>
 *   <li><b>The door.</b> A level takes in no entity whose UUID it already knows. Every new body of an
 *       erased class finds its UUID taken, however it is added, so no copy gets in.</li>
 *   <li><b>The lookup.</b> The level stops finding the body by its id. A mod that replaces lost bodies
 *       now ends this one itself, along its own unguarded way, and its copy stands before a closed
 *       door.</li>
 * </ol>
 * <p>A body that is still there after that is taken out of every structure of the level. The classes
 * of its mod are searched for further references once, at the click.</p>
 *
 * <p>Everything is held in memory: no file, setting or save of any mod is touched, and the ban ends
 * with the game.</p>
 */
public final class DeepErase {

    /** Time a mod gets to end the body by itself. */
    private static final int YIELD_TICKS = 30;
    /** Nothing of the class seen for this long: done. */
    private static final int CLEAR_TICKS = 40;
    private static final int LIMIT_TICKS = 400;
    private static final int PATROL_TICKS = 20;

    private static final class Job {
        final Class<?> type;
        final UUID by;
        final Set<Entity> bodies = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int age;
        int present;
        int clear;
        /** What the player calls it: class names may be scrambled. */
        Component name;

        Job(Class<?> type, UUID by) {
            this.type = type;
            this.by = by;
        }
    }

    private record Taken(ServerLevel level, UUID id, long until) {}

    private static final long BANNED_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<String>> BANNED() {
        return new com.hmbre.agent.Vault.Cell<>(BANNED_AT);
    }

    /** Server thread only. */
    private static final long JOBS_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Job>>lay(new LinkedHashMap<String, Job>());

    private static com.hmbre.agent.Vault.Cell<Map<String, Job>> JOBS() {
        return new com.hmbre.agent.Vault.Cell<>(JOBS_AT);
    }

    private static final long TAKEN_AT =
            com.hmbre.agent.Vault.Cell.<List<Taken>>lay(new ArrayList<Taken>());

    private static com.hmbre.agent.Vault.Cell<List<Taken>> TAKEN() {
        return new com.hmbre.agent.Vault.Cell<>(TAKEN_AT);
    }

    private static final long REFUSED_AT =
            com.hmbre.agent.Vault.Cell.<List<Entity>>lay(new ArrayList<Entity>());

    private static com.hmbre.agent.Vault.Cell<List<Entity>> REFUSED() {
        return new com.hmbre.agent.Vault.Cell<>(REFUSED_AT);
    }

    private static long ticks;
    private static volatile Class<?>[] searched;

    private DeepErase() {}

    /** Classes to search while a deep erase is running, null otherwise. */
    public static Class<?>[] searchedClasses() {
        return searched;
    }

    /** Some mods define the same body again and again as a hidden class; the ban is on all of them. */
    private static String key(Entity e) {
        return OwnerClasses.plainName(e.getClass());
    }

    private static boolean eligible(Entity e) {
        if (e == null || e instanceof Player) {
            return false;
        }
        String n = e.getClass().getName();
        return !n.startsWith("com.hmbre.") && !n.startsWith("net.minecraft.world.entity.");
    }

    /** A targeted erase that searches the owning mod and does not let go of the class afterwards. */
    public static void erase(ServerLevel level, Entity target, String via, ServerPlayer by) {
        if (com.hmbre.verify.GenericSparringMob.spared(target)) {
            return;
        }
        if (!eligible(target)) {
            GenericOps.eraseTargeted(level, target, via);
            return;
        }
        noteErased(target);
        String name = key(target);
        long t0 = System.nanoTime();
        BANNED().get().add(name);
        Class<?>[] owner = OwnerClasses.of(target.getClass());
        searched = owner;
        try {
            GenericOps.eraseTargeted(level, target, via);
        } finally {
            searched = null;
        }
        Job job = new Job(target.getClass(), by == null ? null : by.getUUID());
        job.bodies.add(target);
        job.name = target.getName();
        JOBS().get().put(name, job);
    }

    /** The same, and from now on whoever puts in another one of its kind is gone after. */
    public static void eraseFull(ServerLevel level, Entity target, String via, ServerPlayer by) {
        if (com.hmbre.verify.GenericSparringMob.spared(target)) {
            return;
        }
        if (eligible(target)) {
            Revivers.after(level, target);
            stopDrivers(target.getClass());
        }
        erase(level, target, via, by);
    }

    /** From now on nothing its mod does with a body of this kind has an effect, except to end it. */
    private static void stopDrivers(Class<?> type) {
        BodyGuard.stopDrivers(type.getName());
        agent("stopDrivers", type.getName());
    }

    private static void letDrive(String type) {
        BodyGuard.letDrive(type);
        agent("letDrive", type);
    }

    /** The guards may ask either copy of the class: the one of the game or the one of the agent. */
    private static void agent(String what, String type) {
        try {
            Class.forName("com.hmbre.agent.AgentBridge", true, ClassLoader.getSystemClassLoader())
                    .getMethod(what, String.class).invoke(null, type);
        } catch (Throwable t) {
            // no agent
        }
    }

    /** One of a crowd: the search and the ban are done once for all of them. */
    public static void noteErased(Entity body) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return;
        }
        if (eligible(body)) {
            Comebacks.erased(body);
        }
    }

    /** A body of a kind that is not let in any more is in the level all the same. */
    public static void noteReturned(ServerLevel level, Entity body) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return;
        }
        if (eligible(body)) {
            Comebacks.returned(level, body);
            Revivers.found(level, body);
        }
    }

    // ------------------------------------------------------------------ the door

    /**
     * Attached without an annotation: some mods write an exception for their own entities into every
     * annotated join handler of other mods.
     */
    public static void onJoin(EntityJoinLevelEvent event) {
        Entity e = event.getEntity();
        if (event.getLevel() instanceof ServerLevel in && eligible(e) && Seams.arrives(in, e)) {
            EventAnchor.cancel(event);
            return;
        }
        if (!BANNED().get().contains(key(e))) {
            if (!(event.getLevel() instanceof ServerLevel level) || !eligible(e)) {
                return;
            }
            if (CoreEraser.standsForEnded(level, e)) { // its mod had it in a save file
                CoreEraser.endLater(level, e);
                EventAnchor.cancel(event);
            } else if (com.hmbre.kill.KillEngine.isErasedType(e) && Comebacks.follows(e)) { // turned away elsewhere
                CoreEraser.endLater(level, e);
                Comebacks.refused(level, e);
            }
            return;
        }
        if (event.getLevel() instanceof ServerLevel level) {
            Revivers.caught(level, e);
            outside(level, e);
            // also closes the ways in that ask nobody
            if (LevelAccess.entities(level).knownUuids.add(e.getUUID())) {
                TAKEN().get().add(new Taken(level, e.getUUID(), ticks + 5));
            }
            REFUSED().get().add(e);
        }
        EventAnchor.cancel(event);
    }

    private static void outside(ServerLevel level, Entity body) {
        CoreEraser.endLater(level, body);
        Comebacks.refused(level, body);
    }

    /** With the JVM agent bodies are refused before there is an event. That must not make a difference. */
    static void turnedAway(ServerLevel level, Entity body) {
        if (eligible(body) && (BANNED().get().contains(key(body)) || Comebacks.follows(body))) {
            outside(level, body);
        }
    }

    // ------------------------------------------------------------------ after the click

    /** End of every server tick. */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Comebacks.tick(server);
        Revivers.tick(server);
        Seams.tick(server);
        if (BANNED().get().isEmpty()) {
            return;
        }
        ticks++;
        for (Iterator<Taken> it = TAKEN().get().iterator(); it.hasNext(); ) {
            Taken t = it.next();
            if (ticks >= t.until) {
                it.remove();
                LevelAccess.entities(t.level).knownUuids.remove(t.id);
            }
        }
        if (!REFUSED().get().isEmpty()) {
            REFUSED().get().forEach(EventAnchor::detach); // never entered, but may listen already
            REFUSED().get().clear();
        }
        if (JOBS().get().isEmpty() && ticks % PATROL_TICKS != 0) {
            return;
        }
        Map<String, List<Entity>> found = new LinkedHashMap<>();
        Map<Entity, ServerLevel> where = new java.util.IdentityHashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity e : EntityResolver.allReachable(level)) {
                if (e != null && BANNED().get().contains(key(e))) {
                    found.computeIfAbsent(key(e), k -> new ArrayList<>()).add(e);
                    where.put(e, level);
                }
            }
        }
        for (Map.Entry<String, List<Entity>> f : found.entrySet()) {
            JOBS().get().computeIfAbsent(f.getKey(), k -> new Job(f.getValue().get(0).getClass(), null));
        }
        for (Iterator<Map.Entry<String, Job>> it = JOBS().get().entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Job> entry = it.next();
            Job job = entry.getValue();
            List<Entity> bodies = found.getOrDefault(entry.getKey(), List.of());
            job.age++;
            if (bodies.isEmpty()) {
                job.clear++;
            } else {
                job.clear = 0;
                job.present++;
                for (Entity e : bodies) {
                    job.bodies.add(e);
                    if (job.name == null) {
                        job.name = e.getName();
                    }
                    Revivers.found(where.get(e), e);
                    hide(where.get(e), e, job.present);
                }
            }
            if (job.clear >= CLEAR_TICKS || job.age >= LIMIT_TICKS) {
                it.remove();
                finish(server, job, job.clear >= CLEAR_TICKS);
            }
        }
    }

    private static void hide(ServerLevel level, Entity e, int present) {
        try {
            PersistentEntitySectionManager<Entity> mgr = LevelAccess.entities(level);
            int id = e.getId();
            GuardedMaps.forget(mgr.visibleEntityStorage.byId, id, e);
            if (present < YIELD_TICKS || present % 5 != 0) {
                return;
            }
            BodyRecords.release(e);
            GuardedMaps.forget(level.entityTickList.active, id, e);
            GuardedMaps.forget(level.entityTickList.passive, id, e);
            var tracked = level.getChunkSource().chunkMap.entityMap;
            ChunkMap.TrackedEntity te = tracked.get(id);
            if (te != null && te.entity == e) {
                GuardedMaps.forget(tracked, id, te);
            }
            GenericOps.eraseLight(level, e);
        } catch (Throwable t) {
        }
    }

    private static void finish(MinecraftServer server, Job job, boolean gone) {
        if (gone) {
            job.bodies.forEach(EventAnchor::detach);
        }
    }

    public static boolean isBanned(String type) {
        return BANNED().get().contains(type);
    }

    public static boolean isBanned(Class<?> type) {
        return BANNED().get().contains(OwnerClasses.plainName(type));
    }

    public static void clear() {
        BANNED().get().clear();
        JOBS().get().clear();
        Comebacks.clear();
        Revivers.clear();
        Seams.clear();
        letDrive(null);
    }

    public static void unban(Class<?> type) {
        BANNED().get().remove(OwnerClasses.plainName(type));
        JOBS().get().remove(OwnerClasses.plainName(type));
        Revivers.unban(type);
        Seams.unban(type);
        letDrive(type.getName());
    }

    public static void onServerStopped() {
        JOBS().get().clear();
        TAKEN().get().clear();
        REFUSED().get().clear();
        Comebacks.clear();
        Revivers.onServerStopped();
        Seams.onServerStopped();
    }
}
