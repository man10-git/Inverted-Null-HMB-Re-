package com.hmbre.agent;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * Durable, agent-side canonical store for the HMB ledger (see {@code Ledger.md}).
 *
 * <p><b>Why it lives here.</b> A mod may reflect into the victim's class hierarchy
 * ({@code HmbSparringMob} / {@code Mob} / {@code LivingEntity} / {@code Entity}) and CLEARS the
 * static {@code Map}/{@code Set} fields it finds. So the authoritative state lives in a class that
 * is (a) outside that hierarchy, and (b) kept in the {@link com.hmbre.agent.Vault}, where no search
 * through static fields arrives.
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

    /**
     * The replicas in memory. Not static fields of this class: whoever goes through those can empty
     * arrays, or put shorter ones in their place. They are in the vault.
     */
    private static final class Rows {
        final long[] data = new long[CAPACITY * ROW];
        final String[] dim = new String[CAPACITY];
        final String[] type = new String[CAPACITY];
        /**
         * UUID of the body this row is linked to (block_duping_v3.md §1). Persisted because the
         * player-spawned ORIGINAL body keeps a RANDOM uuid (managed id 0); only this string can
         * re-identify it after a full ledger wipe / restart.
         */
        final String[] bodyUuid = new String[CAPACITY];
        /** Opaque state of a self-driven body (written and read by the mod). */
        final byte[][] state = new byte[CAPACITY][];
        /** Live body reference per row. */
        final Object[] body = new Object[CAPACITY];
        /** Second replica: off-heap. Mirrors {@link #data}. */
        final ByteBuffer mirror = ByteBuffer.allocateDirect(CAPACITY * ROW * 8);
        /** Number of valid rows in the store. */
        volatile int count;
        /** Monotonic revision of the canonical state (only increases). */
        volatile long epoch;
        /** Mod-reported legitimate deletion counter. A snapshot may only shrink the store if it moved. */
        volatile long deletions;
        long deletionsSeen;
        /** Timestamp of the last mod heartbeat (updated every server tick by the mod). */
        volatile long lastHeartbeat;
        /** Row count the mod currently sees in its own cache (used by the watchdog). */
        volatile int viewCount;
        volatile String diskPath;

        void clear() {
            java.util.Arrays.fill(this.data, 0L);
            java.util.Arrays.fill(this.dim, null);
            java.util.Arrays.fill(this.type, null);
            java.util.Arrays.fill(this.bodyUuid, null);
            java.util.Arrays.fill(this.state, null);
            java.util.Arrays.fill(this.body, null);
            this.count = 0;
            this.viewCount = 0;
        }
    }

    private static final long ROWS_AT = com.hmbre.agent.Vault.Cell.<Rows>lay(new Rows());

    private static com.hmbre.agent.Vault.Cell<Rows> ROWS() {
        return new com.hmbre.agent.Vault.Cell<>(ROWS_AT);
    }

    private static Rows rows() {
        Rows r = ROWS().get();
        if (r == null) {
            r = new Rows();
            ROWS().set(r);
        }
        return r;
    }

    public static long[] data() {
        return rows().data;
    }

    public static String[] dim() {
        return rows().dim;
    }

    public static String[] type() {
        return rows().type;
    }

    public static String[] bodyUuid() {
        return rows().bodyUuid;
    }

    public static byte[][] state() {
        return rows().state;
    }

    public static void keep(int row, Object body) {
        rows().body[row] = body;
    }

    public static Object body(int row) {
        return rows().body[row];
    }

    public static int count() {
        return rows().count;
    }

    public static long epoch() {
        return rows().epoch;
    }

    public static void noteDeletion() {
        rows().deletions++;
    }

    private static volatile boolean watchdogStarted;
    @com.hmbre.agent.Firm
    private static volatile Runnable restoreHook;

    private VerifySlab() {}

    /** The mod supplies the world-directory path for the disk replica. */
    public static void setDiskPath(String path) {
        rows().diskPath = path;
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
        Rows r = rows();
        synchronized (r) {
            boolean legitShrink = r.deletions != r.deletionsSeen;
            if (rows < r.count && !legitShrink) {
                // The mod sees fewer records than the durable store without a legitimate deletion:
                // somebody wiped the in-memory ledger. Do NOT overwrite the good copy.
                return false;
            }
            r.count = rows;
            r.epoch++;
            r.deletionsSeen = r.deletions;

            // Replica 2: direct buffer.
            try {
                r.mirror.clear();
                r.mirror.asLongBuffer().put(r.data, 0, rows * ROW);
            } catch (Throwable ignored) {
            }
            writeDiskLocked(r, rows);
            return true;
        }
    }

    /** Called by the mod right AFTER it built rows into DATA, to update the view count. */
    public static void noteView(int rows) {
        rows().viewCount = rows;
    }

    /** The world was closed: forget the memory replicas, keep its file for the next start. */
    public static void unload(long gameTime) {
        Rows r = rows();
        synchronized (r) {
            if (r.diskPath != null) {
                if (r.count > 0) {
                    CLOSED().get().put(r.diskPath, new Closed(encode(r, r.count), gameTime));
                } else {
                    CLOSED().get().remove(r.diskPath);
                }
            }
            r.diskPath = null;
            r.lastHeartbeat = 0L;
            r.deletionsSeen = r.deletions;
            r.clear();
        }
    }

    /** What was on record in a world of this session when it was closed. */
    private record Closed(byte[] file, long gameTime) {}

    private static final long CLOSED_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<String, Closed>>lay(new java.util.concurrent.ConcurrentHashMap<>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<String, Closed>> CLOSED() {
        return new com.hmbre.agent.Vault.Cell<>(CLOSED_AT);
    }

    /**
     * A world is opened again: its file is what it was when the world was closed, whatever happened
     * to the files in between. A world that has gone back in time is another one (a backup, or a new
     * one of the same name) and keeps what it brings.
     */
    public static void reopen(long gameTime) {
        String path = rows().diskPath;
        Closed c = path == null ? null : CLOSED().get().remove(path);
        if (c == null || gameTime < c.gameTime) {
            return;
        }
        try {
            java.nio.file.Files.write(new File(path).toPath(), c.file);
        } catch (java.io.IOException ignored) {
            // the file that is there has to do
        }
    }

    public static void heartbeat() {
        rows().lastHeartbeat = System.nanoTime();
    }

    // ---------------------------------------------------------------- disk replica

    /** The first four bytes of a file that can be read by anybody ("VFRY"). */
    private static final int PLAIN = 0x56465259;

    /**
     * What is written is hidden behind numbers that are different every time. Whoever looks for a body
     * goes through all files of the world for its UUID or the name of its kind, and takes away the file.
     */
    private static byte[] hide(byte[] plain) {
        long seed;
        do {
            seed = java.util.concurrent.ThreadLocalRandom.current().nextLong();
        } while ((int) (seed >>> 32) == PLAIN);
        byte[] out = new byte[plain.length + 8];
        for (int i = 0; i < 8; i++) {
            out[i] = (byte) (seed >>> 56 - i * 8);
        }
        System.arraycopy(plain, 0, out, 8, plain.length);
        cover(out, seed);
        return out;
    }

    private static byte[] show(byte[] file) {
        if (file.length < 8 || java.nio.ByteBuffer.wrap(file).getInt() == PLAIN) {
            return file;
        }
        cover(file, java.nio.ByteBuffer.wrap(file).getLong());
        return java.util.Arrays.copyOfRange(file, 8, file.length);
    }

    private static void cover(byte[] file, long seed) {
        java.util.SplittableRandom numbers = new java.util.SplittableRandom(seed);
        long now = 0L;
        for (int i = 8; i < file.length; i++) {
            now = (i & 7) == 0 ? numbers.nextLong() : now >>> 8;
            file[i] ^= (byte) now;
        }
    }

    private static byte[] encode(Rows r, int rows) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(PLAIN);
            out.writeInt(3);          // version 2 adds the body UUID, 3 the state
            out.writeLong(r.epoch);
            out.writeInt(rows);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < ROW; j++) {
                    out.writeLong(r.data[i * ROW + j]);
                }
                out.writeUTF(r.type[i] == null ? "" : r.type[i]);
                out.writeUTF(r.dim[i] == null ? "" : r.dim[i]);
                out.writeUTF(r.bodyUuid[i] == null ? "" : r.bodyUuid[i]);
                byte[] state = r.state[i];
                out.writeInt(state == null ? 0 : state.length);
                if (state != null) {
                    out.write(state);
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e); // not in memory
        }
        return hide(bytes.toByteArray());
    }

    private static void writeDiskLocked(Rows r, int rows) {
        String path = r.diskPath;
        if (path == null) {
            return;
        }
        try {
            File tmp = new File(path + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(encode(r, rows));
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
        Rows r = rows();
        if (r.count > 0) {
            return r.count;
        }
        String path = r.diskPath;
        if (path == null) {
            return 0;
        }
        File file = new File(path);
        if (!file.isFile()) {
            return 0;
        }
        synchronized (r) {
            if (r.count > 0) {
                return r.count;
            }
            try (DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(
                    show(java.nio.file.Files.readAllBytes(file.toPath()))))) {
                if (in.readInt() != PLAIN) {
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
                        r.data[i * ROW + j] = in.readLong();
                    }
                    r.type[i] = in.readUTF();
                    r.dim[i] = in.readUTF();
                    r.bodyUuid[i] = version >= 2 ? in.readUTF() : null;
                    int len = version >= 3 ? in.readInt() : 0;
                    if (len < 0 || len > 1 << 20) {
                        return 0;
                    }
                    r.state[i] = len > 0 ? in.readNBytes(len) : null;
                    r.body[i] = null; // no object references survive a restart
                }
                r.count = rows;
                r.epoch = Math.max(r.epoch, diskEpoch) + 1;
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
            Object held = null; // on this stack only: the drawers come back when they were taken away
            while (true) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    held = Vault.hold(held);
                    Runnable hook = restoreHook;
                    if (hook == null) {
                        continue;
                    }
                    Rows r = rows();
                    long now = System.nanoTime();
                    boolean stalled = r.lastHeartbeat != 0L && now - r.lastHeartbeat > 1_000_000_000L;
                    boolean shrunk = r.viewCount < r.count;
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
