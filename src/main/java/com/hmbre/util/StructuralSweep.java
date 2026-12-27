package com.hmbre.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntityTickList;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The escalation behind the generic erase: a <b>pure structure-based</b> purge of every container
 * that still holds an erased entity, reached by walking object graphs and static fields by TYPE
 * SHAPE only (Map / Collection / EntitySection / entity-management classes). No mod names, no
 * field names - a mod that wraps, replaces or vetoes the vanilla containers (wrapped lookups,
 * parallel storage, mixin-swallowed removal callbacks) still loses the entity, because the sweep
 * purges whatever container actually holds it, wherever that container lives.
 *
 * <p>Works on both a {@link ServerLevel} and a client {@code ClientLevel}: only the level object
 * itself is seeded, and the entity-management sub-objects (persistent/transient section manager,
 * entity lookup, section storage, tick list) are discovered by walking its fields. A server level
 * additionally seeds the chunk tracker.
 *
 * <p>A {@code remove()} that lies (returns null yet the key stays, i.e. a vetoing map) is beaten
 * with an {@code entrySet().iterator().remove()} pass, which goes through the entry iterator
 * instead of the vetoing lookup path.
 */
public final class StructuralSweep {

    /** Bounds the instance walk: a level graph is huge, the entity-management slice is not. */
    private static final int MAX_NODES = 512;
    private static final int MAX_HITS = 16;

    private static final long STATIC_COOLDOWN_NANOS = 1_000_000_000L;
    private static volatile long nextStaticNanos;

    /**
     * Walks the level's entity-management object graph and purges the entity from every Map,
     * Collection and EntitySection found there. Returns how many containers were purged.
     *
     * @param hits optional diagnostic sink (owner#field of each purged container, capped)
     */
    public static int purge(Object level, Entity entity, List<String> hits) {
        if (level == null || entity == null) {
            return 0;
        }
        Deque<Object> queue = new ArrayDeque<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seed(queue, seen, level);
        if (level instanceof ServerLevel serverLevel) {
            try {
                seed(queue, seen, serverLevel.getChunkSource().chunkMap);
            } catch (Throwable ignored) {
            }
        }
        int purged = 0;
        while (!queue.isEmpty() && seen.size() < MAX_NODES) {
            Object node = queue.poll();
            Iterable<Field> fields;
            try {
                fields = instanceFields(node.getClass());
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(node);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += treat(value, entity, seen, queue, node, f, hits);
            }
        }
        return purged;
    }

