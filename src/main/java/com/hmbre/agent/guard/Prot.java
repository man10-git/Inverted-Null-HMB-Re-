package com.hmbre.agent.guard;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v9 §2.1: 保護対象の判定（O(1)。アロケーション・ロック・リフレクションなし）。
 *
 * <p>名指しのクラス判定はしない。判定材料は次の3つだけ:
 * <ul>
 *   <li>protectedBodies: 実体オブジェクトの <b>identity</b> 集合（HmbSparringMob は equals を
 *       上書きしていないので Object identity で一意）。</li>
 *   <li>IDS: entity id 集合（{@code GuardedIntMap} のキー、{@code Int2ObjectMap} のキー判定用）。</li>
 *   <li>PLAYERS / Managed UUID: プレイヤー集合と世代 UUID。</li>
 * </ul>
 *
 * <p>このクラスは {@code com.hmbre.agent.*} 配下で parent-first により 1 インスタンスだけが
 * ロードされる（BodyGuard / LedgerSlab と同じ前提）。注入先のバニラクラスからもモッド側からも
 * 同じ静的集合が見える。
 */
public final class Prot {

    private static final long MANAGED_MARKER = 0x484D4252L;

    /** 保護実体（identity）。 */
    private static final java.util.concurrent.atomic.AtomicReference<Set<Object>> BODIES =
            new java.util.concurrent.atomic.AtomicReference<>(
                    java.util.Collections.newSetFromMap(new ConcurrentHashMap<>()));
    /** HMB が管理するダミー本体の entity id。 */
    private static final Set<Integer> IDS = ConcurrentHashMap.newKeySet();
    /** 保護プレイヤーの UUID。 */
    private static final Set<UUID> PLAYERS = ConcurrentHashMap.newKeySet();

    /** 保護対象が 1 体でも居るか。偽なら Guarded* は即 super へ素通し（ゼロコスト）。 */
    public static volatile boolean active;

    private static final AtomicLong REGISTERED = new AtomicLong();

    private Prot() {}

    public static void registerBody(Object body, int entityId) {
        if (body != null) {
            BODIES.get().add(body);
            // The first protected body is loaded by the game classloader: adopt it so Trust can
            // tell genuine vanilla (net.minecraft.* on THAT loader) from a foreign loader that
            // merely aliases net.minecraft.*. Without this, vanilla removals would be
            // misjudged as untrusted and blocked.
            Trust.setGameLoader(body.getClass().getClassLoader());
        }
        if (entityId >= 0) {
            IDS.add(entityId);
        }
        active = true;
        REGISTERED.incrementAndGet();
    }

    public static void unregisterBody(Object body, int entityId) {
        if (body != null) {
            BODIES.get().remove(body);
        }
        if (entityId >= 0) {
            IDS.remove(entityId);
        }
        refreshActive();
    }

    public static void registerPlayer(UUID uuid) {
        if (uuid != null) {
            PLAYERS.add(uuid);
            active = true;
        }
    }

    private static void refreshActive() {
        active = !BODIES.get().isEmpty() || !IDS.isEmpty() || !PLAYERS.isEmpty();
    }

    /** Managed UUID か（上位32bit が HMBR マーカー）。 */
    public static boolean isManaged(UUID u) {
        if (u == null) {
            return false;
        }
        return (u.getMostSignificantBits() & 0xFFFFFFFF00000000L) == (MANAGED_MARKER << 32);
    }

    /** Integer / UUID / Object キーが保護対象か。 */
    public static boolean keyProtected(Object key) {
        if (key == null || !active) {
            return false;
        }
        if (key instanceof Integer i) {
            return IDS.contains(i);
        }
        if (key instanceof UUID u) {
            return PLAYERS.contains(u) || isManaged(u);
        }
        return false;
    }

    /** 実体オブジェクトが保護対象か。 */
    public static boolean is(Object o) {
        if (o == null || !active) {
            return false;
        }
        if (o instanceof UUID u) {
            return PLAYERS.contains(u) || isManaged(u);
        }
        if (o instanceof Integer i) {
            return IDS.contains(i);
        }
        return BODIES.get().contains(o); // identity（equals 未上書きのため等価）
    }

    public static int size() {
        return BODIES.get().size();
    }

}
