package com.hmbre.agent.guard;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * v9 §2.1: entity id（int）をキーに持つ保護マップ。保護キーの除去を「成功を装って」無視する。
 * 要素が保護対象でなければ完全に素通し。
 */
public class GuardedIntMap<V> extends Int2ObjectOpenHashMap<V> {

    private static final long serialVersionUID = 1L;

    public GuardedIntMap() {
        super();
    }

    public GuardedIntMap(Int2ObjectMap<V> src) {
        super(src == null ? 0 : src.size());
        if (src != null) {
            super.putAll(src);
        }
    }

    @Override
    public V remove(int key) {
        try {
            if (Guards.blockKey(Integer.valueOf(key), "GuardedIntMap")) {
                return super.get(key); // pretend removed, keep it
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key);
    }

    @Override
    public V remove(Object key) {
        try {
            if (Guards.blockKey(key, "GuardedIntMap")) {
                return (key instanceof Integer i) ? super.get(i.intValue()) : null;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key);
    }

    @Override
    public boolean remove(int key, Object value) {
        try {
            if (Guards.blockKey(Integer.valueOf(key), "GuardedIntMap")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key, value);
    }

    @Override
    public void clear() {
        try {
            if (!Prot.active) {
                super.clear();
                return;
            }
            java.util.List<Int2ObjectMap.Entry<V>> keep = new java.util.ArrayList<>();
            for (Int2ObjectMap.Entry<V> e : int2ObjectEntrySet()) {
                if (Guards.blockKey(Integer.valueOf(e.getIntKey()), "GuardedIntMap.clear")) {
                    keep.add(e);
                }
            }
            if (keep.isEmpty()) {
                super.clear();
                return;
            }
            java.util.List<Integer> keys = new java.util.ArrayList<>();
            java.util.List<V> vals = new java.util.ArrayList<>();
            for (Int2ObjectMap.Entry<V> e : keep) {
                keys.add(e.getIntKey());
                vals.add(e.getValue());
            }
            super.clear();
            for (int i = 0; i < keys.size(); i++) {
                super.put(keys.get(i).intValue(), vals.get(i));
            }
        } catch (Throwable ignored) {
            super.clear();
        }
    }
}