    /**
     * Purges the entity from every loaded class' static Map/Collection fields. Throttled to one
     * pass per second per JVM; returns -1 when the call was skipped by the throttle.
     */
    public static int purgeStatics(Entity entity, List<String> hits) {
        if (entity == null) {
            return 0;
        }
        long now = System.nanoTime();
        if (now < nextStaticNanos) {
            return -1;
        }
        nextStaticNanos = now + STATIC_COOLDOWN_NANOS;
        int purged = 0;
        for (Class<?> c : loadedClasses()) {
            if (c == null || sideEffectPackage(c.getName())) {
                continue;
            }
            Field[] fields;
            try {
                fields = LoadedClasses.statics(c);
            } catch (Throwable ignored) {
                // A mod class whose field types cannot resolve (e.g. a missing optional library)
                // must not abort the whole sweep.
                continue;
            }
            for (Field f : fields) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += treatStatic(value, entity, c, f, hits);
            }
        }
        return purged;
    }

    private static int treat(Object value, Entity entity, Set<Object> seen, Deque<Object> queue,
                             Object owner, Field field, List<String> hits) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Object[] array) {
            int purged = 0;
            for (int i = 0; i < array.length; i++) {
                Object element = array[i];
                if (element instanceof Map<?, ?> map) {
                    final int index = i;
                    purged += purgeMap(map, entity, owner, field, hits,
                            copy -> array[index] = copy);
                } else {
                    purged += treat(element, entity, seen, queue, owner, field, hits);
                }
            }
            return purged;
        }
        if (value instanceof Map<?, ?> map) {
            return purgeMap(map, entity, owner, field, hits);
        }
        if (value instanceof EntityTickList list) {
            return purgeTickList(list, entity, owner, field, hits);
        }
        if (value instanceof EntitySection<?> section) {
            if (!seen.add(value)) {
                return 0;
            }
            try {
                @SuppressWarnings("unchecked")
                EntitySection<Entity> typed = (EntitySection<Entity>) section;
                typed.remove(entity);
                hit(hits, owner, field, "section");
                return 1;
            } catch (Throwable ignored) {
                return 0;
            }
        }
        if (value instanceof Collection<?> collection) {
            return purgeCollection(collection, entity, owner, field, hits);
        }
        // Never walk into entities or levels: that graph is unbounded and holds nothing we need.
        if (value instanceof Entity || value instanceof Level) {
            return 0;
        }
        if (isEntityManagementObject(value) && seen.add(value)) {
            queue.add(value);
        }
        return 0;
    }

    private static int treatStatic(Object value, Entity entity, Class<?> owner, Field field,
                                   List<String> hits) {
        return treatStatic(value, entity, owner, field, hits, 0, defaultSink(owner, field));
    }

    private static int treatStatic(Object value, Entity entity, Class<?> owner, Field field,
                                   List<String> hits, int depth,
                                   java.util.function.Consumer<Object> sink) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Object[] array) {
            int purged = 0;
            for (int i = 0; i < array.length; i++) {
                Object element = array[i];
                if (element instanceof Map<?, ?> map) {
                    final int index = i;
                    purged += purgeMap(map, entity, owner, field, hits,
                            copy -> array[index] = copy);
                } else {
                    purged += treatStatic(element, entity, owner, field, hits, depth + 1, sink);
                }
            }
            return purged;
        }
        // Private tick lists are owned by PrivateTickLists (iterated-map safety rules).
        if (value instanceof EntityTickList
                || value instanceof Entity
                || value instanceof Level
                || value instanceof ClassLoader
                || value instanceof Thread) {
            return 0;
        }
        if (value instanceof Map<?, ?> map) {
            return purgeMap(map, entity, owner, field, hits, sink);
        }
        if (value instanceof Collection<?> collection) {
            return purgeCollection(collection, entity, owner, field, hits);
        }
        if (depth < 3 && isContainerHolder(value)) {
            // A manager singleton: its instance fields hold the actual containers.
            int purged = 0;
            for (Field f : instanceFields(value.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object nested;
                try {
                    f.setAccessible(true);
                    nested = f.get(value);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += treatStatic(nested, entity, owner, f, hits, depth + 1,
                        defaultSink(value, f));
            }
            return purged;
        }
        return 0;
    }

    /** True for manager-like objects with container-typed instance fields (never entities). */
    private static boolean isContainerHolder(Object value) {
        if (value instanceof Entity || value instanceof Level || value instanceof ClassLoader
                || value instanceof Thread || value instanceof String) {
            return false;
        }
        return HOLDS_CONTAINER.get(value.getClass());
    }

    private static final ClassValue<Boolean> HOLDS_CONTAINER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    for (Field f : RawReflect.fields(c)) {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        Class<?> t = f.getType();
                        if (Map.class.isAssignableFrom(t) || Collection.class.isAssignableFrom(t)
                                || t.isArray()) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    };

    private static int purgeMap(Map<?, ?> map, Entity entity, Object owner, Field field,
                                List<String> hits) {
        return purgeMap(map, entity, owner, field, hits, defaultSink(owner, field));
    }

    private static java.util.function.Consumer<Object> defaultSink(Object owner, Field field) {
        return value -> ContainerRewrite.write(field, owner instanceof Class ? null : owner, value);
    }

    private static int purgeMap(Map<?, ?> map, Entity entity, Object owner, Field field,
                                List<String> hits, java.util.function.Consumer<Object> sink) {
        int removed = 0;
        try {
            // Only remove the int-id key when the value there is actually an entity (or a wrapper
            // holding one). Blind remove(id) also hits unrelated int-keyed maps whose ids merely
            // collide with the entity id (stat ids etc.), which corrupted vanilla registries.
            if (map.containsKey(entity.getId())
                    && entityFromValue(map.get(entity.getId())) != null
                    && map.remove(entity.getId()) != null) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        try {
            // fastutil maps return a non-null defaultReturnValue for ABSENT keys, so get()/remove()
            // alone is not evidence of presence. Gate on containsKey, which is accurate.
            if (map.containsKey(entity.getUUID()) && map.remove((Object) entity.getUUID()) != null) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        // Veto bypass: remove() reported nothing, yet the entries are still there.
        try {
            if (entityFromValue(map.get(entity.getId())) != null
                    || map.containsKey(entity.getUUID())) {
                removed += forceRemoveEntries(map, entity.getId(), entity.getUUID());
            }
        } catch (Throwable ignored) {
        }
        // Value-based removal: the map may key on something else entirely while its values are
        // the entity itself or a wrapper object holding it (Map<UUID, EntityInstance> style).
        removed += purgeMapValues(map, entity);
        if (removed == 0 && containsTarget(map, entity)) {
            // Every removal API was vetoed: replace the whole container with a filtered copy.
            Object copy = ContainerRewrite.filteredCopy(map,
                    k -> !Integer.valueOf(entity.getId()).equals(k) && !entity.getUUID().equals(k),
                    v -> {
                        Entity actual = entityFromValue(v);
                        return actual == null
                                || (actual != entity && !entity.getUUID().equals(actual.getUUID()));
                    });
            if (copy != null) {
                try {
                    sink.accept(copy);
                    removed++;
                } catch (Throwable ignored) {
                }
            }
        }
        if (removed > 0) {
            hit(hits, owner, field, "map");
        }
        return removed;
    }

    private static boolean containsTarget(Map<?, ?> map, Entity entity) {
        try {
            if (map.containsKey(entity.getId()) && entityFromValue(map.get(entity.getId())) != null) {
                return true;
            }
            if (map.containsKey(entity.getUUID())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        int probes = 0;
        try {
            for (Object v : map.values()) {
                Entity actual = entityFromValue(v);
                if (actual == null) {
                    if (++probes > 32) {
                        return false;
                    }
                    continue;
                }
                if (actual == entity || entity.getUUID().equals(actual.getUUID())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int purgeMapValues(Map<?, ?> map, Entity entity) {
        int removed = 0;
        int probes = 0;
        boolean entityContainer = false;
        try {
            Iterator<?> it = map.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) it.next();
                Entity actual = entityFromValue(entry.getValue());
                if (actual == null) {
                    if (!entityContainer && ++probes > 8) {
                        break;
                    }
                    continue;
                }
                entityContainer = true;
                if (actual == entity || entity.getUUID().equals(actual.getUUID())) {
                    it.remove();
                    removed++;
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    private static int forceRemoveEntries(Map<?, ?> map, Object id, UUID uuid) {
        int removed = 0;
        try {
            Iterator<?> it = map.entrySet().iterator();
            while (it.hasNext()) {
                try {
                    Object key = ((Map.Entry<?, ?>) it.next()).getKey();
                    if (id.equals(key) || uuid.equals(key)) {
                        it.remove();
                        removed++;
                    }
                } catch (Throwable ignored) {
                    return removed;
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    private static int purgeCollection(Collection<?> collection, Entity entity, Object owner,
                                       Field field, List<String> hits) {
        int removed = 0;
        try {
            if (collection.remove(entity)) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (collection.remove(entity.getUUID())) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        if (removed == 0 && containsIdentity(collection, entity)) {
            Object copy = ContainerRewrite.filteredCopy(collection, k -> true,
                    v -> v != entity && !entity.getUUID().equals(v));
            if (copy != null && ContainerRewrite.write(field,
                    owner instanceof Class ? null : owner, copy)) {
                removed++;
            }
        }
        if (removed > 0) {
            hit(hits, owner, field, "collection");
        }
        return removed;
    }

    private static boolean containsIdentity(Collection<?> collection, Object target) {
        int probes = 0;
        try {
            for (Object v : collection) {
                if (v == target) {
                    return true;
                }
                if (++probes > 64) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int purgeTickList(EntityTickList list, Entity entity, Object owner, Field field,
                                     List<String> hits) {
        int removed = 0;
        int id = entity.getId();
        try {
            Object iterated = list.iterated;
            if (list.active != iterated && list.active.remove(id) != null) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object iterated = list.iterated;
            if (list.passive != iterated && list.passive.remove(id) != null) {
                removed++;
            }
        } catch (Throwable ignored) {
        }
        if (removed == 0) {
            // A vetoed tick-list map keeps driving the erased body every tick (a
            // revival loop). Replace the map with a filtered copy so the driver loses it.
            removed += rewriteTickMap(list, id);
        }
        if (removed > 0) {
            hit(hits, owner, field, "tickList");
        }
        return removed;
    }

    private static int rewriteTickMap(EntityTickList list, int id) {
        int removed = 0;
        for (String name : new String[]{"active", "passive"}) {
            try {
                Field f = list.getClass().getDeclaredField(name);
                f.setAccessible(true);
                Object mapObj = f.get(list);
                if (!(mapObj instanceof Map<?, ?> map) || mapObj == list.iterated) {
                    continue;
                }
                if (map.get(id) == null) {
                    continue;
                }
                Object copy = ContainerRewrite.filteredCopy(map,
                        k -> !(k instanceof Integer i && i == id), v -> true);
                if (copy != null && ContainerRewrite.write(f, list, copy)) {
                    removed++;
                }
            } catch (Throwable ignored) {
            }
        }
        return removed;
    }

    private static void hit(List<String> hits, Object owner, Field field, String kind) {
        if (hits == null || hits.size() >= MAX_HITS) {
            return;
        }
        String ownerName = owner instanceof Class<?> c ? c.getName() : owner.getClass().getName();
        hits.add(ownerName + "#" + field.getName() + "(" + kind + ")");
    }

    /**
     * Packages whose statics must never be touched: reading a static field initializes its class,
     * and initializing JDK/logging/ASM infrastructure has visible side effects (observed: log4j's
     * MulticastDnsAdvertiser clinit spamming JmDNS warnings during a sweep).
     */
    private static boolean sideEffectPackage(String name) {
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("com.sun.")
                || name.startsWith("org.apache.logging.") || name.startsWith("org.objectweb.asm.")
                || name.startsWith("org.spongepowered.") || name.startsWith("cpw.mods.modlauncher.")
                || name.startsWith("cpw.mods.securejarhandler.");
    }

    /** Entity-management classes, matched by name along the superclass chain (loader-agnostic). */
    private static boolean isEntityManagementObject(Object value) {
        for (Class<?> c = value.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String name = c.getName();
            if (name.startsWith("net.minecraft.world.level.entity.")) {
                return true;
            }
        }
        return false;
    }

    private static void seed(Deque<Object> queue, Set<Object> seen, Object root) {
        if (root != null && seen.add(root)) {
            queue.add(root);
        }
    }

    private static Iterable<Field> instanceFields(Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Collections.addAll(out, RawReflect.fields(c));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** Every class in use, with or without the agent. */
    private static Class<?>[] loadedClasses() {
        return LoadedClasses.all();
    }

    /**
     * For what is done to objects that only look like a boss: no more than the mod a deep erase is
     * after. The agent knows of all the others, but they have nothing to do with it.
     */
    private static Class<?>[] namedClasses() {
        Class<?>[] searched = com.hmbre.verify.DeepErase.searchedClasses();
        return searched != null ? searched : new Class<?>[0];
    }

    /**
     * Finds an entity hidden in storage the standard lookup chain cannot see. Some bosses (on
     * some launches, or after they notice the first erase) live ONLY in a mod's private static
     * containers - not in getAllEntities(), the tick list, the chunk tracker, or any private
     * EntityTickList. Scan every loaded class' static Map/Collection/EntityTickList fields for
     * the entity, by UUID when non-null, otherwise by simple class name.
     *
     * <p>Cost control: a container is only fully scanned when a small sample of its values
     * actually contains entities, so registries and other giant maps are skipped after a handful
     * of probes. Used on-demand, never per tick.
     *
     * @param id        UUID to match, or null to match by class instead
     * @param simpleKey simple class name to match when id is null
     * @param out       matches are appended (bounded); the first match is also returned
     */
    public static Entity findInStatics(UUID id, String simpleKey, List<Entity> out) {
        return findInStatics(id != null ? e -> id.equals(e.getUUID())
                : e -> simpleKey != null && simpleKey.equals(ModClasses.simpleKey(e.getClass())), id, out);
    }

    /** The same for several bodies at once. */
    public static void findInStatics(java.util.function.Predicate<UUID> wanted, List<Entity> out) {
        findInStatics(e -> wanted.test(e.getUUID()), null, out);
    }

    private static Entity findInStatics(java.util.function.Predicate<Entity> wanted, UUID id, List<Entity> out) {
        Entity first = null;
        for (Class<?> c : loadedClasses()) {
            if (c == null || sideEffectPackage(c.getName())) {
                continue;
            }
            Field[] fields;
            try {
                fields = LoadedClasses.statics(c);
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                Entity found = matchContainer(value, id, wanted, out);
                if (found != null && first == null) {
                    first = found;
                }
                if (out.size() >= 512) {
                    return first;
                }
            }
        }
        return first;
    }

    private static Entity matchContainer(Object value, UUID id,
                                         java.util.function.Predicate<Entity> wanted, List<Entity> out) {
        if (value == null) {
            return null;
        }
        if (value instanceof Object[] array) {
            // Map[] / Collection[] style storages (e.g. a mod's Map<UUID, EntityInstance>[]).
            Entity first = null;
            for (Object element : array) {
                Entity found = matchContainer(element, id, wanted, out);
                if (found != null && first == null) {
                    first = found;
                }
            }
            return first;
        }
        if (value instanceof EntityTickList list) {
            Entity first = null;
            try {
                first = scanValues(list.active.values(), wanted, out);
            } catch (Throwable ignored) {
            }
            Entity second = null;
            try {
                second = scanValues(list.passive.values(), wanted, out);
            } catch (Throwable ignored) {
            }
            return first != null ? first : second;
        }
        if (value instanceof Map<?, ?> map) {
            if (id != null) {
                try {
                    Object v = map.get(id);
                    if (v instanceof Entity e) {
                        if (!out.contains(e)) {
                            out.add(e);
                        }
                        return e;
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                return scanValues(map.values(), wanted, out);
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (value instanceof Collection<?> collection) {
            return scanValues(collection, wanted, out);
        }
        return null;
    }

    private static Entity scanValues(Iterable<?> values, java.util.function.Predicate<Entity> wanted,
                                     List<Entity> out) {
        Entity first = null;
        int probes = 0;
        boolean entityContainer = false;
        try {
            for (Object v : values) {
                Entity actual = entityFromValue(v);
                if (actual == null) {
                    // Skip registries and other non-entity containers after a few probes.
                    if (!entityContainer && ++probes > 8) {
                        return first;
                    }
                    continue;
                }
                entityContainer = true;
                if (wanted.test(actual)) {
                    if (first == null) {
                        first = actual;
                    }
                    if (!out.contains(actual)) {
                        out.add(actual);
                    }
                    if (out.size() >= 512) {
                        return first;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return first;
    }

    /** Unwraps an Entity held directly or inside a wrapper object (e.g. EntityInstance). */
    private static Entity entityFromValue(Object value) {
        if (value instanceof Entity e) {
            return e;
        }
        if (value == null) {
            return null;
        }
        for (Field f : ENTITY_FIELDS.get(value.getClass())) {
            try {
                Object w = f.get(value);
                if (w instanceof Entity e) {
                    return e;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final ClassValue<Field[]> ENTITY_FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    for (Field f : RawReflect.fields(c)) {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        if (!Entity.class.isAssignableFrom(f.getType())) {
                            continue;
                        }
                        try {
                            f.setAccessible(true);
                            out.add(f);
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    /**
     * Removes an arbitrary OBJECT (a ticking controller, not an Entity) from every static
     * container of every loaded class: identity removal from collections, key/value identity
     * removal from maps, arrays of containers included. Used to stop a proxy's controller.
     */
    public static int purgeObjectStatics(Object target) {
        if (target == null) {
            return 0;
        }
        int purged = 0;
        for (Class<?> c : loadedClasses()) {
            if (c == null || sideEffectPackage(c.getName())) {
                continue;
            }
            Field[] fields;
            try {
                fields = LoadedClasses.statics(c);
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += purgeObjectValue(value, target, c, f, defaultSink(c, f));
            }
        }
        return purged;
    }

    private static int purgeObjectValue(Object value, Object target, Class<?> owner, Field field,
                                        java.util.function.Consumer<Object> sink) {
        return purgeObjectValue(value, target, owner, field, sink, 0);
    }

    private static int purgeObjectValue(Object value, Object target, Class<?> owner, Field field,
                                        java.util.function.Consumer<Object> sink, int depth) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Object[] array) {
            int purged = 0;
            for (int i = 0; i < array.length; i++) {
                Object element = array[i];
                if (element instanceof Map<?, ?> map) {
                    final int index = i;
                    purged += purgeObjectMap(map, target, copy -> array[index] = copy);
                } else {
                    purged += purgeObjectValue(element, target, owner, field, sink, depth + 1);
                }
            }
            return purged;
        }
        if (value instanceof Map<?, ?> map) {
            return purgeObjectMap(map, target, sink);
        }
        if (value instanceof Collection<?> collection) {
            int purged = 0;
            try {
                purged = collection.remove(target) ? 1 : 0;
            } catch (Throwable ignored) {
            }
            if (purged == 0 && containsIdentity(collection, target)) {
                Object copy = ContainerRewrite.filteredCopy(collection, k -> true, v -> v != target);
                if (copy != null) {
                    try {
                        sink.accept(copy);
                        purged++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            return purged;
        }
        if (depth < 3 && isContainerHolder(value)) {
            int purged = 0;
            for (Field f : instanceFields(value.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object nested;
                try {
                    f.setAccessible(true);
                    nested = f.get(value);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += purgeObjectValue(nested, target, owner, f,
                        defaultSink(value, f), depth + 1);
            }
            return purged;
        }
        return 0;
    }

    private static int purgeObjectMap(Map<?, ?> map, Object target,
                                      java.util.function.Consumer<Object> sink) {
        int purged = 0;
        try {
            Iterator<?> it = map.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) it.next();
                if (entry.getKey() == target || entry.getValue() == target) {
                    it.remove();
                    purged++;
                }
            }
        } catch (Throwable ignored) {
        }
        if (purged == 0 && containsIdentity(map, target)) {
            Object copy = ContainerRewrite.filteredCopy(map, k -> k != target, v -> v != target);
            if (copy != null) {
                try {
                    sink.accept(copy);
                    purged++;
                } catch (Throwable ignored) {
                }
            }
        }
        return purged;
    }

    private static boolean containsIdentity(Map<?, ?> map, Object target) {
        int probes = 0;
        try {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == target || entry.getValue() == target) {
                    return true;
                }
                if (++probes > 64) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Kills controller-shaped objects near a point, for bosses that have NO vanilla Entity at all
     * (a plain object in a manager's list). It is known by what it is: it ticks, it can be ended, it
     * has an id that is no player's, and it is somewhere near. No name of a field is asked for, only
     * types and everyday verbs ({@link com.hmbre.agent.Verbs}). Its manager is asked to end it where
     * it can, and it is taken out of its container (filtered-copy replacement when that is vetoed).
     *
     * @return the killed controllers' UUID id fields (for client notices)
     */
    public static java.util.List<UUID> killControllersNear(net.minecraft.world.phys.Vec3 origin,
                                                           double radius) {
        java.util.List<UUID> killed = new java.util.ArrayList<>();
        for (Class<?> c : namedClasses()) {
            if (c == null || sideEffectPackage(c.getName())) {
                continue;
            }
            Field[] fields;
            try {
                fields = LoadedClasses.statics(c);
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                killInContainer(value, origin, radius, c, f, defaultSink(c, f), 0, killed);
            }
        }
        return killed;
    }

    private static int killInContainer(Object value, net.minecraft.world.phys.Vec3 origin,
                                       double radius, Class<?> owner, Field field,
                                       java.util.function.Consumer<Object> sink, int depth,
                                       java.util.List<UUID> killed) {
        if (value == null) {
            return 0;
        }
        int count = 0;
        if (value instanceof Object[] array) {
            for (Object element : array) {
                count += killInContainer(element, origin, radius, owner, field, sink, depth + 1, killed);
            }
            return count;
        }
        if (value instanceof Map<?, ?> map) {
            java.util.List<Object> found = new java.util.ArrayList<>();
            try {
                for (Object v : map.values()) {
                    if (isKillableController(v, origin, radius)) {
                        found.add(v);
                    }
                }
            } catch (Throwable ignored) {
            }
            for (Object controller : found) {
                killControllerObject(controller, owner);
                UUID id = uuidField(controller);
                if (id != null && !killed.contains(id)) {
                    killed.add(id);
                }
                count++;
            }
            if (!found.isEmpty()) {
                Object copy = ContainerRewrite.filteredCopy(map, k -> true, v -> !found.contains(v));
                if (copy != null) {
                    try {
                        sink.accept(copy);
                    } catch (Throwable ignored) {
                    }
                }
                for (Object controller : found) {
                    try {
                        map.values().remove(controller);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return count;
        }
        if (value instanceof Collection<?> collection) {
            java.util.List<Object> found = new java.util.ArrayList<>();
            try {
                for (Object v : collection) {
                    if (isKillableController(v, origin, radius)) {
                        found.add(v);
                    }
                }
            } catch (Throwable ignored) {
            }
            for (Object controller : found) {
                killControllerObject(controller, owner);
                UUID id = uuidField(controller);
                if (id != null && !killed.contains(id)) {
                    killed.add(id);
                }
                count++;
            }
            if (!found.isEmpty()) {
                Object copy = ContainerRewrite.filteredCopy(collection, k -> true, v -> !found.contains(v));
                if (copy != null) {
                    try {
                        sink.accept(copy);
                    } catch (Throwable ignored) {
                    }
                }
                for (Object controller : found) {
                    try {
                        collection.remove(controller);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return count;
        }
        if (depth < 3 && isContainerHolder(value)) {
            for (Field f : instanceFields(value.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object nested;
                try {
                    f.setAccessible(true);
                    nested = f.get(value);
                } catch (Throwable ignored) {
                    continue;
                }
                count += killInContainer(nested, origin, radius, owner, f,
                        defaultSink(value, f), depth + 1, killed);
            }
        }
        return count;
    }

    private static boolean isKillableController(Object v, net.minecraft.world.phys.Vec3 origin,
                                                double radius) {
        if (v == null || v instanceof Entity || v instanceof Level) {
            return false;
        }
        Class<?> c = v.getClass();
        if (!isController(c)) {
            return false;
        }
        UUID id = uuidField(v);
        if (id == null || ofPlayer(id)) {
            return false;
        }
        return origin == null || near(v, origin, radius);
    }

    private static void killControllerObject(Object controller, Class<?> owner) {
        endController(controller);
        // Its manager may have more to clear away than the list it is in.
        try {
            for (java.lang.reflect.Method m : owner.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                        && com.hmbre.agent.Verbs.endsBody(m.getName())
                        && m.getParameterTypes()[0] != Object.class
                        && m.getParameterTypes()[0].isInstance(controller)) {
                    m.setAccessible(true);
                    m.invoke(null, controller);
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Something of a mod's own that ticks and can be ended. */
    public static boolean isController(Class<?> type) {
        return CONTROLLER.get(type);
    }

    /** Asked for every element of every container. */
    private static final ClassValue<Boolean> CONTROLLER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return looksLikeController(type);
        }
    };

    private static boolean looksLikeController(Class<?> type) {
        boolean ticks = false;
        boolean ends = false;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (java.lang.reflect.Method m : RawReflect.methods(c)) {
                    if (m.getParameterCount() == 0 && !Modifier.isStatic(m.getModifiers())) {
                        ticks |= m.getName().equals("tick");
                        ends |= com.hmbre.agent.Verbs.endsBody(m.getName());
                    }
                }
                for (Field f : RawReflect.fields(c)) {
                    ends |= endedFlag(f);
                }
            } catch (Throwable ignored) {
            }
            if (ticks && ends) {
                return true;
            }
        }
        return false;
    }

    private static boolean endedFlag(Field f) {
        return !Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class
                && com.hmbre.agent.Verbs.ended(f.getName());
    }

    /** Tells it that it is over: its flag, and its own way to go. */
    public static void endController(Object controller) {
        java.lang.reflect.Method way = null;
        for (Class<?> c = controller.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (java.lang.reflect.Method m : RawReflect.methods(c)) {
                    if (way == null && m.getParameterCount() == 0 && m.getReturnType() == void.class
                            && !Modifier.isStatic(m.getModifiers()) && !Modifier.isAbstract(m.getModifiers())
                            && com.hmbre.agent.Verbs.endsBody(m.getName())) {
                        way = m;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (way != null) {
            try {
                RawReflect.open(way);
                way.invoke(controller);
            } catch (Throwable ignored) {
            }
        }
        for (Class<?> c = controller.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : RawReflect.fields(c)) {
                if (endedFlag(f)) {
                    try {
                        f.setAccessible(true);
                        f.setBoolean(controller, true);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /** What a mod keeps for a player ticks and has an id as well. */
    private static boolean ofPlayer(UUID id) {
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        return server != null && server.getPlayerList().getPlayer(id) != null;
    }

    private static UUID uuidField(Object controller) {
        for (Class<?> c = controller.getClass(); c != null && c != Object.class;
                c = c.getSuperclass()) {
            try {
                for (Field f : RawReflect.fields(c)) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != UUID.class) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(controller);
                    if (v instanceof UUID id) {
                        return id;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean near(Object controller, net.minecraft.world.phys.Vec3 origin, double radius) {
        for (Class<?> c = controller.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : RawReflect.fields(c)) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != net.minecraft.world.phys.Vec3.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    if (f.get(controller) instanceof net.minecraft.world.phys.Vec3 pos
                            && !pos.equals(net.minecraft.world.phys.Vec3.ZERO) && pos.distanceTo(origin) <= radius) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    /**
     * Removes UUIDs from every static map (with veto replacement), across manager instances. There are
     * thousands of classes to look through, so whoever draws the game does it a little at a time.
     */
    public static final class UuidPurge {
        private final Set<UUID> ids = new java.util.LinkedHashSet<>();
        /** Asked for while a round was under way: they get one of their own. */
        private final Set<UUID> next = new java.util.LinkedHashSet<>();
        private Class<?>[] classes;
        private int at;

        public void add(UUID id) {
            if (id != null) {
                next.add(id);
            }
        }

        public void clear() {
            ids.clear();
            next.clear();
            classes = null;
        }

        /** Goes on for about this long. */
        public void step(long nanos) {
            if (classes == null) {
                if (next.isEmpty()) {
                    return;
                }
                ids.addAll(next);
                next.clear();
                classes = loadedClasses();
                at = 0;
                return; // the list alone is work enough for once
            }
            long end = System.nanoTime() + nanos;
            while (at < classes.length && System.nanoTime() < end) {
                purge(classes[at++]);
            }
            if (at >= classes.length) {
                ids.clear();
                classes = null;
            }
        }

        private void purge(Class<?> c) {
            if (c == null || sideEffectPackage(c.getName())) {
                return;
            }
            for (Field f : LoadedClasses.statics(c)) {
                try {
                    Object value = f.get(null);
                    if (value != null) {
                        for (UUID id : ids) {
                            purgeUuidValue(value, id, c, f, defaultSink(c, f), 0);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int purgeUuidValue(Object value, UUID id, Class<?> owner, Field field,
                                      java.util.function.Consumer<Object> sink, int depth) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Object[] array) {
            int purged = 0;
            for (Object element : array) {
                purged += purgeUuidValue(element, id, owner, field, sink, depth + 1);
            }
            return purged;
        }
        if (value instanceof Map<?, ?> map) {
            int purged = 0;
            try {
                if (map.remove(id) != null) {
                    purged++;
                }
            } catch (Throwable ignored) {
            }
            if (purged == 0) {
                try {
                    if (map.containsKey(id)) {
                        Object copy = ContainerRewrite.filteredCopy(map, k -> !id.equals(k), v -> true);
                        if (copy != null) {
                            sink.accept(copy);
                            purged++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return purged;
        }
        if (depth < 3 && isContainerHolder(value)) {
            int purged = 0;
            for (Field f : instanceFields(value.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object nested;
                try {
                    f.setAccessible(true);
                    nested = f.get(value);
                } catch (Throwable ignored) {
                    continue;
                }
                purged += purgeUuidValue(nested, id, owner, f, defaultSink(value, f), depth + 1);
            }
            return purged;
        }
        return 0;
    }

    private static String describeContainer(Object value, Entity entity, Class<?> owner,
                                            Field field, int depth) {
        if (value == null) {
            return null;
        }
        if (value instanceof Object[] array) {
            for (int i = 0; i < array.length; i++) {
                String hit = describeContainer(array[i], entity, owner, field, depth + 1);
                if (hit != null) {
                    return hit + "[i=" + i + "]";
                }
            }
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            try {
                // containsKey, not get(): fastutil maps answer a non-null default for absent keys.
                if (map.containsKey(entity.getUUID())) {
                    return owner.getName() + "#" + field.getName() + "(size=" + map.size()
                            + ", uuidHit)";
                }
            } catch (Throwable ignored) {
            }
            int probes = 0;
            try {
                for (Object v : map.values()) {
                    Entity actual = entityFromValue(v);
                    if (actual == null) {
                        if (++probes > 32) {
                            break;
                        }
                        continue;
                    }
                    if (actual == entity || entity.getUUID().equals(actual.getUUID())) {
                        return owner.getName() + "#" + field.getName() + "(size=" + map.size()
                                + ", valueHit)";
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
        if (value instanceof Collection<?> collection) {
            try {
                if (collection.contains(entity)) {
                    return owner.getName() + "#" + field.getName() + "(size=" + collection.size()
                            + ", identityHit)";
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
        if (depth < 2 && isContainerHolder(value)) {
            for (Field f : instanceFields(value.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object nested;
                try {
                    f.setAccessible(true);
                    nested = f.get(value);
                } catch (Throwable ignored) {
                    continue;
                }
                String hit = describeContainer(nested, entity, owner, f, depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private StructuralSweep() {}
}
