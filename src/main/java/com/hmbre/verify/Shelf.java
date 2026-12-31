package com.hmbre.verify;

import com.hmbre.agent.Vault;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** The same as {@link Roll}, for what is looked up by a key. */
public final class Shelf<K, V> {
    private final long drawer;

    /** Never kept: see {@link Vault.Count}. */
    public Shelf(long drawer) {
        this.drawer = drawer;
    }

    public static long lay() {
        return Vault.put(new ConcurrentHashMap<>());
    }

    private ConcurrentHashMap<K, V> held() {
        ConcurrentHashMap<K, V> held = Vault.get(this.drawer);
        if (held == null) {
            held = new ConcurrentHashMap<>();
            Vault.set(this.drawer, held);
        }
        return held;
    }

    public V get(K key) {
        return held().get(key);
    }

    public V put(K key, V value) {
        return held().put(key, value);
    }

    public V remove(K key) {
        return held().remove(key);
    }

    public V computeIfAbsent(K key, Function<? super K, ? extends V> make) {
        return held().computeIfAbsent(key, make);
    }

    public V merge(K key, V value, java.util.function.BiFunction<? super V, ? super V, ? extends V> how) {
        return held().merge(key, value, how);
    }

    public boolean containsKey(K key) {
        return held().containsKey(key);
    }

    public Set<K> keySet() {
        return held().keySet();
    }

    public Collection<V> values() {
        return held().values();
    }

    public Set<Map.Entry<K, V>> entrySet() {
        return held().entrySet();
    }

    public int size() {
        return held().size();
    }

    public boolean isEmpty() {
        return held().isEmpty();
    }

    public void clear() {
        held().clear();
    }
}
