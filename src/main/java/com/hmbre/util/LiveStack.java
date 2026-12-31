package com.hmbre.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the methods that are running on this thread right now are working on: their {@code this}, their
 * arguments and variables. The virtual machine keeps that for its own diagnosis; no agent is needed.
 *
 * <p>Code the compiler has optimised no longer keeps variables it is done with. A loop still has its
 * iterator then, and that knows which element it is at.</p>
 */
public final class LiveStack {

    /**
     * @param owner  the class whose method it is
     * @param method its name and descriptor
     * @param values what it works on, primitives left out
     * @param at     the elements its loops are at
     */
    public record Frame(Class<?> owner, String method, List<Object> values, List<Object> at) {}

    private static final StackWalker WALKER;
    private static final Method LOCALS;

    static {
        StackWalker walker = null;
        Method locals = null;
        try {
            Class<?> live = Class.forName("java.lang.LiveStackFrame");
            Method make = live.getDeclaredMethod("getStackWalker", Set.class);
            RawReflect.open(make);
            walker = (StackWalker) make.invoke(null, Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE,
                    StackWalker.Option.SHOW_HIDDEN_FRAMES));
            locals = live.getDeclaredMethod("getLocals");
            RawReflect.open(locals);
        } catch (Throwable t) {
            walker = null; // another virtual machine: callers do without
        }
        WALKER = walker;
        LOCALS = locals;
    }

    private LiveStack() {}

    public static boolean works() {
        return WALKER != null;
    }

    /** The innermost first; empty where it cannot be told. */
    public static List<Frame> here(int most) {
        if (WALKER == null) {
            return List.of();
        }
        try {
            return WALKER.walk(frames -> {
                List<Frame> out = new ArrayList<>();
                frames.limit(most).forEach(f -> {
                    List<Object> values = new ArrayList<>();
                    List<Object> at = new ArrayList<>();
                    try {
                        for (Object o : (Object[]) LOCALS.invoke(f)) {
                            if (o == null || o.getClass().getName().endsWith("PrimitiveSlot")
                                    || o.getClass().getName().contains("PrimitiveSlot$")
                                    || o.getClass().getName().startsWith("java.lang.LiveStackFrame")) {
                                continue;
                            }
                            values.add(o);
                            Object element = elementAt(o);
                            if (element != null) {
                                at.add(element);
                            }
                        }
                    } catch (Throwable ignored) {
                        // this one does not say; the others may
                    }
                    out.add(new Frame(f.getDeclaringClass(), f.getMethodName() + f.getDescriptor(), values, at));
                });
                return out;
            });
        } catch (Throwable t) {
            return List.of();
        }
    }

    /** The element an iterator of the platform has handed out last. */
    private static Object elementAt(Object iterator) {
        if (!(iterator instanceof java.util.Iterator<?>) || !iterator.getClass().getName().startsWith("java.util.")) {
            return null;
        }
        try {
            Integer last = null;
            Integer cursor = null;
            Object[] shot = null;
            List<?> list = null;
            for (Class<?> c = iterator.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    Object v = f.get(iterator);
                    switch (f.getName()) {
                        case "lastRet" -> last = (Integer) v;
                        case "cursor" -> cursor = (Integer) v;
                        case "snapshot" -> shot = v instanceof Object[] a ? a : null;
                        case "this$0" -> list = v instanceof List<?> l ? l : list;
                        case "current", "lastReturned" -> {
                            if (v instanceof Map.Entry<?, ?> e) {
                                return e.getValue() == null || e.getValue() instanceof Boolean ? e.getKey() : e.getValue();
                            }
                        }
                        default -> { }
                    }
                }
            }
            if (shot != null && cursor != null && cursor > 0 && cursor <= shot.length) {
                return shot[cursor - 1];
            }
            return list != null && last != null && last >= 0 && last < list.size() ? list.get(last) : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
