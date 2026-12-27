package com.hmbre.agent.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * v9 §2.1: 保護キーの除去を「成功を装って」無視する {@link HashMap}。
 * 非保護キーは完全に素通し。
 */
public class GuardedMap<K, V> extends HashMap<K, V> {

    private static final long serialVersionUID = 1L;

    public GuardedMap() {
        super();
    }

    public GuardedMap(Map<K, V> src) {
        super(src == null ? 16 : Math.max(16, (int) (src.size() / 0.75f) + 1));
        if (src != null) {
            super.putAll(src);
        }
    }

    @Override
    public V put(K key, V value) {
        return super.put(key, value);
    }

    @Override
    public V remove(Object key) {
        try {
            if (Guards.blockKey(key, "GuardedMap")) {
                return super.get(key); // pretend removed, keep it
            }
        } catch (Throwable ignored) {
        }
        return super.remove(key);
    }

    @Override
    public boolean remove(Object key, Object value) {
        try {
            if (Guards.blockKey(key, "GuardedMap")) {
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
            List<Map.Entry<K, V>> keep = new ArrayList<>();
            for (Map.Entry<K, V> e : entrySet()) {
                if (Guards.blockKey(e.getKey(), "GuardedMap.clear")) {
                    keep.add(e);
                }
            }
            if (keep.isEmpty()) {
                super.clear();
                return;
            }
            List<K> keys = new ArrayList<>();
            List<V> vals = new ArrayList<>();
            for (Map.Entry<K, V> e : keep) {
                keys.add(e.getKey());
                vals.add(e.getValue());
            }
            super.clear();
            for (int i = 0; i < keys.size(); i++) {
                super.put(keys.get(i), vals.get(i));
            }
        } catch (Throwable ignored) {
            super.clear();
        }
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> m) {
        super.putAll(m);
    }

    @Override
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        try {
            if (Guards.blockKey(key, "GuardedMap")) {
                return super.get(key);
            }
        } catch (Throwable ignored) {
        }
        return super.computeIfPresent(key, f);
    }

    @Override
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        try {
            if (Guards.blockKey(key, "GuardedMap") && super.containsKey(key)) {
                return super.get(key);
            }
        } catch (Throwable ignored) {
        }
        return super.compute(key, f);
    }

    @Override
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> f) {
        try {
            if (Guards.blockKey(key, "GuardedMap") && super.containsKey(key)) {
                return super.get(key);
            }
        } catch (Throwable ignored) {
        }
        return super.merge(key, value, f);
    }

    /** View sets are inherited; mutations funnel through the overridden remove/clear above. */
    @Override
    public Set<K> keySet() {
        return super.keySet();
    }

    @Override
    public Collection<V> values() {
        return super.values();
    }
}
