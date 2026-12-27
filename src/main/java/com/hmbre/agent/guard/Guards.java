package com.hmbre.agent.guard;

import java.util.Map;

/**
 * v9 §2.1 / §2.3 / §3: 保護対象の要素・キー除去を「成功を装って」無視する共通ゲートと、
 * そのログ。{@code Guarded*} コレクションとスレッド外からの呼び出し置換の両方がここを通る。
 */
public final class Guards {

    private Guards() {}

    private static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 除去を拒否すべきか。{@code true} を返したら「除去しない」。
     * 保護対象でなければ false（＝素通し）。保護対象かつ不信なら true。
     */
    public static boolean block(Object target, String container) {
        if (!Prot.active) {
            return false;
        }
        if (!Prot.is(target) && !Prot.keyProtected(target)) {
            return false;
        }
        if (Trust.callerTrusted()) {
            return false; // genuine vanilla unload / save / logout / dimension change
        }
        BLOCKED.incrementAndGet();
        return true;
    }

    /** 集合/マップのキー用（id / UUID / 実体）。 */
    public static boolean blockKey(Object key, String container) {
        return block(key, container);
    }

    public static long blockedCount() {
        return BLOCKED.get();
    }

    // ---- §2.2 差し替え用ファクトリ --------------------------------------------------------
    //
    // v9 §2.2-3/§2.2-5: 元コレクションの内容をコピーしてラッパーを返す。Prot.active が偽なら
    // そのまま元を返す（ゼロコスト）。呼び出しは生成直後（コンストラクタ末尾）だけなので
    // 他参照は存在しない（v9 A6）。

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static java.util.List<Object> wrapList(java.util.List<?> src) {
        if (!Prot.active || src == null) {
            return (java.util.List<Object>) src;
        }
        if (src instanceof GuardedList) {
            return (java.util.List<Object>) src;
        }
        return new GuardedList((java.util.List) src);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static java.util.Set<Object> wrapSet(java.util.Set<?> src) {
        if (!Prot.active || src == null) {
            return (java.util.Set<Object>) src;
        }
        if (src instanceof GuardedSet) {
            return (java.util.Set<Object>) src;
        }
        return new GuardedSet((java.util.Set) src);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <V> it.unimi.dsi.fastutil.ints.Int2ObjectMap<V> wrapIntMap(
            it.unimi.dsi.fastutil.ints.Int2ObjectMap<V> src) {
        if (!Prot.active || src == null) {
            return src;
        }
        if (src instanceof it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<?>) {
            return new GuardedLinkedIntMap<>((it.unimi.dsi.fastutil.ints.Int2ObjectMap) src);
        }
        if (src instanceof GuardedLinkedIntMap || src instanceof GuardedIntMap) {
            return src;
        }
        return new GuardedIntMap<>(src);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <K, V> java.util.Map<K, V> wrapMap(java.util.Map<K, V> src) {
        if (!Prot.active || src == null) {
            return src;
        }
        if (src instanceof GuardedMap) {
            return src;
        }
        return new GuardedMap<>((java.util.Map) src);
    }

    /**
     * v9 §2.2: {@code ClassInstanceMultiMap.byClass}. Its value Lists must become GuardedList,
     * AND the list that was aliased with {@code allInstances} must stay the SAME object (the
     * already-wrapped {@code wrappedAllInstances}).
     *
     * <p>IMPORTANT: if we returned a *different* Map instance, {@code find()}'s
     * {@code computeIfAbsent} would create a fresh List that is NOT the wrapped allInstances,
     * silently breaking the map's invariant and starving {@code getEntitiesOfClass}. So we mutate
     * the SAME map in place (values only) rather than replacing it.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static java.util.Map<Class<?>, java.util.List<?>> wrapByClassMap(
            java.util.Map<Class<?>, java.util.List<?>> src, java.util.List<?> originalAllInstances) {
        if (!Prot.active || src == null) {
            return src;
        }
        try {
            // v9 §2.2: byClass values must be guarded Lists, but the map instance must stay the
            // SAME (find() uses computeIfAbsent on it; EntitySection holds the reference). The
            // entry whose value == originalAllInstances becomes a GuardedList wrapping it; the
            // caller then re-points allInstances at byClass[baseClass] so the identity (which
            // add() depends on) is preserved.
            for (java.util.Map.Entry<Class<?>, java.util.List<?>> e
                    : new java.util.ArrayList<>(src.entrySet())) {
                java.util.List<?> v = e.getValue();
                if (v == null || v instanceof GuardedList) {
                    continue;
                }
                src.put(e.getKey(), new GuardedList((java.util.List) v));
            }
            return src;
        } catch (Throwable ignored) {
            return src;
        }
    }

    /**
     * v9 §2.2: after {@link #wrapByClassMap}, the raw {@code allInstances} field must point at the
     * SAME GuardedList that {@code byClass[baseClass]} holds, because {@code add()} only appends to
     * the byClass lists. Returns {@code byClass[baseClass]} (or the fallback if absent).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static java.util.List<?> aliasAllInstances(java.util.Map<Class<?>, java.util.List<?>> byClass,
                                                      Class<?> baseClass,
                                                      java.util.List<?> fallback) {
        if (!Prot.active || byClass == null) {
            return fallback;
        }
        try {
            java.util.List<?> v = byClass.get(baseClass);
            if (v != null) {
                return v;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    // ---- §3 フィールド書き込み置換の入口 ---------------------------------------------------

    private static volatile java.lang.reflect.Field REMOVAL_REASON_FIELD;

    private static java.lang.reflect.Field reasonField(Object entity) {
        java.lang.reflect.Field cached = REMOVAL_REASON_FIELD;
        if (cached != null) {
            return cached;
        }
        try {
            for (Class<?> c = entity.getClass(); c != null; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    String n = f.getName();
                    if (n.equals("f_146795_") || n.equals("removalReason")) {
                        f.setAccessible(true);
                        REMOVAL_REASON_FIELD = f;
                        return f;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---- §2.3 呼び出し置換の入口 ---------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Object getIntMap(Object map, int key) {
        if (map instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> m) {
            return m.get(key);
        }
        return null;
    }

}
