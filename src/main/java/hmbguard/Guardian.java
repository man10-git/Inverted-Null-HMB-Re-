package hmbguard;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the code of this mod its own when another agent tries to rewrite it while the game runs.
 *
 * <p>A transformer registered by another agent that came later runs after every transformer of
 * this agent, and the JVM hands a redefinition or retransformation through every transformer of
 * every agent before it applies the result. Bytes put back with {@link
 * Instrumentation#redefineClasses} can therefore be overwritten again by that later transformer
 * in the very same call, and the call still reports success.
 *
 * <p>What no later transformer can undo is the bytes themselves: on a redefinition or
 * retransformation of one of our classes that this agent did not start, the last transformer of
 * this agent (this one) hands over bytes that are not a class file. A later transformer that
 * works on class files cannot parse them and drops out; the JVM rejects what is left, the call
 * fails for whoever made it, and the class stays exactly as it was. Loading our classes is not
 * touched, and the code this mod should have is repaired at load time by {@code OwnCode}.
 *
 * <p>This class lives outside {@code com.hmbre} so a rewrite of that package cannot reach it.
 * Copies loaded by other class loaders hold no state that matters; only the agent's copy is
 * called by the JVM as a transformer.
 */
public final class Guardian implements ClassFileTransformer {

    private static final String PREFIX = "com/hmbre/";
    /** Not a class file: the answer to a foreign redefinition of one of our classes. */
    private static final byte[] REFUSED = { (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF };

    private static final ConcurrentHashMap<String, byte[]> GOOD = new ConcurrentHashMap<>();
    private static final ThreadLocal<int[]> SELF = ThreadLocal.withInitial(() -> new int[1]);

    private static volatile Instrumentation inst;
    private static volatile long lastNote;

    private Guardian() {}

    public static void install(Instrumentation instrumentation) {
        if (instrumentation == null || inst != null) {
            return;
        }
        inst = instrumentation;
        try {
            // Registered after every other transformer of this agent, so it is the last one to
            // see a class before the next agent's transformer does.
            instrumentation.addTransformer(new Guardian(), true);
        } catch (Throwable ignored) {
            // never break loading
        }
    }

    /** Marks the redefinitions/retransformations started by this agent, so they are not refused. */
    public static void beginSelf() {
        SELF.get()[0]++;
    }

    public static void endSelf() {
        int[] n = SELF.get();
        if (--n[0] <= 0) {
            SELF.remove();
        }
    }

    public static boolean selfRetransform() {
        return SELF.get()[0] > 0;
    }

    /** Records the code the class of this internal name should have. */
    public static void good(String internalName, byte[] bytes) {
        if (internalName == null || bytes == null || !internalName.startsWith(PREFIX)) {
            return;
        }
        GOOD.putIfAbsent(internalName, bytes);
    }

    /**
     * Called at points the game passes often (a level tick, a frame, an event). Nothing is left
     * broken to put back later: a foreign redefinition is refused before it can apply.
     */
    public static void flush() {
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefined,
                            ProtectionDomain domain, byte[] code) {
        if (inst == null || className == null || redefined == null || code == null
                || !className.startsWith(PREFIX) || selfRetransform()) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (now - lastNote >= 500L) {
            lastNote = now;
        }
        return REFUSED.clone();
    }
}
