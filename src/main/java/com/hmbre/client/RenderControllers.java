package com.hmbre.client;

import com.hmbre.util.ModClasses;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Strips an erased boss's render-controller from the render list its mod keeps itself.
 *
 * <p>Some mods draw their bosses themselves: objects of their own live in a static list and are
 * asked to draw every frame.
 * Deleting the vanilla entity leaves the controller in the list, so the boss keeps being drawn
 * (model texture + HP bar).
 *
 * <p>Everything here is <b>name-independent</b>:
 * <ul>
 *   <li>a boss is a private-loader entity class carrying a controller link (a field whose type
 *       is a private-loader class that draws) - see {@link ModClasses};</li>
 *   <li>the controller's entity back-reference is the single Entity-typed field, or the only
 *       one of the mod's own kind;</li>
 *   <li>the static render list is found through the agent bridge by element type
 *       ({@code AgentBridge.findStaticCollection}), or without the
 *       agent through the loader the controller comes from;</li>
 *   <li>removal uses the inherited {@code CopyOnWriteArrayList.removeIf}, which bypasses the
 *       caller-package guard on the list's own {@code remove}.</li>
 * </ul>
 */
public final class RenderControllers {

    private static final Object LOCK = new Object();
    private static final long TARGET_UUIDS_AT =
            com.hmbre.agent.Vault.Cell.<List<UUID>>lay(new ArrayList<UUID>());

    private static com.hmbre.agent.Vault.Cell<List<UUID>> TARGET_UUIDS() {
        return new com.hmbre.agent.Vault.Cell<>(TARGET_UUIDS_AT);
    }

    private static final List<Class<?>> CONTROLLER_CLASSES = new ArrayList<>();
    private static final List<String> PENDING_CLASSES = new ArrayList<>();
    private static final Map<Class<?>, List<Field>> ENTITY_FIELDS = new HashMap<>();
    private static final long LISTS_AT =
            com.hmbre.agent.Vault.Cell.<Map<Class<?>, Collection<Object>>>lay(new HashMap<Class<?>, Collection<Object>>());

    private static com.hmbre.agent.Vault.Cell<Map<Class<?>, Collection<Object>>> LISTS() {
        return new com.hmbre.agent.Vault.Cell<>(LISTS_AT);
    }

    private static volatile ClassLoader ownLoader;
    private static Method bridgeMethod;
    private static boolean bridgeTried;
    private static boolean loggedResolveFail = false;

    private RenderControllers() {}

    /** True for titans: a mod-private entity class with a render-controller link. */
    public static boolean hasController(Entity e) {
        return e != null && ModClasses.hasRenderController(e.getClass());
    }

    /** The controller class = type of the entity's controller field (or null). */
    public static Class<?> controllerClass(Entity e) {
        Field f = controllerField(e);
        return f == null ? null : f.getType();
    }

    private static Field controllerField(Entity e) {
        return e == null ? null : ModClasses.controllerField(e.getClass());
    }

    /** Registers the boss's UUID + controller class for continuous removal. Idempotent. */
    public static void track(Entity e) {
        if (!hasController(e)) return;
        if (ownLoader == null) ownLoader = e.getClass().getClassLoader();
        Class<?> ctrl = controllerClass(e);
        if (ctrl == null) {
            return;
        }
        synchronized (LOCK) {
            if (!TARGET_UUIDS().get().contains(e.getUUID())) TARGET_UUIDS().get().add(e.getUUID());
            if (!CONTROLLER_CLASSES.contains(ctrl)) CONTROLLER_CLASSES.add(ctrl);
        }
    }

    /**
     * Server told us an entity was erased. We may not have the entity locally (e.g. a titan
     * spawned far up in the sky), so remember its class name and resolve the controller class
     * later via the mod's own classloader. The name comes from the live entity at runtime, so
     * renames are harmless.
     */
    public static void trackErased(UUID uuid, String entityClassName) {
        if (uuid == null) return;
        synchronized (LOCK) {
            if (!TARGET_UUIDS().get().contains(uuid)) TARGET_UUIDS().get().add(uuid);
            if (entityClassName != null && !entityClassName.isEmpty()
                    && !PENDING_CLASSES.contains(entityClassName)) {
                PENDING_CLASSES.add(entityClassName);
            }
        }
        Class<?> ctrl = resolveControllerClass(entityClassName);
        synchronized (LOCK) {
            if (ctrl != null) {
                if (!CONTROLLER_CLASSES.contains(ctrl)) CONTROLLER_CLASSES.add(ctrl);
                PENDING_CLASSES.remove(entityClassName);
            }
        }
    }

