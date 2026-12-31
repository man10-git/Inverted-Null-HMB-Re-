package com.hmbre.agent;

import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Agent-side guard injected into the player-body mutators of Entity / LivingEntity / Player /
 * ServerPlayer (see {@link UnRemoveAgentTransformer}). Companion of {@link InvGuard} for the
 * "mods may not touch the player" rule.
 *
 * <p>Deny-by-default: while the defense is armed, a call is allowed only if every caller frame
 * is genuine vanilla ({@code net.minecraft.*} on the game layer), framework infrastructure, the
 * JDK, or this agent. Any other mod is refused - no matter whether it uses its own classloader
 * (a private one) or Forge's shared game-layer TransformingClassLoader
 * (the usual case), and no matter how its classes are named. {@link #blockDeath} is
 * state-based (no stack inspection) and unconditionally refuses the vanilla death path while
 * armed, which also covers mod code merged into vanilla methods by mixins.
 *
 * <p>Runs on the system classloader (parent of the game loader). Armed through
 * {@link #setArmed(boolean)} by the mod's defense manager (same jar, parent-first resolution to
 * this copy); the system property {@code hmbre.defense.on} stays as the cross-copy fallback.
 */
public final class BodyGuard {

    private static final String PROP = "hmbre.defense.on";

    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private static volatile boolean armed;

    /**
     * Entity classes the player has erased. The mod mirrors its own erased-type set here so the
     * agent can refuse entities that bypass Forge's {@code EntityJoinLevelEvent} (some boss mods
     * add their respawns through {@code PersistentEntitySectionManager.addNewEntityWithoutEvent}).
     */
    private static final long BLOCKED_TYPES_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Set<String>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<java.util.Set<String>> BLOCKED_TYPES() {
        return new com.hmbre.agent.Vault.Cell<>(BLOCKED_TYPES_AT);
    }

    private static java.util.Set<String> blockedTypes() {
        return BLOCKED_TYPES().get();
    }

    /** Marks a class as permanently refused for level insertion (session lifetime). */
    public static boolean blockType(String className) {
        if (className == null) {
            return false;
        }
        blockedTypes().add(simpleKey(className));
        return blockedTypes().add(className);
    }

    /** Lifts a type block (used to un-erase HMB's own sparring-dummy classes). */
    public static boolean unblockType(String className) {
        return className != null && blockedTypes().remove(className)
                & blockedTypes().remove(simpleKey(className));
    }

    /**
     * Simple-name key that survives per-launch package randomization and JDK hidden-class
     * "/0x..." suffixes (BossEntity/0x0000028b...). A full-name-only ban only ever blocks
     * one instance of a hidden class; the simple key blocks every instance.
     */
    private static String simpleKey(String className) {
        String simple = className.substring(className.lastIndexOf('.') + 1);
        int slash = simple.indexOf('/');
        return slash >= 0 ? simple.substring(0, slash) : simple;
    }

    private static boolean isBlocked(String className) {
        return !className.startsWith("com.hmbre.nullboss.") // it has its own end, and namesakes elsewhere
                && (blockedTypes().contains(className) || blockedTypes().contains(simpleKey(className)));
    }

    /**
     * Guard for the Forge bypass entry point: false means "do not add this entity".
     * The first parameter is the section manager ({@code this}); kept so the injected call
     * passes both the receiver and the entity.
     */
    public static boolean allowEntityAdd(Object manager, Object entityAccess) {
        if (entityAccess == null) {
            return true;
        }
        String className = entityAccess.getClass().getName();
        boolean allowed = !isBlocked(className);
        if (!allowed && TURNED_AWAY().get().size() < 256) {
            TURNED_AWAY().get().add(entityAccess);
        }
        java.util.function.Consumer<Object> witness = turnedAwayWitness;
        if (!allowed && witness != null) {
            witness.accept(entityAccess);
        }
        return allowed;
    }

    /** Told at once, on the way of whoever puts it in. */
    public static volatile java.util.function.Consumer<Object> turnedAwayWitness;

    /** No event is ever fired for these. The game calls the copy of this class in its own loader. */
    private static final long TURNED_AWAY_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Queue<Object>>lay(new java.util.concurrent.ConcurrentLinkedQueue<Object>());

    private static com.hmbre.agent.Vault.Cell<java.util.Queue<Object>> TURNED_AWAY() {
        return new com.hmbre.agent.Vault.Cell<>(TURNED_AWAY_AT);
    }

    public static java.util.List<Object> takeTurnedAway() {
        java.util.List<Object> out = new java.util.ArrayList<>();
        for (Object o = TURNED_AWAY().get().poll(); o != null; o = TURNED_AWAY().get().poll()) {
            out.add(o);
        }
        return out;
    }

    /** Kinds nothing of a mod may handle any more: erased by the search that does not let go. */
    private static final long UNDRIVEN_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Set<String>>lay(ConcurrentHashMap.newKeySet());

    private static com.hmbre.agent.Vault.Cell<java.util.Set<String>> UNDRIVEN() {
        return new com.hmbre.agent.Vault.Cell<>(UNDRIVEN_AT);
    }

    private static java.util.Set<String> undriven() {
        return UNDRIVEN().get();
    }

    public static void stopDrivers(String className) {
        undriven().add(simpleKey(className));
    }

    /** @param className null for all of them */
    public static void letDrive(String className) {
        if (className == null) {
            undriven().clear();
        } else {
            undriven().remove(simpleKey(className));
        }
    }

    /** The mod is doing what it was asked to: end the body. */
    private static boolean endingIt() {
        return WALKER.walk(frames -> frames.anyMatch(
                f -> f.getClassName().equals("com.hmbre.verify.ModKillHooks")));
    }

    /**
     * Guard for whatever drives a body of a mod: false means "do nothing for it". Drivers reset the
     * removal reason and register the body again every few milliseconds, so merely clearing the
     * structures of the game never ends such a boss.
     */
    public static boolean allowDriver(Object entity) {
        if (undriven().isEmpty() || entity == null) {
            return true;
        }
        boolean allowed = !undriven().contains(simpleKey(entity.getClass().getName())) || endingIt();
        return allowed;
    }

    /**
     * The full-copy verification bodies share the exact same H pipeline, so they must get the
     * exact same agent treatment. Matched by our OWN package prefix (not a third-party mod name),
     * which keeps the lookup allocation-free and works across the agent's separate classloader.
     */
    private static final java.lang.String HARDENED_VERIFY_PREFIX = "com.hmbre.verify.GenericSparring";

    private static final ClassValue<Boolean> IS_HARDENED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                String n = c.getName();
                if (n.startsWith(HARDENED_VERIFY_PREFIX)) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }
    };

    /**
     * Generic protection registry: any class whose instances get the SAME generic guards as the
     * built-in bodies. Name-independent - a class registers itself (or is registered by its
     * owner) and every guard treats its instances as protected, exactly like a hardened body.
     *
     * <p>This exists so the defense can be exercised with generic processing only (no mod names,
     * no entity-specific self-heal). The built-in {@link #IS_HARDENED} path is untouched.
     */
    @com.hmbre.agent.Firm
    private static final java.util.Set<Class<?>> GENERIC_PROTECTED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Registers a class (and its subclasses) as generically protected. Idempotent. */
    public static void registerProtectedClass(Class<?> type) {
        if (type != null) {
            GENERIC_PROTECTED.add(type);
        }
    }

    public static void unregisterProtectedClass(Class<?> type) {
        if (type != null) {
            GENERIC_PROTECTED.remove(type);
        }
    }

    /**
     * Additional per-level tick listeners. The built-in dummy owns the single head/tail sink; these
     * let independent verification bodies hook the same L6 tick without replacing it.
     * Separate lists for head and tail: a head listener must NOT run again at the tail.
     */
    @com.hmbre.agent.Firm
    private static final java.util.List<java.util.function.Consumer<Object>> LEVEL_HEAD_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    @com.hmbre.agent.Firm
    private static final java.util.List<java.util.function.Consumer<Object>> LEVEL_TAIL_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addLevelTickHeadListener(java.util.function.Consumer<Object> listener) {
        if (listener != null) {
            LEVEL_HEAD_LISTENERS.add(listener);
        }
    }

    public static void addLevelTickTailListener(java.util.function.Consumer<Object> listener) {
        if (listener != null) {
            LEVEL_TAIL_LISTENERS.add(listener);
        }
    }

    private static boolean isGenericProtected(Class<?> type) {
        if (type == null || GENERIC_PROTECTED.isEmpty()) {
            return false;
        }
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            if (GENERIC_PROTECTED.contains(c)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The single "is this instance protected" test used by every state-based guard: the built-in
     * hardened bodies (HMB's own sparring dummies) plus every class registered through
     * {@link #registerProtectedClass}.
     */
    private static boolean isHardenedType(Class<?> type) {
        return type != null && (IS_HARDENED.get(type) || isGenericProtected(type));
    }

    /** True only for the local player classes (vanilla names, version-stable). */
    private static final ClassValue<Boolean> IS_PROTECTED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                String n = c.getName();
                if ("net.minecraft.server.level.ServerPlayer".equals(n)
                        || "net.minecraft.client.player.LocalPlayer".equals(n)) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }
    };

    /** Called by the mod's defense manager (resolves to this agent copy when attached). */
    public static void setArmed(boolean value) {
        armed = value;
    }

    /**
     * True while at least one hardened (HMB sparring) body exists. Guards that need reflection or
     * owner lookups (e.g. the synced-data guard) early-out with two volatile reads when nothing
     * is hardened and the player defense is off, so normal worlds pay nothing.
     */
    private static volatile boolean hardenedPresent =
            Boolean.getBoolean("hmbre.hardened.present");

    public static void noteHardenedPresence(boolean value) {
        hardenedPresent = value;
        try {
            System.setProperty("hmbre.hardened.present", String.valueOf(value));
        } catch (Throwable ignored) {
            // read-only security manager: the volatile above is enough for this class-loader copy
        }
    }

    private static boolean hardenedPresent() {
        return hardenedPresent
                || "true".equals(System.getProperty("hmbre.hardened.present", "false"));
    }

    /**
     * True while at least one protected body of ANY kind exists: a built-in hardened body or a
     * class registered through {@link #registerProtectedClass}. Used by the guards that early-out
     * on the hot path, so a generically-registered body does not silently lose its guards.
     */
    private static boolean protectedPresent() {
        return hardenedPresent() || !GENERIC_PROTECTED.isEmpty();
    }

    private static boolean isArmed() {
        return armed || System.getProperty(PROP, "false").equals("true");
    }

    /**
     * @param entity the entity whose method is about to run (passed as {@code this})
     * @return true to allow, false to refuse the state change
     */
    public static boolean allow(Object entity) {
        if (entity == null) {
            return true;
        }
        if (!isHardenedType(entity.getClass())
                && (!isArmed() || !IS_PROTECTED.get(entity.getClass()))) {
            return true;
        }
        return walkAllowed(entity.getClass().getClassLoader(), entity.getClass().getName());
    }

    @com.hmbre.agent.Firm
    private static volatile java.util.function.BiConsumer<Object, String> REFUSAL_SINK;

    /** Is told the body and the operation whenever a guard refuses one. Display only. */
    public static void setRefusalSink(java.util.function.BiConsumer<Object, String> sink) {
        REFUSAL_SINK = sink;
    }

    private static void refused(Object entity, String operation) {
        java.util.function.BiConsumer<Object, String> sink = REFUSAL_SINK;
        if (sink != null) {
            try {
                sink.accept(entity, operation);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Hardened dummies are protected even while the player's defense toggle is off. */
    private static boolean isProtectedBody(Object entity) {
        if (entity == null) {
            return false;
        }
        return isHardenedType(entity.getClass())
                || (isArmed() && IS_PROTECTED.get(entity.getClass()));
    }

    /**
     * Render-cancel bypass: mixin HEAD handlers that suppress drawing (e.g. a client-side
     * "render blacklist" keyed on entity UUID) must never hide a protected body. The agent
     * injects {@code if (skipRenderCancel(entity)) return;} at the head of every
     * {@code EntityRenderDispatcher} cancel handler, so the entity stays visible even though
     * it is alive on the server. Other entities keep the mod's original behaviour.
     */
    public static boolean skipRenderCancel(Object entity) {
        return isProtectedBody(entity);
    }

    /**
     * Stack walk shared by every guard: <b>deny by default</b>. Only frames that are provably
     * vanilla ({@code net.minecraft.*} on the game classloader), framework infrastructure, the
     * JDK/bootstrap, or this agent are allowed. Everything else - i.e. every other mod, whether
     * it lives in its own loader or shares Forge's game-layer TransformingClassLoader
     * - is refused while armed. Vanilla-package names alone are not
     * trusted: a foreign loader using a {@code net.minecraft.*} alias still refuses.
     */
    static boolean walkAllowed(ClassLoader game, String ownerName) {
        ClassLoader self = BodyGuard.class.getClassLoader();
        Boolean verdict = WALKER.walk(frames -> {
            Iterator<StackWalker.StackFrame> it = frames.iterator();
            if (!it.hasNext()) {
                return Boolean.TRUE;
            }
            it.next(); // this guard method
            while (it.hasNext()) {
                StackWalker.StackFrame f = it.next();
                Class<?> c = f.getDeclaringClass();
                if (c == BodyGuard.class || c == InvGuard.class) {
                    continue;
                }
                ClassLoader cl = c.getClassLoader();
                String n = c.getName();
                if (cl == null || cl == self) {
                    continue; // bootstrap / JDK / agent
                }
                if (n.startsWith("com.hmbre.")) {
                    continue; // our own mod/agent code is trusted (it places and repairs the bodies)
                }
                if (cl == game && n.startsWith("net.minecraft.")) {
                    continue; // genuine vanilla game class
                }
                if (isFramework(c)) {
                    continue; // forge / modlauncher / libraries
                }
                return Boolean.FALSE; // any non-vanilla caller -> refuse
            }
            return Boolean.TRUE;
        });
        boolean ok = Boolean.TRUE.equals(verdict);
        return ok;
    }

    /**
     * Guard for {@code Minecraft.setScreen(Screen)V}: while armed, the death screen can never
     * open (vanilla or mod-injected) - the protected player does not die server-side anyway.
     */
    public static boolean allowScreen(Object owner, Object screen) {
        if (!isArmed() || screen == null) {
            return true;
        }
        String cls = screen.getClass().getName();
        if (cls.contains("Death") || cls.contains("death")) {
            return false;
        }
        return true;
    }

    /**
     * Client-side alive invariant (generic, mod-independent): while armed, the local player always
     * answers "alive" from the vanilla getters, no matter which mod set a custom "dead" flag or
     * hijacked {@code getHealth}/{@code isDeadOrDying}. Anchored on vanilla method identities only.
     */
    private static final ClassValue<Boolean> IS_CLIENT_PLAYER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                if ("net.minecraft.client.player.LocalPlayer".equals(c.getName())) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }
    };

    private static volatile java.lang.reflect.Method ENTITY_DATA_METHOD;
    private static volatile java.lang.reflect.Method DATA_GET_METHOD;
    private static volatile java.lang.reflect.Field DATA_HEALTH_FIELD;
    private static volatile java.lang.reflect.Field DATA_OWNER_FIELD;
    private static volatile java.lang.reflect.Field DATA_ITEMS_FIELD;
    private static volatile java.lang.reflect.Method DATA_ITEM_GET;
    private static volatile java.lang.reflect.Method DATA_ITEM_SET;
    private static volatile Object HEALTH_ACCESSOR;
    private static volatile boolean HEALTH_LOOKUP_DONE;
    private static volatile Object FLAGS_ACCESSOR;
    private static volatile boolean FLAGS_LOOKUP_DONE;
    private static final Object HEALTH_LOCK = new Object();

    /** True only for the local player while armed (server players keep real state). */
    public static boolean forceClientAlive(Object entity) {
        return isArmed() && entity != null && IS_CLIENT_PLAYER.get(entity.getClass());
    }

    /** Vanilla health slot value, floored at 1 so the client can never render its own death. */
    public static float forcedHealth(Object entity) {
        try {
            Float v = readHealth(entity);
            return v == null ? 20.0F : Math.max(1.0F, v);
        } catch (Throwable t) {
            return 20.0F;
        }
    }

    /**
     * Guard for {@code SynchedEntityData.set(EntityDataAccessor, value)} (and the 3-arg variant).
     * Refuses any write that would put the protected player's <b>health accessor</b> below 1,
     * independently of the caller (plain mod call, coremod, or mixin-merged vanilla method).
     */
    public static boolean allowData(Object data, Object accessor, Object value) {
        if (data == null || accessor == null) {
            return true;
        }
        // Fast common-case exit: without a hardened body and with the player defense off there is
        // nothing this guard protects, and dataOwner() is a reflective read per synced write.
        if (!protectedPresent() && !isArmed()) {
            return true;
        }
        Object owner = dataOwner(data);
        if (owner == null) {
            return true;
        }
        boolean hardened = isHardenedType(owner.getClass());
        boolean protectedPlayer = IS_PROTECTED.get(owner.getClass());
        if (!hardened && !protectedPlayer) {
            return true;
        }
        if (!hardened && !isArmed()) {
            return true;
        }
        if (value instanceof Float && (Float) value < 1.0F) {
            Object health = healthAccessor(owner.getClass().getClassLoader());
            if (health != null && accessor == health) {
                refused(owner, "SynchedEntityData.set()");
                return false;
            }
        }
            // Visibility is NOT a boolean slot: setInvisible(true) writes bit 5 of the vanilla
            // shared-flags byte. Refuse it for hardened bodies (and the protected player) no
            // matter which caller writes it, including mixin-merged vanilla frames.
            if (value instanceof Byte && ((((Byte) value) >> 5) & 1) != 0) {
                Object flags = flagsAccessor(owner.getClass().getClassLoader());
                if (flags != null && accessor == flags) {
                    return false;
                }
            }
            // A mod may not flip arbitrary synced booleans on the protected player: that is how
        // instant-death markers ("novelized" and friends) are smuggled in. Vanilla keeps its
        // own writes. Detection is by caller, not by any mod class name. Hardened dummies
        // have no synced boolean of their own, so every TRUE write is refused outright.
        if (value == Boolean.TRUE && (hardened || !allow(owner))) {
            return false;
        }
        return true;
    }

    /** Raw health value from the vanilla data slot (null when unavailable). */
    public static Float rawHealth(Object entity) {
        if (entity == null) {
            return null;
        }
        try {
            return readHealth(entity);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Generic recovery for the protected player: reset every synced <b>boolean</b> slot that is
     * currently {@code true} to {@code false}. Death-lock flags used by mods are booleans that
     * start {@code false}, so this clears them without knowing the owning mod. Called when the
     * defense is armed (to clean state left by earlier hits) and when it is disarmed.
     */
    public static void sanitize(Object entity) {
        if (entity == null) {
            return;
        }
        try {
            Object data = entityData(entity);
            if (data == null) {
                return;
            }
            java.lang.reflect.Field items = DATA_ITEMS_FIELD;
            if (items == null) {
                items = findField(data.getClass(), "f_135345_", "itemsById");
                DATA_ITEMS_FIELD = items;
            }
            if (items == null) {
                return;
            }
            Object map = items.get(data);
            if (!(map instanceof java.util.Map<?, ?> values)) {
                return;
            }
            int cleared = 0;
            for (Object item : values.values()) {
                if (item == null) {
                    continue;
                }
                java.lang.reflect.Method get = dataItemGet(item.getClass());
                java.lang.reflect.Method set = dataItemSet(item.getClass());
                if (get == null || set == null) {
                    continue;
                }
                if (get.invoke(item) == Boolean.TRUE) {
                    set.invoke(item, Boolean.FALSE);
                    cleared++;
                }
            }
        } catch (Throwable t) {
        }
    }

    private static Object entityData(Object entity) {
        if (ENTITY_DATA_METHOD == null) {
            healthAccessor(entity.getClass().getClassLoader());
        }
        if (ENTITY_DATA_METHOD == null) {
            return null;
        }
        try {
            return ENTITY_DATA_METHOD.invoke(entity);
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.lang.reflect.Field findField(Class<?> type, String... names) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field x : c.getDeclaredFields()) {
                for (String n : names) {
                    if (x.getName().equals(n)) {
                        x.setAccessible(true);
                        return x;
                    }
                }
            }
        }
        return null;
    }

    private static java.lang.reflect.Method dataItemGet(Class<?> type) {
        java.lang.reflect.Method m = DATA_ITEM_GET;
        if (m == null) {
            m = findMethod(type, "m_135403_", "getValue");
            DATA_ITEM_GET = m;
        }
        return m;
    }

    private static java.lang.reflect.Method dataItemSet(Class<?> type) {
        java.lang.reflect.Method m = DATA_ITEM_SET;
        if (m == null) {
            m = findMethod(type, "m_135397_", "setValue");
            DATA_ITEM_SET = m;
        }
        return m;
    }

    private static java.lang.reflect.Method findMethod(Class<?> type, String srg, String mapped) {
        for (java.lang.reflect.Method m : type.getDeclaredMethods()) {
            if (m.getName().equals(srg) || m.getName().equals(mapped)) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static Object dataOwner(Object data) {
        try {
            java.lang.reflect.Field f = DATA_OWNER_FIELD;
            if (f == null) {
                for (Class<?> c = data.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (java.lang.reflect.Field x : c.getDeclaredFields()) {
                        if (x.getType().getName().equals("net.minecraft.world.entity.Entity")) {
                            x.setAccessible(true);
                            DATA_OWNER_FIELD = x;
                            f = x;
                            break;
                        }
                    }
                    if (f != null) {
                        break;
                    }
                }
            }
            return f == null ? null : f.get(data);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object healthAccessor(ClassLoader game) {
        if (!HEALTH_LOOKUP_DONE) {
            synchronized (HEALTH_LOCK) {
                if (!HEALTH_LOOKUP_DONE) {
                    try {
                        Class<?> living = Class.forName(
                                "net.minecraft.world.entity.LivingEntity", false, game);
                        for (Class<?> c = living; c != null && c != Object.class; c = c.getSuperclass()) {
                            for (java.lang.reflect.Field x : c.getDeclaredFields()) {
                                if (!java.lang.reflect.Modifier.isStatic(x.getModifiers())) {
                                    continue;
                                }
                                String n = x.getName();
                                if (n.equals("f_20961_") || n.equals("DATA_HEALTH")) {
                                    x.setAccessible(true);
                                    DATA_HEALTH_FIELD = x;
                                    HEALTH_ACCESSOR = x.get(null);
                                    break;
                                }
                            }
                            if (HEALTH_ACCESSOR != null) {
                                break;
                            }
                        }
                        ENTITY_DATA_METHOD = findNoArgMethod(living, "m_20088_", "getEntityData",
                                "SynchedEntityData");
                        Class<?> synched = Class.forName(
                                "net.minecraft.network.syncher.SynchedEntityData", false, game);
                        DATA_GET_METHOD = findAccessorGetter(synched);
                    } catch (Throwable t) {
                        HEALTH_ACCESSOR = null;
                    } finally {
                        HEALTH_LOOKUP_DONE = true;
                    }
                }
            }
        }
        return HEALTH_ACCESSOR;
    }

    /**
     * The vanilla shared-flags accessor (byte slot). Visibility lives in bit 5 of that byte, so a
     * mod can make a body invisible with a plain {@code setInvisible(true)} even though the
     * boolean-slot guard never sees it.
     */
    private static Object flagsAccessor(ClassLoader game) {
        if (!FLAGS_LOOKUP_DONE) {
            synchronized (HEALTH_LOCK) {
                if (!FLAGS_LOOKUP_DONE) {
                    try {
                        Class<?> entity = Class.forName(
                                "net.minecraft.world.entity.Entity", false, game);
                        for (java.lang.reflect.Field x : entity.getDeclaredFields()) {
                            if (!java.lang.reflect.Modifier.isStatic(x.getModifiers())) {
                                continue;
                            }
                            String n = x.getName();
                            if (n.equals("f_19805_") || n.equals("DATA_SHARED_FLAGS_ID")) {
                                x.setAccessible(true);
                                FLAGS_ACCESSOR = x.get(null);
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        FLAGS_ACCESSOR = null;
                    } finally {
                        FLAGS_LOOKUP_DONE = true;
                    }
                }
            }
        }
        return FLAGS_ACCESSOR;
    }

    private static Float readHealth(Object entity) throws Exception {
        healthAccessor(entity.getClass().getClassLoader());
        if (ENTITY_DATA_METHOD == null || DATA_GET_METHOD == null || HEALTH_ACCESSOR == null) {
            return null;
        }
        Object data = ENTITY_DATA_METHOD.invoke(entity);
        Object v = DATA_GET_METHOD.invoke(data, HEALTH_ACCESSOR);
        return v instanceof Float ? (Float) v : null;
    }

    private static java.lang.reflect.Method findNoArgMethod(Class<?> type, String srg, String mapped,
                                                            String returnSuffix) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == 0
                        && m.getReturnType().getName().endsWith(returnSuffix)
                        && (m.getName().equals(srg) || m.getName().equals(mapped))) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static java.lang.reflect.Method findAccessorGetter(Class<?> synched) {
        for (java.lang.reflect.Method m : synched.getDeclaredMethods()) {
            if (m.getParameterCount() == 1
                    && m.getParameterTypes()[0].getName().endsWith("EntityDataAccessor")
                    && (m.getName().equals("m_135370_") || m.getName().equals("get"))) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    /** Cached reflection field of the local player inside a client packet listener. */
    private static volatile java.lang.reflect.Field LISTENER_PLAYER_FIELD;

    private static java.lang.reflect.Field listenerPlayerField(Class<?> type) {
        java.lang.reflect.Field f = LISTENER_PLAYER_FIELD;
        if (f != null) {
            return f;
        }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (java.lang.reflect.Field x : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(x.getModifiers())) {
                    continue;
                }
                if (x.getType().getName().equals("net.minecraft.client.player.LocalPlayer")) {
                    x.setAccessible(true);
                    LISTENER_PLAYER_FIELD = x;
                    return x;
                }
            }
        }
        return null;
    }

    /**
     * Guard for the client-side {@code handlePlayerCombatKill(ClientboundPlayerCombatKillPacket)}
     * packet handler. Mods (or mixin-merged code) can inject the combat-kill packet directly into
     * the server-client connection of a hand-hosted server, which pops the death screen even
     * though the player never died. While armed, this packet is dropped for the local player.
     */
    public static boolean blockKillPacket(Object listener) {
        if (!isArmed() || listener == null) {
            return false;
        }
        try {
            Object p = listenerPlayerField(listener.getClass()).get(listener);
            return p != null && IS_PROTECTED.get(p.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Guard for the disconnect paths (Connection.disconnect(Component) and
     * ServerGamePacketListenerImpl.disconnect(Component)). The "instant death" is a server
     * kick: the guard target is a connection object, not a player, so the protected-player
     * filter cannot apply - instead any mod-owned frame anywhere up the stack is refused
     * while armed. Vanilla frames (normal quit, operator kick) stay allowed.
     */
    public static boolean allowDisconnect(Object entity) {
        if (!isArmed() || entity == null) {
            return true;
        }
        return walkAllowed(entity.getClass().getClassLoader(), entity.getClass().getName());
    }

    /** Last-allowed position per protected entity (state anchor of the position guard). */
    private static final long POS_ANCHOR_AT =
            Vault.Cell.<Map<Object, double[]>>lay(Collections.synchronizedMap(new WeakHashMap<>()));

    private static Vault.Cell<Map<Object, double[]>> POS_ANCHOR() {
        return new Vault.Cell<>(POS_ANCHOR_AT);
    }

    /** Set while HMB itself is placing a body: trusted, never blocked by the jump limiter. */
    private static final ThreadLocal<Boolean> POS_BYPASS = new ThreadLocal<>();
    public static void pushPosBypass() { POS_BYPASS.set(Boolean.TRUE); }
    public static void popPosBypass() { POS_BYPASS.remove(); }

    private static volatile java.lang.reflect.Field REMOVAL_REASON_FIELD;
    private static volatile boolean REMOVAL_FIELD_LOOKUP_DONE;

    private static Object removalReason(Object entity) {
        try {
            if (!REMOVAL_FIELD_LOOKUP_DONE) {
                synchronized (HEALTH_LOCK) {
                    if (!REMOVAL_FIELD_LOOKUP_DONE) {
                        try {
                            Class<?> entityClass = Class.forName(
                                    "net.minecraft.world.entity.Entity", false,
                                    entity.getClass().getClassLoader());
                            for (Class<?> c = entityClass; c != null && c != Object.class; c = c.getSuperclass()) {
                                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                                    String n = f.getName();
                                    if ("f_146795_".equals(n) || "removalReason".equals(n)) {
                                        f.setAccessible(true);
                                        REMOVAL_REASON_FIELD = f;
                                        break;
                                    }
                                }
                                if (REMOVAL_REASON_FIELD != null) {
                                    break;
                                }
                            }
                        } catch (Throwable t) {
                            REMOVAL_REASON_FIELD = null;
                        } finally {
                            REMOVAL_FIELD_LOOKUP_DONE = true;
                        }
                    }
                }
            }
            java.lang.reflect.Field f = REMOVAL_REASON_FIELD;
            return f == null ? null : f.get(entity);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Guard for {@code ChunkMap.broadcast(Entity, Packet)} - the point where the server tells
     * clients about tracked-entity changes. While the server body is still alive, a removal
     * packet must never reach the client: that is the "erase" step of the instant-kill combos
     * (ArcaneVortex sends a remove for a body it could not actually kill), and it is what makes a
     * living dummy vanish on screen. Dropping the packet is "tanking" the hit - the body is not
     * removed and is not re-spawned; the client simply keeps rendering the same entity.
     */
    public static boolean allowBroadcast(Object entity, Object packet) {
        if (entity == null || packet == null || !isProtectedBody(entity)) {
            return true;
        }
        boolean allow = true;
        String p = packet.getClass().getName();
        if (p.equals(REMOVE_PACKET) || p.equals(REMOVE_PACKET_ALT)) {
            if (!isRemovedForReal(entity)) {
                allow = false;
            }
        }
        return allow;
    }

    private static final String REMOVE_PACKET =
            "net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket";
    private static final String REMOVE_PACKET_ALT =
            "net.minecraft.network.protocol.game.PacketPlayOutEntityDestroy";

    /**
     * Client-side choke point: {@code ClientLevel.removeEntity(int, RemovalReason)} is what the
     * vanilla remove packet handler calls. An attacker that sends a vanilla remove packet for a
     * body whose server twin is still alive (or drives the packet path) must not make a living
     * dummy vanish on screen - the client would drop it and our re-add fights it every tick
     * (the flicker). Refuse KILLED/DISCARDED removals of a protected body here; genuine unloads
     * (a different reason) and our own deliberate removals (whitelisted below) still pass.
     */
    public static boolean allowClientRemove(Object level, int id, Object reason) {
        if (level == null) {
            return true;
        }
        Long until = CLIENT_REMOVE_ALLOW().get().get(id);
        if (until != null) {
            if (until < System.currentTimeMillis()) {
                CLIENT_REMOVE_ALLOW().get().remove(id);
            } else {
                return true; // HMB itself is dropping this body on purpose
            }
        }
        Object entity = clientEntityById(level, id);
        if (entity == null || !isProtectedBody(entity)) {
            return true;
        }
        String n = String.valueOf(reason);
        if (n.indexOf("KILLED") >= 0 || n.indexOf("DISCARDED") >= 0) {
            return false;
        }
        return true;
    }

    private static final long CLIENT_REMOVE_ALLOW_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, Long>>lay(new ConcurrentHashMap<Integer, Long>());

    private static com.hmbre.agent.Vault.Cell<Map<Integer, Long>> CLIENT_REMOVE_ALLOW() {
        return new com.hmbre.agent.Vault.Cell<>(CLIENT_REMOVE_ALLOW_AT);
    }

    /**
     * Marks one client-side removal as legitimate (HMB's own CompleteRemover / revival), so our
     * own remove packets are never mistaken for an attacker's erase. Short TTL: the packet is
     * processed within a tick or two.
     */
    public static void allowNextClientRemove(int id) {
        CLIENT_REMOVE_ALLOW().get().put(id, System.currentTimeMillis() + 3000L);
    }

    private static volatile java.lang.reflect.Method LEVEL_GET_ENTITY;

    private static Object clientEntityById(Object level, int id) {
        try {
            java.lang.reflect.Method m = LEVEL_GET_ENTITY;
            if (m == null) {
                for (java.lang.reflect.Method x : level.getClass().getMethods()) {
                    if (x.getParameterCount() == 1 && x.getParameterTypes()[0] == int.class
                            && x.getReturnType().getName().equals("net.minecraft.world.entity.Entity")
                            && (x.getName().equals("getEntity") || x.getName().equals("m_6815_"))) {
                        x.setAccessible(true);
                        m = x;
                        LEVEL_GET_ENTITY = x;
                        break;
                    }
                }
            }
            return m == null ? null : m.invoke(level, id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True only when the body carries a genuine unload/dimension removal reason. */
    private static boolean isRemovedForReal(Object entity) {
        Object reason = removalReason(entity);
        if (reason == null) {
            return false;
        }
        String n = reason.toString();
        return n.contains("UNLOADED") || n.contains("CHANGED_DIMENSION");
    }

    /**
     * L6 read-invalidation. A boss can write a poisoned position (1e9/NaN) directly into the
     * entity's {@code Vec3 position} field between ticks, which no method guard can stop. The agent
     * rewrites {@code Entity.getX/getY/getZ} to pass the raw value through {@link #canonicalX} etc.
     * While an attack is active we substitute HMB's canonical (safe) position, so every consumer
     * (movement, tracking, collision, render) reads the valid position - the foreign write is made
     * invisible instead of being repaired afterwards. On the fast path (no attack) it is a single
     * volatile read and the raw value is returned unchanged.
     */
    private static final long CANON_AT = com.hmbre.verify.Shelf.lay();

    private static com.hmbre.verify.Shelf<Object, double[]> CANON() {
        return new com.hmbre.verify.Shelf<>(CANON_AT);
    }

    public static void setCanonicalPos(Object entity, double x, double y, double z) {
        CANON().put(entity, new double[]{x, y, z});
    }

    public static double canonicalX(Object entity, double raw) {
        if (CANON().isEmpty()) {
            return raw;
        }
        double[] c = CANON().get(entity);
        return c != null ? c[0] : raw;
    }

    public static double canonicalY(Object entity, double raw) {
        if (CANON().isEmpty()) {
            return raw;
        }
        double[] c = CANON().get(entity);
        return c != null ? c[1] : raw;
    }

    public static double canonicalZ(Object entity, double raw) {
        if (CANON().isEmpty()) {
            return raw;
        }
        double[] c = CANON().get(entity);
        return c != null ? c[2] : raw;
    }

    /** A mod's helper is about to end this body or to write where it is, past the guards of the game. */
    public static boolean blockEntityHelper(Object entity) {
        if (!isProtectedBody(entity)) {
            return false;
        }
        return true;
    }

    /**
     * Guard for the Entity position mutators (setPos / setPosRaw / moveTo / absMoveTo /
     * teleportTo). While armed, a protected player is never moved more than the hijack
     * threshold in a single call: the crazies hammer the position from their own entity
     * classes (same classloader as the game), which the stack check cannot see. Small steps
     * keep advancing the anchor, so normal walking and gravity always pass.
     */
    public static boolean allowPos(Object entity, double x, double y, double z) {
        if (Boolean.TRUE.equals(POS_BYPASS.get())) {
            return true; // HMB's own trusted placement (revive / hijack recovery)
        }
        if (!isProtectedBody(entity)) {
            return allow(entity);
        }
        // Refuse only a teleport TO an insane/sentinel position: that is the kill signature
        // (ArcaneVortex uses +-999999 / 1e9 / NaN). Legitimate placement (a freshly constructed
        // entity sits at 0,0,0 until the spawn code moves it) and normal movement must never be
        // mistaken for a hijack - refusing those is what kept every dummy stuck at 0,0,0.
        if (!saneAnchor(x, y, z)) {
            refused(entity, "Entity.setPos()");
            return false;
        }
        // Do NOT refuse a merely LARGE (but sane) move. Refusing a jump without moving the anchor
        // froze movement: once an external effect displaced the body beyond the threshold, every
        // subsequent self-movement was measured against the stale anchor and rejected, so the
        // dummy moved in a wrong vector or not at all. Only an insane/sentinel position is refused.
        // Movement is authoritative for a sane position, so the body keeps its own motion.
        POS_ANCHOR().get().remove(entity);
        boolean ok = allow(entity);
        if (ok) {
            POS_ANCHOR().get().put(entity, new double[]{x, y, z});
        }
        return ok;
    }

    private static boolean isOrigin(double x, double y, double z) {
        return x == 0.0D && y == 0.0D && z == 0.0D;
    }

    private static boolean saneAnchor(double x, double y, double z) {        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) < 3.0E7D && Math.abs(z) < 3.0E7D
                && y > -512.0D && y < 4096.0D;
    }

    /**
     * Guard for {@code setHealth(F)V} (LivingEntity). While armed, a protected player can never
     * be set below the survival floor: bosses such as the crazies call {@code setHealth(0)}
     * directly, which bypasses every Forge damage event. Values at or above the floor go through
     * the normal stack check (mod frames refused), vanilla frames stay untouched.
     */
    public static boolean allowHealth(Object entity, float value) {
        if (entity == null) {
            return true;
        }
        boolean hardened = isHardenedType(entity.getClass());
        boolean protectedPlayer = IS_PROTECTED.get(entity.getClass());
        if (!hardened && (!isArmed() || !protectedPlayer)) {
            return true;
        }
        if (value < 1.0F) {
            refused(entity, "LivingEntity.setHealth()");
            return false;
        }
        return hardened || allow(entity);
    }

    /**
     * Guard for {@code actuallyHurt(DamageSource,F)V} (LivingEntity + Player override).
     * A mod may call it directly on the player - that path skips every damage event, so while
     * armed it is refused for a protected player outright.
     */
    public static boolean allowActuallyHurt(Object entity, Object source, float amount) {
        if (entity == null) {
            return true;
        }
        boolean hardened = isHardenedType(entity.getClass());
        if (!hardened && (!isArmed() || !IS_PROTECTED.get(entity.getClass()))) {
            return true;
        }
        refused(entity, "LivingEntity.actuallyHurt()");
        return false;
    }

    /**
     * Guard for {@code knockback(DDD)V} on LivingEntity: the push kernel. Normal combat
     * knockback stays (strength is at most a few blocks), heavy launch impulses are refused.
     */
    public static boolean allowKnockback(Object entity, double strength, double dx, double dz) {
        if (!isProtectedBody(entity)) {
            return allow(entity);
        }
        boolean heavy = Math.abs(strength) > 4.0 || (dx * dx + dz * dz) > 196.0;
        if (heavy) {
            refused(entity, "LivingEntity.knockback()");
            return false;
        }
        return allow(entity);
    }

    /**
     * Guard for {@code setDeltaMovement(DDD)V} on Entity: velocity impulses. Anything beyond
     * legitimate motion (falls, elytra, explosions) is refused while armed.
     */
    public static boolean allowVelocity(Object entity, double dx, double dy, double dz) {
        if (!isProtectedBody(entity)) {
            return allow(entity);
        }
        boolean heavy = (dx * dx + dy * dy + dz * dz) > 36.0;
        if (heavy) {
            refused(entity, "Entity.setDeltaMovement()");
            return false;
        }
        return allow(entity);
    }

    /**
     * Guard for {@code dropAllDeathLoot(DamageSource)V} (LivingEntity/Player) and
     * {@code die(DamageSource)V}: while armed, the protected player's death pipeline never
     * runs (no drops, no death message, no combat-kill packet, no death screen), regardless
     * of which code (or mixin-merged code) called it.
     */
    public static boolean blockDeath(Object entity) {
        boolean block = entity != null && (isHardenedType(entity.getClass())
                || (isArmed() && IS_PROTECTED.get(entity.getClass())));
        if (block) {
            refused(entity, "LivingEntity.die()");
        }
        return block;
    }

    /**
     * What {@code Entity.unsetRemoved()} leaves behind. A player who changes the level is taken out of
     * one and put into the other, and the mark of it has to go: with it nothing ticks the player any
     * more. A body that was killed or thrown away does not come back that way.
     */
    public static Object revivedReason(Object entity, Object reason) {
        if (reason == null || entity == null || IS_PROTECTED.get(entity.getClass())) {
            return null;
        }
        String n = String.valueOf(reason);
        return n.contains("KILLED") || n.contains("DISCARDED") ? reason : null;
    }

    /**
     * Guard for {@code remove(RemovalReason)V}: while armed, a protected player is never
     * KILLED/DISCARDED (that is the instant-kill path that bypasses {@code die}), but chunk
     * unload / logout / dimension-change removals stay allowed. Then falls back to the normal
     * stack-based check, so the protected player's body still cannot be removed by mod frames.
     */
    public static boolean allowRemove(Object entity, Object reason) {
        if (entity == null) {
            return true;
        }
        boolean hardened = isHardenedType(entity.getClass());
        boolean protectedPlayer = IS_PROTECTED.get(entity.getClass());
        if (!hardened && (!isArmed() || !protectedPlayer)) {
            return allow(entity);
        }
        String n = String.valueOf(reason);
        if (n.indexOf("KILLED") >= 0 || n.indexOf("DISCARDED") >= 0) {
            refused(entity, "Entity.remove()");
            return false;
        }
        return hardened || allow(entity);
    }

    /**
     * Guard for the structural removal primitives (PersistentEntitySectionManager
     * removeEntity/stopTracking, EntityLookup.remove, EntitySection.remove, ChunkMap/ChunkCache
     * removeEntity). Some mods do not call {@code Entity.remove}; they deregister the entity from
     * these vanilla structures directly, which bypasses {@link #allowRemove}. The receiver of
     * these calls is not the entity, so the protected body is passed as the first argument and
     * the decision is caller-based: a genuine vanilla frame (chunk unload, dimension change) may
     * proceed, any foreign mod frame may not. Hardened dummies are protected even while the
     * player's defense toggle is off.
     */
    /**
     * v6-D 列挙フィルタ: 外部の呼び出し元が {@code getAllEntities()} / {@code getAll()} で
     * 実体を列挙しても、保護対象を含まない {@link Iterable} を返す。自前・バニラは素通し。
     *
     * <p>右クリック全消去（{@code safeGetAllEntities} → 全件 {@code forceKill}）の入口を塞ぐ。
     * ここで漏れた分は B/C（シンク/入口ゲート）が受ける。名前は一切使わず、呼び出し元の
     * 信頼判定（{@link #walkAllowed}）だけで決める。ホットパスなので、保護対象がいない時に
     * 早期 return する。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Iterable<?> filterEnumeration(Object source, Iterable<?> iterable) {
        if (iterable == null) {
            return null;
        }
        if (!blockedTypes().isEmpty()) {
            // ENTITY ERASE: a type the player erased must never be enumerated again, no matter
            // which mod-private driver re-registers it (it may keep re-adding through its own
            // ChunkMap, which bypasses every add guard). Filter for ALL callers, trusted or not.
            final java.util.List<Object> withoutErased = new java.util.ArrayList<>();
            try {
                for (Object o : (Iterable) iterable) {
                    if (o instanceof net.minecraft.world.entity.Entity entity
                            && isBlocked(entity.getClass().getName())) {
                        continue;
                    }
                    withoutErased.add(o);
                }
            } catch (Throwable ignored) {
                return iterable;
            }
            iterable = withoutErased;
        }
        if (!protectedPresent() && !isArmed()) {
            return iterable; // nothing protected anywhere: zero cost
        }
        // Untrusted (mod) caller only. Vanilla/our own frames keep the full list.
        ClassLoader game = source == null ? null : source.getClass().getClassLoader();
        if (walkAllowed(game, source == null ? "" : source.getClass().getName())) {
            return iterable;
        }
        final java.util.List<Object> kept = new java.util.ArrayList<>();
        try {
            for (Object o : (Iterable) iterable) {
                if (!isProtectedBody(o)) {
                    kept.add(o);
                }
            }
        } catch (Throwable ignored) {
            return iterable;
        }
        return kept;
    }

    public static boolean allowStructuralRemove(Object entity) {
        if (!isProtectedBody(entity)) {
            return true;
        }
        boolean ok = walkAllowed(entity.getClass().getClassLoader(), entity.getClass().getName());
        // Observation (作戦A): a structural removal of a protected body that our guards ALLOWED is
        // exactly what we must explain - either the caller is genuine vanilla (a real unload) or a
        // mod reached these structures through a vanilla frame. Log who called it, throttled.
        return ok;
    }

    /**
     * Framework/infrastructure frames are trusted. Deliberately <b>package-based only</b>: the
     * loader simple name must not be used as a trust signal, because under Forge every normal mod
     * shares the game-layer {@code TransformingClassLoader} with vanilla - trusting that loader
     * would silently whitelist every mod (the old behaviour).
     *
     * <p>The FML loader layer is a sibling of the game loader, so its launch infrastructure
     * appears in the stack without being reachable through the parent chain; those packages are
     * listed explicitly.
     */
    private static boolean isFramework(Class<?> c) {
        String n = c.getName();
        return n.startsWith("net.minecraftforge.")
                || n.startsWith("cpw.mods.")
                || n.startsWith("org.spongepowered.")
                || n.startsWith("com.mojang.")
                || n.startsWith("com.hmbre.")
                || n.startsWith("org.lwjgl.")
                || n.startsWith("org.slf4j.")
                || n.startsWith("org.apache.")
                || n.startsWith("org.jetbrains.")
                || n.startsWith("org.joml.")
                || n.startsWith("it.unimi.")
                || n.startsWith("com.google.")
                || n.startsWith("java.")
                || n.startsWith("javax.")
                || n.startsWith("jdk.")
                || n.startsWith("sun.")
                || n.startsWith("kotlin.")
                || n.startsWith("scala.")
                || n.startsWith("io.netty.");
    }

    /**
     * L6-A frame-end hook. The agent injects a call to {@link #runVisualComposite()} at the end of
     * {@code GameRenderer.render} (after the GUI is drawn, i.e. after every other mod's
     * post-processing). The mod registers what to run via {@link #setVisualComposite(Object)}.
     * Because this class is loaded once by the system classloader (parent-first), the mod's
     * Runnable and the agent's call site share the same static.
     */
    @com.hmbre.agent.Firm
    private static volatile Runnable VISUAL_COMPOSITE;

    /** {@code r} is a Runnable: some mods empty every foreign method that declares one. */
    public static void setVisualComposite(Object r) {
        VISUAL_COMPOSITE = (Runnable) r;
    }

    public static void runVisualComposite() {
        VISUAL_COMPOSITE_CALLS++;
        Runnable r = VISUAL_COMPOSITE;
        if (r == null) {
            return;
        }
        try {
            r.run();
            VISUAL_COMPOSITE_RUNS++;
        } catch (Throwable t) {
            // Never let the visual layer break the frame, but record the failure ONCE so a silent
            // "composite never draws" is diagnosable (v7 rule: no silent failure).
        }
    }

    private static volatile long VISUAL_COMPOSITE_CALLS;
    private static volatile long VISUAL_COMPOSITE_RUNS;

    private static volatile long COMPOSITE_ALIVE_LAST_CALLS;
    private static volatile long COMPOSITE_ALIVE_LAST_CHANGE_NANOS;

    /**
     * True when the agent's frame-end composite hook is actually EXECUTING (not merely injected).
     * Production evidence: the injected {@code GameRenderer.render} RETURN call sometimes never
     * runs (CDIAG compHooks calls=0) even though the transformer logged the patch, leaving a
     * private framebuffer that is never composited and NOTHING visible. The mod uses this to
     * decide between the agent (private-target) path and the event-driven main-target fallback.
     *
     * <p>Alive = the call counter advanced within the last 2 seconds. Starts false, so the safe
     * main-target fallback is used until the agent proves itself.
     */
    public static boolean visualCompositeAlive() {
        long now = System.nanoTime();
        long c = VISUAL_COMPOSITE_CALLS;
        if (c != COMPOSITE_ALIVE_LAST_CALLS) {
            COMPOSITE_ALIVE_LAST_CALLS = c;
            COMPOSITE_ALIVE_LAST_CHANGE_NANOS = now;
            return c > 0L;
        }
        return c > 0L && (now - COMPOSITE_ALIVE_LAST_CHANGE_NANOS) < 2_000_000_000L;
    }

    /** L6: called at the tail of ServerLevel.tickEntities (after entity ticks, before tracking). */
    @com.hmbre.agent.Firm
    private static volatile java.util.function.Consumer<Object> TICK_ENTITIES_SINK;

    /**
     * Additional tick-entity listeners. The built-in dummy owns the single sink above; a second
     * body (e.g. a full copy used for verification) registers here so both can run.
     */
    @com.hmbre.agent.Firm
    private static final java.util.List<java.util.function.Consumer<Object>> TICK_ENTITIES_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addTickEntitiesListener(java.util.function.Consumer<Object> l) {
        if (l != null) {
            TICK_ENTITIES_LISTENERS.add(l);
        }
    }

    /** L6-A: called at the head of ServerEntity.sendChanges with the tracked entity. */
    @com.hmbre.agent.Firm
    private static volatile java.util.function.Consumer<Object> POSITION_FIX;

    /** Additional position-fix listeners (the built-in dummy owns the single sink). */
    @com.hmbre.agent.Firm
    private static final java.util.List<java.util.function.Consumer<Object>> POSITION_FIX_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addEntityPositionFixListener(java.util.function.Consumer<Object> l) {
        if (l != null) {
            POSITION_FIX_LISTENERS.add(l);
        }
    }

    public static void runEntityPositionFix(Object entity) {
        for (java.util.function.Consumer<Object> l : POSITION_FIX_LISTENERS) {
            try {
                l.accept(entity);
            } catch (Throwable ignored) {
            }
        }
        java.util.function.Consumer<Object> c = POSITION_FIX;
        if (c == null || entity == null) {
            return;
        }
        try {
            c.accept(entity);
        } catch (Throwable ignored) {
        }
    }

    /**
     * L6 (Presentation independence): receives vanilla's actual world view + projection matrices,
     * captured every frame at the head of {@code LevelRenderer.renderLevel}. This path runs even
     * while a boss silences the Forge event bus (no RenderLevelStageEvent), and the matrices are
     * vanilla's own, so the proxy cannot freeze, mirror or roll.
     */
    public interface MatSink {
        void accept(Object view, Object proj);
    }

    @com.hmbre.agent.Firm
    private static volatile MatSink MAT_SINK;

    public static void setWorldMatrixSink(MatSink s) {
        MAT_SINK = s;
    }

    public static void captureWorldMatrices(Object view, Object proj) {
        MatSink s = MAT_SINK;
        if (s == null || view == null) {
            return;
        }
        try {
            s.accept(view, proj);
        } catch (Throwable ignored) {
        }
    }

    /**
     * L6 (Movement independence): called at the head and tail of {@code ServerLevel.tick}, i.e.
     * every server tick for every level, independent of Forge's {@code LevelTickEvent}. A boss
     * Event Bus Override that silences the event bus must not stop the ledger from advancing.
     */
    @com.hmbre.agent.Firm
    private static volatile java.util.function.Consumer<Object> LEVEL_HEAD_SINK;
    @com.hmbre.agent.Firm
    private static volatile java.util.function.Consumer<Object> LEVEL_TAIL_SINK;

    public static void runLevelTickHead(Object level) {
        runListeners(LEVEL_HEAD_LISTENERS, level);
        java.util.function.Consumer<Object> c = LEVEL_HEAD_SINK;
        if (c == null || level == null) {
            return;
        }
        try {
            c.accept(level);
        } catch (Throwable ignored) {
        }
    }

    private static void runListeners(
            java.util.List<java.util.function.Consumer<Object>> listeners, Object level) {
        if (listeners.isEmpty() || level == null) {
            return;
        }
        for (java.util.function.Consumer<Object> l : listeners) {
            try {
                l.accept(level);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void runLevelTickTail(Object level) {
        runListeners(LEVEL_TAIL_LISTENERS, level);
        java.util.function.Consumer<Object> c = LEVEL_TAIL_SINK;
        if (c == null || level == null) {
            return;
        }
        try {
            c.accept(level);
        } catch (Throwable ignored) {
        }
    }

    private BodyGuard() {}
}
