package com.hmbre.verify;

import com.hmbre.event.EventAnchor;
import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.LevelAccess;
import com.hmbre.util.LiveStack;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The strongest erase of the OVERRIDE sword: it goes after whoever makes the body again.
 *
 * <p>{@link CoreEraser} and {@link Comebacks} look for a boss by what it is filed under: an id, a place.
 * One that hides both is not found that way. But it has to put its body back, and while it does so it is
 * at work on this very thread: {@link LiveStack} tells what the methods that lead to the new body are
 * working on. Whoever refers to the new body as it did to the erased one is meant as well, and whoever
 * bears the id in some other spelling.</p>
 *
 * <p>In this order, the next only if the body still comes back:</p>
 * <ol>
 *   <li>the individual is taken out of the lists of its mod; everybody else stays in them;</li>
 *   <li>the timed task that puts it back is cancelled;</li>
 *   <li>the thread its mod runs for it is asked to end, then ended;</li>
 *   <li>the event handler that puts it back is taken off the bus.</li>
 * </ol>
 *
 * <p>Fields are not emptied: a mod relies on its own singletons. Threads and handlers of the game, of
 * libraries and of other mods are never touched. All of it is in memory only and over with the game.</p>
 */
public final class Revivers {

    private static final int MAX_NODES = 4_000_000;
    private static final int FRAMES = 60;
    /** Between two searches for one kind. */
    private static final int WAIT = 4;
    private static final int LONGEST_WAIT = 400;
    /** Rounds without a find, after which the next stronger way is taken. */
    private static final int TASKS = 2;
    private static final int THREADS = 3;
    private static final int STOP = 6;
    private static final int HANDLERS = 8;

    /** Somebody at the door, and what the methods that brought them there were working on. */
    private record Caught(String kind, ServerLevel level, Entity body, List<LiveStack.Frame> by, Thread on) {}

    private static final class Kind {
        final Class<?> type;
        final List<Reference<Entity>> bodies = new ArrayList<>();
        final Set<UUID> ids = ConcurrentHashMap.newKeySet();
        final List<Caught> caught = new ArrayList<>();
        int since;
        int notBefore;
        int wait = WAIT;
        int rounds;
        int strong;

        Kind(Class<?> type) {
            this.type = type;
        }
    }

    private static final long KINDS_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, Kind>>lay(new ConcurrentHashMap<String, Kind>());

    private static com.hmbre.agent.Vault.Cell<Map<String, Kind>> KINDS() {
        return new com.hmbre.agent.Vault.Cell<>(KINDS_AT);
    }

    private static final long DOOR_AT =
            com.hmbre.agent.Vault.Cell.<ConcurrentLinkedQueue<Caught>>lay(new ConcurrentLinkedQueue<Caught>());

    private static com.hmbre.agent.Vault.Cell<ConcurrentLinkedQueue<Caught>> DOOR() {
        return new com.hmbre.agent.Vault.Cell<>(DOOR_AT);
    }

    private Revivers() {}

    /** Whether the strongest erase has been used since the game started: then searches go further, too. */
    static boolean used() {
        return !KINDS().get().isEmpty();
    }

    static void after(ServerLevel level, Entity body) {
        Kind kind = KINDS().get().computeIfAbsent(OwnerClasses.plainName(body.getClass()), k -> new Kind(body.getClass()));
        Seams.watch();
        kind.since = level.getServer().getTickCount();
        kind.rounds = 0;
        kind.strong = 0;
        kind.wait = WAIT;
        kind.notBefore = 0;
        note(kind, body);
        for (ServerLevel each : level.getServer().getAllLevels()) {
            watchLookup(each);
        }
    }

    private static void note(Kind kind, Entity body) {
        kind.bodies.removeIf(r -> r.get() == null || r.get() == body);
        kind.bodies.add(new WeakReference<>(body));
        if (kind.bodies.size() > 64) {
            kind.bodies.remove(0);
        }
        if (kind.ids.size() < 256) {
            kind.ids.add(body.getUUID());
        }
    }

    /** To be called on the way of whoever puts the body in, on any thread. */
    static void caught(ServerLevel level, Entity body) {
        String name = OwnerClasses.plainName(body.getClass());
        if (KINDS().get().containsKey(name) && DOOR().get().size() < 64) {
            DOOR().get().add(new Caught(name, level, body, LiveStack.here(FRAMES), Thread.currentThread()));
        }
    }

