package com.hmbre.verify;

import com.hmbre.network.CoreEndedPacket;
import com.hmbre.network.ModPackets;
import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.Doors;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkDirection;

import java.lang.ref.Reference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Ends a boss whose entity is only a stand-in.
 *
 * <p>Such a boss is a plain object in its mod's own lists: it moves, attacks and is saved without the
 * game knowing it. The entity is made anew whenever it is missing, so that there is something to
 * aim at, and all it knows of the boss is its id. Removing the entity therefore changes nothing; it
 * only takes away the target.</p>
 *
 * <p>The id is followed instead. A body that does not even know the id is found in its mod's notes,
 * which name it by its number. If an object of the same mod carries it <em>and lives in a
 * level</em>, that object is the boss, and everything of the mod filed under the id is let go of: the
 * lists that move it, the registers it would be restored from, what it has thrown. Only entries of
 * this one individual are taken out. No class, field or mod is named here, no code is changed, and
 * the mod goes on working for the next boss.</p>
 *
 * <p>An object may live in a level without saying so: it is filed in the save data of that level. That
 * alone would also be true of a claim or a village. It counts once the mod has made a new body for the
 * same id after the first was erased. If its mod then restores it again and again, from a copy that is
 * not in the game's memory, the list it is put back into gets a {@link Doors door}.</p>
 *
 * <p>The id may also be the body's own. That says nothing at first, for a mod notes the ids of ordinary
 * mobs as well; it does once the body is made again after it was erased ({@link Comebacks}). If the
 * record states no id, its place does: what is put on one spot again and again is ended with the
 * save data that names the spot. Blocks it is shown as go with it ({@link BossBlocks}).</p>
 *
 * <p>A boss that never had a body is found by {@link BodilessBosses} and ended here as well. It need
 * not be kept in a list: its mod may hold it in a field, or be it itself, with its save data. Such
 * places are put back to what they are without a boss. If its mod puts it back from a copy that names
 * nobody, that copy goes with it ({@link MaskedCopies}).</p>
 */
public final class CoreEraser {

    private static final int MAX_NODES = 400_000;

