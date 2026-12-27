package com.hmbre.verify;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** The same as {@link Roll}, for what is looked up by a key. */
public final class Shelf<K, V> {
    private final AtomicReference<ConcurrentHashMap<K, V>> held = new AtomicReference<>(new ConcurrentHashMap<>());

    public V get(K key) {
        return this.held.get().get(key);
    }

    public V put(K key, V value) {
        return this.held.get().put(key, value);
    }

    public V remove(K key) {
        return this.held.get().remove(key);
    }

    public boolean containsKey(K key) {
        return this.held.get().containsKey(key);
    }

    public Collection<V> values() {
        return this.held.get().values();
    }

    public java.util.Set<java.util.Map.Entry<K, V>> entrySet() {
        return this.held.get().entrySet();
    }

    public int size() {
        return this.held.get().size();
    }

    public boolean isEmpty() {
        return this.held.get().isEmpty();
    }

    public void clear() {
        this.held.get().clear();
    }
}
