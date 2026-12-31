package com.hmbre.util;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A map that is what it was, except that certain individuals are not entered in it any more.
 *
 * <p>For a register that is filled again from a copy outside the game's memory each time it is found
 * empty. The copy is not touched; what is read from it just does not get in. Everybody else does.</p>
 */
public final class Doors {

    private static final long SHUT_OUT_AT =
            com.hmbre.agent.Vault.Cell.<Set<UUID>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<UUID>> SHUT_OUT() {
        return new com.hmbre.agent.Vault.Cell<>(SHUT_OUT_AT);
    }

    private static Set<UUID> shutOut() {
        return SHUT_OUT().get();
    }

    private Doors() {}

    public static void shutOut(UUID id) {
        if (com.hmbre.verify.GenericSparringMob.spared(id)) {
            return;
        }
        shutOut().add(id);
    }

    public static void openAll() {
        shutOut().clear();
    }

    private static boolean out(Object key) {
        return key instanceof UUID && shutOut().contains(key);
    }

    /** A copy with a door, or null if this kind of map cannot be stood in for. */
    @SuppressWarnings("unchecked")
    public static Map<Object, Object> guard(Map<?, ?> map) {
        Map<Object, Object> all = (Map<Object, Object>) map;
        Class<?> type = map.getClass();
        return type == LinkedHashMap.class ? new Linked(all) : type == HashMap.class ? new Hashed(all)
                : type == ConcurrentHashMap.class ? new Concurrent(all) : null;
    }

    // Whoever computes a value gets it, but it is not kept: a null where none is expected would be a crash.

    private static final class Linked extends LinkedHashMap<Object, Object> {
        Linked(Map<Object, Object> all) {
            all.forEach(super::put);
        }

        @Override
        public Object put(Object k, Object v) {
            return out(k) ? null : super.put(k, v);
        }

        @Override
        public Object putIfAbsent(Object k, Object v) {
            return out(k) ? null : super.putIfAbsent(k, v);
        }

        @Override
        public void putAll(Map<?, ?> m) {
            m.forEach(this::put);
        }

        @Override
        public Object computeIfAbsent(Object k, Function<? super Object, ?> f) {
            return out(k) ? f.apply(k) : super.computeIfAbsent(k, f);
        }

        @Override
        public Object compute(Object k, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? f.apply(k, null) : super.compute(k, f);
        }

        @Override
        public Object merge(Object k, Object v, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? v : super.merge(k, v, f);
        }
    }

    private static final class Hashed extends HashMap<Object, Object> {
        Hashed(Map<Object, Object> all) {
            all.forEach(super::put);
        }

        @Override
        public Object put(Object k, Object v) {
            return out(k) ? null : super.put(k, v);
        }

        @Override
        public Object putIfAbsent(Object k, Object v) {
            return out(k) ? null : super.putIfAbsent(k, v);
        }

        @Override
        public void putAll(Map<?, ?> m) {
            m.forEach(this::put);
        }

        @Override
        public Object computeIfAbsent(Object k, Function<? super Object, ?> f) {
            return out(k) ? f.apply(k) : super.computeIfAbsent(k, f);
        }

        @Override
        public Object compute(Object k, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? f.apply(k, null) : super.compute(k, f);
        }

        @Override
        public Object merge(Object k, Object v, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? v : super.merge(k, v, f);
        }
    }

    private static final class Concurrent extends ConcurrentHashMap<Object, Object> {
        Concurrent(Map<Object, Object> all) {
            all.forEach(super::put);
        }

        @Override
        public Object put(Object k, Object v) {
            return out(k) ? null : super.put(k, v);
        }

        @Override
        public Object putIfAbsent(Object k, Object v) {
            return out(k) ? null : super.putIfAbsent(k, v);
        }

        @Override
        public void putAll(Map<?, ?> m) {
            m.forEach(this::put);
        }

        @Override
        public Object computeIfAbsent(Object k, Function<? super Object, ?> f) {
            return out(k) ? f.apply(k) : super.computeIfAbsent(k, f);
        }

        @Override
        public Object compute(Object k, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? f.apply(k, null) : super.compute(k, f);
        }

        @Override
        public Object merge(Object k, Object v, BiFunction<? super Object, ? super Object, ?> f) {
            return out(k) ? v : super.merge(k, v, f);
        }
    }
}