    /** One was found in the level, whoever put it there. */
    static void found(ServerLevel level, Entity body) {
        String name = OwnerClasses.plainName(body.getClass());
        Kind kind = KINDS().get().get(name);
        if (kind != null && DOOR().get().size() < 64 && kind.bodies.stream().noneMatch(r -> r.get() == body)) {
            DOOR().get().add(new Caught(name, level, body, List.of(), null));
        }
    }

    static void tick(MinecraftServer server) {
        if (KINDS().get().isEmpty()) {
            return;
        }
        int now = server.getTickCount();
        if (now % 20 == 0) {
            server.getAllLevels().forEach(Revivers::watchLookup);
        }
        for (Caught c; (c = DOOR().get().poll()) != null; ) {
            Kind kind = KINDS().get().get(c.kind);
            if (kind != null && kind.caught.size() < 16) {
                kind.caught.add(c);
            }
        }
        KINDS().get().forEach((name, kind) -> {
            // the ordinary search comes first; what it has ended does not come back
            if (kind.caught.isEmpty() || now < kind.notBefore || now - kind.since < 3) {
                return;
            }
            List<Caught> caught = new ArrayList<>(kind.caught);
            kind.caught.clear();
            for (Caught c : caught) {
                note(kind, c.body);
            }
            boolean done = false;
            try {
                done = round(server, name, kind, caught);
            } catch (Throwable t) {
            }
            // a boss that is made anew each time is not ended by taking it out again and again
            kind.rounds = done && ++kind.strong <= 6 ? 0 : kind.rounds + 1;
            kind.wait = done || kind.rounds <= HANDLERS ? WAIT : Math.min(kind.wait * 2, LONGEST_WAIT);
            kind.notBefore = now + kind.wait;
        });
    }

    private static boolean round(MinecraftServer server, String name, Kind kind, List<Caught> caught) {
        long t0 = System.nanoTime();
        Trail trail = new Trail(kind, caught);
        Search s = new Search(server, kind, trail);
        CoreEraser.undisturbed(s::run);
        String how = null;
        if (s.strong && kind.rounds < TASKS) {
            how = "let go of " + s.what;
        } else if (kind.rounds >= TASKS && s.cancel()) {
            how = "cancelled its timed task";
        } else if (kind.rounds >= THREADS && endThread(trail, kind.rounds >= STOP)) {
            how = "ended its thread";
        } else if (kind.rounds >= HANDLERS && trail.detach()) {
            how = "took its handler off the bus";
        } else if (s.strong) {
            how = "let go of " + s.what;
        }
        return how != null;
    }

    // ------------------------------------------------------------------ who it was

    /** The part of the mod that was at work when the bodies came. */
    private static final class Trail {
        private final Set<Object> objects = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Of those the ones a loop was just at. */
        private final Set<Object> current = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Object> tasks = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Where the way to the new body began: who has sent the task, or runs the thread. */
        private final Set<Class<?>> origins = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Class<?>> hosts = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Thread> threads = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Kind kind;

        Trail(Kind kind, List<Caught> caught) {
            this.kind = kind;
            for (Caught c : caught) {
                if (c.on != null && c.on != c.level.getServer().getRunningThread()) {
                    threads.add(c.on);
                }
                Class<?> outermost = null;
                for (LiveStack.Frame f : c.by) {
                    if (mine(f.owner(), kind.type) && !Entity.class.isAssignableFrom(f.owner())) {
                        outermost = host(f.owner());
                        hosts.add(outermost);
                    }
                    f.values().forEach(o -> add(o, false));
                    f.at().forEach(o -> add(o, true));
                }
                if (outermost != null) {
                    origins.add(outermost);
                }
            }
        }

        private void add(Object o, boolean at) {
            if (o instanceof RunnableScheduledFuture<?> task && task.isPeriodic()) {
                Object work = workOf(task);
                if (work != null && mine(work.getClass(), kind.type)) {
                    tasks.add(task);
                }
                return;
            }
            if (!candidate(o) || !mine(o.getClass(), kind.type)) {
                return;
            }
            if (o instanceof java.util.TimerTask) {
                tasks.add(o);
            }
            if (objects.add(o) && o.getClass().isHidden()) { // a lambda: what it was given
                for (Field f : RawReflect.fields(o.getClass())) {
                    Object given = Modifier.isStatic(f.getModifiers()) ? null : CoreEraser.get(f, o);
                    if (given != null) {
                        add(given, false);
                    }
                }
            }
            if (at) {
                current.add(o);
            }
        }

