package com.hmbre.util;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Name-independent classification of mod-defined classes.
 *
 * <p>A mod may define its classes in its own private classloader (defineClass)
 * and renames packages/classes between versions, so hardcoded names are not a contract. Instead
 * the classloader identity is used: the game (transforming) loader and its ancestors are
 * trusted; a child private loader or an unrelated loader belongs to a mod.
 *
 * <p>On top of that, a body that is drawn by something else than the game is recognised: it has a field
 * for an object of its mod that is no entity and draws ({@code PoseStack} is what the game gives to
 * whoever draws).
 */
public final class ModClasses {

    /** Loader of vanilla/Forge classes; mods normally share it, not all do. */
    private static final ClassLoader GAME = Entity.class.getClassLoader();

    /**
     * Identity key that survives per-launch package randomization. A mod's coremod may inject
     * duplicate "reference" classes (same class simple name, random package such as
     * {@code net.minecraft.usuoklncq}) whose package changes every launch, so an exact-class or
     * full-name match only works on the launches where the visible body is the original class.
     * The simple name ({@code C123}, {@code C456$4}) is stable across those duplicates.
     */
    public static String simpleKey(Class<?> type) {
        if (type == null) {
            return "";
        }
        String name = type.getName();
        name = name.substring(name.lastIndexOf('.') + 1);
        // JDK hidden classes append a per-instance "/0x<hex>" identity suffix
        // (BossEntity/0x000001f8...). Strip it or every instance gets its own key and
        // class-wide erase / type bans never match twice.
        int slash = name.indexOf('/');
        if (slash >= 0) {
            name = name.substring(0, slash);
        }
        return name;
    }

    /** Whether two classes share the same {@link #simpleKey} (package-randomization tolerant). */
    public static boolean sameSimpleClass(Class<?> a, Class<?> b) {
        return a != null && b != null && simpleKey(a).equals(simpleKey(b));
    }

    private static final Field[] NONE = new Field[0];

    private static final ClassValue<Field[]> CONTROLLER_FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (isControllerType(type, f.getType()) && hasRenderMethod(f.getType())) {
                        return new Field[]{f};
                    }
                }
            }
            return NONE;
        }
    };

    private static final ClassValue<Field[]> BACKREF_FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            Field only = null;
            Field own = null;
            int all = 0;
            int owns = 0;
            for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || !Entity.class.isAssignableFrom(f.getType())) continue;
                    only = f;
                    all++;
                    if (isModPrivate(f.getType())) {
                        own = f;
                        owns++;
                    }
                }
            }
            if (all > 1) {
                only = owns == 1 ? own : null; // a target can be any creature; otherwise never guess
            }
            return only == null ? NONE : new Field[]{only};
        }
    };

    private static final ClassValue<Boolean> RENDER_METHODS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Method m : k.getDeclaredMethods()) {
                    if (draws(m)) return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }
    };

    private static final ClassValue<Boolean> WITH_CONTROLLER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return isModPrivate(type) && controllerField(type) != null;
        }
    };

    /** True when the class was defined by a mod's private loader (not the game loader). */
    public static boolean isModPrivate(Class<?> c) {
        if (c == null) return false;
        ClassLoader cl = c.getClassLoader();
        if (cl == null || cl == GAME) return false;
        return !isAncestor(GAME, cl); // loader above the game loader is JDK/system
    }

    /** True for a mod's bodies that something else of the mod draws. */
    public static boolean hasRenderController(Class<?> c) {
        return c != null && WITH_CONTROLLER.get(c);
    }

    /** The controller field of a boss class, or null when there is none. */
    public static Field controllerField(Class<?> entityClass) {
        if (entityClass == null) return null;
        Field[] f = CONTROLLER_FIELDS.get(entityClass);
        return f.length == 0 ? null : f[0];
    }

    /** The entity back-reference field of a controller class, or null when ambiguous. */
    public static Field backrefField(Class<?> controllerClass) {
        if (controllerClass == null) return null;
        Field[] f = BACKREF_FIELDS.get(controllerClass);
        return f.length == 0 ? null : f[0];
    }

    /** Current value of the back-reference field, or null. */
    public static Object backref(Object controller) {
        if (controller == null) return null;
        Field f = backrefField(controller.getClass());
        if (f == null) return null;
        try {
            f.setAccessible(true);
            return f.get(controller);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the class has a method that draws. */
    public static boolean hasRenderMethod(Class<?> c) {
        return c != null && RENDER_METHODS.get(c);
    }

    private static boolean isControllerType(Class<?> entityClass, Class<?> type) {
        return type != null && type != entityClass
                && !Entity.class.isAssignableFrom(type)
                && isModPrivate(type);
    }

    /** Whatever draws something in the world is handed the game's pose stack, whatever else it wants. */
    private static boolean draws(Method m) {
        if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
            return false;
        }
        for (Class<?> p : m.getParameterTypes()) {
            if (p.getName().equals("com.mojang.blaze3d.vertex.PoseStack")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAncestor(ClassLoader node, ClassLoader maybeAncestor) {
        for (ClassLoader p = node; p != null; p = p.getParent()) {
            if (p == maybeAncestor) {
                return true;
            }
        }
        return false;
    }

    private ModClasses() {}
}
