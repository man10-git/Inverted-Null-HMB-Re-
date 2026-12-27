package com.hmbre.agent.guard;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;

/**
 * v9 §2.1 / §2.2 注意: 順序付き反復が必要なホスト（{@code EntityTickList.active/passive}、
 * {@code EntityLookup.byId}）用。{@link Int2ObjectLinkedOpenHashMap} を継承する。
 */
public class GuardedLinkedIntMap<V> extends Int2ObjectLinkedOpenHashMap<V> {

    private static final long serialVersionUID = 1L;

    public GuardedLinkedIntMap() {
        super();
    }

    public GuardedLinkedIntMap(Int2ObjectMap<V> src) {
        super(src == null ? 0 : src.size());
        if (src != null) {
            super.putAll(src);
        }
    }

    @Override
    public V put(int key, V value) {
        return super.put(key, value);
    }

    @Override
    public V put(Integer key, V value) {
        return super.put(key, value);
    }

    @Override
    public V remove(int key) {
        try {
            if (Guards.blockKey(Integer.valueOf(key), "GuardedLinkedIntMap")) {
                return super.get(key);
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key);
    }

    @Override
    public V remove(Object key) {
        try {
            if (Guards.blockKey(key, "GuardedLinkedIntMap")) {
                return (key instanceof Integer i) ? super.get(i.intValue()) : null;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key);
    }

    @Override
    public boolean remove(int key, Object value) {
        try {
            if (Guards.blockKey(Integer.valueOf(key), "GuardedLinkedIntMap")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key, value);
    }

    // NOTE: clear() is NOT guarded on purpose. EntityTickList.ensureActiveIsNotIterated() uses
    // passive.clear() as the swap operation; preserving protected entries here corrupts the
    // active/passive swap and stops EVERY entity from ticking (total loss of revival). A
    // "clear" on a tick list is always an internal structural operation, never an attacker kill.
    @Override
    public void clear() {
        super.clear();
    }
}
