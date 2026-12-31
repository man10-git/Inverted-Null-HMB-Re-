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

    /** 保護実体（identity）。 */
    private static final long BODIES_AT =
            com.hmbre.agent.Vault.Cell.<Set<Object>>lay(java.util.Collections.newSetFromMap(new ConcurrentHashMap<>()));

    private static com.hmbre.agent.Vault.Cell<Set<Object>> BODIES() {
        return new com.hmbre.agent.Vault.Cell<>(BODIES_AT);
    }

    /** HMB が管理するダミー本体の entity id。 */
    private static final long IDS_AT =
            com.hmbre.agent.Vault.Cell.<Set<Integer>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<Integer>> IDS() {
        return new com.hmbre.agent.Vault.Cell<>(IDS_AT);
    }

    /** 保護プレイヤーの UUID。 */
    private static final long PLAYERS_AT =
            com.hmbre.agent.Vault.Cell.<Set<UUID>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<Set<UUID>> PLAYERS() {
        return new com.hmbre.agent.Vault.Cell<>(PLAYERS_AT);
    }

    /** 保護対象が 1 体でも居るか。偽なら Guarded* は即 super へ素通し（ゼロコスト）。 */
    public static volatile boolean active;

    private static final AtomicLong REGISTERED = new AtomicLong();

    private Prot() {}

    public static void registerBody(Object body, int entityId) {
        if (body != null) {
            BODIES().get().add(body);
            // The first protected body is loaded by the game classloader: adopt it so Trust can
            // tell genuine vanilla (net.minecraft.* on THAT loader) from a foreign loader that
            // merely aliases net.minecraft.*. Without this, vanilla removals would be
            // misjudged as untrusted and blocked.
            Trust.setGameLoader(body.getClass().getClassLoader());
        }
        if (entityId >= 0) {
            IDS().get().add(entityId);
        }
        active = true;
        REGISTERED.incrementAndGet();
    }

    public static void unregisterBody(Object body, int entityId) {
        if (body != null) {
            BODIES().get().remove(body);
        }
        if (entityId >= 0) {
            IDS().get().remove(entityId);
        }
        refreshActive();
    }

    public static void registerPlayer(UUID uuid) {
        if (uuid != null) {
            PLAYERS().get().add(uuid);
            active = true;
        }
    }

    private static void refreshActive() {
        active = !BODIES().get().isEmpty() || !IDS().get().isEmpty() || !PLAYERS().get().isEmpty();
    }

    /** Managed UUID か（{@link com.hmbre.agent.BodyIds}）。 */
    public static boolean isManaged(UUID u) {
        return com.hmbre.agent.BodyIds.record(u) != 0L;
    }

    /** Integer / UUID / Object キーが保護対象か。 */
    public static boolean keyProtected(Object key) {
        if (key == null || !active) {
            return false;
        }
        if (key instanceof Integer i) {
            return IDS().get().contains(i);
        }
        if (key instanceof UUID u) {
            return PLAYERS().get().contains(u) || isManaged(u);
        }
        return false;
    }

    /** 実体オブジェクトが保護対象か。 */
    public static boolean is(Object o) {
        if (o == null || !active) {
            return false;
        }
        if (o instanceof UUID u) {
            return PLAYERS().get().contains(u) || isManaged(u);
        }
        if (o instanceof Integer i) {
            return IDS().get().contains(i);
        }
        return BODIES().get().contains(o); // identity（equals 未上書きのため等価）
    }

    public static int size() {
        return BODIES().get().size();
    }

}
