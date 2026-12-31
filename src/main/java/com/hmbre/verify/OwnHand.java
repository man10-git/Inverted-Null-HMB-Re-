package com.hmbre.verify;

import com.hmbre.override.OverrideGate;
import net.minecraftforge.eventbus.EventBus;

import java.util.Iterator;

/**
 * Tells what a body does by itself from what is done to it.
 *
 * <p>Whatever a self-driven body does goes through {@link #run}. A method that moves it looks up the
 * call stack: when it does not come from there, or an event handler of a mod sits in between, it is
 * somebody else who is pushing. Nobody is recognised by name.</p>
 */
public final class OwnHand {

    /** Not a Runnable: some mods empty every foreign method that takes one. */
    @FunctionalInterface
    public interface Act {
        void run();
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private OwnHand() {}

    static void run(Act act) {
        if (OverrideGate.own(act.getClass())) { // what others hand in is not its own
            act.run();
        }
    }

    private static final StackWalker DIRECT = StackWalker.getInstance(java.util.Set.of(
            StackWalker.Option.RETAIN_CLASS_REFERENCE, StackWalker.Option.SHOW_REFLECT_FRAMES));

    /** The method that asks was called by the code of this mod itself, and not by its name from anywhere. */
    static boolean called() {
        return DIRECT.walk(frames -> frames.skip(2).findFirst())
                .map(f -> OverrideGate.own(f.getDeclaringClass())).orElse(false);
    }

    /** True when the body is not the one who wants this. */
    static boolean absent() {
        return WALKER.walk(frames -> {
            boolean mod = false;
            for (Iterator<StackWalker.StackFrame> it = frames.iterator(); it.hasNext(); ) {
                StackWalker.StackFrame f = it.next();
                Class<?> c = f.getDeclaringClass();
                if (c == OwnHand.class) {
                    if (f.getMethodName().equals("run")) {
                        return false;
                    }
                } else if (mod && c == EventBus.class) {
                    return true; // code mixed into the body's own methods is not told apart
                } else if (!mod) {
                    mod = OverrideGate.ofAMod(c);
                }
            }
            return true;
        });
    }
}
