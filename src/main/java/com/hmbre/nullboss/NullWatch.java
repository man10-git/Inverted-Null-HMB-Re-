package com.hmbre.nullboss;

import com.hmbre.event.EventAnchor;
import com.hmbre.verify.GenericSparringMob;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * The parts that keep a Null going watch each other. None of them is in charge, so whichever of
 * them is stopped, another one notices and does what is needed:
 *
 * <ul>
 *   <li><b>brain</b> - watched by the body in the same tick ({@link InvertedNullEntity#tick}): the
 *       autopilot takes over at once while the brain is reset;</li>
 *   <li><b>body</b> - its ticks are counted by the ledger's pass over the level, which moves it by
 *       the autopilot when they stay away;</li>
 *   <li><b>ledger</b> (level tick event) - watched by the server's tick list, by every body and by
 *       the client; each of them can run the pass instead;</li>
 *   <li><b>server list</b> - watched by the bodies, the ledger and the client; it is put back;</li>
 *   <li><b>display</b> - the client notices when the server side goes quiet or a body is missing and
 *       lets the autopilot move the picture; its drawing pass watches its own tick.</li>
 * </ul>
 */
public final class NullWatch {

    /** Server ticks a part may stay silent. */
    private static final int PATIENCE = 3;

    private static volatile MinecraftServer server;
    private static volatile int ledgerSeen;
    private static volatile int listSeen;
    /** Counts every sign of life of the server side, for the client. */
    private static volatile long signs;
    private static volatile boolean asked;
    private static int restored;

    private static final Runnable LIST = com.hmbre.guise.Guise.plain(Runnable.class,
            () -> EventAnchor.steadily("the watch", NullWatch::fromList));

    private NullWatch() {}

    public static void start(MinecraftServer s) {
        server = s;
        ledgerSeen = listSeen = s.getTickCount();
        s.addTickable(LIST);
    }

    public static void stop() {
        server = null;
        NullPulse.prune(id -> false);
    }

    public static long signs() {
        return signs;
    }

    /** How often a silent part was started again (tests). */
    public static int restored() {
        return restored;
    }

    // ---- signs of life, each with a look at the others ----

    /** The ledger's pass over a level begins. */
    public static void fromLedger(ServerLevel level) {
        MinecraftServer s = level.getServer();
        if (server == null && s.isRunning()) {
            start(s); // forgotten: this event does not come after the server has stopped
        }
        ledgerSeen = s.getTickCount();
        signs++;
        look(s);
    }

    /** A body ticks. */
    static void fromBody(ServerLevel level) {
        signs++;
        look(level.getServer());
    }

    /** The server's own tick list. */
    private static void fromList() {
        MinecraftServer s = server;
        if (s == null || listSeen == s.getTickCount()) {
            return;
        }
        listSeen = s.getTickCount();
        signs++;
        if (s.getTickCount() - ledgerSeen >= 1) {
            pass(s); // the event that should have come before this did not
        }
        for (ServerLevel level : GenericSparringMob.leftOutLevels(s)) {
            pass(level); // struck from the server's list, with the Null in it
        }
        if (s.getTickCount() % 200 == 0) {
            InvertedNullEntity.prunePulses();
        }
    }

    /** The client heard nothing for a while although it is not paused. */
    public static void fromClient(MinecraftServer s) {
        look(s);
    }

    private static void look(MinecraftServer s) {
        if (server != s || asked) {
            return;
        }
        int t = s.getTickCount();
        if (t - ledgerSeen <= PATIENCE && t - listSeen <= PATIENCE) {
            return;
        }
        asked = true;
        // the server is given a task of the Java library: ours would be told by its class and dropped
        s.execute(new java.util.concurrent.FutureTask<>(() -> EventAnchor.steadily("the watch", () -> { // between two ticks: nothing is being walked over then
            asked = false;
            int now = s.getTickCount();
            if (now - listSeen > PATIENCE) {
                s.addTickable(LIST);
                listSeen = now;
                restored++;
            }
            if (now - ledgerSeen > PATIENCE) {
                EventAnchor.verify();
                pass(s);
            }
        }), null));
    }

    private static void pass(ServerLevel level) {
        GenericSparringMob.tickOwn(level);
        GenericSparringMob.tickLedgerMovement(level);
        GenericSparringMob.reassert(level);
    }

    private static void pass(MinecraftServer s) {
        if (ledgerSeen != s.getTickCount()) {
            restored++;
        }
        for (ServerLevel level : s.getAllLevels()) {
            pass(level);
        }
        InvertedNullEntity.sweepBars();
        ledgerSeen = s.getTickCount();
    }
}