        /** Handlers of the mod that were running each time. */
        boolean detach() {
            boolean any = false;
            try {
                Field table = net.minecraftforge.eventbus.EventBus.class.getDeclaredField("listeners");
                RawReflect.open(table);
                for (Object key : new ArrayList<>(((Map<?, ?>) table.get(MinecraftForge.EVENT_BUS)).keySet())) {
                    if (objects.contains(key) || key instanceof Class<?> c && origins.contains(c)) {
                        EventAnchor.detach(key);
                        any = true;
                    }
                }
            } catch (Throwable ignored) {
                // another bus
            }
            return any;
        }
    }

    private static boolean candidate(Object o) {
        return o != null && !(o instanceof Entity) && !(o instanceof Level) && !(o instanceof MinecraftServer)
                && !(o instanceof Class<?>) && !(o instanceof ClassLoader) && !(o instanceof Thread)
                && !(o instanceof net.minecraftforge.eventbus.api.Event) && !(o instanceof Enum<?>)
                && !(o instanceof net.minecraftforge.registries.IForgeRegistry<?>);
    }

    /** The class a lambda stands in; what the platform calls its host is the outermost class around that. */
    private static final ClassValue<Class<?>> WRITTEN_IN = new ClassValue<>() {
        @Override
        protected Class<?> computeValue(Class<?> c) {
            int cut = c.getName().indexOf("$$Lambda");
            if (cut > 0) {
                try {
                    return Class.forName(c.getName().substring(0, cut), false, c.getClassLoader());
                } catch (Throwable ignored) {
                    // made at run time as well
                }
            }
            return c.getNestHost();
        }
    };

    static Class<?> host(Class<?> c) {
        return c.isHidden() ? WRITTEN_IN.get(c) : c;
    }

    private static boolean mine(Class<?> c, Class<?> body) {
        Class<?> host = host(c);
        if (host.isArray() || CoreEraser.foreign(host)) {
            return false;
        }
        return host.getClassLoader() == body.getClassLoader() && samePackageRoot(host, body)
                || OwnerClasses.files(host).stream().anyMatch(OwnerClasses.files(body)::contains);
    }

    private static boolean samePackageRoot(Class<?> a, Class<?> b) {
        return !a.getPackageName().isEmpty() && a.getPackageName().equals(b.getPackageName());
    }

