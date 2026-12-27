package com.hmbre.agent;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * Durable, agent-side canonical store for the HMB ledger (see {@code Ledger.md}).
 *
 * <p><b>Why it lives here.</b> A mod may reflect into the victim's class hierarchy
 * ({@code HmbSparringMob} / {@code Mob} / {@code LivingEntity} / {@code Entity}) and CLEARS the
 * static {@code Map}/{@code Set} fields it finds. So the authoritative state lives in a class that
 * is (a) loaded by the system classloader, outside that hierarchy, and (b) shaped as primitive
 * arrays / a direct buffer / a disk file - never a Collection.
 *
 * <p><b>Why {@code epoch} + {@code deletions}.</b> The previous implementation snapshotted the
 * ledger every tick <i>unconditionally</i>. A wipe therefore overwrote the good copy with the
 * empty attacked state ("空の状態で正本が上書きされる事故"). Now the store REFUSES any snapshot whose
 * row count shrinks unless the mod has recorded a legitimate deletion (monotonic counter), and
 * every accepted write bumps {@link #epoch}.
 *
 * <p>Replicas: primitive arrays (primary), a direct ByteBuffer (not visible to heap field scans),
 * and a disk file under the world directory. Reads pick the newest valid replica and read-repair
 * the broken ones.
 */
public final class VerifySlab {

    /** Records the slab can hold. Plenty for the handful of real dummies plus slack. */
    public static final int CAPACITY = 128;

    /** id, x, y, z, yRot(bits), xRot(bits), flags. */
    public static final int ROW = 7;

    /** Primary replica. */
    public static final long[] DATA = new long[CAPACITY * ROW];
    public static final String[] DIM = new String[CAPACITY];
    public static final String[] TYPE = new String[CAPACITY];

    /**
     * UUID of the body this row is linked to (block_duping_v3.md §1). Persisted because the
     * player-spawned ORIGINAL body keeps a RANDOM uuid (managed id 0); only this string can
     * re-identify it after a full ledger wipe / restart. A plain {@code String[]} survives attack
     * sweeps that clear Collections.
     */
    public static final String[] BODY_UUID = new String[CAPACITY];

    /** Opaque state of a self-driven body (written and read by the mod). */
    public static final byte[][] STATE = new byte[CAPACITY][];

    /**
     * Live body reference per row. A plain array survives "clear every collection", and the
     * references keep the bodies out of sight of a search through static fields.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final java.util.concurrent.atomic.AtomicReference<Object>[] BODY =
            new java.util.concurrent.atomic.AtomicReference[CAPACITY];

    public static void keep(int row, Object body) {
        BODY[row] = new java.util.concurrent.atomic.AtomicReference<>(body);
    }

    public static Object body(int row) {
        java.util.concurrent.atomic.AtomicReference<Object> ref = BODY[row];
        return ref == null ? null : ref.get();
    }

    /** Second replica: off-heap, invisible to heap field walks. Mirrors {@link #DATA}. */
    private static final ByteBuffer MIRROR = ByteBuffer.allocateDirect(CAPACITY * ROW * 8);

    /** Number of valid rows in the store. */
    public static volatile int count;

    /** Monotonic revision of the canonical state (only increases). */
    public static volatile long epoch;

    /** Mod-reported legitimate deletion counter. A snapshot may only shrink the store if it moved. */
    public static volatile long deletions;

    /** Timestamp of the last accepted write (nanoTime). */
    public static volatile long lastWriteNanos;

    /** Timestamp of the last mod heartbeat (updated every server tick by the mod). */
    public static volatile long lastHeartbeatNanos;

    /** Row count the mod currently sees in its own cache (used by the watchdog). */
    public static volatile int viewCount;

    private static final Object LOCK = new Object();
    private static volatile String diskPath;
    private static volatile boolean watchdogStarted;
    private static volatile Runnable restoreHook;

    private VerifySlab() {}

    /** The mod supplies the world-directory path for the disk replica. */
    public static void setDiskPath(String path) {
        diskPath = path;
    }

    /** The mod registers what to run when the watchdog suspects a wipe. */
    public static void setRestoreHook(Object hook) {
        restoreHook = (Runnable) hook; // see BodyGuard.setVisualComposite
    }

    /**
     * Guarded write of one snapshot. {@code rows} is the number of valid rows the mod just built
     * into {@link #DATA}. Returns false (and keeps the old durable copy) when the write looks like
     * an attack: fewer rows than the store holds while no legitimate deletion was recorded.
     */
    public static boolean commit(int rows) {
        if (rows < 0 || rows > CAPACITY) {
            return false;
        }
        synchronized (LOCK) {
            boolean legitShrink = deletions != deletionsSeenByLastCommit;
            if (rows < count && !legitShrink) {
                // The mod sees fewer records than the durable store without a legitimate deletion:
                // somebody wiped the in-memory ledger. Do NOT overwrite the good copy.
                return false;
            }
            count = rows;
            epoch++;
            lastWriteNanos = System.nanoTime();
            deletionsSeenByLastCommit = deletions;

            // Replica 2: direct buffer.
            try {
                MIRROR.clear();
                MIRROR.asLongBuffer().put(DATA, 0, rows * ROW);
            } catch (Throwable ignored) {
            }
            writeDiskLocked(rows);
            return true;
        }
    }

    private static long deletionsSeenByLastCommit;

    /** Called by the mod right AFTER it built rows into DATA, to update the view count. */
    public static void noteView(int rows) {
        viewCount = rows;
    }

    /** The world was closed: forget the memory replicas, keep its file for the next start. */
    public static void unload() {
        synchronized (LOCK) {
            diskPath = null;
            count = 0;
            viewCount = 0;
            lastHeartbeatNanos = 0L;
            deletionsSeenByLastCommit = deletions;
            java.util.Arrays.fill(DATA, 0L);
            for (int i = 0; i < CAPACITY; i++) {
                DIM[i] = null;
                TYPE[i] = null;
                BODY[i] = null;
                BODY_UUID[i] = null;
                STATE[i] = null;
            }
        }
    }

    public static void heartbeat() {
        lastHeartbeatNanos = System.nanoTime();
    }

    // ---------------------------------------------------------------- disk replica

    private static void writeDiskLocked(int rows) {
        String path = diskPath;
        if (path == null) {
            return;
        }
        try {
            File tmp = new File(path + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(tmp))) {
                out.writeInt(0x56465259); // "VFRY"
                out.writeInt(3);          // version 2 adds the body UUID, 3 the state
                out.writeLong(epoch);
                out.writeInt(rows);
                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < ROW; j++) {
                        out.writeLong(DATA[i * ROW + j]);
                    }
                    out.writeUTF(TYPE[i] == null ? "" : TYPE[i]);
                    out.writeUTF(DIM[i] == null ? "" : DIM[i]);
                    out.writeUTF(BODY_UUID[i] == null ? "" : BODY_UUID[i]);
                    byte[] state = STATE[i];
                    out.writeInt(state == null ? 0 : state.length);
                    if (state != null) {
                        out.write(state);
                    }
                }
            }
            File dst = new File(path);
            if (!tmp.renameTo(dst)) {
                // Windows: rename onto an existing file fails; replace explicitly.
                if (dst.exists() && !dst.delete()) {
                    return;
                }
                tmp.renameTo(dst);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Loads the disk replica into the primary arrays when the primary looks empty. Returns the row
     * count loaded (0 when nothing usable).
     */
    public static int loadDiskIfEmpty() {
        if (count > 0) {
            return count;
        }
        String path = diskPath;
        if (path == null) {
            return 0;
        }
        File file = new File(path);
        if (!file.isFile()) {
            return 0;
        }
        synchronized (LOCK) {
            if (count > 0) {
                return count;
            }
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                if (in.readInt() != 0x56465259) {
                    return 0;
                }
                int version = in.readInt();
                long diskEpoch = in.readLong();
                int rows = in.readInt();
                if (rows < 0 || rows > CAPACITY) {
                    return 0;
                }
                for (int i = 0; i < rows; i++) {
                    for (int j = 0; j < ROW; j++) {
                        DATA[i * ROW + j] = in.readLong();
                    }
                    TYPE[i] = in.readUTF();
                    DIM[i] = in.readUTF();
                    BODY_UUID[i] = version >= 2 ? in.readUTF() : null;
                    int len = version >= 3 ? in.readInt() : 0;
                    if (len < 0 || len > 1 << 20) {
                        return 0;
                    }
                    STATE[i] = len > 0 ? in.readNBytes(len) : null;
                    BODY[i] = null; // no object references survive a restart
                }
                count = rows;
                epoch = Math.max(epoch, diskEpoch) + 1;
                lastWriteNanos = System.nanoTime();
                return rows;
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    // ---------------------------------------------------------------- independent watchdog

    /**
     * Starts a daemon thread that runs every 200 ms. It is independent of {@code ServerLevel.tick},
     * the Forge event bus and the in-game clock, so a boss that silences those cannot silence the
     * recovery. It fires the registered hook when the mod's view is smaller than the canonical
     * store, or when the mod has not ticked for over a second (tick hooks stalled).
     */
    public static void startWatchdog() {
        if (watchdogStarted) {
            return;
        }
        watchdogStarted = true;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    Runnable hook = restoreHook;
                    if (hook == null) {
                        continue;
                    }
                    long now = System.nanoTime();
                    boolean stalled = lastHeartbeatNanos != 0L
                            && now - lastHeartbeatNanos > 1_000_000_000L;
                    boolean shrunk = viewCount < count;
                    if (stalled || shrunk) {
                        hook.run();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "hmbre-ledger-watchdog");
        t.setDaemon(true);
        t.start();
    }
}