    /** The mod's own classloader: its classes are invisible to Class.forName via our loader. */
    private static ClassLoader ownLoader() {
        ClassLoader cached = ownLoader;
        if (cached != null) return cached;
        synchronized (LOCK) {
            for (Class<?> c : CONTROLLER_CLASSES) {
                ClassLoader cl = c.getClassLoader();
                if (cl != null) {
                    ownLoader = cl;
                    return cl;
                }
            }
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                for (Entity e : mc.level.entitiesForRendering()) {
                    if (ModClasses.isModPrivate(e.getClass())) {
                        ownLoader = e.getClass().getClassLoader();
                        return ownLoader;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Class<?> resolveControllerClass(String entityClassName) {
        if (entityClassName == null || entityClassName.isEmpty()) return null;
        List<ClassLoader> loaders = new ArrayList<>();
        ClassLoader mad = ownLoader();
        if (mad != null) loaders.add(mad);
        loaders.add(RenderControllers.class.getClassLoader());
        loaders.add(Thread.currentThread().getContextClassLoader());
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try {
                Class<?> entityClass = Class.forName(entityClassName, false, cl);
                Field f = ModClasses.controllerField(entityClass);
                if (f != null) {
                    return f.getType();
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /** Retries pending notice classes once the mod's loader becomes available. */
    private static void resolvePending() {
        List<String> pending;
        synchronized (LOCK) {
            if (PENDING_CLASSES.isEmpty()) return;
            pending = new ArrayList<>(PENDING_CLASSES);
        }
        for (String cn : pending) {
            Class<?> ctrl = resolveControllerClass(cn);
            if (ctrl == null) {
                if (!loggedResolveFail) {
                    loggedResolveFail = true;
                }
                continue;
            }
            synchronized (LOCK) {
                if (!CONTROLLER_CLASSES.contains(ctrl)) CONTROLLER_CLASSES.add(ctrl);
                PENDING_CLASSES.remove(cn);
            }
        }
    }

    /** Removes every tracked titan's controller from the mod's static render list. */
    public static void sweep() {
        resolvePending();
        List<UUID> uuids;
        List<Class<?>> classes;
        synchronized (LOCK) {
            if (TARGET_UUIDS().get().isEmpty() || CONTROLLER_CLASSES.isEmpty()) return;
            uuids = new ArrayList<>(TARGET_UUIDS().get());
            classes = new ArrayList<>(CONTROLLER_CLASSES);
        }
        for (Class<?> ctrlClass : classes) {
            try {
                Collection<Object> list = renderList(ctrlClass);
                if (list == null) {
                    continue;
                }
                int before = count(list);
                list.removeIf(o -> matches(o, uuids));
            } catch (Throwable t) {
            }
        }
    }

    /**
     * One-shot removal of "ghost" controllers, run only when the player presses K. The list is
     * snapshotted by the removeIf pass, so controllers created <em>after</em> K (a freshly
     * summoned boss) are never touched. A controller is a ghost when its back-reference link is
     * null, already removed, or no longer present in the client level.
     *
     * <p>Must NOT be called every tick: at spawn time a controller can briefly exist before its
     * entity is registered, so a per-tick sweep deletes legitimate new titans.
     */
    public static void stripLingering() {
        resolvePending();
        List<Class<?>> classes;
        synchronized (LOCK) {
            if (CONTROLLER_CLASSES.isEmpty()) return;
            classes = new ArrayList<>(CONTROLLER_CLASSES);
        }
        Minecraft mc = Minecraft.getInstance();
        for (Class<?> ctrlClass : classes) {
            try {
                Collection<Object> list = renderList(ctrlClass);
                if (list == null) continue;
                int before = count(list);
                List<String> ghosts = new ArrayList<>();
                list.removeIf(o -> {
                    String d = lingering(o, mc);
                    if (d != null) { ghosts.add(d); return true; }
                    return false;
                });
            } catch (Throwable t) {
            }
        }
    }

    /** Element count via iteration: the guarded size() may lie to us. */
    private static int count(Collection<?> c) {
        int n = 0;
        for (Object ignored : c) n++;
        return n;
    }

    @SuppressWarnings("unchecked")
    private static Collection<Object> renderList(Class<?> ctrlClass) {
        synchronized (LOCK) {
            Collection<Object> cached = LISTS().get().get(ctrlClass);
            if (cached != null) return cached;
        }
        Collection<Object> found = agentList(ctrlClass);
        if (found == null) found = loaderList(ctrlClass);
        if (found != null) {
            synchronized (LOCK) {
                LISTS().get().put(ctrlClass, found);
            }
        }
        return found;
    }

    /** Name-free discovery through the agent bridge (works across renames). */
    @SuppressWarnings("unchecked")
    private static Collection<Object> agentList(Class<?> ctrlClass) {
        if (!bridgeTried) {
            bridgeTried = true;
            try {
                Class<?> bridge = Class.forName("com.hmbre.agent.AgentBridge", true,
                        ClassLoader.getSystemClassLoader());
                bridgeMethod = bridge.getMethod("findStaticCollection", Class.class);
            } catch (Throwable t) {
            }
        }
        if (bridgeMethod == null) return null;
        try {
            Object o = bridgeMethod.invoke(null, ctrlClass);
            return o instanceof Collection<?> c ? (Collection<Object>) c : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Without the agent: the same question, put to the loader the controller comes from. */
    @SuppressWarnings("unchecked")
    private static Collection<Object> loaderList(Class<?> ctrlClass) {
        ClassLoader loader = ctrlClass.getClassLoader();
        if (loader == null) return null;
        Class<?> base = ctrlClass;
        while (base.getSuperclass() != null && base.getSuperclass().getClassLoader() == loader) {
            base = base.getSuperclass();
        }
        for (Class<?> c : com.hmbre.util.OwnerClasses.loadedBy(loader)) {
            for (Field f : com.hmbre.util.LoadedClasses.statics(c)) {
                try {
                    if (!Collection.class.isAssignableFrom(f.getType())
                            || !(f.get(null) instanceof Collection<?> all) || all.isEmpty()) continue;
                    boolean fits = true;
                    for (Object o : all) {
                        if (!base.isInstance(o)) {
                            fits = false;
                            break;
                        }
                    }
                    if (fits) return (Collection<Object>) all;
                } catch (Throwable ignored) {
                    // being changed just now: next time
                }
            }
        }
        return null;
    }

    /**
     * Description of a controller that should be removed because its titan no longer exists
     * client-side, or {@code null} if it is still backed by a live entity in the level (or the
     * link is ambiguous, in which case we never guess).
     */
    private static String lingering(Object controller, Minecraft mc) {
        Class<?> cls = controller.getClass();
        Field f = ModClasses.backrefField(cls);
        if (f == null) return null;
        Object body;
        try {
            f.setAccessible(true);
            body = f.get(controller);
        } catch (Throwable t) {
            return null;
        }
        String cn = cls.getName();
        if (body == null) return cn + " backref=null";
        if (body instanceof Entity ent) {
            if (ent.isRemoved()) return cn + " backref=removed " + ent.getUUID();
            if (mc == null || mc.level == null || mc.level.getEntity(ent.getId()) == null) {
                return cn + " backref=absent " + ent.getUUID();
            }
        }
        return null;
    }

    private static boolean matches(Object controller, List<UUID> uuids) {
        Object body = ModClasses.backref(controller);
        if (body instanceof Entity ent) return uuids.contains(ent.getUUID());
        for (Field f : entityFields(controller.getClass())) {
            try {
                Object v = f.get(controller);
                if (v instanceof Entity ent && uuids.contains(ent.getUUID())) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static List<Field> entityFields(Class<?> c) {
        return ENTITY_FIELDS.computeIfAbsent(c, k -> {
            List<Field> out = new ArrayList<>();
            for (Class<?> cur = k; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field f : cur.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (!Entity.class.isAssignableFrom(f.getType())) continue;
                    try { f.setAccessible(true); out.add(f); } catch (Throwable ignored) {}
                }
            }
            return out;
        });
    }
}
