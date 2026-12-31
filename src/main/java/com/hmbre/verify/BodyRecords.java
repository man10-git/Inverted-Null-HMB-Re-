package com.hmbre.verify;

import com.hmbre.util.ContainerRewrite;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.lang.ref.Reference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What a mod has written down about one of its bodies, in objects of its own.
 *
 * <p>A mod can keep a record of a body (the body itself, where it stood, what it carried) and have
 * the game count the recorded body among the entities of the level, wherever it is missing. Such a body
 * is in none of the game's containers, so none of them can be cleared of it; and when only the body
 * is taken from the record, it is made anew from the rest. The record is therefore made blank, the way
 * the mod itself begins one. It stays in its place: how the mod files its records is its own affair.</p>
 *
 * <p>Found by nothing but the reference: an object of the mod, reachable from its statics, that
 * holds this body in a field. Everything is in memory.</p>
 */
public final class BodyRecords {

    private static final int MAX_NODES = 200_000;
    private static final long LOOK_AGAIN = 5_000_000_000L;

    private static final ClassValue<Field[]> FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers())) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private static final ClassValue<Field[]> BARS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (!Modifier.isStatic(f.getModifiers()) && BossEvent.class.isAssignableFrom(f.getType())) {
                        out.add(f);
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private record Classes(Class<?>[] all, long at) {}

    private static final Map<String, Classes> CLASSES = new ConcurrentHashMap<>();
    /** By class of body: the statics that led to it. The rest of its mod is not gone through every time. */
    private static final Map<String, Set<Field>> LED = new ConcurrentHashMap<>();

    private BodyRecords() {}

    /** @return how many records and entries of the body's mod do not hold it any more */
    public static int release(Entity body) {
        if (com.hmbre.verify.GenericSparringMob.spared(body)) {
            return 0;
        }
        if (body == null || body instanceof Player || CoreEraser.foreign(body.getClass())) {
            return 0;
        }
        String name = OwnerClasses.plainName(body.getClass());
        long now = System.nanoTime();
        Search s = new Search(body, name);
        Set<Field> led = LED.computeIfAbsent(name, k -> ConcurrentHashMap.newKeySet());
        led.forEach(s::from);
        Classes classes = CLASSES.get(name);
        if (classes != null && now - classes.at < LOOK_AGAIN) {
            return s.done; // all of it was gone through just now
        }
        classes = new Classes(OwnerClasses.of(body.getClass()), now);
        CLASSES.put(name, classes);
        for (Class<?> c : classes.all) {
            if (!CoreEraser.foreign(c)) {
                for (Field f : RawReflect.fields(c)) {
                    int before = s.done;
                    s.from(f);
                    if (s.done > before) {
                        led.add(f);
                    }
                }
            }
        }
        return s.done;
    }

    private static final class Search {
        private final Entity body;
        private final String name;
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<Object> queue = new ArrayDeque<>();
        private final Map<String, Integer> what = new java.util.TreeMap<>();
        private int done;
        private boolean watching;

        Search(Entity body, String name) {
            this.body = body;
            this.name = name;
        }

        /** This one, or its twin on the other side of the game. */
        private boolean same(Object o) {
            return o == body || o instanceof Entity e && !(o instanceof Player)
                    && body.getUUID().equals(e.getUUID()) && name.equals(OwnerClasses.plainName(e.getClass()));
        }

        /** Everything that hangs on this one static. */
        void from(Field f) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                return;
            }
            Object v = CoreEraser.get(f, null);
            if (same(v)) {
                if (ContainerRewrite.write(f, null, null)) {
                    count(f.getDeclaringClass());
                }
                return;
            }
            visit(v, false);
            while (!queue.isEmpty() && seen.size() < MAX_NODES) {
                Object o = queue.poll();
                for (Field inside : FIELDS.get(o.getClass())) {
                    if (!inside.getType().isPrimitive()) {
                        visit(CoreEraser.get(inside, o), false);
                    }
                }
            }
            queue.clear();
        }

        private void count(Class<?> c) {
            done++;
            what.merge(c.getSimpleName(), 1, Integer::sum);
        }

        /** @param filed whether it is one of several in a container */
        private void visit(Object o, boolean filed) {
            if (o == null || o instanceof String || o instanceof Class<?> || o instanceof ClassLoader
                    || o instanceof Thread || o instanceof Entity || o instanceof Level
                    || o instanceof MinecraftServer || !seen.add(o)) {
                return;
            }
            try {
                if (o instanceof Map<?, ?> map) {
                    boolean holds = false;
                    for (Map.Entry<?, ?> e : new ArrayList<Map.Entry<?, ?>>(map.entrySet())) {
                        if (same(e.getKey()) || same(e.getValue())) {
                            holds = true;
                        } else {
                            visit(e.getKey(), true);
                            visit(e.getValue(), true);
                        }
                    }
                    if (holds && map.entrySet().removeIf(e -> same(e.getKey()) || same(e.getValue()))) {
                        count(map.getClass());
                    }
                } else if (o instanceof Collection<?> all) {
                    boolean holds = false;
                    for (Object e : all.toArray()) {
                        holds |= same(e);
                        visit(e, true);
                    }
                    if (holds && all.removeIf(this::same)) {
                        count(all.getClass());
                    }
                } else if (o instanceof Object[] array) {
                    for (Object e : array) {
                        visit(e, true);
                    }
                } else if (o instanceof Reference<?> ref) {
                    if (same(ref.get())) {
                        ref.clear();
                        count(ref.getClass());
                    } else {
                        visit(ref.get(), filed);
                    }
                } else if (o instanceof AtomicReference<?> ref) {
                    if (same(ref.get())) {
                        ref.set(null);
                        count(ref.getClass());
                    } else {
                        visit(ref.get(), filed);
                    }
                } else if (!CoreEraser.foreign(o.getClass())) {
                    record(o, filed);
                    queue.add(o);
                }
            } catch (Throwable ignored) {
                // being changed just now, or not willing: the next pass gets it
            }
        }

        private void record(Object o, boolean filed) {
            List<Field> holding = new ArrayList<>();
            for (Field f : FIELDS.get(o.getClass())) {
                if (!f.getType().isPrimitive() && same(CoreEraser.get(f, o))) {
                    holding.add(f);
                }
            }
            if (holding.isEmpty()) {
                return;
            }
            Object blank = filed ? blank(o.getClass()) : null;
            if (blank != null) {
                // the body last: a record without one, but with a place, is an order to make it
                for (Field f : FIELDS.get(o.getClass())) {
                    if (!holding.contains(f) && !Modifier.isFinal(f.getModifiers())) {
                        try {
                            f.set(o, f.get(blank));
                        } catch (Throwable ignored) {
                            // keeps what it has
                        }
                    }
                }
            }
            boolean all = true;
            for (Field f : holding) {
                all &= ContainerRewrite.write(f, o, null);
            }
            if (all) {
                count(o.getClass());
                if (!watching) {
                    watch(this, o, filed);
                }
            }
        }

        private static Object blank(Class<?> type) {
            try {
                Constructor<?> make = type.getDeclaredConstructor();
                RawReflect.open(make);
                return make.newInstance();
            } catch (Throwable t) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ kept blank

    /**
     * A thread of the mod may have the body in its hands while the record is made blank, and enters it
     * again a moment later; once a tick is not often enough to come between. So the records that were
     * found, and only they, are looked at every few milliseconds until nothing was entered for a while.
     */
    private static final long WATCH_EVERY_MS = 2;
    private static final long WATCH_FOR = 2_000_000_000L;
    private static final int MAX_WATCHED = 256;

    private static final class Watched {
        final Search search;
        final Object record;
        final boolean filed;
        volatile long until;

        Watched(Search search, Object record, boolean filed) {
            this.search = search;
            this.record = record;
            this.filed = filed;
        }
    }

    private static final long WATCHED_AT =
            com.hmbre.agent.Vault.Cell.<List<Watched>>lay(new ArrayList<Watched>());

    private static com.hmbre.agent.Vault.Cell<List<Watched>> WATCHED() {
        return new com.hmbre.agent.Vault.Cell<>(WATCHED_AT);
    }

    private static Thread watcher;

    private static void watch(Search found, Object record, boolean filed) {
        long until = System.nanoTime() + WATCH_FOR;
        synchronized (WATCHED().get()) {
            for (Watched w : WATCHED().get()) {
                if (w.record == record && w.search.same(found.body)) {
                    w.until = until;
                    return;
                }
            }
            if (WATCHED().get().size() >= MAX_WATCHED) {
                return;
            }
            Search own = new Search(found.body, found.name);
            own.watching = true;
            Watched w = new Watched(own, record, filed);
            w.until = until;
            WATCHED().get().add(w);
            if (watcher == null) {
                watcher = new Thread(BodyRecords::keepBlank, "HMB records");
                watcher.setDaemon(true);
                watcher.start();
            }
        }
    }

    private static void keepBlank() {
        while (true) {
            List<Watched> now;
            synchronized (WATCHED().get()) {
                long time = System.nanoTime();
                WATCHED().get().removeIf(w -> w.until - time < 0);
                if (WATCHED().get().isEmpty()) {
                    watcher = null;
                    return;
                }
                now = new ArrayList<>(WATCHED().get());
            }
            for (Watched w : now) {
                try {
                    int before = w.search.done;
                    w.search.record(w.record, w.filed);
                    if (w.search.done > before) {
                        w.until = System.nanoTime() + WATCH_FOR;
                    }
                } catch (Throwable ignored) {
                    // the next look gets it
                }
            }
            try {
                Thread.sleep(WATCH_EVERY_MS);
            } catch (InterruptedException e) {
                // nobody has reason to: go on
            }
        }
    }

    // ------------------------------------------------------------------ its bar

    private static final int BAR_TICKS = 100;
    /** Erased bodies that have a bar, and for how long it is still looked after. Server thread. */
    private static final long BARRED_AT =
            com.hmbre.agent.Vault.Cell.<Map<Entity, Integer>>lay(new IdentityHashMap<Entity, Integer>());

    private static com.hmbre.agent.Vault.Cell<Map<Entity, Integer>> BARRED() {
        return new com.hmbre.agent.Vault.Cell<>(BARRED_AT);
    }

    /** A body that is put back for an instant shows its bar again, and nobody takes it down after that. */
    static void watchBars(Entity erased) {
        if (!CoreEraser.foreign(erased.getClass()) && BARS.get(erased.getClass()).length > 0) {
            BARRED().get().put(erased, BAR_TICKS);
        }
    }

    /** End of every server tick. */
    static void tick(MinecraftServer server) {
        if (BARRED().get().isEmpty()) {
            return;
        }
        for (Map.Entry<Entity, Integer> e : new ArrayList<>(BARRED().get().entrySet())) {
            Entity body = e.getKey();
            int left = e.getValue() - 1;
            if (left % 10 == 0 && !(body.level() instanceof ServerLevel level && inLevel(level, body))) {
                hideBars(server, body);
            }
            if (left <= 0) {
                BARRED().get().remove(body);
            } else {
                BARRED().get().put(body, left);
            }
        }
    }

    private static boolean inLevel(ServerLevel level, Entity body) {
        for (Entity e : level.getAllEntities()) {
            if (e == body) {
                return true;
            }
        }
        return false;
    }

    static void onServerStopped() {
        BARRED().get().clear();
        synchronized (WATCHED().get()) {
            WATCHED().get().clear();
        }
    }

    /** Takes the bars this object holds off the screens. Server thread. */
    public static void hideBars(MinecraftServer server, Object holder) {
        if (server == null || holder == null || CoreEraser.foreign(holder.getClass())) {
            return;
        }
        for (Field f : BARS.get(holder.getClass())) {
            try {
                if (CoreEraser.get(f, holder) instanceof BossEvent bar) {
                    if (bar instanceof ServerBossEvent own) {
                        own.removeAllPlayers();
                        continue;
                    }
                    // one of the mod's making: whoever it goes on telling of changes must have the bar
                    for (Class<?> c = bar.getClass(); c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                        for (Field held : RawReflect.fields(c)) {
                            if (CoreEraser.get(held, bar) instanceof Collection<?> watchers
                                    && watchers.stream().anyMatch(ServerPlayer.class::isInstance)) {
                                try {
                                    watchers.clear();
                                } catch (UnsupportedOperationException view) {
                                    // of the one that was or will be cleared
                                }
                            }
                        }
                    }
                    server.getPlayerList().broadcastAll(ClientboundBossEventPacket.createRemovePacket(bar.getId()));
                }
            } catch (Throwable ignored) {
                // a bar that stays is no reason to stop
            }
        }
    }
}