    /** What a task of the platform's executors is to do. */
    private static Object workOf(Object task) {
        Object at = task;
        for (int i = 0; i < 5 && at != null && at.getClass().getName().startsWith("java."); i++) {
            Object next = null;
            for (Class<?> c = at.getClass(); c != null && c != Object.class && next == null; c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (f.getName().equals("callable") || f.getName().equals("task") && !Modifier.isStatic(f.getModifiers())) {
                        next = CoreEraser.get(f, at);
                        break;
                    }
                }
            }
            at = next;
        }
        return at;
    }

    static Object targetOf(Thread t) {
        for (Field f : RawReflect.fields(Thread.class)) {
            if (f.getName().equals("target")) {
                return CoreEraser.get(f, t);
            }
        }
        return null;
    }

    /** A thread the mod has made for this; never one that others work on, too. */
    @SuppressWarnings({"deprecation", "removal"})
    private static boolean endThread(Trail trail, boolean now) {
        boolean any = false;
        List<Thread> theirs = new ArrayList<>();
        boolean exact = false;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            Object target = targetOf(t);
            Object own = target != null ? target : t;
            if (own.getClass().getName().startsWith("java.") || !mine(own.getClass(), trail.kind.type)) {
                continue;
            }
            if (trail.threads.contains(t) || trail.objects.contains(own)) {
                if (!exact) {
                    theirs.clear();
                    exact = true;
                }
                theirs.add(t);
            } else if (!exact && trail.origins.contains(host(own.getClass()))) {
                theirs.add(t);
            }
        }
        for (Thread t : theirs) {
            t.interrupt();
            if (now) {
                try {
                    t.stop();
                    any = true;
                } catch (Throwable ignored) {
                    // later versions of Java do not do that
                }
            }
        }
        return any;
    }

    // ------------------------------------------------------------------ where it is kept

    private static final class Search {
        private final MinecraftServer server;
        private final Kind kind;
        private final Trail trail;
        private final Set<Object> bodies = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<Object> queue = new ArrayDeque<>();
        private final Set<ClassLoader> loaders = Collections.newSetFromMap(new IdentityHashMap<>());
        private final List<Runnable> cuts = new ArrayList<>();
        private final List<RunnableScheduledFuture<?>> timed = new ArrayList<>();
        private final Map<String, Integer> what = new java.util.TreeMap<>();
        private SavedData filing;
        private int done;
        /** More than a note of the body was found: the individual itself. */
        private boolean strong;

        Search(MinecraftServer server, Kind kind, Trail trail) {
            this.server = server;
            this.kind = kind;
            this.trail = trail;
            kind.bodies.forEach(r -> {
                if (r.get() != null) {
                    bodies.add(r.get());
                }
            });
        }

        void run() {
            Class<?>[] owner = OwnerClasses.of(kind.type);
            for (ClassLoader l = Revivers.class.getClassLoader(); l != null; l = l.getParent()) {
                loaders.add(l);
            }
            for (Class<?> c : owner) {
                statics(c);
                enter(c.getClassLoader());
            }
            Set<Class<?>> own = Collections.newSetFromMap(new IdentityHashMap<>());
            Collections.addAll(own, owner);
            CoreEraser.forSaveData(server, (level, data) -> {
                if (own.contains(data.getClass())) {
                    visit(data, null, null);
                }
            });
            trail.objects.forEach(o -> visit(o, null, null));
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                Object target = targetOf(t);
                if (target != null && mine(target.getClass(), kind.type)) {
                    visit(target, null, null);
                }
            }
            while (!queue.isEmpty() && seen.size() < MAX_NODES) {
                Object o = queue.poll();
                filing = o instanceof SavedData data ? data : null;
                boolean platform = o.getClass().getName().startsWith("java.");
                for (Class<?> c = o.getClass(); c != null && c != Object.class
                        && (platform || !CoreEraser.foreign(c)); c = c.getSuperclass()) {
                    for (Field f : RawReflect.fields(c)) {
                        if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                            visit(CoreEraser.get(f, o), o, f);
                        }
                    }
                }
            }
            cuts.forEach(cut -> {
                try {
                    cut.run();
                } catch (Throwable t) {
                }
            });
        }

        private void enter(ClassLoader loader) {
            if (loader != null && loaders.add(loader)) {
                OwnerClasses.loadedBy(loader).forEach(this::statics);
            }
        }

        private void statics(Class<?> c) {
            if (CoreEraser.foreign(c)) {
                return;
            }
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                    visit(CoreEraser.get(f, null), null, f);
                }
            }
        }

        private void visit(Object o, Object holder, Field field) {
            if (o == null || o instanceof String || o instanceof Class<?> || o instanceof Entity || o instanceof Level
                    || o instanceof MinecraftServer || o instanceof Thread || o instanceof ClassLoader || !seen.add(o)) {
                return;
            }
            try {
                if (o instanceof Map<?, ?> map) {
                    map(map, holder, field);
                } else if (o instanceof Collection<?> all) {
                    collection(all, holder, field);
                } else if (o instanceof Object[] array) {
                    array(array);
                } else if (o instanceof AtomicReference<?> ref) {
                    Object held = ref.get();
                    if (goes(held, true)) {
                        cuts.add(() -> done += ref.compareAndSet(cast(held), null) ? 1 : 0);
                    } else {
                        visit(held, null, null);
                    }
                } else if (o instanceof Reference<?> ref) {
                    visit(ref.get(), null, null);
                } else if (o instanceof java.util.concurrent.Executor || o instanceof java.util.Timer
                        || o instanceof java.util.Optional<?> || !CoreEraser.foreign(host(o.getClass()))) {
                    queue.add(o);
                }
            } catch (Throwable ignored) {
                // does not want to be read, or is being changed
            }
        }

        @SuppressWarnings("unchecked")
        private static <T> T cast(Object o) {
            return (T) o;
        }

        /** @param individuals the container is one of individuals, not a table of kinds or levels */
        private boolean goes(Object o, boolean individuals) {
            if (o == null) {
                return false;
            }
            if (bodies.contains(o) || spells(o)) {
                return true;
            }
            if (o instanceof Object[] row) {
                return java.util.Arrays.stream(row).anyMatch(bodies::contains);
            }
            if (!candidate(o) || CoreEraser.foreign(host(o.getClass())) || o instanceof SavedData) {
                return false;
            }
            if (refers(o)) {
                return true;
            }
            // at work when the body came, and there is something that says it is about this one
            return trail.objects.contains(o) && (trail.current.contains(o) && individuals
                    || beside(o) || individuals && kind.rounds >= 2);
        }

        /** To a body of the kind, new or erased, by itself, by its id or by a note of the id. */
        private boolean refers(Object o) {
            Long before = null;
            for (Class<?> c = o.getClass(); c != null && !CoreEraser.foreign(host(c)); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (f.getType() == long.class) {
                        long now = (Long) java.util.Objects.requireNonNullElse(CoreEraser.get(f, o), 0L);
                        if (before != null && (kind.ids.contains(new UUID(before, now)) || kind.ids.contains(new UUID(now, before)))) {
                            return true;
                        }
                        before = now;
                        continue;
                    }
                    before = null;
                    if (f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v = CoreEraser.get(f, o);
                    v = v instanceof Reference<?> r ? r.get() : v instanceof AtomicReference<?> r ? r.get()
                            : v instanceof java.util.Optional<?> r ? r.orElse(null) : v;
                    if (v != null && (bodies.contains(v) || spells(v))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** The id of an erased body, however it is written. */
        private boolean spells(Object o) {
            if (o instanceof UUID id) {
                return kind.ids.contains(id);
            }
            if (o instanceof CharSequence text) {
                if (text.length() < 32 || text.length() > 80) {
                    return false;
                }
                String t = plain(text.toString());
                return kind.ids.stream().anyMatch(id -> t.contains(plain(id.toString())));
            }
            if (o instanceof long[] n && n.length == 2) {
                return kind.ids.contains(new UUID(n[0], n[1])) || kind.ids.contains(new UUID(n[1], n[0]));
            }
            if (o instanceof int[] n && n.length == 4) {
                return kind.ids.contains(net.minecraft.core.UUIDUtil.uuidFromIntArray(n));
            }
            if (o instanceof byte[] n && n.length == 16) {
                var in = java.nio.ByteBuffer.wrap(n);
                return kind.ids.contains(new UUID(in.getLong(0), in.getLong(8)));
            }
            return o instanceof java.math.BigInteger n
                    && kind.ids.contains(new UUID(n.shiftRight(64).longValue(), n.longValue()));
        }

        private static String plain(String id) {
            return id.replace("-", "").toLowerCase(Locale.ROOT);
        }

        /** Names a place at which one of the bodies stands or stood. */
        private boolean beside(Object o) {
            List<Double> row = new ArrayList<>();
            for (Class<?> c = o.getClass(); c != null && !CoreEraser.foreign(host(c)); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Object v = CoreEraser.get(f, o);
                    if (v instanceof Vec3 at && near(at.x, at.y, at.z)
                            || v instanceof BlockPos p && near(p.getX(), p.getY(), p.getZ())) {
                        return true;
                    }
                    if (v instanceof Number n && !(v instanceof Long) && !(v instanceof Byte)) {
                        row.add(n.doubleValue());
                        int i = row.size();
                        if (i >= 3 && near(row.get(i - 3), row.get(i - 2), row.get(i - 1))) {
                            return true;
                        }
                    } else {
                        row.clear();
                    }
                }
            }
            return false;
        }

        private boolean near(double x, double y, double z) {
            for (Object b : bodies) {
                if (x * x + z * z > 1.0D && ((Entity) b).distanceToSqr(x, y, z) < 36.0D) {
                    return true;
                }
            }
            return false;
        }

        private void count(Object o) {
            strong |= !bodies.contains(o) && !spells(o);
            what.merge(o.getClass().getName(), 1, Integer::sum);
        }

        private void map(Map<?, ?> map, Object holder, Field field) {
            List<Object> keys = new ArrayList<>();
            for (Map.Entry<?, ?> e : new ArrayList<Map.Entry<?, ?>>(map.entrySet())) {
                Object k = e.getKey();
                boolean table = k instanceof Level || k instanceof ResourceKey<?> || k instanceof Class<?>;
                boolean kinds = k instanceof ResourceLocation || k instanceof Enum<?>
                        || k instanceof String s && s.length() < 24;
                if (!table && (goes(k, false) || goes(e.getValue(), !kinds))) {
                    keys.add(k);
                    count(e.getValue() == null || e.getValue() instanceof Boolean ? k : e.getValue());
                } else {
                    visit(k, null, null);
                    visit(e.getValue(), null, null);
                }
            }
            if (keys.isEmpty()) {
                return;
            }
            SavedData data = filing;
            cuts.add(() -> {
                for (Object k : keys) {
                    try {
                        map.remove(k);
                    } catch (Throwable ignored) {
                        // refuses
                    }
                }
                if (keys.stream().anyMatch(map::containsKey) && !ContainerRewrite.removeWithin(map, keys)) {
                    replace(holder, field, ContainerRewrite.filteredCopy(map, k -> !keys.contains(k), v -> true));
                }
                finished(data, keys.size());
            });
        }

        private void collection(Collection<?> all, Object holder, Field field) {
            Set<Object> out = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object e : all.toArray()) {
                if (e instanceof RunnableScheduledFuture<?> task) {
                    Object work = workOf(task);
                    if (work != null && (trail.objects.contains(work) || trail.origins.contains(host(work.getClass())))) {
                        timed.add(task);
                    }
                    visit(work, null, null);
                } else if (goes(e, true)) {
                    out.add(e);
                    count(e);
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
                    all.removeIf(out::contains);
                } catch (Throwable ignored) {
                    // refuses
                }
                if (java.util.Arrays.stream(all.toArray()).anyMatch(out::contains)
                        && !ContainerRewrite.removeWithin(all, out)) {
                    replace(holder, field, ContainerRewrite.filteredCopy(all, k -> true, v -> !out.contains(v)));
                }
                finished(data, out.size());
            });
        }

        /** Slots stay slots. */
        private void array(Object[] array) {
            for (int i = 0; i < array.length; i++) {
                Object e = array[i];
                if (goes(e, true)) {
                    int at = i;
                    count(e);
                    cuts.add(() -> {
                        if (array[at] == e) {
                            array[at] = null;
                            done++;
                        }
                    });
                } else {
                    visit(e, null, null);
                }
            }
        }

        private void finished(SavedData data, int entries) {
            if (data != null) {
                data.setDirty();
            }
            done += entries;
        }

        private static void replace(Object holder, Field field, Object value) {
            if (field != null && value != null && field.getType().isInstance(value)) {
                ContainerRewrite.write(field, holder, value);
            }
        }

        boolean cancel() {
            boolean any = false;
            Set<Object> all = Collections.newSetFromMap(new IdentityHashMap<>());
            all.addAll(trail.tasks);
            all.addAll(timed);
            for (Object task : all) {
                any |= task instanceof java.util.TimerTask t ? t.cancel()
                        : task instanceof RunnableScheduledFuture<?> f && f.cancel(false);
            }
            return any;
        }
    }

    // ------------------------------------------------------------------ the way past the door

    /**
     * A mod may write its body into the level's lookup by itself; then nobody is asked at the door. The
     * lookup is still a map of the platform's, and one in its place notices who is writing.
     */
    private static void watchLookup(ServerLevel level) {
        try {
            var lookup = LevelAccess.entities(level).visibleEntityStorage;
            for (Field f : RawReflect.fields(net.minecraft.world.level.entity.EntityLookup.class)) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == Map.class
                        && f.get(lookup) instanceof Map<?, ?> map && map.getClass() == HashMap.class) {
                    ContainerRewrite.write(f, lookup, new Lookup(level, map));
                }
            }
        } catch (Throwable t) {
        }
    }

    private static final class Lookup extends HashMap<Object, Object> {
        private final transient ServerLevel level;

        Lookup(ServerLevel level, Map<?, ?> all) {
            this.level = level;
            all.forEach(super::put);
        }

        @Override
        public Object put(Object id, Object o) {
            if (o instanceof Entity body && !KINDS().get().isEmpty() && DeepErase.isBanned(body.getClass())) {
                caught(level, body);
                return null;
            }
            return super.put(id, o);
        }

        @Override
        public Object putIfAbsent(Object id, Object o) {
            return containsKey(id) ? get(id) : put(id, o);
        }

        @Override
        public void putAll(Map<?, ?> all) {
            all.forEach(this::put);
        }
    }

    static void unban(Class<?> type) {
        KINDS().get().remove(OwnerClasses.plainName(type));
    }

    /** The ban outlasts the world, and so does this. */
    static void onServerStopped() {
        DOOR().get().clear();
        KINDS().get().values().forEach(kind -> {
            kind.caught.clear();
            kind.since = 0;
            kind.notBefore = 0;
        });
    }

    static void clear() {
        KINDS().get().clear();
        DOOR().get().clear();
    }
}
