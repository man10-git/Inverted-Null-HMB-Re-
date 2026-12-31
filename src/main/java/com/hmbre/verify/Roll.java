package com.hmbre.verify;

import com.hmbre.agent.Vault;

import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A set of bodies that does not say so: neither a collection nor a map, and there is no way from here
 * to its content. Whoever wants all of a kind gone looks through the static fields of all classes and
 * everything that hangs on them, and strikes at what is alive there; this one only knows the number
 * of its drawer in the {@link Vault}, and even the number is all that a class keeps of it. The drawer
 * is never given back.
 */
public final class Roll<T> implements Iterable<T> {
    private final long drawer;

    /** Never kept: see {@link Vault.Count}. */
    public Roll(long drawer) {
        this.drawer = drawer;
    }

    public static long lay() {
        return Vault.put(ConcurrentHashMap.newKeySet());
    }

    private Set<T> held() {
        Set<T> held = Vault.get(this.drawer);
        if (held == null) {
            held = ConcurrentHashMap.newKeySet();
            Vault.set(this.drawer, held);
        }
        return held;
    }

    public boolean add(T one) {
        return held().add(one);
    }

    public boolean remove(T one) {
        return held().remove(one);
    }

    public boolean contains(T one) {
        return held().contains(one);
    }

    public int size() {
        return held().size();
    }

    public void clear() {
        held().clear();
    }

    @Override
    public Iterator<T> iterator() {
        return held().iterator();
    }

    Set<T> view() {
        return held();
    }
}
