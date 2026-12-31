package com.hmbre.override;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Set;

/**
 * The one way past the Null's defence, and it is HMB's alone. Everything that ends a Null for good
 * (the OVERRIDE sword's space, once it is let go) asks here first.
 *
 * <p>Nobody is recognised by name. The call stack is read with the real classes, and a class
 * counts by the module and loader it comes from: HMB's own, the game's, the libraries'. Anything
 * else - another mod calling in directly, by reflection, by a method handle, a proxy, or a lambda
 * it queued on the server - is refused, and the Null's ordinary defence stays in force.</p>
 *
 * <p>The leave itself is a single-use {@link Ticket}: drawn when the sword is let go, used up when
 * the deletion is due.</p>
 */
public final class OverrideGate {

    /** Leave to delete once, later. Only the instances handed out here count. */
    public static final class Ticket {
        private Ticket() {}
    }

    /** Not a Runnable: some mods empty every foreign method that takes one. */
    @FunctionalInterface
    public interface Action {
        void run();
    }

    private static final StackWalker WALKER = StackWalker.getInstance(
            Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE, StackWalker.Option.SHOW_HIDDEN_FRAMES));
    private static final long TICKETS_AT =
            com.hmbre.agent.Vault.Cell.<Set<Ticket>>lay(Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>())));

    private static com.hmbre.agent.Vault.Cell<Set<Ticket>> TICKETS() {
        return new com.hmbre.agent.Vault.Cell<>(TICKETS_AT);
    }

    private static Set<Ticket> tickets() {
        return TICKETS().get();
    }
    private static final ThreadLocal<Boolean> OPEN = new ThreadLocal<>();

    private OverrideGate() {}

    /** May the caller end a Null now? Only while a ticket is being redeemed. */
    public static boolean allowed() {
        return OPEN.get() != null && calledFromHmb();
    }

    /** A pass for {@link #redeem}, or null when the caller has no right to one. */
    public static Ticket ticket() {
        if (!cleanStack()) {
            return null;
        }
        Ticket t = new Ticket();
        tickets().add(t);
        return t;
    }

    /** Uses the pass up and runs {@code action} with the gate open. */
    public static void redeem(Ticket ticket, Action action) {
        if (ticket == null || !tickets().remove(ticket) || !calledFromHmb()) {
            return;
        }
        OPEN.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            OPEN.remove();
        }
    }

    public static void drop(Ticket ticket) {
        tickets().remove(ticket);
    }

    /**
     * HMB was called by the game itself: the nearest frame that is not HMB's or the JDK's. Mods may
     * sit further out, as relays of the event bus do.
     */
    public static boolean calledFromHmb() {
        return WALKER.walk(frames -> {
            for (Iterator<StackWalker.StackFrame> it = frames.iterator(); it.hasNext(); ) {
                Class<?> c = it.next().getDeclaringClass();
                if (own(c)) {
                    continue;
                }
                if (reflective(c)) {
                    return false;
                }
                if (!jdk(c)) {
                    return platform(c);
                }
            }
            return false;
        });
    }

    /** No other mod anywhere between the server's main loop and here. */
    private static boolean cleanStack() {
        Class<?> refused = WALKER.walk(frames -> {
            boolean game = false;
            boolean entry = false;
            for (Iterator<StackWalker.StackFrame> it = frames.iterator(); it.hasNext(); ) {
                Class<?> c = it.next().getDeclaringClass();
                if (own(c)) {
                    // Code mixed into a class of the game looks like the game. It cannot call the
                    // Null directly all the same: the way leads through one of HMB's own doors.
                    entry |= !game && !sink(c);
                    continue;
                }
                if (reflective(c)) {
                    return c;
                }
                if (jdk(c)) {
                    continue;
                }
                if (!platform(c)) {
                    return c;
                }
                game = true;
            }
            return game && entry ? null : Void.class;
        });
        return refused == null;
    }

    /** Neither HMB nor the game nor a library: code of another mod. */
    public static boolean ofAMod(Class<?> c) {
        return !own(c) && !jdk(c) && !platform(c);
    }

    /** A class of this mod, also one made for a lambda in it. */
    public static boolean own(Class<?> c) {
        return c.getModule() == OverrideGate.class.getModule()
                && c.getClassLoader() == OverrideGate.class.getClassLoader();
    }

    /** What is being protected, as opposed to who may ask for it. */
    private static boolean sink(Class<?> c) {
        return c == OverrideGate.class || com.hmbre.verify.GenericSparringMob.class.isAssignableFrom(c);
    }

    private static boolean reflective(Class<?> c) {
        return c == java.lang.reflect.Method.class || c == java.lang.reflect.Constructor.class
                || java.lang.reflect.Proxy.isProxyClass(c)
                || java.lang.invoke.MethodHandle.class.isAssignableFrom(c);
    }

    private static boolean jdk(Class<?> c) {
        ClassLoader l = c.getClassLoader();
        return l == null || l == ClassLoader.getPlatformClassLoader();
    }

    /** The game, Forge, and the libraries below the mods. */
    private static boolean platform(Class<?> c) {
        Module m = c.getModule();
        ClassLoader l = c.getClassLoader();
        if (l == Entity.class.getClassLoader()) {
            return m == Entity.class.getModule() || m == MinecraftForge.class.getModule();
        }
        return l == CommandDispatcher.class.getClassLoader() || l == IEventBus.class.getClassLoader();
    }
}
