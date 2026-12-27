package com.hmbre.verify;

import com.hmbre.util.LoadedClasses;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Finds bosses that are no entity, not even for show: their mod only keeps a record of them and
 * sends pictures.
 *
 * <p>What gives such a boss away is its bar, which the game itself draws. A bar the player sees and
 * that no entity, raid, dragon fight or command stands behind leads to the mod that holds it. Of
 * that mod's records one is a boss when it states an id that is nobody else's, a place near the
 * player in the same dimension, <em>and goes on changing by itself</em>. The last tells it from
 * a waypoint, a claim or a grave, which look the same and lie still.</p>
 *
 * <p>A record may also show its boss as blocks ({@link BossBlocks}). Together with the bar that is
 * proof enough, and it need not even have an id.</p>
 *
 * <p>The search is spread over ticks, {@link #SLICE} each, and lists of classes are drawn up on
 * another thread: nothing is to be felt of it. {@link CoreEraser} does the ending.</p>
 */
public final class BodilessBosses {

    private static final long SLICE = 4_000_000L;
    private static final int MAX_NODES = 600_000;
    /** Between the two looks. */
    private static final int PAUSE = 5;
    private static final double REACH = 512.0;

    private static final ClassValue<Field[]> REFERENCES = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()
                            && f.getType() != String.class) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    /** Every instance field, of the game's classes as well. */
    private static final ClassValue<Field[]> BARS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers()) && BossEvent.class.isAssignableFrom(f.getType())) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private static final ClassValue<Field[]> VALUES = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                Arrays.stream(RawReflect.fields(c)).filter(f -> !Modifier.isStatic(f.getModifiers()))
                        .forEach(out::add);
            }
            return out.toArray(new Field[0]);
        }
    };

    /** Server thread only. */
    private static final List<Hunt> HUNTS = new ArrayList<>();

    private BodilessBosses() {}

    // ------------------------------------------------------------------ the bars

    /** Of these bars those that nothing known to the game stands behind. */
    public static Set<UUID> unexplained(ServerLevel level, BlockPos at, Collection<UUID> bars) {
        Set<UUID> left = new LinkedHashSet<>(bars);
        level.getServer().getCustomBossEvents().getEvents().forEach(b -> left.remove(b.getId()));
        explain(level.getRaidAt(at), left);
        explain(level.getDragonFight(), left);
        if (!left.isEmpty()) {
            for (Entity e : level.getAllEntities()) {
                explain(e, left);
            }
        }
        return left;
    }

    /**
     * A boss of this mod has just been ended. If it was the one its bar was for, the mod has no more
     * reason to touch the bar and it would stay on the screen: it is taken from everybody. A bar that
     * is for another boss is shown again by its mod.
     */
    static void hideLeftBars(ServerLevel level, Class<?>[] owner) {
        LEFT_BARS.removeIf(b -> b.level == level && b.walk.roots.containsAll(Arrays.asList(owner)));
        LEFT_BARS.add(new LeftBars(level, owner));
    }

    /** Server thread only. */
    private static final List<LeftBars> LEFT_BARS = new ArrayList<>();

    private static final class LeftBars {
        /** Its mod takes a moment to notice that the boss is gone. */
        static final int WAIT = 20;

        final ServerLevel level;
        final Walk walk;
        final Map<UUID, ServerBossEvent> bars = new HashMap<>();
        int age;

        LeftBars(ServerLevel level, Class<?>[] owner) {
            this.level = level;
            walk = new Walk(level.getServer(), (o, root) -> {
                if (o instanceof ServerBossEvent bar && !bar.getPlayers().isEmpty()) {
                    bars.put(bar.getId(), bar);
                }
            });
            walk.only = Collections.newSetFromMap(new IdentityHashMap<>());
            Collections.addAll(walk.only, owner);
            walk.only.forEach(walk::root);
        }

        /** @return true when done */
        boolean step() {
            if (++age < WAIT || !walk.go(System.nanoTime() + SLICE)) {
                return false;
            }
            for (UUID id : unexplained(level, BlockPos.ZERO, bars.keySet())) {
                bars.get(id).removeAllPlayers();
            }
            return true;
        }
    }

    private static void explain(Object holder, Set<UUID> bars) {
        if (holder == null) {
            return;
        }
        for (Field f : BARS.get(holder.getClass())) {
            if (CoreEraser.get(f, holder) instanceof BossEvent bar) {
                bars.remove(bar.getId());
            }
        }
    }

    /**
     * Looks for what is behind these bars and ends it. Without a bar, or when it leads nowhere, the
     * records of all mods are gone through: a mod may draw a bar of its own, which the game knows
     * nothing of. Returns at once.
     */
    public static void hunt(ServerLevel level, Vec3 origin, ServerPlayer by, Set<UUID> bars) {
        if (HUNTS.stream().noneMatch(h -> h.then == null && h.by == by)) {
            HUNTS.add(new Hunt(level, origin, by, bars));
        }
    }

    /**
     * The same among the mods these bodies belonged to and nowhere else: what was cleared away may have
     * been the doing of a boss that has no body just now.
     */
    public static void huntKin(ServerLevel level, Vec3 origin, ServerPlayer by, Set<Class<?>> bodies) {
        Set<Class<?>> kin = new HashSet<>(bodies);
        kin.removeIf(c -> !LoadedClasses.isOfAMod(c));
        if (!kin.isEmpty() && HUNTS.stream().noneMatch(h -> h.then == null && h.by == by)) {
            HUNTS.add(new Hunt(level, origin, by, Set.of(), kin));
        }
    }

    /** A place a record was found in: it, or what has replaced it there since. */
    public static final class Source {
        private final Reference<Object> record;
        /** What held it: an object, or the class with the static field. */
        private final Reference<Object> holder;

        private Source(Object record, Object holder) {
            this.record = new java.lang.ref.WeakReference<>(record);
            this.holder = holder == null ? null : new java.lang.ref.WeakReference<>(holder);
        }

        /** What is on record there about {@code who} at this moment. */
        public List<Object> now(UUID who) {
            List<Object> out = new ArrayList<>();
            Object h = holder == null ? null : holder.get();
            if (h == null) {
                Object o = record.get();
                if (o != null && who.equals(CoreEraser.named(o))) {
                    out.add(o);
                }
                return out;
            }
            for (Field f : h instanceof Class<?> c ? LoadedClasses.statics(c) : REFERENCES.get(h.getClass())) {
                gather(CoreEraser.get(f, h instanceof Class<?> ? null : h), who, out, 0);
            }
            return out;
        }

        private static void gather(Object o, UUID who, List<Object> out, int depth) {
            try {
                if (o instanceof Reference<?> ref) {
                    o = ref.get();
                } else if (o instanceof AtomicReference<?> ref) {
                    o = ref.get();
                }
                Collection<?> many = o instanceof Map<?, ?> map ? map.values() : o instanceof Collection<?> some ? some
                        : o instanceof Object[] array ? Arrays.asList(array) : null;
                if (many == null) {
                    if (o != null && who.equals(CoreEraser.named(o))) {
                        out.add(o);
                    }
                } else if (depth < 2 && many.size() <= 1024) {
                    for (Object e : many.toArray()) {
                        gather(e, who, out, depth + 1);
                    }
                }
            } catch (Throwable ignored) {
                // a container that does not want to be read
            }
        }
    }

    /**
     * Looks for what is behind these bars, or without any for whatever is on record near here, and
     * only tells of it; nothing is ended. Returns at once,
     * {@code then} is called some ticks later in any case.
     */
    public static void find(ServerLevel level, Vec3 origin, Set<UUID> bars,
            java.util.function.Consumer<Map<UUID, List<Source>>> then) {
        Hunt h = new Hunt(level, origin, null, bars);
        h.then = then;
        h.open = bars.isEmpty();
        HUNTS.add(h);
    }

    /** @param whole not made up of the ends of two others */
    public record Place(Vec3 at, boolean whole) {}

    /** Every place a record may mean, always in the same order. */
    public static List<Place> placesOf(Object o) {
        List<Place> out = new ArrayList<>();
        double[] row = new double[3];
        int n = 0;
        int run = 0;
        for (Field f : VALUES.get(o.getClass())) {
            Object v = CoreEraser.get(f, o);
            Double d = v instanceof Double plain && f.getType() == double.class ? plain
                    : v instanceof Long bits && f.getType() == long.class ? Hunt.coordinate(bits) : null;
            if (d == null) {
                n = 0;
                run = 0;
                if (v instanceof Vec3 p) {
                    out.add(new Place(p, true));
                }
                continue;
            }
            if (n == 3) {
                row[0] = row[1];
                row[1] = row[2];
                n = 2;
            }
            row[n++] = d;
            run++;
            if (n == 3) {
                out.add(new Place(new Vec3(row[0], row[1], row[2]), run % 3 == 0));
            }
        }
        return out;
    }

    /** Whether a record says that it is about this level. */
    public static boolean isIn(Object o, ServerLevel level) {
        for (Field f : VALUES.get(o.getClass())) {
            if (names(CoreEraser.get(f, o), level)) {
                return true;
            }
        }
        return false;
    }

    private static boolean names(Object v, ServerLevel level) {
        return v == level || v instanceof Level l && l.dimension() == level.dimension()
                || v instanceof ResourceKey<?> key && key == level.dimension()
                || (v instanceof String || v instanceof net.minecraft.resources.ResourceLocation)
                && level.dimension().location().toString().equals(v.toString());
    }

    /** All its numbers. */
    public static String stateOf(Object o) {
        StringBuilder state = new StringBuilder();
        for (Field f : VALUES.get(o.getClass())) {
            if (f.getType().isPrimitive() || Number.class.isAssignableFrom(f.getType())) {
                state.append(CoreEraser.get(f, o)).append(' ');
            }
        }
        return state.toString();
    }

    public static void tick() {
        BlockNotes.tick();
        BossBlocks.tick();
        LEFT_BARS.removeIf(LeftBars::step);
        for (Hunt h : List.copyOf(HUNTS)) {
            boolean over;
            long t0 = System.nanoTime();
            Stage stage = h.stage;
            try {
                over = h.step(t0 + (h.then == null ? SLICE : SLICE / 2));
            } catch (Throwable t) {
                over = true;
            }
            h.note(System.nanoTime() - t0, stage);
            if (over && h.then != null) {
                HUNTS.remove(h);
                h.then.accept(h.found);
            } else if (over && !h.open && h.ended == 0) {
                h.widen();
            } else if (over) {
                HUNTS.remove(h);
            }
        }
    }

    public static void onServerStopped() {
        HUNTS.clear();
        BlockNotes.clear();
        BossBlocks.clear();
        LEFT_BARS.clear();
    }

    // ------------------------------------------------------------------ one search

    private enum Stage { LIST, SURFACE, DEPTH, FIRST_LOOK, WAIT, SECOND_LOOK }

    private static final class Hunt {
        final ServerLevel level;
        final Vec3 origin;
        final ServerPlayer by;
        final Set<UUID> wanted;
        final Map<UUID, Boolean> somebody = new HashMap<>();
        /** Found bars with the class they hang on. */
        final Map<ServerBossEvent, Class<?>> bars = new IdentityHashMap<>();
        /** One class of each mod, with all of its classes. */
        final Map<Class<?>, Class<?>[]> owners = new IdentityHashMap<>();
        final CompletableFuture<Class<?>[]> list;
        CompletableFuture<Void> ownersKnown;
        Class<?>[] classes;
        Stage stage = Stage.LIST;
        int at;
        int wait;
        Walk walk;
        Map<UUID, Set<String>> before = Map.of();
        Map<UUID, Class<?>> records = new HashMap<>();
        /** No bar to go by: a record has to show more of a being then. */
        boolean open;
        int ended;
        /** Set when the bosses are only asked for. */
        java.util.function.Consumer<Map<UUID, List<Source>>> then;
        final Map<UUID, List<Source>> sources = new HashMap<>();
        Map<UUID, List<Source>> found = Map.of();
        /** Records with a place and blocks for a body; these need neither an id nor to change. */
        final Set<SavedData> inBlocks = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<UUID> beings = new HashSet<>();
        final Map<UUID, Set<List<Double>>> spots = new HashMap<>();
        Map<UUID, Set<String>> states = new HashMap<>();
        int steps;
        long spent;
        long longest;
        Stage longestAt = Stage.LIST;

        Hunt(ServerLevel level, Vec3 origin, ServerPlayer by, Set<UUID> wanted) {
            this(level, origin, by, wanted, null);
        }

        Hunt(ServerLevel level, Vec3 origin, ServerPlayer by, Set<UUID> wanted, Set<Class<?>> kin) {
            this.level = level;
            this.origin = origin;
            this.by = by;
            this.wanted = new HashSet<>(wanted);
            this.open = kin != null;
            this.list = CompletableFuture.supplyAsync(() -> (kin == null ? Arrays.stream(LoadedClasses.all())
                    : kin.stream().map(OwnerClasses::near).flatMap(Arrays::stream).distinct())
                    .filter(BodilessBosses::ofAMod).toArray(Class<?>[]::new));
        }

        void widen() {
            open = true;
            stage = Stage.LIST;
            wait = 0;
            before = Map.of();
            records = new HashMap<>();
            spots.clear();
        }

        void note(long nanos, Stage at) {
            steps++;
            spent += nanos;
            if (nanos > longest) {
                longest = nanos;
                longestAt = at;
            }
        }

        boolean step(long until) {
            switch (stage) {
                case LIST -> {
                    if (list.isDone()) {
                        classes = list.join();
                        if (open) {
                            return look(Stage.FIRST_LOOK);
                        }
                        stage = wanted.isEmpty() ? Stage.LIST : Stage.SURFACE;
                        return wanted.isEmpty(); // no bar at all
                    }
                }
                case SURFACE -> {
                    for (; at < classes.length; at++) {
                        if ((at & 63) == 0 && System.nanoTime() > until) {
                            return false;
                        }
                        surface(classes[at]);
                    }
                    if (!wanted.isEmpty()) {
                        walk = new Walk(level.getServer(), (o, root) -> {
                            if (o instanceof ServerBossEvent bar) {
                                bar(bar, root);
                            }
                        });
                        Arrays.stream(classes).forEach(walk::root);
                        stage = Stage.DEPTH;
                    } else {
                        return look(Stage.FIRST_LOOK);
                    }
                }
                case DEPTH -> {
                    if (!wanted.isEmpty() && !walk.go(until)) {
                        return false;
                    }
                    return look(Stage.FIRST_LOOK);
                }
                case FIRST_LOOK -> {
                    if (!walk.go(until)) {
                        return false;
                    }
                    before = states;
                    if (!inBlocks.isEmpty()) {
                        end();
                        return true;
                    }
                    stage = Stage.WAIT;
                    return before.isEmpty() && nothing();
                }
                case WAIT -> {
                    if (++wait >= PAUSE) {
                        return look(Stage.SECOND_LOOK);
                    }
                }
                case SECOND_LOOK -> {
                    if (!walk.go(until)) {
                        return false;
                    }
                    end();
                    return true;
                }
            }
            return false;
        }

        private void surface(Class<?> c) {
            for (Field f : LoadedClasses.statics(c)) {
                Object v = CoreEraser.get(f, null);
                if (v instanceof ServerBossEvent bar) {
                    bar(bar, c);
                }
            }
        }

        private void bar(ServerBossEvent bar, Class<?> root) {
            if (wanted.remove(bar.getId())) {
                bars.put(bar, root);
            }
        }

        private boolean nothing() {
            return true;
        }

        /** Goes through the mods the bars belong to. */
        private boolean look(Stage next) {
            if (!open && bars.isEmpty()) {
                return true;
            }
            if (open) {
                return lookThrough(Arrays.asList(classes), next);
            }
            if (ownersKnown == null) {
                List<Class<?>> roots = List.copyOf(bars.values());
                ownersKnown = CompletableFuture.runAsync(() -> {
                    for (Class<?> root : roots) {
                        if (owners.values().stream().noneMatch(all -> Arrays.asList(all).contains(root))) {
                            owners.put(root, OwnerClasses.of(root));
                        }
                    }
                });
            }
            if (!ownersKnown.isDone()) {
                return false; // asked again next tick
            }
            ownersKnown.join();
            List<Class<?>> all = new ArrayList<>();
            owners.values().forEach(some -> Collections.addAll(all, some));
            return lookThrough(all, next);
        }

        private boolean lookThrough(Collection<Class<?>> theirs, Stage next) {
            states = new HashMap<>();
            sources.clear();
            walk = new Walk(level.getServer(), (o, root) -> record(o));
            Set<Class<?>> own = Collections.newSetFromMap(new IdentityHashMap<>());
            own.addAll(theirs);
            own.forEach(walk::root);
            walk.only = own;
            stage = next;
            return false;
        }

        private void record(Object o) {
            if (!open && then == null && o instanceof SavedData data && !inBlocks.contains(data) && isHere(o)
                    && BossBlocks.standsFor(level, o)) {
                inBlocks.add(data);
            }
            UUID id = CoreEraser.named(o);
            if (id == null || !isHere(o)
                    || somebody.computeIfAbsent(id, x -> CoreEraser.belongsToSomebody(level.getServer(), x))) {
                return;
            }
            if (open) {
                if (Arrays.stream(VALUES.get(o.getClass())).filter(f -> f.getType() == float.class).count() >= 2) {
                    beings.add(id); // it looks somewhere
                }
                Set<List<Double>> known = spots.computeIfAbsent(id, k -> new HashSet<>());
                known.add(List.copyOf(place));
            }
            states.computeIfAbsent(id, k -> new HashSet<>()).add(stateOf(o));
            if (then != null) {
                List<Source> known = sources.computeIfAbsent(id, k -> new ArrayList<>());
                if (known.size() < 8) {
                    known.add(new Source(o, walk.holder));
                }
            }
            // save data leads to the mod after a restart, too
            if (!(records.get(id) != null && SavedData.class.isAssignableFrom(records.get(id)))) {
                records.put(id, o.getClass());
            }
        }

        /** Says where it is, and that is in this level and not far. */
        private boolean isHere(Object o) {
            boolean dimension = false;
            boolean near = false;
            place.clear();
            double[] row = new double[3];
            int n = 0;
            for (Field f : VALUES.get(o.getClass())) {
                Object v = CoreEraser.get(f, o);
                Double d = v instanceof Double plain && f.getType() == double.class ? plain
                        : v instanceof Long bits && f.getType() == long.class ? coordinate(bits) : null;
                if (d != null) {
                    if (n == 3) {
                        row[0] = row[1];
                        row[1] = row[2];
                        n = 2;
                    }
                    row[n++] = d;
                    // three zeros are a row of counters as well
                    if (n == 3 && near(row[0], row[2]) && (v instanceof Double || row[0] != 0 || row[1] != 0 || row[2] != 0)) {
                        near = true;
                        Collections.addAll(place, row[0], row[1], row[2]);
                    }
                    continue;
                }
                n = 0;
                if (v instanceof Vec3 p) {
                    near |= near(p.x, p.z);
                } else if (v instanceof BlockPos p) {
                    near |= near(p.getX(), p.getZ());
                } else {
                    dimension |= names(v, level);
                }
            }
            return dimension && near;
        }

        /** Where the last record looked at said it is. */
        private final List<Double> place = new ArrayList<>();

        /** A number that is a coordinate written down bit by bit; counters and ids make no sense as one. */
        private static Double coordinate(long bits) {
            double d = Double.longBitsToDouble(bits);
            return bits == 0L || Math.abs(d) > 1.0E-4 && Math.abs(d) < 3.0E7 ? d : null;
        }

        private boolean near(double x, double z) {
            return Math.abs(x - origin.x) <= REACH && Math.abs(z - origin.z) <= REACH;
        }

        private void end() {
            Set<UUID> alive = new LinkedHashSet<>();
            states.forEach((id, now) -> {
                if (before.containsKey(id) && !before.get(id).equals(now)
                        && (!open || beings.contains(id) || spots.get(id).size() > 1)) {
                    alive.add(id);
                }
            });
            for (SavedData data : inBlocks) {
                CoreEraser.endRecord(level.getServer(), data, level);
                ended++;
            }
            if (alive.isEmpty() && inBlocks.isEmpty()) {
                nothing();
                return;
            }
            if (then != null) {
                found = new HashMap<>(sources);
                found.keySet().retainAll(alive);
                return;
            }
            for (UUID id : alive) {
                Class<?> anchor = records.get(id);
                Class<?>[] owner = owners.values().stream().filter(all -> Arrays.asList(all).contains(anchor))
                        .findFirst().orElseGet(() -> OwnerClasses.of(anchor));
                ended += CoreEraser.endBodiless(level.getServer(), anchor, owner, Set.of(id), "bar");
            }
            if (ended > 0) {
                bars.keySet().forEach(ServerBossEvent::removeAllPlayers);
            }
        }
    }

    private static boolean ofAMod(Class<?> c) {
        return LoadedClasses.isOfAMod(c) && !CoreEraser.foreign(c);
    }

    // ------------------------------------------------------------------ everything a mod holds

    /** Goes through all objects reachable from the static fields of classes, a little at a time. */
    private static final class Walk {
        private record Step(Object o, Class<?> root) {}

        private final java.util.function.BiConsumer<Object, Class<?>> found;
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<Step> queue = new ArrayDeque<>();
        private final ArrayDeque<Class<?>> roots = new ArrayDeque<>();
        private final MinecraftServer server;
        private boolean saved;
        /** What the object being reported hangs on: an object, a class, or null for save data. */
        Object holder;
        /** Whose save data is looked at; null for everybody's. */
        Set<Class<?>> only;

        Walk(MinecraftServer server, java.util.function.BiConsumer<Object, Class<?>> found) {
            this.server = server;
            this.found = found;
        }

        void root(Class<?> c) {
            roots.add(c);
        }

        /** @return true when there is nothing left */
        boolean go(long until) {
            if (!saved) {
                saved = true;
                saveData();
            }
            for (int n = 1; seen.size() < (Revivers.used() ? 5 * MAX_NODES : MAX_NODES); n++) {
                if ((n & 63) == 0 && System.nanoTime() > until) {
                    return false;
                }
                Step s = queue.poll();
                if (s != null) {
                    holder = s.o;
                    for (Field f : REFERENCES.get(s.o.getClass())) {
                        visit(CoreEraser.get(f, s.o), s.root);
                    }
                } else if (!roots.isEmpty()) {
                    Class<?> c = roots.poll();
                    holder = c;
                    for (Field f : LoadedClasses.statics(c)) {
                        visit(CoreEraser.get(f, null), c);
                    }
                } else {
                    return true;
                }
            }
            return true;
        }

        private void saveData() {
            for (ServerLevel level : server.getAllLevels()) {
                for (Field f : RawReflect.fields(DimensionDataStorage.class)) {
                    if (CoreEraser.get(f, level.getDataStorage()) instanceof Map<?, ?> loaded) {
                        for (Object data : new ArrayList<Object>(loaded.values())) {
                            if (data instanceof SavedData
                                    && (only == null ? ofAMod(data.getClass()) : only.contains(data.getClass()))) {
                                visit(data, data.getClass());
                            }
                        }
                    }
                }
            }
        }

        private void visit(Object o, Class<?> root) {
            if (o == null || o instanceof String || o instanceof Number || o instanceof UUID || o instanceof Enum<?>
                    || o instanceof Class<?> || o instanceof ClassLoader || o instanceof Thread
                    || o instanceof Entity || o instanceof Level || o instanceof MinecraftServer) {
                return;
            }
            if (o instanceof ServerBossEvent) {
                found.accept(o, root);
                return;
            }
            boolean theirs = !CoreEraser.foreign(o.getClass());
            boolean holds = o instanceof Map<?, ?> || o instanceof Collection<?> || o instanceof Object[]
                    || o instanceof Reference<?> || o instanceof AtomicReference<?>;
            if (!theirs && !holds || !seen.add(o)) {
                return;
            }
            try {
                if (theirs) {
                    found.accept(o, root);
                    queue.add(new Step(o, root));
                }
                if (o instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> e : new ArrayList<Map.Entry<?, ?>>(map.entrySet())) {
                        visit(e.getKey(), root);
                        visit(e.getValue(), root);
                    }
                } else if (o instanceof Collection<?> list) {
                    for (Object e : list.toArray()) {
                        visit(e, root);
                    }
                } else if (o instanceof Object[] array) {
                    for (Object e : array) {
                        visit(e, root);
                    }
                } else if (o instanceof Reference<?> ref) {
                    visit(ref.get(), root);
                } else if (o instanceof AtomicReference<?> ref) {
                    visit(ref.get(), root);
                }
            } catch (Throwable ignored) {
                // a container that does not want to be read
            }
        }
    }
}
