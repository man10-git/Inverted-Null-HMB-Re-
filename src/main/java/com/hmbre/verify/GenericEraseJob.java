package com.hmbre.verify;

import com.hmbre.util.EntityResolver;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps what was erased gone for a moment: by its id, and by its class for bosses that come back as a new body. */
public final class GenericEraseJob {

    /** How many server ticks the erase is re-applied after the first time. */
    private static final int WINDOW_TICKS = 60;
    private static final int STATICS_EVERY = 10;

    private static final class Job {
        final UUID id;
        /** Class of the original target, so a same-class respawn is swept too (null = id only). */
        Class<?> targetClass;
        /** Simple-name key of targetClass: survives per-launch package randomization. */
        String simpleKey;
        int remaining = WINDOW_TICKS;

        Job(UUID id) {
            this.id = id;
        }
    }

    private static final long JOBS_AT =
            com.hmbre.agent.Vault.Cell.<List<Job>>lay(new CopyOnWriteArrayList<Job>());

    private static com.hmbre.agent.Vault.Cell<List<Job>> JOBS() {
        return new com.hmbre.agent.Vault.Cell<>(JOBS_AT);
    }

    /**
     * Starts a job that ALSO sweeps by class. Some bosses are not revived by UUID - they
     * are respawned as a brand-new entity of the same class. A UUID-only job then reports
     * {@code STICK-OK} while the player still sees the boss. Binding the job to the class lets the
     * sweep keep the whole class gone for the window, which is what "erase" has to mean for those
     * bosses. Only classes from a non-game loader are eligible, so vanilla mobs are never swept.
     */
    public static void start(UUID id, Class<?> targetClass) {
        if (com.hmbre.verify.GenericSparringMob.spared(id)) {
            return;
        }
        if (id == null) {
            return;
        }
        Job job = new Job(id);
        try {
            // Bind the class sweep to any non-vanilla entity class, not just private-loader
            // classes: coremod-injected reference variants sit on the game loader.
            if (targetClass != null && (com.hmbre.util.ModClasses.isModPrivate(targetClass)
                    || !targetClass.getName().startsWith("net.minecraft.world.entity."))) {
                job.targetClass = targetClass;
                job.simpleKey = com.hmbre.util.ModClasses.simpleKey(targetClass);
            }
        } catch (Throwable ignored) {
        }
        JOBS().get().add(job);
    }

    /** Called once per server tick (END, lowest priority). */
    public static void tick(MinecraftServer server) {
        if (server == null || JOBS().get().isEmpty()) {
            return;
        }
        // Snapshot the currently active jobs, then remove finished ones from the list - NEVER via
        // the iterator (a CopyOnWriteArrayList iterator is immutable and remove() throws
        // UnsupportedOperationException). That throw aborted the whole tick handler every tick, so
        // the target was never kept erased.
        try {
            for (Job job : JOBS().get()) {
                try {
                    tickJob(server, job);
                } catch (Throwable ignored) {
                    // One malformed job (or a target that throws from resolve/erase) must never
                    // abort the whole server tick: that is exactly the failure mode that crashed
                    // the tick loop.
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tickJob(MinecraftServer server, Job job) {
        // what mods keep to themselves belongs to no level: once is enough, and not every tick
        boolean statics = job.remaining % STATICS_EVERY == 0;
        for (ServerLevel l : server.getAllLevels()) {
            EntityResolver.Resolved probe = EntityResolver.resolveVerbose(l, job.id,
                    statics && l == server.overworld());
            if (probe.found()) {
                GenericOps.erase(l, probe.entity);
                break;
            }
        }
        // Class-level sweep: some bosses respawn as a NEW UUID of the SAME class, so the
        // UUID probe above never sees them again (it would report STICK-OK while the boss is back).
        // Erase every live instance of the target class in every level, every tick of the window.
        if (job.targetClass != null) {
            for (ServerLevel l : server.getAllLevels()) {
                try {
                    // a copy: a mod may put a new one in for each that goes
                    for (Entity e : com.google.common.collect.Lists.newArrayList(l.getAllEntities())) {
                        if (e == null || !job.simpleKey.equals(com.hmbre.util.ModClasses.simpleKey(e.getClass()))) {
                            continue;
                        }
                        GenericOps.eraseLight(l, e);
                    }
                } catch (Throwable ignored) {
                }
            }
            // Also catch instances hidden in a private tick list (not in getAllEntities).
            try {
                for (Entity e : com.hmbre.util.PrivateTickLists.snapshotAll()) {
                    // removalReason is attacker-writable and isRemoved() can therefore lie. If a
                    // matching body is still held by a private list it must be detached even when
                    // it already claims to be removed. Client-side lists need a different chain.
                    if (job.simpleKey.equals(com.hmbre.util.ModClasses.simpleKey(e.getClass()))
                            && e.level() instanceof ServerLevel sl) {
                        GenericOps.eraseLight(sl, e);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (--job.remaining <= 0) {
            JOBS().get().remove(job);
        }
    }

    private GenericEraseJob() {}
}