    private static final String[] FOREIGN = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
            "com.mojang.", "it.unimi.", "org.", "io.netty.", "com.google.", "cpw.mods.", "com.hmbre."};

    /** Fields of the type itself and its parents, down to the game's own classes. */
    private static final ClassValue<Field[]> INSTANCE = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !foreign(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    /**
     * Where an object states an id: in one field, or as two bare numbers, one after the other.
     *
     * @param low the second number; null when {@code at} holds the id itself
     */
    private record IdPlace(Field at, Field low) {
        UUID of(Object o) {
            if (low == null) {
                return get(at, o) instanceof UUID id ? id : null;
            }
            return get(at, o) instanceof Long a && get(low, o) instanceof Long b ? pair(a, b) : null;
        }

        void forget(Object o) {
            Sweep.replaceQuietly(o, at, low == null ? null : (Object) 0L);
            if (low != null) {
                Sweep.replaceQuietly(o, low, 0L);
            }
        }
    }

    /** Any two numbers make an id; only one that was drawn at random, as those of beings are, is meant. */
    private static UUID pair(long most, long least) {
        return (most & 0xF000L) == 0x4000L && least >>> 62 == 2L ? new UUID(most, least) : null;
    }

    private static final ClassValue<IdPlace[]> IDS = new ClassValue<>() {
        @Override
        protected IdPlace[] computeValue(Class<?> type) {
            List<IdPlace> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !foreign(c); c = c.getSuperclass()) {
                Field before = null;
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (f.getType() == UUID.class) {
                        out.add(new IdPlace(f, null));
                    } else if (f.getType() == long.class && before != null) {
                        out.add(new IdPlace(before, f));
                    }
                    before = f.getType() == long.class ? f : null;
                }
            }
            return out.toArray(new IdPlace[0]);
        }
    };

    /** Every field of one class that can say which body is meant. */
    private static final ClassValue<Field[]> ALL = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Field f : RawReflect.fields(type)) {
                if (!Modifier.isStatic(f.getModifiers())
                        && (f.getType() == int.class || !f.getType().isPrimitive())) {
                    out.add(f);
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private static Level levelIn(Object o) {
        if (o instanceof Entity e) {
            return e.level();
        }
        if (o == null || foreign(o.getClass())) {
            return null;
        }
        for (Field f : INSTANCE.get(o.getClass())) {
            if (Level.class.isAssignableFrom(f.getType()) && get(f, o) instanceof Level level) {
                return level;
            }
        }
        return null;
    }

    private record Pending(ServerLevel level, Entity body) {}

    /** Stand-ins turned away at the door; their boss is ended after the tick, not in the middle of it. */
    private static final long PENDING_AT =
            com.hmbre.agent.Vault.Cell.<List<Pending>>lay(new ArrayList<Pending>());

    private static com.hmbre.agent.Vault.Cell<List<Pending>> PENDING() {
        return new com.hmbre.agent.Vault.Cell<>(PENDING_AT);
    }

    private static final long LOOKED_AT_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Integer>>lay(new java.util.HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Integer>> LOOKED_AT() {
        return new com.hmbre.agent.Vault.Cell<>(LOOKED_AT_AT);
    }

    private static final long CAME_BACK_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Integer>>lay(new java.util.HashMap<UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Integer>> CAME_BACK() {
        return new com.hmbre.agent.Vault.Cell<>(CAME_BACK_AT);
    }

    private CoreEraser() {}

    static boolean foreign(Class<?> c) {
        return NOT_A_MODS.get(c);
    }

    private static final ClassValue<Boolean> NOT_A_MODS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return library(type);
        }
    };

    private static boolean library(Class<?> c) {
        String n = c.getName();
        for (String p : FOREIGN) {
            if (n.startsWith(p)) {
                // a mod may call itself whatever it likes, the game included: where it comes from decides
                return p.equals("com.hmbre.") || c.getClassLoader() == null
                        || !com.hmbre.util.LoadedClasses.isOfAMod(c);
            }
        }
        return false;
    }

    static Object get(Field f, Object holder) {
        try {
            return f.get(holder);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ server

    /**
     * What goes wrong in a search through somebody else's objects must not keep the body from being
     * erased.
     *
     * @return how many bosses behind this body were ended
     */
    public static int endBehind(ServerLevel level, Entity body, String via) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return 0;
        }
        try {
            return behind(level, body, via);
        } catch (Throwable t) {
            String type = plainName(body.getClass());
            NO_LINK().get().put(type, level.getServer().getTickCount() + 100);
            return 0;
        }
    }

    private static int behind(ServerLevel level, Entity body, String via) {
        if (body == null || body instanceof Player || foreign(body.getClass())) {
            return 0;
        }
        MinecraftServer server = level.getServer();
        int now = server.getTickCount();
        Set<UUID> named = namedBy(body);
        named.removeIf(id -> belongsToSomebody(server, id));
        LOOKED_AT().get().values().removeIf(at -> now - at > 20 || at > now);
        CAME_BACK().get().values().removeIf(at -> now - at > 20 || at > now);
        boolean again = via.equals("door");
        // its other parts name it as well
        named.removeIf(id -> (again ? CAME_BACK().get() : LOOKED_AT().get()).putIfAbsent(id, now) != null);
        String type = plainName(body.getClass());
        boolean search = NO_LINK().get().getOrDefault(type, -1) < now;
        if (named.isEmpty() && !search) {
            return 0;
        }
        Class<?>[] owner = OwnerClasses.of(body.getClass());
        return end(server, type, owner, via, () -> {
            Set<UUID> ids = new LinkedHashSet<>(named);
            if (search) {
                Set<UUID> linked = linkedTo(body, owner);
                linked.removeIf(id -> belongsToSomebody(server, id));
                if (linked.isEmpty()) {
                    NO_LINK().get().put(type, now + 100); // a crowd of them is not searched one by one
                }
                ids.addAll(linked);
            }
            return ids;
        });
    }

    /**
     * Ends bosses that have no body at all.
     *
     * @param anchor a class of their mod, by which it is found again after a restart
     * @param owner  all classes of that mod
     * @return how many were ended
     */
    static int endBodiless(MinecraftServer server, Class<?> anchor, Class<?>[] owner, Set<UUID> ids, String via) {
        BODILESS().get().add(plainName(anchor));
        return end(server, plainName(anchor), owner, via, () -> ids);
    }

    /**
     * Ends bosses that are filed under the id of the body itself. To be asked only when such a body was
     * made again after its end.
     */
    static int endReturning(MinecraftServer server, String body, Class<?>[] owner, Set<UUID> ids) {
        Set<UUID> theirs = new LinkedHashSet<>(ids);
        theirs.removeIf(id -> server.getPlayerList().getPlayer(id) != null);
        if (theirs.isEmpty()) {
            return 0;
        }
        boolean known = !RETURNING().get().add(body);
        int ended = end(server, body, owner, "return", () -> theirs);
        if (ended == 0 && !known) {
            RETURNING().get().remove(body);
        }
        return ended;
    }

    static void forgetReturning() {
        RETURNING().get().clear();
    }

    static boolean isFiledByOwnId(String body) {
        return RETURNING().get().contains(body);
    }

    /** Kinds of bodies that are filed under their own id. */
    private static final long RETURNING_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(java.util.concurrent.ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<String>> RETURNING() {
        return new com.hmbre.agent.Vault.Cell<>(RETURNING_AT);
    }

    /** How far from the spot of its body a record may place a boss. */
    private static final int BESIDE = 4;

    /**
     * Ends what puts a body on this spot again and again without stating an id: save data of the mod
     * that says this level and this place, or has the place on a list.
     */
    static int endAt(ServerLevel level, BlockPos at, String body, Class<?>[] owner) {
        List<SavedData> about = new ArrayList<>();
        int[] entries = {0};
        Set<Class<?>> own = Collections.newSetFromMap(new IdentityHashMap<>());
        Collections.addAll(own, owner);
        forSaveData(level.getServer(), (filedIn, data) -> {
            if (!own.contains(data.getClass()) || foreign(data.getClass())) {
                return;
            }
            boolean here = BodilessBosses.isIn(data, level);
            if (here && BossBlocks.placesIn(data).stream().anyMatch(p -> p.distManhattan(at) <= BESIDE)) {
                about.add(data);
            } else if (here || filedIn == level) {
                entries[0] += strike(data, at);
            }
        });
        for (SavedData data : about) {
            endRecord(level.getServer(), data, level);
        }
        if (entries[0] > 0) {
            BossBlocks.takeOne(level, at, BossBlocks.modsOf(owner.length == 0 ? Object.class : owner[0]));
        }
        return about.size() + entries[0];
    }

    /** Takes one place off the lists of save data. */
    private static int strike(SavedData data, BlockPos at) {
        int out = 0;
        for (Field f : INSTANCE.get(data.getClass())) {
            try {
                Object v = get(f, data);
                if (v instanceof Map<?, ?> map && map.containsKey(at)) {
                    map.remove(at);
                    out++;
                } else if (v instanceof Collection<?> list && list.contains(at)) {
                    list.remove(at);
                    out++;
                }
            } catch (Throwable ignored) {
                // a container of something else, or one that does not want to be read
            }
        }
        if (out > 0) {
            data.setDirty();
        }
        return out;
    }

    /** Save data that is a boss by itself becomes nobody's; the blocks it is shown as go. */
    static void endRecord(MinecraftServer server, SavedData data, ServerLevel filedIn) {
        BossBlocks.take(server, data, filedIn);
        Runnable work = () -> new Sweep(Set.of(), new Class<?>[0], server, false, x -> false).asNew(data);
        if (!(net.minecraftforge.fml.loading.FMLEnvironment.dist == Dist.CLIENT && OnClient.during(work))) {
            work.run();
        }
    }

    // ------------------------------------------------------------------ bosses that state no id

    /**
     * Save data that is the boss and nothing else, although it states no id: becomes what it is in a
     * world that never had one, its lists included. Whom the boss had marked is marked no more.
     */
    static void endNamelessRecord(ServerLevel level, SavedData data, Class<?>[] owner) {
        MinecraftServer server = level.getServer();
        BossBlocks.takeListed(level, data);
        BossBlocks.take(server, data, level);
        undisturbed(() -> {
            Sweep sweep = new Sweep(Set.of(), new Class<?>[0], server, false, x -> false);
            sweep.lists = true;
            sweep.asNew(data);
        });
        tellClients(level, data, owner);
    }

    /**
     * Its mod has told the clients of the boss and would tell them of the end; now it does not know of
     * any. It is asked to say how things are: by a static method that says in its name that this is all
     * it does, and that needs nothing but the level and the record.
     */
    private static void tellClients(ServerLevel level, SavedData data, Class<?>[] owner) {
        for (Class<?> c : owner) {
            for (java.lang.reflect.Method m : foreign(c) ? new java.lang.reflect.Method[0] : RawReflect.methods(c)) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class
                        || !com.hmbre.agent.Verbs.tellsClients(m.getName())) {
                    continue;
                }
                Class<?>[] types = m.getParameterTypes();
                Object[] with = new Object[types.length];
                boolean about = false;
                boolean known = true;
                for (int i = 0; i < types.length; i++) {
                    with[i] = types[i].isInstance(level) && Level.class.isAssignableFrom(types[i]) ? level
                            : types[i].isInstance(data) && SavedData.class.isAssignableFrom(types[i]) ? data
                            : types[i] == MinecraftServer.class ? level.getServer() : types[i] == boolean.class ? true : null;
                    about |= with[i] == level || with[i] == data;
                    known &= with[i] != null;
                }
                if (!about || !known) {
                    continue;
                }
                try {
                    RawReflect.open(m);
                    m.invoke(null, with);
                } catch (Throwable t) {
                }
            }
        }
    }

    /** Ended without an id to know it by: the object itself is looked for some more times. */
    private static final class Nameless {
        final java.lang.ref.WeakReference<Object> boss;
        final Class<?>[] owner;
        int age;

        Nameless(Object boss, Class<?>[] owner) {
            this.boss = new java.lang.ref.WeakReference<>(boss);
            this.owner = owner;
        }
    }

    private static final long NAMELESS_AT =
            com.hmbre.agent.Vault.Cell.<List<Nameless>>lay(new ArrayList<Nameless>());

    private static com.hmbre.agent.Vault.Cell<List<Nameless>> NAMELESS() {
        return new com.hmbre.agent.Vault.Cell<>(NAMELESS_AT);
    }

    /**
     * Ends a boss that is an object of its mod and states no id: it is taken from every place that
     * holds it, with what its mod keeps beside it and that points to it.
     *
     * @return whether it was held anywhere
     */
    static boolean endNameless(ServerLevel level, Object boss, net.minecraft.world.phys.Vec3 at, Class<?>[] owner) {
        if (cutOut(level.getServer(), boss, owner) == 0) {
            return false;
        }
        NAMELESS().get().add(new Nameless(boss, owner));
        var notice = new com.hmbre.network.NamelessEndedPacket(plainName(boss.getClass()), at.x, at.y, at.z);
        for (ServerPlayer sp : level.getServer().getPlayerList().getPlayers()) {
            ModPackets.CHANNEL.sendTo(notice, sp.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        }
        return true;
    }

    private static int cutOut(MinecraftServer server, Object boss, Class<?>[] owner) {
        Sweep s = new Sweep(Set.of(), owner, server, false, x -> false);
        s.whole = true;
        s.nameless = o -> o == boss;
        s.family = family(boss.getClass());
        undisturbed(s::runKnown);
        return s.done;
    }

    private static void watchNameless(MinecraftServer server) {
        NAMELESS().get().removeIf(n -> {
            Object boss = n.boss.get();
            n.age++;
            if (boss != null && (n.age == 5 || n.age == 40)) {
                cutOut(server, boss, n.owner);
            }
            return boss == null || n.age >= 40;
        });
    }

    /** What all things of this kind have in common with it, or null when there are no others. */
    private static Class<?> family(Class<?> type) {
        Class<?> c = type;
        while (c.getSuperclass() != null && !foreign(c.getSuperclass())) {
            c = c.getSuperclass();
        }
        return c == type ? null : c;
    }

    /** How far the client's copy may be from where the server had it. */
    private static final double COPY = 128.0D;

    /** The client's copies of a boss without an id, on the client thread. */
    public static void endNamelessOnClient(Level level, String type, net.minecraft.world.phys.Vec3 at) {
        try {
            Class<?> kind = Class.forName(type, false, CoreEraser.class.getClassLoader());
            Sweep s = new Sweep(Set.of(), OwnerClasses.of(kind), null, true, x -> false);
            s.whole = true;
            s.family = family(kind);
            s.nameless = o -> o.getClass() == kind && levelIn(o) == level && BodilessBosses.placesOf(o).stream()
                    .anyMatch(p -> p.at().distanceTo(at) <= COPY);
            int cut = s.runKnown();
        } catch (Throwable t) {
        }
    }

    /** The save data of a level that is in memory, by name. */
    private static Map<?, ?> loaded(ServerLevel level) {
        for (Field f : RawReflect.fields(net.minecraft.world.level.storage.DimensionDataStorage.class)) {
            if (get(f, level.getDataStorage()) instanceof Map<?, ?> all) {
                return all;
            }
        }
        return Map.of();
    }

    static void forSaveData(MinecraftServer server, java.util.function.BiConsumer<ServerLevel, SavedData> use) {
        for (ServerLevel level : server.getAllLevels()) {
            for (Field f : RawReflect.fields(net.minecraft.world.level.storage.DimensionDataStorage.class)) {
                if (get(f, level.getDataStorage()) instanceof Map<?, ?> loaded) {
                    for (Object data : new ArrayList<Object>(loaded.values())) {
                        if (data instanceof SavedData d) {
                            use.accept(level, d);
                        }
                    }
                }
            }
        }
    }

    private static final long BODILESS_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(java.util.concurrent.ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<String>> BODILESS() {
        return new com.hmbre.agent.Vault.Cell<>(BODILESS_AT);
    }

    /** What stands for the boss is no body: then it has none, and is looked for in every place. */
    private static boolean bodiless(String type) {
        if (BODILESS().get().contains(type)) {
            return true;
        }
        try {
            return !Entity.class.isAssignableFrom(Class.forName(type, false, CoreEraser.class.getClassLoader()));
        } catch (Throwable t) {
            return false; // made at run time: that is only done with bodies
        }
    }

    /** Of its own, so that a dedicated server never comes across the client's class. */
    private static final class OnClient {
        static boolean during(Runnable work) {
            return com.hmbre.client.ClientPause.during(work);
        }
    }

    /** In single player both sides share the mod's lists: the client waits meanwhile. */
    static void undisturbed(Runnable work) {
        if (!(net.minecraftforge.fml.loading.FMLEnvironment.dist == Dist.CLIENT && OnClient.during(work))) {
            work.run();
        }
    }

    private static int end(MinecraftServer server, String body, Class<?>[] owner, String via,
                           java.util.function.Supplier<Set<UUID>> which) {
        long t0 = System.nanoTime();
        Sweep[] sweep = {null};
        Runnable work = () -> {
            Set<UUID> ids = which.get();
            if (!ids.isEmpty()) {
                Homes known = HOMES().get(body);
                boolean back = known != null && via.equals("watch");
                if (known != null) {
                    known.copies.in(owner);
                }
                if (back) {
                    known.copies.back();
                }
                sweep[0] = new Sweep(ids, owner, server, false, x -> belongsToSomebody(server, x));
                sweep[0].whole = bodiless(body);
                sweep[0].proven = !named(via);
                sweep[0].shut = ids.stream().anyMatch(RETURNED()::containsKey);
                sweep[0].returning(RETURNING().get().contains(body));
                sweep[0].run();
                if (sweep[0].done > 0) { // before its mod gets to do anything
                    (back ? known : HOMES().computeIfAbsent(body, k -> new Homes(owner))).copies.ended();
                }
            }
        };
        // in single player both sides share the mod's lists
        if (!(net.minecraftforge.fml.loading.FMLEnvironment.dist == Dist.CLIENT && OnClient.during(work))) {
            work.run();
        }
        if (sweep[0] == null || sweep[0].done <= 0) {
            return 0;
        }
        Homes home = HOMES().computeIfAbsent(body, k -> new Homes(owner));
        home.add(sweep[0]);
        home.shellsUntil = age + SHELL_TICKS;
        for (UUID id : sweep[0].living) {
            EndedCores.of(server).add(id, body);
            Doors.shutOut(id);
            if (!RETURNED().containsKey(id)) {
                home.late.put(id, age);
            }
            CoreEndedPacket notice = new CoreEndedPacket(id, body);
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                ModPackets.CHANNEL.sendTo(notice, sp.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
            }
            RETURNED().merge(id, 1, Integer::sum);
        }
        return sweep[0].living.size();
    }

    /** Whether a body merely names the id, and nothing has shown yet that a boss is behind it. */
    private static boolean named(String via) {
        return !via.equals("door") && !via.equals("watch") && !via.equals("saved") && !via.equals("return");
    }

    // ------------------------------------------------------------------ where they live

    /** Classes of bodies that lead to nothing, and until when that is taken for granted. */
    private static final long NO_LINK_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Integer>>lay(new java.util.HashMap<String, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<String, Integer>> NO_LINK() {
        return new com.hmbre.agent.Vault.Cell<>(NO_LINK_AT);
    }

    private static final long HOMES_AT = Shelf.lay();

    private static Shelf<String, Homes> HOMES() {
        return new Shelf<>(HOMES_AT);
    }

    /** How often one was ended. */
    private static final long RETURNED_AT = Shelf.lay();

    private static Shelf<UUID, Integer> RETURNED() {
        return new Shelf<>(RETURNED_AT);
    }

    /** Ticks after the start at which a mod may have read its save files. */
    private static final int[] LOOK_AGAIN = {1, 10, 40, 100, 210, 420, 1200};
    private static int age;

    /**
     * The lists a boss of one kind was found in. Its mod may put it back from a copy, or start a new
     * one, and neither needs an entity: so the lists are watched, not the bodies.
     */
    private static final class Homes {
        private Class<?>[] owner;
        /** How often one of them was back at once. */
        private int backs;
        private final Set<Object> lists = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<Class<?>, IdPlace> kinds = new IdentityHashMap<>();
        /** Fields a boss without a body was held in. */
        private final Set<Place> places = new java.util.HashSet<>();
        /** Those that lived beside it: only a thorough erase means them too. */
        private final Set<UUID> spared = new java.util.HashSet<>();
        /** Those of the lists that belong to a level's save data: who is in them lives there. */
        private final Set<Object> filed = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Ended for the first time, and when: what was on its way then comes after the end. */
        private final Map<UUID, Integer> late = new java.util.HashMap<>();
        /** Until when bodies without a boss are looked for. */
        private int shellsUntil;
        /** What it is put back from although nothing readable is left of it. */
        private final MaskedCopies copies;

        Homes(Class<?>[] owner) {
            this.owner = owner;
            this.copies = new MaskedCopies(owner);
        }

        void add(Sweep s) {
            boolean first = kinds.isEmpty();
            lists.removeAll(s.replaced);
            filed.removeAll(s.replaced);
            lists.addAll(s.homes);
            filed.addAll(s.filed);
            kinds.putAll(s.kinds);
            places.addAll(s.places);
            if (first) {
                spared.addAll(living(null));
                spared.removeAll(s.ids);
            }
        }

        Set<UUID> living(java.util.function.Predicate<UUID> wanted) {
            Set<UUID> out = new LinkedHashSet<>();
            for (Place place : places) {
                Object now = place.get();
                UUID id = now instanceof UUID bare ? bare : now == null ? null : named(now);
                if (id != null && wanted != null && wanted.test(id)) {
                    out.add(id);
                }
            }
            for (Object list : lists) {
                try {
                    for (Object o : (list instanceof Map<?, ?> m ? m.values() : (Collection<?>) list).toArray()) {
                        IdPlace name = o == null ? null : kinds.get(o.getClass());
                        UUID id = name == null ? null : name.of(o);
                        if (id != null && (wanted == null || wanted.test(id))
                                && (filed.contains(list) || levelIn(o) instanceof ServerLevel)) {
                            out.add(id);
                        }
                    }
                } catch (Throwable ignored) {
                    // being changed just now; there is a next tick
                }
            }
            return out;
        }
    }

    /**
     * One field of the mod, or what an {@link java.util.concurrent.atomic.AtomicReference} holds, or
     * save data that is the boss itself. The latter is known by its name: once the game has let go of
     * it, it is read from the disk again, and another object says the same.
     */
    private record Place(Object holder, Field field, String name) {
        Place(Object holder, Field field) {
            this(holder, field, null);
        }

        Object get() {
            return name != null ? loaded((ServerLevel) holder).get(name) : field != null ? CoreEraser.get(field, holder)
                    : holder instanceof java.util.concurrent.atomic.AtomicReference<?> ref ? ref.get() : holder;
        }

        @SuppressWarnings("unchecked")
        void set(Object value) throws IllegalAccessException {
            if (field == null) {
                ((java.util.concurrent.atomic.AtomicReference<Object>) holder).set(value);
            } else {
                field.set(holder, value);
            }
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Place p && p.holder == holder && java.util.Objects.equals(p.field, field)
                    && java.util.Objects.equals(p.name, name);
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(holder) * 31 + java.util.Objects.hash(field, name);
        }
    }

    /** Whose record this is: the id it states first. Those behind it are whom it deals with. */
    static UUID named(Object o) {
        if (o == null || o instanceof Entity || o instanceof Level || foreign(o.getClass())) {
            return null;
        }
        for (IdPlace place : IDS.get(o.getClass())) {
            UUID id = place.of(o);
            if (id != null || place.low == null) {
                return id; // two numbers that are no id say nothing about whose record it is
            }
        }
        return null;
    }

    private static final int SHELL_TICKS = 100;

    /**
     * Bodies whose boss was ended before they could be found by it: its mod may put one into the world
     * after the end, from what it had already read. Nobody moves them any more, they only stand there.
     */
    private static void clearShells(MinecraftServer server, String type) {
        List<Entity> shells = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity e : level.getAllEntities()) {
                if (e != null && e.tickCount > 10 && shells.size() < 8 && plainName(e.getClass()).equals(type)
                        && !standsForCore(level, e)) {
                    shells.add(e);
                }
            }
        }
        for (Entity e : shells) {
            GenericOps.eraseLight((ServerLevel) e.level(), e);
            com.hmbre.network.EraseNoticePacket notice = new com.hmbre.network.EraseNoticePacket(e.getUUID(), "");
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                ModPackets.CHANNEL.sendTo(notice, sp.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
            }
        }
    }

    /** A message that was under way at the end may have left another note of it, on either side. */
    private static void lateComers(MinecraftServer server, String body, Class<?>[] owner, UUID id) {
        Sweep s = new Sweep(Set.of(id), owner, server, false, x -> belongsToSomebody(server, x));
        s.whole = bodiless(body);
        s.proven = true;
        s.returning(RETURNING().get().contains(body));
        Runnable work = () -> s.runKnown();
        if (!(net.minecraftforge.fml.loading.FMLEnvironment.dist == Dist.CLIENT && OnClient.during(work))) {
            work.run();
        }
    }

    private static Class<?>[] ownerOf(String type, Class<?>[] known) {
        try {
            Class<?>[] now = OwnerClasses.of(Class.forName(type, false, CoreEraser.class.getClassLoader()));
            return now.length < known.length ? known : now;
        } catch (Throwable t) {
            return known; // made at run time
        }
    }

    private static void watchHomes(MinecraftServer server) {
        age++;
        EndedCores ended = EndedCores.of(server);
        for (Map.Entry<String, Homes> e : HOMES().entrySet()) {
            Homes h = e.getValue();
            boolean all = DeepErase.isBanned(e.getKey());
            boolean fresh = !e.getKey().startsWith("com.hmbre.")
                    && (all || com.hmbre.kill.KillEngine.isErasedTypeName(e.getKey()));
            Set<UUID> back = h.living(id -> ended.contains(id) || fresh && (all || !h.spared.contains(id)));
            if (!back.isEmpty()) {
                // at once, however often: left alone for a few ticks it gets a body in
                if (++h.backs % 10 == 3) { // from a part of its mod that was not in use when it was first looked at?
                    h.owner = ownerOf(e.getKey(), h.owner);
                }
                end(server, e.getKey(), h.owner, "watch", () -> back);
            } else if (age % 20 == 0 && age < h.shellsUntil) {
                clearShells(server, e.getKey());
            }
            h.late.entrySet().removeIf(l -> {
                int since = age - l.getValue();
                if (since == 5 || since == 40) {
                    lateComers(server, e.getKey(), h.owner, l.getKey());
                }
                return since >= 40;
            });
        }
        if (java.util.Arrays.binarySearch(LOOK_AGAIN, age) < 0 || ended.all().isEmpty()) {
            return;
        }
        Map<String, Set<UUID>> byBody = new java.util.HashMap<>();
        ended.all().forEach((id, body) -> {
            if (!body.isEmpty() && !HOMES().containsKey(body)) {
                byBody.computeIfAbsent(body, k -> new LinkedHashSet<>()).add(id);
            }
        });
        byBody.forEach((body, ids) -> {
            try {
                Class<?> type = Class.forName(body, false, CoreEraser.class.getClassLoader());
                end(server, body, OwnerClasses.of(type), "saved", () -> ids);
            } catch (Throwable ignored) {
                // its mod is not installed any more
            }
        });
    }

    /** Whether bodies of this kind stand for something that lives elsewhere. Changes nothing. */
    public static boolean standsForCore(ServerLevel level, Entity body) {
        return !coresOf(level, body).isEmpty();
    }

    /** Those of these bosses that are still alive, with or without a body. */
    public static Set<UUID> alive(MinecraftServer server, Class<?> body, Set<UUID> ids) {
        Sweep s = new Sweep(ids, OwnerClasses.of(body), server, false, x -> belongsToSomebody(server, x));
        s.search();
        return s.living;
    }

    /** The living bosses this body stands for. */
    public static Set<UUID> coresOf(ServerLevel level, Entity body) {
        if (body instanceof Player || foreign(body.getClass())) {
            return Set.of();
        }
        MinecraftServer server = level.getServer();
        Class<?>[] owner = OwnerClasses.of(body.getClass());
        Set<UUID> ids = namedBy(body);
        ids.addAll(linkedTo(body, owner));
        ids.removeIf(id -> belongsToSomebody(server, id));
        if (ids.isEmpty()) {
            return Set.of();
        }
        Sweep s = new Sweep(ids, owner, server, false, x -> belongsToSomebody(server, x));
        s.search();
        return s.living;
    }

    /**
     * The ids its mod files this body under. A stand-in need not know what it stands for; then its
     * mod keeps a note of its own, which says: for this one, that body in that level.
     */
    private static Set<UUID> linkedTo(Entity body, Class<?>[] owner) {
        Sweep s = new Sweep(Set.of(), owner, null, false, x -> false);
        s.body = body;
        s.search();
        return s.links;
    }

    /** The ids a body carries besides its own. */
    private static Set<UUID> namedBy(Entity body) {
        Set<UUID> out = new LinkedHashSet<>();
        if (body == null || body instanceof Player) {
            return out;
        }
        for (IdPlace f : IDS.get(body.getClass())) {
            if ((Object) f.of(body) instanceof UUID id && !id.equals(body.getUUID())) {
                out.add(id);
            }
        }
        return out;
    }

    /** An owner, a target, a summoner: a player or an entity in its own right. */
    static boolean belongsToSomebody(MinecraftServer server, UUID id) {
        if (server.getPlayerList().getPlayer(id) != null
                || server.getProfileCache() != null && server.getProfileCache().get(id).isPresent()) {
            return true;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (level.getEntity(id) != null) {
                return true;
            }
        }
        return false;
    }

    /** Whether this body stands in for a boss that has already been ended. */
    public static boolean standsForEnded(ServerLevel level, Entity body) {
        if (EndedCores.of(level.getServer()).contains(body.getUUID())) {
            return true;
        }
        for (IdPlace f : IDS.get(body.getClass())) {
            if ((Object) f.of(body) instanceof UUID id && EndedCores.of(level.getServer()).contains(id)) {
                return true;
            }
        }
        return false;
    }

    /** A stand-in that was not let in: what it stands for must not go on without one. */
    public static void endLater(ServerLevel level, Entity body) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return;
        }
        if (IDS.get(body.getClass()).length > 0) {
            PENDING().get().add(new Pending(level, body));
        }
    }

    /** End of every server tick. */
    public static void tick(MinecraftServer server) {
        if (server != null) {
            watchHomes(server);
            watchNameless(server);
            BodyRecords.tick(server);
            Leftovers.tick(server);
        }
        if (PENDING().get().isEmpty()) {
            return;
        }
        List<Pending> now = new ArrayList<>(PENDING().get());
        PENDING().get().clear();
        for (Pending p : now) {
            endBehind(p.level, p.body, "door");
        }
    }

    public static void onServerStopped() {
        PENDING().get().clear();
        NAMELESS().get().clear();
        LOOKED_AT().get().clear();
        CAME_BACK().get().clear();
        BodyRecords.onServerStopped();
        Leftovers.onServerStopped();
        Doors.openAll();
        NO_LINK().get().clear();
        RETURNED().clear();
        HOMES().clear(); // the next world finds them by the ids it has saved
        age = 0;
    }

    // ------------------------------------------------------------------ client

    /** The client's copy of the boss, on the client thread. */
    public static void endOnClient(UUID id, String bodyClass) {
        try {
            Class<?> type = Class.forName(bodyClass, false, CoreEraser.class.getClassLoader());
            Sweep sweep = new Sweep(Set.of(id), OwnerClasses.of(type), null,
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer() != null,
                    com.hmbre.client.ClientPause::isSomebody);
            sweep.whole = bodiless(bodyClass);
            sweep.returning(RETURNING().get().contains(bodyClass));
            int cut = sweep.run();
        } catch (Throwable t) {
        }
    }

    private static String plainName(Class<?> type) {
        return OwnerClasses.plainName(type);
    }

    // ------------------------------------------------------------------ the search

    private static final class Sweep {
        private final Set<UUID> ids;
        /** Set when only the ids of this body are looked for. */
        private Entity body;
        /** Tells the boss when it states no id. */
        private java.util.function.Predicate<Object> nameless;
        /** What the nameless one has in common with what else its mod keeps beside it. */
        private Class<?> family;
        /** The save data is the boss's alone: its lists go as well. */
        private boolean lists;
        /** The boss has no body: every place that holds it is emptied, not only lists. */
        private boolean whole;
        /** Known to be a boss: then whoever is filed in a level's save data lives in that level. */
        private boolean proven;
        /** It was ended before and is back: this time the lists are to refuse it. */
        private boolean shut;
        /** Filed under the body's own id: whoever is in one of those lists is a boss that lives. */
        private boolean sure;
        private final Set<Object> filed = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Object> replaced = Collections.newSetFromMap(new IdentityHashMap<>());
        private SavedData filing;
        private final Set<Place> places = new java.util.HashSet<>();
        /** The level whose save data is being looked through. */
        private ServerLevel within;
        private final Map<Object, ServerLevel> levels = new IdentityHashMap<>();
        private final Map<Object, String> names = new IdentityHashMap<>();
        private final BlockNotes blocks = new BlockNotes();
        private final Set<UUID> links = new LinkedHashSet<>();
        private final Set<UUID> living = new LinkedHashSet<>();
        private final Set<Object> homes = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<Class<?>, IdPlace> kinds = new IdentityHashMap<>();
        private final Set<ClassLoader> loaders = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Class<?>[] owner;
        private final MinecraftServer server; // null on the client
        private final boolean sharedWithServer;
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<Object> queue = new ArrayDeque<>();
        private final List<Runnable> cuts = new ArrayList<>();
        private int done;
        private final java.util.function.Predicate<UUID> somebody;
        private final Map<UUID, Boolean> asked = new java.util.HashMap<>();
        /** What was taken out, for the log. */
        final Map<String, Integer> what = new java.util.TreeMap<>();

        Sweep(Set<UUID> ids, Class<?>[] owner, MinecraftServer server, boolean sharedWithServer,
              java.util.function.Predicate<UUID> somebody) {
            this.somebody = somebody;
            this.ids = ids;
            this.owner = owner;
            this.server = server;
            this.sharedWithServer = sharedWithServer;
        }

        void returning(boolean is) {
            sure = is;
            whole |= is;
            proven |= is;
            shut |= is;
        }

        /** Those of the ids that are stated here. */
        private void note(Object o) {
            if (o instanceof UUID id) {
                if (ids.contains(id)) {
                    living.add(id);
                }
            } else if (o != null && !foreign(o.getClass())) {
                for (IdPlace f : IDS.get(o.getClass())) {
                    note(f.of(o));
                }
            }
        }

        int run() {
            search();
            return living.isEmpty() ? 0 : cut();
        }

        /** For one whose end is a fact already. */
        int runKnown() {
            search();
            return cut();
        }

        private int cut() {
            // found first and cut afterwards: the mod must not see half of it
            cuts.forEach(Runnable::run);
            blocks.putBack();
            return done;
        }

        void search() {
            for (Class<?> c : owner) {
                for (ClassLoader l = c.getClassLoader(); l != null; l = l.getParent()) {
                    if (!loaders.add(l)) {
                        break;
                    }
                }
            }
            loaders.add(CoreEraser.class.getClassLoader());
            loaders.add(ClassLoader.getSystemClassLoader());
            loaders.add(ClassLoader.getPlatformClassLoader());
            if (server != null) {
                savedData(); // before the mod's own ways to it, which do not say where it is filed
            }
            for (Class<?> c : owner) {
                statics(c);
            }
            for (Object data : names.keySet()) {
                visit(data, null, null);
            }
            while (!queue.isEmpty() && seen.size() < (Revivers.used() ? 10 * MAX_NODES : MAX_NODES)) {
                Object o = queue.poll();
                within = levels.get(o);
                filing = o instanceof SavedData data ? data : null;
                if (body != null && pointsToBody(o)) {
                    for (IdPlace f : IDS.get(o.getClass())) {
                        if ((Object) f.of(o) instanceof UUID named) {
                            links.add(named);
                        }
                    }
                }
                for (Field f : INSTANCE.get(o.getClass())) {
                    visit(get(f, o), o, f);
                }
            }
        }

        private void statics(Class<?> c) {
            if (foreign(c)) {
                return;
            }
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                    visit(get(f, null), null, f);
                }
            }
        }

        /** A part of the mod behind a loader of its own: that part's statics belong to the search. */
        private void enter(ClassLoader loader) {
            if (loader != null && loaders.add(loader)) {
                OwnerClasses.loadedBy(loader).forEach(this::statics);
            }
        }

        /** The body itself, or its number together with its level. */
        private boolean pointsToBody(Object o) {
            if (o == body) {
                return true;
            }
            if (o == null || o instanceof Entity || o instanceof Level || foreign(o.getClass())) {
                return false;
            }
            boolean number = false;
            boolean level = false;
            for (Class<?> c = o.getClass(); c != null && !foreign(c); c = c.getSuperclass()) {
                for (Field f : ALL.get(c)) {
                    if (f.getType() == int.class) {
                        number |= get(f, o) instanceof Integer n && n == body.getId();
                    } else {
                        Object v = get(f, o);
                        if (v == body) {
                            return true;
                        }
                        level |= v == body.level();
                    }
                }
            }
            return number && level;
        }

        private void savedData() {
            Set<Class<?>> own = Collections.newSetFromMap(new IdentityHashMap<>());
            Collections.addAll(own, owner);
            for (ServerLevel level : server.getAllLevels()) {
                for (Field f : RawReflect.fields(net.minecraft.world.level.storage.DimensionDataStorage.class)) {
                    if (!(get(f, level.getDataStorage()) instanceof Map<?, ?> loaded)) {
                        continue;
                    }
                    for (Map.Entry<?, ?> e : new ArrayList<Map.Entry<?, ?>>(loaded.entrySet())) {
                        if (e.getValue() instanceof SavedData data && own.contains(data.getClass())) {
                            levels.put(data, level);
                            names.put(data, String.valueOf(e.getKey()));
                        }
                    }
                }
            }
        }

        /** The boss itself, or a record of it. */
        private boolean carriesId(Object o) {
            if (o == null || o instanceof Entity || o instanceof Level || foreign(o.getClass())) {
                return false;
            }
            if (nameless != null) {
                return nameless.test(o) || family != null && family.isInstance(o) && pointsToNameless(o);
            }
            if (whole && named(o) != null && ids.contains(named(o))) {
                return true;
            }
            boolean carries = false;
            for (IdPlace f : IDS.get(o.getClass())) {
                if ((Object) f.of(o) instanceof UUID named) {
                    if (ids.contains(named)) {
                        carries = true;
                    } else if (isSomebody(named)) {
                        return false; // somebody else's record, which only mentions the boss
                    }
                }
            }
            return carries;
        }

        /** Its shots, its parts: without it they would be left with nobody. */
        private boolean pointsToNameless(Object o) {
            for (Field f : INSTANCE.get(o.getClass())) {
                Object v = f.getType().isArray() ? null : get(f, o);
                if (v != null && v != o && family.isInstance(v) && nameless.test(v)) {
                    return true;
                }
            }
            return false;
        }

        /** Whoever still has it in hand is told so in the way its mod does it, and its bar goes. */
        private void over(Object o) {
            if (nameless == null || o == null || !carriesId(o)) {
                return;
            }
            cuts.add(() -> {
                for (Class<?> c = o.getClass(); c != null && !foreign(c); c = c.getSuperclass()) {
                    for (Field f : RawReflect.fields(c)) {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        if (f.getType() == boolean.class && com.hmbre.agent.Verbs.ended(f.getName())) {
                            replaceQuietly(o, f, true);
                        } else if (server != null
                                && get(f, o) instanceof net.minecraft.server.level.ServerBossEvent bar) {
                            bar.removeAllPlayers();
                        }
                    }
                }
            });
        }

        private boolean isSomebody(UUID named) {
            return asked.computeIfAbsent(named, somebody::test);
        }

        private Level levelOf(Object o) {
            return levelIn(o);
        }

        /** Whether an entry is on this sweep's side of the game. */
        private boolean mine(Object value) {
            Level level = levelOf(value);
            if (level == null) {
                return !sharedWithServer; // the server has dealt with what names no side
            }
            return level.isClientSide() == (server == null);
        }

        private boolean goes(Object key, Object value) {
            if (body != null) {
                if (key instanceof UUID named && pointsToBody(value)) {
                    links.add(named);
                }
                return false;
            }
            if (!(key instanceof UUID named && ids.contains(named) || carriesId(key) || carriesId(value))
                    || !mine(value) || key instanceof UUID other && !ids.contains(other) && isSomebody(other)) {
                return false;
            }
            what.merge((value == null ? key : value).getClass().getName(), 1, Integer::sum);
            over(value);
            if (whole) {
                note(key);
                note(value);
                blocks.add(within, value);
            }
            if (server != null) {
                cuts.add(() -> BodyRecords.hideBars(server, value));
            }
            if (carriesId(value) && (levelOf(value) != null || proven && within != null || sure)) {
                for (IdPlace f : IDS.get(value.getClass())) {
                    if ((Object) f.of(value) instanceof UUID named && ids.contains(named)) {
                        living.add(named);
                        kinds.put(value.getClass(), f);
                    }
                }
            }
            return true;
        }

        private void visit(Object o, Object holder, Field field) {
            if (o instanceof ClassLoader loader) {
                enter(loader);
                return;
            }
            if (o instanceof long[] numbers) {
                numbers(numbers);
                return;
            }
            if (whole && o != null && (o instanceof UUID id ? ids.contains(id) && mine(holder) : !seen.contains(o)
                    && !(o instanceof Map<?, ?>) && !(o instanceof Collection<?>) && carriesId(o) && mine(o))) {
                empty(o, holder, field);
                return;
            }
            if (o == null || o instanceof String || o instanceof Class<?>
                    || o instanceof Thread || o instanceof Entity || o instanceof Level
                    || o instanceof MinecraftServer || !seen.add(o)) {
                return;
            }
            try {
                if (!foreign(o.getClass())) {
                    enter(o.getClass().getClassLoader());
                }
                if (o instanceof Map<?, ?> map) {
                    map(map, holder, field);
                } else if (o instanceof Collection<?> collection) {
                    collection(collection, holder, field);
                } else if (o instanceof Object[] array) {
                    array(array, holder, field);
                } else if (o instanceof Reference<?> ref) {
                    visit(ref.get(), null, null);
                } else if (o instanceof java.util.concurrent.atomic.AtomicReference<?> ref) {
                    visit(ref.get(), ref, null);
                } else if (!foreign(o.getClass()) && !carriesId(o)) {
                    queue.add(o);
                }
            } catch (Throwable ignored) {
                // a container that does not want to be read
            }
        }

        /** The boss, or a note of it, in a place of its own. */
        private void empty(Object o, Object holder, Field field) {
            note(o);
            over(o);
            what.merge(o.getClass().getName(), 1, Integer::sum);
            if (o instanceof SavedData data) {
                ServerLevel filedIn = levels.get(o);
                places.add(names.containsKey(o) ? new Place(filedIn, null, names.get(o)) : new Place(o, null));
                queue.add(o); // its lists may hold more
                seen.add(o);
                cuts.add(() -> {
                    if (server != null) {
                        BossBlocks.take(server, data, filedIn);
                    }
                    asNew(data);
                    done++;
                });
                return;
            }
            boolean ref = field == null && holder instanceof java.util.concurrent.atomic.AtomicReference<?>;
            if (field == null && !ref) {
                return;
            }
            Place place = new Place(holder, field);
            places.add(place);
            cuts.add(() -> {
                try {
                    place.set(o instanceof UUID ? null : nobody(o.getClass()));
                } catch (Throwable t) { // held for good: then it forgets whose it is
                    for (IdPlace f : IDS.get(o.getClass())) {
                        if ((Object) f.of(o) instanceof UUID id && ids.contains(id)) {
                            f.forget(o);
                        }
                    }
                }
                Object left = place.get();
                if (left == o && (o instanceof UUID || carriesId(o))) {
                    // a page of a closed book: it cannot be emptied, nor watched for a return
                    places.remove(place);
                } else {
                    done++;
                }
            });
        }

        /** What a mod puts where there is no boss: the constant it made for that, or nothing. */
        private Object nobody(Class<?> type) {
            for (Field f : RawReflect.fields(type)) {
                if (Modifier.isStatic(f.getModifiers()) && Modifier.isFinal(f.getModifiers()) && f.getType() == type
                        && get(f, null) != null && !carriesId(get(f, null))) {
                    return get(f, null);
                }
            }
            return null;
        }

        /**
         * Save data that is the boss itself becomes what it is in a world that never had one. Its lists
         * stay: they may be about others, and the entries of this boss go one by one.
         */
        private void asNew(SavedData data) {
            Object fresh = null;
            try {
                var make = data.getClass().getDeclaredConstructor();
                RawReflect.open(make);
                fresh = make.newInstance();
            } catch (Throwable t) {
                for (var m : RawReflect.methods(data.getClass())) {
                    if (fresh == null && Modifier.isStatic(m.getModifiers()) && m.getReturnType() == data.getClass()
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == net.minecraft.nbt.CompoundTag.class) {
                        try {
                            RawReflect.open(m);
                            fresh = m.invoke(null, new net.minecraft.nbt.CompoundTag());
                        } catch (Throwable ignored) {
                            // does not come without content
                        }
                    }
                }
            }
            for (Class<?> c = data.getClass(); c != null && !foreign(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Object now = get(f, data);
                    if (lists) {
                        try {
                            if (now instanceof Map<?, ?> map) {
                                map.clear();
                            } else if (now instanceof Collection<?> list) {
                                list.clear();
                            }
                        } catch (Throwable ignored) {
                            // a list that is never written to
                        }
                    }
                    if (fresh == null ? now instanceof UUID id && ids.contains(id)
                            : !(now instanceof Map<?, ?> || now instanceof Collection<?> || now instanceof Object[])) {
                        replaceQuietly(data, f, fresh == null ? null : get(f, fresh));
                    }
                }
            }
            for (IdPlace f : IDS.get(data.getClass())) {
                if ((Object) f.of(data) instanceof UUID id && ids.contains(id)) {
                    f.forget(data);
                }
            }
            data.setDirty();
        }

        private static void replaceQuietly(Object holder, Field f, Object value) {
            try {
                f.set(holder, value);
            } catch (Throwable ignored) {
                // a record's, or a constant
            }
        }

        /** A record kept as bare numbers: without its id it is nobody's. */
        private void numbers(long[] a) {
            if (body != null || ids.isEmpty() || a.length > 1 << 20) {
                return;
            }
            for (int i = 0; i + 1 < a.length; i++) {
                if ((a[i] | a[i + 1]) != 0L && ids.contains(new UUID(a[i], a[i + 1]))) {
                    int at = i;
                    what.merge("long[]", 1, Integer::sum);
                    cuts.add(() -> {
                        a[at] = 0L;
                        a[at + 1] = 0L;
                        done++;
                    });
                }
            }
        }

        private void home(Object list, Object value) {
            if (value != null && kinds.containsKey(value.getClass())) {
                homes.add(list);
                if (within != null || sure) {
                    filed.add(list);
                }
            }
        }

        private void map(Map<?, ?> map, Object holder, Field field) {
            List<Object> keys = new ArrayList<>();
            for (Map.Entry<?, ?> e : new ArrayList<Map.Entry<?, ?>>(map.entrySet())) {
                if (whole && e.getValue() instanceof SavedData) {
                    visit(e.getValue(), null, null); // taken out, it would be read from the disk again
                } else if (goes(e.getKey(), e.getValue())) {
                    keys.add(e.getKey());
                    home(map, e.getValue());
                } else {
                    visit(e.getKey(), null, null);
                    visit(e.getValue(), null, null);
                }
            }
            if (keys.isEmpty()) {
                return;
            }
            SavedData data = filing;
            cuts.add(() -> {
                for (Object key : keys) {
                    try {
                        map.remove(key);
                    } catch (Throwable ignored) {
                    }
                }
                if (data != null) {
                    data.setDirty();
                }
                boolean left = keys.stream().anyMatch(map::containsKey);
                if (!left) {
                    shutTheDoor(map, holder, field);
                } else if (!ContainerRewrite.removeWithin(map, keys)) {
                    replace(holder, field, ContainerRewrite.filteredCopy(map, k -> !keys.contains(k), v -> true));
                }
                done += keys.size();
            });
        }

        private void shutTheDoor(Map<?, ?> map, Object holder, Field field) {
            Map<Object, Object> guarded = shut && (sure || homes.contains(map)) ? Doors.guard(map) : null;
            if (guarded == null) {
                return;
            }
            if (field == null && holder instanceof java.util.concurrent.atomic.AtomicReference<?>) {
                @SuppressWarnings("unchecked")
                var ref = (java.util.concurrent.atomic.AtomicReference<Object>) holder;
                if (!ref.compareAndSet(map, guarded)) {
                    return;
                }
            } else if (field == null || !field.getType().isInstance(guarded)
                    || !ContainerRewrite.write(field, holder, guarded)) {
                return;
            }
            boolean home = homes.remove(map);
            if (home) {
                homes.add(guarded);
            }
            replaced.add(map);
            if (filed.remove(map)) {
                filed.add(guarded);
            }
        }

        private void collection(Collection<?> collection, Object holder, Field field) {
            Set<Object> out = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object e : collection.toArray()) {
                if (goes(e, e instanceof UUID ? null : e)) {
                    out.add(e);
                    home(collection, e);
                } else {
                    visit(e, null, null);
                }
            }
            if (out.isEmpty()) {
                return;
            }
            SavedData data = filing;
            cuts.add(() -> {
                try {
                    collection.removeIf(out::contains);
                } catch (Throwable ignored) {
                }
                if (data != null) {
                    data.setDirty();
                }
                boolean left = false;
                for (Object e : collection.toArray()) {
                    left |= out.contains(e);
                }
                if (left && !ContainerRewrite.removeWithin(collection, out)) {
                    replace(holder, field, ContainerRewrite.filteredCopy(collection, k -> true, v -> !out.contains(v)));
                }
                done += out.size();
            });
        }

        private void array(Object[] array, Object holder, Field field) {
            List<Object> keep = new ArrayList<>();
            boolean gaps = false;
            int out = 0;
            for (Object e : array) {
                if (e != null && goes(e, e instanceof UUID ? null : e)) {
                    out++;
                } else {
                    gaps |= e == null;
                    keep.add(e);
                    visit(e, null, null);
                }
            }
            if (out == 0) {
                return;
            }
            int count = out;
            // a list kept by hand gets shorter; an array of slots gets an empty slot
            boolean list = field != null && !gaps && !Modifier.isFinal(field.getModifiers());
            cuts.add(() -> {
                if (list) {
                    Object[] shorter = (Object[]) Array.newInstance(array.getClass().getComponentType(), keep.size());
                    replace(holder, field, keep.toArray(shorter));
                } else {
                    Set<Object> kept = Collections.newSetFromMap(new IdentityHashMap<>());
                    kept.addAll(keep);
                    for (int i = 0; i < array.length; i++) {
                        if (!kept.contains(array[i])) {
                            array[i] = null;
                        }
                    }
                }
                done += count;
            });
        }

        private static void replace(Object holder, Field field, Object value) {
            if (field == null || value == null) {
                return;
            }
            try {
                field.set(holder, value);
            } catch (Throwable t) {
            }
        }
    }
}
