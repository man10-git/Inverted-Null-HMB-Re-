package com.hmbre.verify;

import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A set of bodies that does not say so: neither a collection nor a map. Whoever wants all of a kind
 * gone looks through the static collections of its class and strikes at everything alive in them,
 * and so finds the next body before it has had its first tick. The search goes on through the fields
 * of our own objects, but not into those of the JDK: hence the reference in between.
 */
public final class Roll<T> implements Iterable<T> {
    private final AtomicReference<Set<T>> held = new AtomicReference<>(ConcurrentHashMap.newKeySet());

    public boolean add(T one) {
        return this.held.get().add(one);
    }

    public boolean remove(T one) {
        return this.held.get().remove(one);
    }

    public boolean contains(T one) {
        return this.held.get().contains(one);
    }

    public int size() {
        return this.held.get().size();
    }

    public void clear() {
        this.held.get().clear();
    }

    @Override
    public Iterator<T> iterator() {
        return this.held.get().iterator();
    }

    Set<T> view() {
        return this.held.get();
    }
}
