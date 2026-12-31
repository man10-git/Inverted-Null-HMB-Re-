package com.hmbre.verify;

import com.hmbre.kill.DeathRegistry;
import com.hmbre.kill.KillEngine;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A body that stays: it refuses damage, deaths, removals and health writes that are not HMB's own,
 * and is put back from its ledger record when it was taken out of the level all the same. What is
 * built on it ({@link com.hmbre.nullboss.InvertedNullEntity}) decides what it can be ended by.
 */
public class GenericSparringMob extends Monster {

    private static final float BASE_MAX_HEALTH = 1024.0F;

    /**
     * Live server-side dummies. A mod that deregisters an entity from the vanilla structures
     * directly (PESM/ChunkMap) also takes it out of the level tick list, so the dummy can no
     * longer repair itself. This registry lets the level-tick watchdog re-add the same instance.
     */
    private static final long LIVE_AT = Roll.lay();

    private static Roll<GenericSparringMob> LIVE() {
        return new Roll<>(LIVE_AT);
    }

    /**
     * Client-side copies of our dummies. Some weapons (ArcaneVortex) send a remove packet for a
     * body whose server twin is still alive, which hides a living dummy. This registry lets the
     * client tick put the same instance back into the level (never a new one).
     */
    private static final long CLIENT_LIVE_AT = Roll.lay();

    private static Roll<GenericSparringMob> CLIENT_LIVE() {
        return new Roll<>(CLIENT_LIVE_AT);
    }

    /** Client-side copies currently tracked (see {@link #CLIENT_LIVE}). */
    public static Set<GenericSparringMob> clientBodies() {
        return CLIENT_LIVE().view();
    }

    /**
     * Visual State feed (divide.md 竭｢): the authoritative description of every logical dummy,
     * taken from the ISOLATED LEDGER - not from the live body. The ledger record survives every
     * erase, so the visual layer can keep drawing a dummy whose body the attackers removed. The
     * position/type are the ledger's remembered values, updated from the live body when present.
     */
    public static final class VisualRecord {
        public final long managedId;
        public final net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension;
        public final EntityType<?> type;
        public final double x;
        public final double y;
        public final double z;
        public final float yRot;
        /** UUID of the live body, or null while the body is erased. */
        public final java.util.UUID liveUuid;
        /** True when a real, non-removed body currently backs this record. */
        public final boolean bodyPresent;

        VisualRecord(long managedId,
                     net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                     EntityType<?> type, double x, double y, double z, float yRot,
                     java.util.UUID liveUuid, boolean bodyPresent) {
            this.managedId = managedId;
            this.dimension = dimension;
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yRot = yRot;
            this.liveUuid = liveUuid;
            this.bodyPresent = bodyPresent;
        }
    }

    /**
     * True when a server-side HMB body with this UUID is still tracked. LIVE only ever contains
     * bodies we consider alive - it is exited on structural removal or deliberate deregistration,
     * never by a poisoned {@code removalReason} (which is cleared every tick). Using
     * {@code isRemoved()} here would stop the client re-assertion exactly when a killer poisons
     * the field, which is what kept the dummy invisible while the server body was fine.
     */
    public static boolean isLiveOnServer(java.util.UUID uuid) {
        for (GenericSparringMob mob : LIVE()) {
            if (!mob.level().isClientSide && mob.getUUID().equals(uuid)
                    && !mob.structurallyDead()) {
                return true;
            }
        }
        return false;
    }

    /** Tick-progress probe: a registered body whose tickCount never advances is frozen. */
    private long lastTickProbe;
    private int tickCountAtProbe = -1;
    /** True once this body's tickCount has been observed advancing at least once. */
    private boolean hasTicked;
    /** Game time when this body was created (fresh spawn or watchdog replacement). */
    private long bornGameTime;

    private boolean incubating;

    /**
     * Per-position respawn scheduler. A hostile aura that structurally kills every new body
     * within a few ticks would otherwise start a 20-times-per-second spawn/remove war that
     * floods the client with packets (each new body renders before the previous remove packet
     * lands, so the player sees the dummy "multiply"). Instead the next replacement for a
     * position is SCHEDULED with an exponentially growing delay while bodies keep dying
     * young, and the delay resets once a body survives for a while.
     */
    /**
     * <b>Isolated revival ledger.</b> One record exists per logical dummy, created the moment the
     * dummy is constructed and surviving every kill. The record - not the entity - is the origin
     * of revival: it keeps the spawn data in isolation, owns at most ONE live body, and is the
     * only thing the watchdog revives from. Because a record can never hold two bodies, a slot
     * cannot grow; because the record outlives the body, a killed dummy always comes back.
     */
    private static final long LEDGER_AT = Shelf.lay();

    private static Shelf<Long, SlotRecord> LEDGER() {
        return new Shelf<>(LEDGER_AT);
    }

    /**
     * Record ids start high so they can never collide with the built-in dummy's ledger: both
     * classes derive the managed UUID from (recordId, generation), so overlapping ids would make
     * the two ledgers mint the same UUID for different bodies.
     */
    private static final long RECORD_IDS_AT = com.hmbre.agent.Vault.Count.lay(1_000_000L);

    private static com.hmbre.agent.Vault.Count RECORD_IDS() {
        return new com.hmbre.agent.Vault.Count(RECORD_IDS_AT);
    }

    /**
     * Global, monotonically increasing counter for the per-revival generation encoded into the
     * managed UUID. It is deliberately NOT per-record: a record's own generation resets to 0
     * whenever the record is recreated (restoreLedger after enforceCaps, a wipe, a restart), which
     * handed every revival the SAME UUID ("...-0001") and produced thousands of client
     * "Duplicate entity UUID" lines and a revive loop that never stuck. It starts at the
     * time of day: the first body of every game would have the same UUID otherwise, and a mod that
     * keeps a list of those it has destroyed would find it on it.
     */
    private static final long GLOBAL_GEN_AT = com.hmbre.agent.Vault.Count.lay(System.currentTimeMillis() - 1_600_000_000_000L);

    private static com.hmbre.agent.Vault.Count GLOBAL_GEN() {
        return new com.hmbre.agent.Vault.Count(GLOBAL_GEN_AT);
    }

    /**
     * Verbose diagnostics are OPT-IN. The full-copy body kept every per-tick diagnostic line of the
     * built-in dummy, but with hundreds of bodies that produced tens of thousands of log lines per
     * second: the server fell far behind real time and the watchdog kicked the player, and the
     * oversized log then slowed every later start. Enable with
     * {@code -Dhmbre.verify.verbose=true} when diagnosing.
     */
    private static final boolean VERBOSE =
            Boolean.getBoolean("hmbre.verify.verbose");

    /** Lets the constructor adopt the ledger record of the body it is replacing (no junk records). */
    private static final ThreadLocal<Long> INHERIT_RECORD = new ThreadLocal<>();
    /** How often (ticks) abandoned records in unloaded levels are swept. */
    private static final long LEDGER_SWEEP_PERIOD = 600L;
    private static long lastLedgerSweep;

    /**
     * Monotonic HMB clock (microticks of the server tick), independent of {@code getGameTime()}.
     * Another mod may REWIND the world clock (observed gt 143335 -> 2606). Every time-based
     * decision that used game time then broke: the record sweep never ran (records piled up) and
     * "fresh body never ticked" windows went negative (revival refused). All HMB bookkeeping now
     * uses this counter, which only ever advances.
     */
    private static final long HMB_TICK_AT = com.hmbre.agent.Vault.Count.lay(0L);

    private static com.hmbre.agent.Vault.Count HMB_TICK() {
        return new com.hmbre.agent.Vault.Count(HMB_TICK_AT);
    }

    private static final class SlotRecord {
        /** When a body was last replaced for being struck out of the level over and over. */
        long wornAt = Long.MIN_VALUE / 2;
        long id;
        ServerLevel level;
        EntityType<GenericSparringMob> type;
        /** The one live body of this logical dummy, or null while dead. */
        GenericSparringMob body;
        double x;
        double y;
        double z;
        float yRot;
        float xRot;
        boolean pending;
        long nextSpawnAt;
        long backoffTicks = 20L;
        long lastKillTime;
        /**
         * Managed-identity generation. The logical dummy is the record ({@link #id}); each
         * replacement body gets a NEW UUID derived from (id, generation) so it is (a) unique in
         * the world, (b) assigned before the body is registered, and (c) never equal to the body
         * it replaces (generation always advances).
         */
        long generation;
        /** The UUID currently assigned to this record's live body (for the uniqueness check). */
        java.util.UUID assignedUuid;

        /**
         * block_duping_v3.md ﾂｧ1: identity of the body this record is LINKED to, independent of the
         * Managed-UUID scheme. The player-spawned original body keeps a RANDOM UUID (managed id 0),
         * so matching by managed UUID alone lost it. These are updated on every (re)link.
         */
        java.util.UUID bodyUuid;
        int bodyEntityId = -1;

        /** block_duping.md ﾂｧ2: single-flight guard. While this is in the future, no revive may run. */
        long spawnLeaseUntilNanos;
        /** block_duping_v2.md ﾂｧ2: nanotime of the last accepted revive (rate limit, never ticks). */
        long lastReviveNanos;
        /** block_duping_v5.md ﾂｧ4: when this record was restored from the slab (grace before revive). */
        long restoredAtNanos;
        /**
         * When this record was first observed with NO body and NOT pending. Anchors the bodyless
         * watchdog so a record can never hang at pending=false/body=null forever (that permanently
         * stopped revival in production).
         */
        long bodylessSinceNanos;
        /** Death-spot rounded coords (kill signature) and the offset coords used to add the
         *  replacement body. The two must differ or the killer refuses the add. */
        long deathRx, deathRy, deathRz, spawnRx, spawnRy, spawnRz;

        /** Cached identity strings for the durable slab snapshot (avoid per-tick allocation). */
        String typeIdCache;
        String dimKeyCache;
        EntityType<?> typeCacheRef;
        Object levelCacheRef;

        // ---- State Manager / Supervisor (HMB_architecture.md 竭､竭･竭ｦ竭ｧ) ----
        /** Monotonic revision of the canonical state; bumped on every accepted change. */
        long updateNumber;
        /** Consecutive failed recovery attempts since the last RUNNING body. */
        int retryCount;

        // ---- self-driven bodies (see GenericSparringMob#selfDriven) ----
        boolean selfDriven;
        /** Tells two logical bodies apart when a saved copy carries a reused record id. */
        long nonce;
        /** Last known state of the body, restored into its replacement. */
        net.minecraft.nbt.CompoundTag state;
        /** Body the next replacement takes over from (runtime objects that are not in the state). */
        GenericSparringMob previous;
        /** The body goes on without being in any list of its level (see GenericSparringMob#goOutside). */
        boolean outside;
        int outsideUntil;
        int outsideTimes;
        /** Until then a single cut is enough to send it out again. */
        int probation;
        int cuts;
        int cutAt = Integer.MIN_VALUE / 2;
        /** Bodies of this record that were destroyed in a row, and when the last one was. */
        int losses;
        int lostAt = Integer.MIN_VALUE / 2;
        /** Passes in which its chunk was there and a player near, but the level kept it quiet. */
        int hushed;
        int hushedAt;
        /** Shows a body outside to players in other games; the one of this game looks into the ledger. */
        OutsideView view;
        /** Lifecycle state: 0=RUNNING, 1=RECOVERING, 2=DEGRADED, 3=FAILED. */
        int lifecycle = STATE_RUNNING;
    }

    static final int STATE_RUNNING = 0;
    static final int STATE_RECOVERING = 1;
    static final int STATE_FAILED = 3;

    /**
     * UUID for a logical dummy (managed id) and a generation, derived deterministically so the
     * same logical dummy is recognisable, while every new body differs from the one it replaces.
     * To anybody else it is an ordinary random UUID.
     */
    private static java.util.UUID managedUuid(long managedId, long generation) {
        return com.hmbre.agent.BodyIds.make(managedId, generation);
    }

    /**
     * True when this UUID is already used by a LIVE body (other than {@code self}) or known to the
     * level's registry. The fresh body being placed is in LIVE and carries the UUID it was just
     * assigned, so WITHOUT the self exclusion the check always returned true, the dedup loop ran to
     * its guard limit and the body was finally added with a colliding UUID anyway.
     */
    private static boolean uuidInUse(ServerLevel level, java.util.UUID uuid, GenericSparringMob self) {
        for (GenericSparringMob mob : LIVE()) {
            if (mob != self && mob.getUUID().equals(uuid)) {
                return true;
            }
        }
        try {
            return com.hmbre.util.LevelAccess.entities(level).knownUuids.contains(uuid);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Record id of this body (replacement bodies inherit their predecessor's id). */
    private long recordId;

    /**
     * True for a body reconstructed from chunk NBT that must NOT become a second logical dummy
     * (its ledger record already has a live owner, or the copy predates the Managed-ID tag). The
     * body stays in {@link #LIVE} exactly until the next {@link #reassert} removes it structurally.
     */
    private boolean staleDiskCopy;

    /** A record counts as "under attack" while it was hit by a kill within this many ticks. */
    private static final long PRESSURE_TICKS = 100L;

   // 3 s even under a sustained kill-farm
    private static final long YOUNG_DEATH = 40L;    // alive < 2 s = machine-gun kill, escalate

    /** Last position seen while healthy; used to undo reflection-driven teleports. */
    private double safeX;
    private double safeY;
    private double safeZ;
    private float safeYRot;
    private float safeXRot;
    private boolean hasSafePos;

    private final boolean aggressive;
    private final boolean erasesNonPlayers;

    protected GenericSparringMob(EntityType<? extends GenericSparringMob> type, Level level, boolean aggressive) {
        this(type, level, aggressive, false);
    }

    protected GenericSparringMob(EntityType<? extends GenericSparringMob> type, Level level,
                             boolean aggressive, boolean erasesNonPlayers) {
        super(type, level);
        this.aggressive = aggressive;
        this.erasesNonPlayers = erasesNonPlayers;
        // Despawn immunity (vanilla Mob.checkDespawn discards a non-persistent Monster when the
        // player is far away AND on PEACEFUL). This is NOT the same as saving to disk: disk
        // persistence is refused separately by shouldBeSaved()=false, so a body can be
        // despawn-proof yet never written to the world save.
        this.setPersistenceRequired();
        this.xpReward = 0;
        if (!level.isClientSide) {
            if (!selfDriven()) {
                // a self-driven body is managed from the moment it really joins a level
                LIVE().add(this);
            }
            // v9 ﾂｧ2.1: register this body as protected so the Guarded* collections refuse a
            // foreign caller's remove() of it. Registered by identity + entity id (no class name).
            try {
                com.hmbre.agent.guard.Prot.registerBody(this, this.getId());
            } catch (Throwable ignored) {
            }
            this.bornGameTime = HMB_TICK().get();
            com.hmbre.agent.BodyGuard.noteHardenedPresence(true);
            Long inherited = INHERIT_RECORD.get();
            if (inherited != null) {
                this.recordId = inherited;
            }
            if (this.recordId == 0L) {
                // A mod may reload chunk-saved dummy copies (EntityType.m_20615_ <- m_262451_
                // <- m_262455_), and the ctor below used to mint a FRESH record per copy - the
                // observed 15-record proxy farm. The ctor runs BEFORE readAdditionalSaveData,
                // so it cannot tell "player spawned a new dummy" from "a disk copy inflated".
                // DEFER instead: readAdditionalSaveData re-links identified copies to their
                // original record ("reestablish"/"stale") and flags identity-less copies
                // ("wild") for structural purge; a genuine player-spawned body gets its record
                // from ensureRecord in reassert within a tick or two of appearing. Do NOTHING here.
            } else {
                // Replacement body: adopt the predecessor's record so the logical dummy stays
                // singular.
                SlotRecord rec = LEDGER().get(this.recordId);
                if (rec != null) {
                    linkBody(rec, this);
                    rec.type = (EntityType<GenericSparringMob>) this.getType();
                }
            }
        } else {
            if (Boolean.TRUE.equals(AS_PROXY.get())) {
                // A render-only proxy owned by HMB: never tracked as a real client body and never
                // re-added to the level, so no server/other-mod packet can remove it.
                this.visualProxy = true;
            } else {
                CLIENT_LIVE().add(this);
            }
        }
    }

    /**
     * When set while constructing on the client, the new body is a render-only proxy (see
     * {@link #isVisualProxy()}) - the Visual State layer's own copy, independent of the entity
     * that the attackers keep erasing.
     */
    public static final ThreadLocal<Boolean> AS_PROXY = new ThreadLocal<>();

    /** True for HMB's own render-only visual proxy (never a real, registered client entity). */
    private boolean visualProxy;

    public boolean isVisualProxy() {
        return this.visualProxy;
    }

    // =====================================================================================
    // Self-driven bodies: same ledger, guards, watchdog and revival, but the body keeps its own
    // movement, health, appearance and saved state. The ledger follows it instead of leading it.
    // =====================================================================================

    private long recordNonce;
    /** The legitimate end was reached: never tracked or revived again. */
    private boolean managedEnded;
    /** The next large position change is the body's own (blink, command). */
    private boolean ownJump;
    /** Farther than this in one tick without {@link #noteOwnJump()} is a foreign teleport. */
    private static final double MAX_OWN_STEP = 32.0D;
    /** Records ended in this server session (id -> nonce); a leftover copy must not return. */
    private static final long ENDED_AT = Shelf.lay();

    private static Shelf<Long, Long> ENDED() {
        return new Shelf<>(ENDED_AT);
    }

    /** Constant per class: this body drives itself and the ledger only records and revives it. */
    public boolean selfDriven() {
        return false;
    }

    // ---- by its own hand (see BodyImage) ----

    /** Nothing is missing that the game takes for granted in every body. */
    final boolean sound() {
        net.minecraft.world.phys.Vec3 at = this.position;
        net.minecraft.world.phys.Vec3 way = this.deltaMovement;
        return !broken() && this.random != null && this.dimensions != null && this.navigation != null
                && this.moveControl != null && this.goalSelector != null && at != null && way != null
                && Double.isFinite(at.x + at.y + at.z) && Double.isFinite(way.x + way.y + way.z);
    }

    private boolean broken() {
        return this.position == null || this.blockPosition == null || this.chunkPosition == null || this.bb == null
                || this.level == null || this.uuid == null || this.type == null || this.entityData == null
                || this.deltaMovement == null;
    }

    /** The game is about to ask this body something it could not answer. */
    private void mend() {
        BodyImage i = selfDriven() ? BodyImage.of(this) : null;
        if (i != null && i.ready() && i.thread == Thread.currentThread() && i.busy == 0) {
            putRight(i);
        }
    }

    /**
     * From now on this body is only changed by itself; on a client only what is missing is put back.
     *
     * @param anew take a picture although there is one
     */
    protected final void keepImage(boolean anew) {
        BodyImage i = BodyImage.of(this);
        if (i == null) {
            if (this.level() == null || !this.level().isClientSide && backed(this) == null) {
                return;
            }
            i = BodyImage.start(this);
        } else if (!anew) {
            return;
        }
        if (i.thread == Thread.currentThread() && i.busy == 0) {
            i.take(this);
        }
    }

    /** On a client: whatever was taken out of this body is put back. */
    protected final void mendIfBroken() {
        if (!sound()) {
            mend();
        }
    }

    /** Runs something this body does itself. All other changes to it are undone, before and after. */
    public final void byOwnHand(OwnHand.Act act) {
        BodyImage i = BodyImage.of(this);
        if (i == null || i.client || i.thread != Thread.currentThread() || i.busy > 0) {
            OwnHand.run(act);
            return;
        }
        putRight(i);
        i.busy++;
        try {
            OwnHand.run(act);
        } finally {
            i.busy--;
            if (BodyImage.of(this) == i) {
                i.take(this);
            }
        }
    }

    /** Back to the last state of its own in the middle of a deed that went wrong. */
    protected final void startOver() {
        BodyImage i = BodyImage.of(this);
        if (i != null && i.ready() && i.thread == Thread.currentThread()) {
            putRight(i);
        }
    }

    /**
     * Somebody else is doing this to the body: moving it, pushing it, reading a state into it.
     * Asked by the methods that would, before they do.
     */
    protected final boolean isForeignDeed() {
        BodyImage i = selfDriven() ? BodyImage.of(this) : null;
        return i != null && i.ready() && !i.client && (i.thread != Thread.currentThread() || OwnHand.absent());
    }

    private void putRight(BodyImage i) {
        // what the level and its trackers write into every body, tick by tick
        var tie = this.levelCallback;
        RemovalReason reason = this.removalReason;
        boolean added = this.isAddedToWorld;
        boolean impulse = this.hasImpulse;
        boolean marked = this.hurtMarked;
        int ticks = this.tickCount;
        double ox = this.xo;
        double oy = this.yo;
        double oz = this.zo;
        float oyr = this.yRotO;
        float oxr = this.xRotO;
        double lx = this.xOld;
        double ly = this.yOld;
        double lz = this.zOld;
        i.restore(this);
        this.levelCallback = tie == null ? net.minecraft.world.level.entity.EntityInLevelCallback.NULL : tie;
        this.removalReason = reason;
        this.isAddedToWorld = added;
        this.hasImpulse = impulse;
        this.hurtMarked = marked;
        this.tickCount = ticks == i.ticks + 1 ? ticks : i.ticks;
        if (nearby(ox, oy, oz)) {
            this.xo = ox;
            this.yo = oy;
            this.zo = oz;
        } else {
            this.xo = getX();
            this.yo = getY();
            this.zo = getZ();
        }
        if (Float.isFinite(oyr) && Float.isFinite(oxr)) {
            this.yRotO = oyr;
            this.xRotO = oxr;
        }
        if (nearby(lx, ly, lz)) {
            this.xOld = lx;
            this.yOld = ly;
            this.zOld = lz;
        } else {
            this.xOld = getX();
            this.yOld = getY();
            this.zOld = getZ();
        }
        SlotRecord rec = i.client ? null : backed(this);
        if (rec != null) {
            this.recordId = rec.id;
            this.recordNonce = rec.nonce;
            this.managedEnded = false;
            adoptSafePosition(getX(), getY(), getZ());
        }
    }

    private boolean nearby(double x, double y, double z) {
        double dx = x - getX();
        double dy = y - getY();
        double dz = z - getZ();
        return dx * dx + dy * dy + dz * dz <= MAX_OWN_STEP * MAX_OWN_STEP;
    }

    /** The record this body stands for, whatever its own note of it says. */
    private static SlotRecord backed(GenericSparringMob mob) {
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        if (rec != null && rec.body == mob) {
            return rec;
        }
        if (mob.selfDriven()) {
            for (SlotRecord r : LEDGER().values()) {
                if (r.selfDriven && r.body == mob) {
                    return r;
                }
            }
        }
        return null;
    }

    /**
     * HMB's own means against others do not take a Null that is on record, whoever has them in hand:
     * they are ordinary methods, and any mod can call them. It has its one end at the
     * {@link com.hmbre.override.OverrideGate}, and what is left afterwards is not spared any more.
     */
    public static boolean spared(net.minecraft.world.entity.Entity e) {
        return e instanceof GenericSparringMob m && m.selfDriven() && backed(m) != null;
    }

    public static boolean spared(java.util.UUID id) {
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.selfDriven && id != null && (id.equals(rec.bodyUuid)
                    || rec.body != null && id.equals(rec.body.getUUID()))) {
                return true;
            }
        }
        return false;
    }

    /** The bodies are objects of their own classes again (any thread). */
    public static void rightClasses() {
        BodyImage.rightClasses();
    }

    /** Every pass over a level begins with this: the bodies are what they were by their own hand. */
    public static void setAllRight() {
        BodyImage.rightClasses();
        for (SlotRecord rec : LEDGER().values()) {
            GenericSparringMob body = rec.selfDriven ? rec.body : null;
            if (body != null) {
                try {
                    body.mend();
                } catch (RuntimeException e) {
                    // the next pass tries again; the other bodies must not wait for it
                }
            }
        }
    }

    /** Health the repair pass guarantees. */
    protected float baseMaxHealth() {
        return BASE_MAX_HEALTH;
    }

    /** State a replacement body needs to continue where this one was. */
    protected net.minecraft.nbt.CompoundTag captureLedgerState() {
        return null;
    }

    /** Runs on a replacement right before it joins the level. Both arguments may be null. */
    protected void restoreLedgerState(net.minecraft.nbt.CompoundTag state, GenericSparringMob previous) {
    }

    /** A foreign removal was undone in place. */
    protected void onRemovalRefused(String what) {
    }

    /** Announces that the body itself is about to jump further than a normal step. */
    protected final void noteOwnJump() {
        this.ownJump = true;
    }

    /** Called when a self-driven body joined a server level. */
    protected final void beginManaged() {
        if (this.managedEnded || this.level().isClientSide) {
            return;
        }
        LIVE().add(this);
        this.bornGameTime = HMB_TICK().get();
        com.hmbre.agent.BodyGuard.noteHardenedPresence(true);
        // Its record starts now and not with the next pass over the level: a body that is struck
        // down in the very moment it joins would be gone by then, and nobody would miss it.
        if (this.recordId == 0L && this.recordNonce == 0L && this.level() instanceof ServerLevel sl) {
            enrol(sl, this);
        }
    }

    private static SlotRecord enrol(ServerLevel level, GenericSparringMob mob) {
        if (!mob.hasSafePos && sanePosition(mob.getX(), mob.getY(), mob.getZ())
                && !isOrigin(mob.getX(), mob.getY(), mob.getZ())) {
            mob.adoptSafePosition(mob.getX(), mob.getY(), mob.getZ());
        }
        return ensureRecord(level, mob);
    }

    // ---- the way into the level ----

    /** Bodies that are about to be added to a level by whoever placed them. */
    private static final long JOINING_AT = Roll.lay();

    private static Roll<GenericSparringMob> JOINING() {
        return new Roll<>(JOINING_AT);
    }

    /**
     * The ordinary way into the level is not safe: something turns away or strikes down whatever
     * comes in through it. From then on the replacements are put into the level's structures
     * directly, the way {@link #reseatSelfDriven} puts back one that was cut out.
     */
    private static volatile boolean closedDoor;

    /** Announces a body that is placed on purpose; {@link #admitRefused} looks whether it arrived. */
    protected final void expectJoin() {
        if (selfDriven() && !this.level().isClientSide && this.recordId == 0L) {
            JOINING().add(this);
        }
    }

    /** Whether HMB itself keeps this body out. */
    private static boolean unwanted(GenericSparringMob mob) {
        return com.hmbre.level.SpawnBlocklist.isBlocked(mob)
                || DeathRegistry.contains(mob) || KillEngine.isErasedType(mob);
    }

    /** Bodies that were placed but turned away: the ledger brings them in. */
    private static void admitRefused(ServerLevel level, long now) {
        for (GenericSparringMob mob : JOINING()) {
            if (mob.level() != level) {
                continue;
            }
            JOINING().remove(mob);
            if (mob.isAddedToWorld || mob.removalReason != null || mob.recordId != 0L || mob.managedEnded
                    || unwanted(mob) || !sanePosition(mob.getX(), mob.getY(), mob.getZ())) {
                continue;
            }
            SlotRecord rec = enrol(level, mob);
            if (rec != null) {
                struckAtDoor(rec, mob, now, "was turned away from the level");
            }
        }
    }

    /** This body did not get into the level alive. Another one takes the direct way at once. */
    private static void struckAtDoor(SlotRecord rec, GenericSparringMob mob, long now, String how) {
        if (!closedDoor) {
            closedDoor = true;
        }
        if (rec.level != null && rec.selfDriven) {
            int tick = rec.level.getServer().getTickCount();
            rec.cuts = tick - rec.cutAt > CUT_MEMORY || tick < rec.cutAt ? 1 : rec.cuts + 1;
            rec.cutAt = tick;
            if (rec.cuts >= CUTS || tick < rec.probation) {
                goOutside(rec.level, rec, null);
            }
        }
        handOver(rec, mob, now);
    }

    /** Leaves the record to a new body as soon as possible; this one is not taken back. */
    private static void handOver(SlotRecord rec, GenericSparringMob mob, long now) {
        RECONCILED_AWAY().add(mob.getUUID());
        LIVE().remove(mob);
        synchronized (rec) {
            rec.previous = mob;
            rec.body = null;
            tellBodyless(rec, 1);
            rec.pending = true;
            rec.lifecycle = STATE_RECOVERING;
            retryNow(rec, now);
        }
    }

    /** Diagnostics: which way a record lost its body. */
    private static void tellBodyless(SlotRecord rec, int way) {
        if (VERBOSE && rec.selfDriven) {
            StringBuilder at = new StringBuilder();
            StackTraceElement[] from = new Throwable().getStackTrace();
            for (int i = 1; i < Math.min(from.length, 9); i++) {
                at.append(' ').append(from[i].getClassName().replaceAll(".*[.]", "")).append('.')
                        .append(from[i].getMethodName()).append(':').append(from[i].getLineNumber());
            }
            GenericSparringMob b = rec.body;
        }
    }

    private static void retryNow(SlotRecord rec, long now) {
        rec.nextSpawnAt = now;
        rec.lastReviveNanos = 0L;
        rec.spawnLeaseUntilNanos = 0L;
    }

    /** A body that cannot be put right any more asks the ledger for a new one in its place. */
    protected final void giveUpBody() {
        SlotRecord rec = this.recordId > 0L ? LEDGER().get(this.recordId) : null;
        if (rec == null || rec.body != this || !(this.level() instanceof ServerLevel sl)) {
            return;
        }
        try {
            net.minecraft.nbt.CompoundTag state = captureLedgerState();
            if (state != null) {
                rec.state = state;
            }
        } catch (RuntimeException ignored) {
            // the last good state stays
        }
        handOver(rec, this, HMB_TICK().get());
        com.hmbre.kill.CompleteRemover.remove(sl, this);
    }

    /** Puts a new body into every structure of the level itself, without asking to be let in. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean seatDirectly(ServerLevel level, GenericSparringMob mob) {
        try {
            net.minecraft.world.level.entity.PersistentEntitySectionManager manager =
                    com.hmbre.util.LevelAccess.entities(level);
            long key = net.minecraft.core.SectionPos.asLong(mob.blockPosition());
            net.minecraft.world.level.entity.EntitySection section = manager.sectionStorage.getOrCreateSection(key);
            section.add(mob);
            mob.levelCallback = manager.new Callback(mob, key, section);
            manager.knownUuids.add(mob.getUUID());
            manager.visibleEntityStorage.byId.put(mob.getId(), mob);
            manager.visibleEntityStorage.byUuid.put(mob.getUUID(), mob);
            if (!ownTick) {
                level.entityTickList.add(mob);
            }
            if (!level.getChunkSource().chunkMap.entityMap.containsKey(mob.getId())) {
                level.getChunkSource().addEntity(mob);
            }
            level.navigatingMobs.add(mob);
            mob.onAddedToWorld();
            return registeredExactly(level, mob);
        } catch (Throwable t) {
            return false;
        }
    }

    /** The legitimate end: forget the record in every replica, so nothing brings the body back. */
    protected final void endManaged() {
        if (this.level().isClientSide || this.managedEnded || !com.hmbre.override.OverrideGate.calledFromHmb()) {
            return;
        }
        BodyImage.forget(this);
        this.managedEnded = true;
        LIVE().remove(this);
        SlotRecord rec = null;
        for (SlotRecord cand : LEDGER().values()) {
            if (cand.body == this) {
                rec = cand;
                break;
            }
        }
        if (rec == null && this.recordId > 0L) {
            rec = LEDGER().get(this.recordId);
        }
        if (rec != null) {
            forgetRecord(rec);
        }
    }

    private static void forgetRecord(SlotRecord rec) {
        if (rec.body != null) {
            BodyImage.forget(rec.body);
        }
        if (rec.view != null) {
            rec.view.close();
        }
        ENDED().put(rec.id, rec.nonce);
        LEDGER().remove(rec.id);
        noteLegitDeletion();
        snapshotLedger();
    }

    /** The ledger record this body belongs to, 0 without one. */
    public final long ledgerId() {
        return this.recordId;
    }

    /** False once the record was ended: its body does not come back. */
    protected static boolean isRecorded(long id) {
        return LEDGER().containsKey(id);
    }

    /** Ends a record for good, whatever has become of its body. */
    protected static void endRecord(long id) {
        SlotRecord rec = LEDGER().get(id);
        if (rec == null || !com.hmbre.override.OverrideGate.allowed()) {
            return;
        }
        GenericSparringMob body = rec.body;
        if (body != null) {
            body.endManaged();
        }
        if (LEDGER().get(id) == rec) {
            forgetRecord(rec);
        }
    }

    /** What the drawing needs to know about one self-driven body. */
    public record SelfDrivenRecord(long id,
                                   net.minecraft.resources.ResourceKey<Level> dimension,
                                   EntityType<?> type, double x, double y, double z, float yRot,
                                   java.util.UUID uuid, int entityId, GenericSparringMob body,
                                   net.minecraft.nbt.CompoundTag state) {
    }

    /** Ledger view of the self-driven bodies; it stays complete while a body is erased. */
    public static java.util.List<SelfDrivenRecord> selfDrivenRecords() {
        java.util.List<SelfDrivenRecord> out = new ArrayList<>();
        for (SlotRecord rec : LEDGER().values()) {
            if (!rec.selfDriven) {
                continue;
            }
            synchronized (rec) {
                if (rec.level == null || rec.type == null || isOrigin(rec.x, rec.y, rec.z)) {
                    continue;
                }
                out.add(new SelfDrivenRecord(rec.id, rec.level.dimension(), rec.type, rec.x, rec.y, rec.z,
                        rec.yRot, rec.bodyUuid, rec.bodyEntityId, rec.body, rec.state));
            }
        }
        return out;
    }

    /** The world was closed: its records live on in its own files, not in the next world. */
    public static void onServerStopped() {
        ownTick = false;
        long closedAt = 0L;
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.level != null) {
                closedAt = Math.max(closedAt, rec.level.getGameTime());
            }
        }
        com.hmbre.agent.VerifySlab.unload(closedAt);
        ledgerDiskConfigured = false;
        LEDGER().clear();
        LIVE().clear();
        ENDED().clear();
        JOINING().clear();
        closedDoor = false;
        LAST_MOVE_NANOS().clear();
        com.hmbre.agent.BodyGuard.noteHardenedPresence(false);
    }

    private static boolean unloadLike(RemovalReason reason) {
        return reason == RemovalReason.UNLOADED_TO_CHUNK || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION;
    }

    /**
     * Said to have left with its chunk, or to another dimension, while the chunk goes on ticking:
     * nothing of the kind has happened. It is a removal that hopes not to be looked into.
     */
    private static boolean pretends(GenericSparringMob mob, RemovalReason reason) {
        if (!unloadLike(reason) || !mob.selfDriven() || !(mob.level() instanceof ServerLevel level)
                || !level.getServer().isRunning()) {
            return false;
        }
        double x = mob.hasSafePos ? mob.safeX : mob.getX();
        double y = mob.hasSafePos ? mob.safeY : mob.getY();
        double z = mob.hasSafePos ? mob.safeZ : mob.getZ();
        return sanePosition(x, y, z) && level.isPositionEntityTicking(net.minecraft.core.BlockPos.containing(x, y, z));
    }

    /** Asked by a removal: it is none that this body or its level has to do with. */
    protected final boolean isPretence(RemovalReason reason) {
        return !this.managedEnded && backed(this) != null && pretends(this, reason);
    }

    /** Told that it has left the world while it stands in the middle of it. */
    protected final boolean isStillHere() {
        return this.removalReason == null && isPretence(RemovalReason.UNLOADED_TO_CHUNK);
    }

    /** Calls such a removal what it is, so that it is dealt with like every other. */
    private static void unmask(GenericSparringMob mob) {
        if (mob.removalReason != null && pretends(mob, mob.removalReason)) {
            mob.removalReason = RemovalReason.DISCARDED;
        }
    }

    /** Known to the level under its own identity (not merely another body with the same UUID). */
    private static boolean registeredExactly(ServerLevel level, GenericSparringMob mob) {
        try {
            return com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage.byId.get(mob.getId()) == mob
                    || level.entityTickList.active.get(mob.getId()) == mob
                    || level.entityTickList.passive.get(mob.getId()) == mob;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The chunk is there and its saved entities have been read: a missing body is really missing. */
    private static boolean settled(ServerLevel level, double x, double y, double z) {
        net.minecraft.core.BlockPos p = net.minecraft.core.BlockPos.containing(x, y, z);
        return level.hasChunkAt(p)
                && level.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(p));
    }

    private static boolean mayReviveAt(ServerLevel level, SlotRecord rec) {
        return !rec.selfDriven || rec.hushed > HUSHED || settled(level, rec.x, rec.y, rec.z)
                && level.isPositionEntityTicking(net.minecraft.core.BlockPos.containing(rec.x, rec.y, rec.z));
    }

    /** The record follows the body: position (foreign teleports are undone) and state. */
    private static void followSelfDriven(ServerLevel level, SlotRecord rec) {
        GenericSparringMob body;
        synchronized (rec) {
            body = rec.body;
        }
        listenAt(level, rec);
        if (body == null || body.level() != level || body.removalReason != null
                || !rec.outside && !registeredExactly(level, body)) {
            return;
        }
        body.trackOwnPosition();
        if (!body.hasSafePos) {
            return;
        }
        net.minecraft.nbt.CompoundTag state = null;
        try {
            state = body.captureLedgerState();
        } catch (Throwable ignored) {
        }
        synchronized (rec) {
            rec.x = body.safeX;
            rec.y = body.safeY;
            rec.z = body.safeZ;
            rec.yRot = body.safeYRot;
            rec.xRot = body.safeXRot;
            if (state != null) {
                rec.state = state;
            }
        }
    }

    private void trackOwnPosition() {
        BodyImage i = BodyImage.of(this);
        if (i != null && i.ready()) {
            mend(); // takes the place along
            return;
        }
        double x = this.getX();
        double y = this.getY();
        double z = this.getZ();
        boolean sane = sanePosition(x, y, z);
        if (this.hasSafePos) {
            double dx = x - this.safeX;
            double dy = y - this.safeY;
            double dz = z - this.safeZ;
            if (!sane || !this.ownJump && dx * dx + dy * dy + dz * dz > MAX_OWN_STEP * MAX_OWN_STEP) {
                this.ownJump = false;
                restoreSafePosition();
                return;
            }
        } else if (!sane || isOrigin(x, y, z)) {
            return;
        }
        this.ownJump = false;
        adoptSafePosition(x, y, z);
    }

    /**
     * The level asks this before every tick. A self-driven body never stops itself, so the flag is
     * not consulted: it can be cleared from outside, and the write that restores it be refused.
     */
    @Override
    public boolean canUpdate() {
        return selfDriven() && !this.level().isClientSide || super.canUpdate();
    }

    /** Only the field counts: foreign hooks in {@code Entity.isRemoved()} may claim anything. */
    @Override
    public boolean isRemoved() {
        if (broken()) {
            mend();
        }
        return this.removalReason != null && super.isRemoved();
    }

    /** The choke point of every orderly removal. A managed body only leaves with its chunk. */
    /** What is noted in the body, whatever others make {@code Entity} answer about it. */
    @Override
    public RemovalReason getRemovalReason() {
        return selfDriven() ? this.removalReason : super.getRemovalReason();
    }

    /** Others are told that this body is gone although nothing in it says so. */
    private boolean disowned() {
        return this.removalReason == null && super.getRemovalReason() != null;
    }

    @Override
    public void setRemoved(RemovalReason reason) {
        if (selfDriven() && this.isAddedToWorld && !this.level().isClientSide && (!unloadLike(reason) || pretends(this, reason))
                && !this.managedEnded && !DeathRegistry.contains(this)) {
            onRemovalRefused("Entity.setRemoved()");
            return;
        }
        super.setRemoved(reason);
    }

    /** A foreign throw is refused before the level can drop the body with its far-off section. */
    @Override
    public void setPosRaw(double x, double y, double z) {
        if (this.hasSafePos && !this.ownJump && !this.managedEnded && selfDriven() && this.isAddedToWorld
                && !this.level().isClientSide && isForeignJump(x, y, z) || isForeignDeed()) {
            return;
        }
        super.setPosRaw(x, y, z);
        if (wasHeld(x, y, z)) {
            placeAt(x, y, z);
        }
    }

    /** The move to this place was dropped on the way, and it is one the body may make by itself. */
    private boolean wasHeld(double x, double y, double z) {
        if (!selfDriven()) {
            return false;
        }
        net.minecraft.world.phys.Vec3 at = this.position;
        if (at != null && at.x == x && at.y == y && at.z == z) {
            return false;
        }
        return sanePosition(x, y, z) && (!this.hasSafePos || this.ownJump || this.managedEnded
                || this.level().isClientSide || !isForeignJump(x, y, z));
    }

    /**
     * What {@code Entity.setPosRaw} does. Something may treat every body around it as its own and
     * drop the calls that move them - also those by which this one moves itself.
     */
    private void placeAt(double x, double y, double z) {
        if (!OwnHand.called()) {
            return;
        }
        this.position = new net.minecraft.world.phys.Vec3(x, y, z);
        net.minecraft.core.BlockPos block = net.minecraft.core.BlockPos.containing(x, y, z);
        if (!block.equals(this.blockPosition)) {
            this.blockPosition = block;
            this.feetBlockState = null;
            this.chunkPosition = new net.minecraft.world.level.ChunkPos(block);
        }
        if (this.levelCallback != null) {
            this.levelCallback.onMove();
        }
    }

    @Override
    public void setPos(double x, double y, double z) {
        super.setPos(x, y, z);
        if (wasHeld(x, y, z)) {
            setPosRaw(x, y, z);
            setBoundingBox(makeBoundingBox());
        }
    }

    @Override
    public void moveTo(double x, double y, double z, float yRot, float xRot) {
        if (isForeignDeed()) {
            return;
        }
        super.moveTo(x, y, z, yRot, xRot);
        if (wasHeld(x, y, z)) {
            setPosRaw(x, y, z);
            this.yRot = yRot;
            this.xRot = xRot;
            setOldPosAndRot();
            setBoundingBox(makeBoundingBox());
        }
    }

    @Override
    public void setDeltaMovement(net.minecraft.world.phys.Vec3 motion) {
        if (isForeignDeed()) {
            return;
        }
        super.setDeltaMovement(motion);
        if (selfDriven() && motion != null && this.deltaMovement != motion) {
            this.deltaMovement = motion;
        }
    }

    /** It does not get on anything, so nothing can carry it off. */
    @Override
    public boolean startRiding(net.minecraft.world.entity.Entity vehicle, boolean force) {
        return !selfDriven() && super.startRiding(vehicle, force);
    }

    @Override
    public boolean canChangeDimensions() {
        return !selfDriven() && super.canChangeDimensions();
    }

    @Override
    public net.minecraft.world.entity.Entity changeDimension(ServerLevel to,
                                                             net.minecraftforge.common.util.ITeleporter how) {
        return isForeignDeed() ? null : super.changeDimension(to, how);
    }

    /** What it knows and where it stands is not read into it from outside once it is there. */
    @Override
    public void load(net.minecraft.nbt.CompoundTag tag) {
        if (!isForeignDeed()) {
            super.load(tag);
        }
    }

    // The game asks these of every body before anything else; none may come back empty.

    @Override
    public EntityType<?> getType() {
        if (this.type == null) {
            mend();
        }
        if (!selfDriven()) {
            return super.getType();
        }
        EntityType<?> own = this.type;
        return own != null ? own : kept(i -> i.kind);
    }

    @Override
    public net.minecraft.world.level.ChunkPos chunkPosition() {
        if (this.chunkPosition == null) {
            mend();
        }
        if (!selfDriven()) {
            return super.chunkPosition();
        }
        net.minecraft.world.level.ChunkPos own = this.chunkPosition;
        return own != null ? own : new net.minecraft.world.level.ChunkPos(blockPosition());
    }

    @Override
    public net.minecraft.core.BlockPos blockPosition() {
        if (this.blockPosition == null) {
            mend();
        }
        if (!selfDriven()) {
            return super.blockPosition();
        }
        net.minecraft.core.BlockPos own = this.blockPosition;
        return own != null ? own : net.minecraft.core.BlockPos.containing(getX(), getY(), getZ());
    }

    // Where it is and who it is: read from the body itself. The game's own answers can be rewritten
    // for one kind of body, and everything that is asked here - its brain, the ledger, the drawing -
    // would believe it stands at zero, has no level, or is somebody else.

    // Another thread may empty the body at any moment, also between two of the game's questions; then
    // it answers with what it was a tick ago.

    private <T> T kept(java.util.function.Function<BodyImage, T> what) {
        BodyImage i = BodyImage.of(this);
        if (i == null) {
            return null;
        }
        if (i.thread == Thread.currentThread() && i.busy > 0) {
            i.gaps++;
        }
        return what.apply(i);
    }

    /** Its own tick came to nothing, and so did the repair in it. */
    protected final void torn(Throwable e) {
        if (TORN.add(e.getClass())) {
        }
        BodyImage i = BodyImage.of(this);
        if (i != null) {
            i.gaps += 3;
        }
    }

    private static final java.util.Set<Class<?>> TORN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Somebody keeps hold of this very object and works on it without a pause, from another thread.
     * It is left to them. A new one goes on in its place, outside, where they have not seen it.
     */
    private static void leaveBehind(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        goOutside(level, rec, null);
        handOver(rec, mob, HMB_TICK().get());
        try {
            com.hmbre.kill.CompleteRemover.remove(level, mob);
        } catch (RuntimeException e) {
            // it is in pieces; what holds it asks its record, and that is not its any more
        }
    }

    /** It was whole when it began: somebody works on it at the same time, from another thread. */
    private boolean underFire() {
        BodyImage i = BodyImage.of(this);
        boolean yes = i != null && i.gaps > 2;
        if (i != null) {
            i.gaps = 0;
        }
        return yes;
    }

    @Override
    public java.util.List<net.minecraft.world.entity.Entity> getPassengers() {
        return selfDriven() && this.passengers == null ? java.util.List.of() : super.getPassengers();
    }

    @Override
    public boolean isVehicle() {
        return (!selfDriven() || this.passengers != null) && super.isVehicle();
    }

    @Override
    public net.minecraft.world.entity.ai.attributes.AttributeMap getAttributes() {
        net.minecraft.world.entity.ai.attributes.AttributeMap own = super.getAttributes();
        return own != null || !selfDriven() ? own
                : kept(i -> i.part(net.minecraft.world.entity.ai.attributes.AttributeMap.class));
    }

    /** Where it is, or null: it is just being made, or does not answer for itself. */
    private net.minecraft.world.phys.Vec3 spot() {
        if (!selfDriven()) {
            return null;
        }
        net.minecraft.world.phys.Vec3 own = this.position;
        return own != null ? own : kept(i -> i.position);
    }

    @Override
    public double getX() {
        net.minecraft.world.phys.Vec3 at = spot();
        return at != null ? at.x : super.getX();
    }

    @Override
    public double getY() {
        net.minecraft.world.phys.Vec3 at = spot();
        return at != null ? at.y : super.getY();
    }

    @Override
    public double getZ() {
        net.minecraft.world.phys.Vec3 at = spot();
        return at != null ? at.z : super.getZ();
    }

    @Override
    public double getX(double widths) {
        return selfDriven() ? getX() + getBbWidth() * widths : super.getX(widths);
    }

    @Override
    public double getY(double heights) {
        return selfDriven() ? getY() + getBbHeight() * heights : super.getY(heights);
    }

    @Override
    public double getZ(double widths) {
        return selfDriven() ? getZ() + getBbWidth() * widths : super.getZ(widths);
    }

    @Override
    public double getEyeY() {
        return selfDriven() ? getY() + this.eyeHeight : super.getEyeY();
    }

    @Override
    public net.minecraft.world.phys.Vec3 getEyePosition() {
        return selfDriven() ? new net.minecraft.world.phys.Vec3(getX(), getEyeY(), getZ()) : super.getEyePosition();
    }

    @Override
    public net.minecraft.world.phys.Vec3 getEyePosition(float partial) {
        return !selfDriven() ? super.getEyePosition(partial) : new net.minecraft.world.phys.Vec3(
                net.minecraft.util.Mth.lerp(partial, this.xo, getX()),
                net.minecraft.util.Mth.lerp(partial, this.yo, getY()) + this.eyeHeight,
                net.minecraft.util.Mth.lerp(partial, this.zo, getZ()));
    }

    @Override
    public net.minecraft.world.phys.Vec3 position() {
        net.minecraft.world.phys.Vec3 at = spot();
        return at != null ? at : super.position();
    }

    @Override
    public net.minecraft.world.phys.AABB getBoundingBox() {
        net.minecraft.world.phys.AABB own = selfDriven() ? this.bb : super.getBoundingBox();
        return own != null ? own : kept(i -> i.bb);
    }

    @Override
    public net.minecraft.world.phys.Vec3 getDeltaMovement() {
        net.minecraft.world.phys.Vec3 own = selfDriven() ? this.deltaMovement : super.getDeltaMovement();
        return own != null ? own : kept(i -> i.motion);
    }

    @Override
    public float getYRot() {
        return selfDriven() ? this.yRot : super.getYRot();
    }

    @Override
    public float getXRot() {
        return selfDriven() ? this.xRot : super.getXRot();
    }

    @Override
    public boolean onGround() {
        return selfDriven() ? this.onGround : super.onGround();
    }

    @Override
    public int getId() {
        return selfDriven() ? this.id : super.getId();
    }

    @Override
    public java.util.UUID getUUID() {
        java.util.UUID own = selfDriven() ? this.uuid : super.getUUID();
        return own != null ? own : kept(i -> i.uuid);
    }

    @Override
    public Level level() {
        Level own = selfDriven() ? this.level : super.level();
        return own != null ? own : kept(i -> i.level);
    }

    @Override
    public net.minecraft.network.syncher.SynchedEntityData getEntityData() {
        net.minecraft.network.syncher.SynchedEntityData own = selfDriven() ? this.entityData : super.getEntityData();
        return own != null ? own : kept(i -> i.data);
    }

    @Override
    public boolean shouldRender(double x, double y, double z) {
        if (broken()) {
            mend();
        }
        return super.shouldRender(x, y, z);
    }

    /** Weight and friction come this way: without them the body slides off for good. */
    @Override
    public void setDeltaMovement(double x, double y, double z) {
        setDeltaMovement(new net.minecraft.world.phys.Vec3(x, y, z));
    }

    /** Switched off from outside, a body that is somebody of its own goes on thinking. */
    @Override
    public boolean isNoAi() {
        return !(selfDriven() && this.ranTicks > 0 && this.level() instanceof ServerLevel) && super.isNoAi();
    }

    private boolean isForeignJump(double x, double y, double z) {
        double dx = x - this.safeX;
        double dy = y - this.safeY;
        double dz = z - this.safeZ;
        return !sanePosition(x, y, z) || dx * dx + dy * dy + dz * dz > MAX_OWN_STEP * MAX_OWN_STEP;
    }

    /**
     * Set when a self-driven body was cut out of a level's tick list from outside. Such cuts can
     * happen while the list is being walked, and the walk then runs into a hole and crashes the
     * server. Offering the body for that tick after tick would only repeat it: from the first cut
     * on, self-driven bodies stay out of the list and are ticked by {@link #tickOwn}.
     *
     * <p>Also set when the level counts the body's ticks but they never run: something clears the
     * flag that allows them ({@code canUpdate}) between the start of the level tick and the body's
     * turn - even a mod that means to protect it, by resetting its fields every tick. In
     * {@link #tickOwn} nothing comes between the repair of the flags and the tick.</p>
     */
    private static volatile boolean ownTick;

    /** Whether the body gets its ticks, from the level's list or from {@link #tickOwn}. */
    private static boolean ticked(ServerLevel level, GenericSparringMob mob) {
        return level.entityTickList.contains(mob)
                || ownTick && mob.selfDriven() && registeredExactly(level, mob) || outside(level, mob);
    }

    // ---- outside of the level's lists ----

    private static final int CUTS = 6;
    private static final int CUT_MEMORY = 200;
    private static final int PROBATION = 100;
    private static final int OUTSIDE_FIRST = 100;
    private static final int OUTSIDE_MAX = 6000;
    /** So many bodies destroyed, each within so long of the one before: the next one stays out at once. */
    private static final int LOSSES = 2;
    private static final int LOSS_MEMORY = 2400;
    private static final int OUTSIDE_LOST = 1200;
    private static final int HUSHED = 40;

    /** It lives, but the level does not know of it. */
    private static boolean outside(ServerLevel level, GenericSparringMob mob) {
        SlotRecord rec = mob.selfDriven() ? backed(mob) : null;
        return rec != null && rec.outside && rec.level == level;
    }

    protected final boolean isOutside() {
        SlotRecord rec = backed(this);
        return rec != null && rec.outside;
    }

    /**
     * Once more it was struck out of the level. Someone who does that over and over reads the lists
     * of the level and takes out what he is after, and often remembers what he took out, to strike
     * at once when it is back. There is nothing to be gained by coming back every time: the body
     * leaves the lists by itself and goes on where nobody looks. From time to time it tries to come in.
     */
    private static void noteCut(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        int tick = level.getServer().getTickCount();
        if (tick == rec.cutAt) {
            return;
        }
        rec.cuts = tick - rec.cutAt > CUT_MEMORY || tick < rec.cutAt ? 1 : rec.cuts + 1;
        rec.cutAt = tick;
        if (rec.cuts >= CUTS || tick < rec.probation) {
            goOutside(level, rec, mob);
        }
    }

    /**
     * A body was destroyed, not only cut out, and a new one is about to be made. Who destroyed the last
     * one as well waits for the next: it would be gone before its first tick, slowly enough that no
     * cut is ever counted. It is made where nobody waits.
     */
    private static void noteLoss(ServerLevel level, SlotRecord rec) {
        int tick = level.getServer().getTickCount();
        rec.losses = tick - rec.lostAt > LOSS_MEMORY || tick < rec.lostAt ? 1 : rec.losses + 1;
        rec.lostAt = tick;
        if (rec.losses >= LOSSES) {
            goOutside(level, rec, null, OUTSIDE_LOST);
        }
    }

    private static boolean toldOutside;

    private static void goOutside(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        goOutside(level, rec, mob, OUTSIDE_FIRST);
    }

    private static void goOutside(ServerLevel level, SlotRecord rec, GenericSparringMob mob, int first) {
        if (!toldOutside) {
            toldOutside = true;
        }
        int tick = level.getServer().getTickCount();
        rec.outside = true;
        rec.cuts = 0;
        rec.outsideUntil = tick + Math.min(OUTSIDE_MAX, first << Math.min(6, rec.outsideTimes++));
        if (mob != null) {
            com.hmbre.kill.CompleteRemover.remove(level, mob);
            standOutside(mob);
            if (rec.body == mob) {
                renewIdentity(level, rec, mob); // whoever noted down the UUID is not to find it again
            }
        }
    }

    /** A body that no list of the level holds and that nobody has marked. */
    private static void standOutside(GenericSparringMob mob) {
        mob.removalReason = null;
        mob.levelCallback = net.minecraft.world.level.entity.EntityInLevelCallback.NULL;
        mob.isAddedToWorld = true;
        LIVE().add(mob);
        mob.onOutside();
    }

    /** Its ties to the level were cut on purpose; it goes on. */
    protected void onOutside() {
    }

    /** One pass over a body outside: whatever was written to it is wiped off; it may try to come in. */
    private static void keepOutside(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        if (mob.removalReason != null || untied(mob)
                && mob.levelCallback != net.minecraft.world.level.entity.EntityInLevelCallback.NULL) {
            mob.removalReason = null;
            mob.levelCallback = net.minecraft.world.level.entity.EntityInLevelCallback.NULL;
        }
        mob.isAddedToWorld = true;
        int tick = level.getServer().getTickCount();
        if (tick >= rec.outsideUntil && level.isPositionEntityTicking(mob.blockPosition())
                && settled(level, mob.getX(), mob.getY(), mob.getZ())) {
            comeIn(level, rec, mob);
        }
    }

    private static void comeIn(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        int tick = level.getServer().getTickCount();
        if (rec.view != null) {
            rec.view.close();
            rec.view = null;
        }
        rec.outside = false;
        rec.hushed = 0;
        rec.probation = tick + PROBATION;
        if (!seatDirectly(level, mob)) {
            goOutside(level, rec, mob);
        }
    }

    /** The world is closed and saved: a body outside would not be saved with it. */
    public static void bringIn(net.minecraft.server.MinecraftServer server) {
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.selfDriven && rec.outside && rec.body != null && rec.level != null
                    && settled(rec.level, rec.x, rec.y, rec.z)) {
                comeIn(rec.level, rec, rec.body);
            }
        }
    }

    /** Levels that hold a self-driven body although the server does not go through them any more. */
    public static java.util.List<ServerLevel> leftOutLevels(net.minecraft.server.MinecraftServer server) {
        java.util.List<ServerLevel> out = new ArrayList<>();
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.selfDriven && rec.level != null && rec.level.getServer() == server && !out.contains(rec.level)
                    && server.getLevel(rec.level.dimension()) == null) {
                out.add(rec.level);
            }
        }
        return out;
    }

    /** Players of this level, also when the level's own list was emptied. */
    private static java.util.List<net.minecraft.server.level.ServerPlayer> playersIn(ServerLevel level) {
        if (!level.players().isEmpty()) {
            return level.players();
        }
        java.util.List<net.minecraft.server.level.ServerPlayer> out = new ArrayList<>();
        for (net.minecraft.server.level.ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
            if (p.level() == level) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Whether a body at this place has its ticks. The level says so, but it can be told to keep a
     * chunk quiet that is loaded and in plain sight; after a while that is no longer believed.
     */
    private static boolean mayTickAt(ServerLevel level, SlotRecord rec, net.minecraft.core.BlockPos at) {
        return level.isPositionEntityTicking(at) || rec != null && rec.hushed > HUSHED && level.hasChunkAt(at);
    }

    /** Once a tick. */
    private static void listenAt(ServerLevel level, SlotRecord rec) {
        int tick = level.getServer().getTickCount();
        if (tick == rec.hushedAt) {
            return;
        }
        rec.hushedAt = tick;
        net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(rec.x, rec.y, rec.z);
        if (level.isPositionEntityTicking(at) && settled(level, rec.x, rec.y, rec.z) || !level.hasChunkAt(at)) {
            rec.hushed = 0;
            return;
        }
        int reach = Math.max(2, level.getServer().getPlayerList().getSimulationDistance() - 1);
        boolean near = false;
        for (net.minecraft.server.level.ServerPlayer p : playersIn(level)) {
            near |= Math.max(Math.abs(p.getX() - rec.x), Math.abs(p.getZ() - rec.z)) <= reach * 16.0D;
        }
        rec.hushed = near ? rec.hushed + 1 : 0;
        if (rec.hushed > HUSHED && !rec.outside) {
            goOutside(level, rec, rec.body);
        }
    }

    /** Ticks that really ran. */
    private int ranTicks;

    /**
     * What the ledger remembers about this body from one pass to the next. Not in fields of the body:
     * those are the first thing that is overwritten by whoever wants to do it harm.
     */
    private static final class Notes {
        int seenRan;
        int seenCount;
        int missedTicks;
        int ranBefore;
        int watchedRan;
        int heldTicks;
        int unseated;
        int reseats;
        int reseatsBefore;
        int ranAtPass;
        int ranInRow;
        int putBackInRow;
        int judgedAt = Integer.MIN_VALUE;
        long untiedAt = Long.MIN_VALUE / 2;
        int untiedTimes;
    }

    private Notes notes = new Notes();

    private Notes notes() {
        Notes n = this.notes;
        if (n == null) {
            n = this.notes = new Notes();
        }
        return n;
    }

    /** True when the level has been counting ticks of this body that never ran. */
    private boolean suppressed() {
        if (this.tickCount != this.notes().seenCount) {
            this.notes().missedTicks = this.ranTicks == this.notes().seenRan ? this.notes().missedTicks + 1 : 0;
        }
        this.notes().seenCount = this.tickCount;
        this.notes().seenRan = this.ranTicks;
        return this.notes().missedTicks >= 3;
    }

    /** The ledger passed by and the body had not been ticked since the time before. */
    protected void onTickMissed() {
    }

    /** After the level's own entities: the bodies that are not in its list, and those left out. */
    public static void tickOwn(ServerLevel level) {
        setAllRight();
        tickUnlisted(level);
        if (playersIn(level).isEmpty()) {
            return; // an empty level stops ticking its entities
        }
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() != level || !mob.selfDriven() || mob.managedEnded) {
                continue;
            }
            boolean ran = mob.notes().watchedRan != mob.ranTicks;
            mob.notes().watchedRan = mob.ranTicks;
            SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
            if (rec != null && rec.body == mob && mob.underFire() && !rec.outside) {
                leaveBehind(level, rec, mob);
                continue;
            }
            if (rec != null && rec.body == mob && rec.outside) {
                if (!ran && mayTickAt(level, rec, mob.blockPosition())) {
                    mob.tickPastLevel(level);
                    if (rec.view == null) {
                        rec.view = new OutsideView(level, mob);
                    }
                    rec.view.show(playersIn(level));
                }
                continue;
            }
            if (!ran && rec != null && rec.body == mob && !mob.isPassenger()
                    && level.isPositionEntityTicking(mob.blockPosition())) {
                if (++mob.notes().heldTicks >= HELD_LIMIT && mob.removalReason == null) {
                    mob.tickPastLevel(level);
                } else if (mob.ranTicks > 0) {
                    mob.onTickMissed();
                }
            } else {
                mob.notes().heldTicks = 0;
            }
        }
    }

    private static final int HELD_LIMIT = 2;

    /**
     * The level itself does not pass the tick on any more: it is held back on the way, for this
     * body or for everything around it. The body is ticked without the level's help, the way
     * {@code ServerLevel.tickNonPassenger} does it.
     */
    private void tickPastLevel(ServerLevel level) {
        clearMixinHaltFlags(this);
        int before = this.ranTicks;
        try {
            setOldPosAndRot();
            this.tickCount++;
            tick();
        } catch (Throwable t) {
        }
        if (this.ranTicks != before) {
            this.notes().watchedRan = this.ranTicks;
        } else {
            onTickMissed();
        }
    }

    private static void tickUnlisted(ServerLevel level) {
        // Whoever marks the body as removed again and again does it between two ticks: repaired only
        // afterwards, it would be skipped every time and stand there without a thought.
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() == level && mob.selfDriven() && !mob.managedEnded && mob.recordId > 0L) {
                SlotRecord rec = LEDGER().get(mob.recordId);
                if (rec != null && rec.body == mob) {
                    reseatSelfDriven(level, mob);
                }
            }
        }
        if (!ownTick) {
            for (GenericSparringMob mob : LIVE()) {
                if (mob.level() == level && mob.selfDriven() && mob.suppressed()) {
                    ownTick = true;
                }
            }
            if (!ownTick) {
                return;
            }
        }
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() == level && mob.selfDriven() && level.entityTickList.contains(mob)) {
                level.entityTickList.remove(mob);
            }
        }
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() != level || !mob.selfDriven() || mob.removalReason != null || mob.managedEnded
                    || mob.isPassenger() || !registeredExactly(level, mob) || !level.isPositionEntityTicking(mob.blockPosition())) {
                continue;
            }
            if (level.entityTickList.contains(mob)) {
                // its removal from the list was refused: only stand in for a tick that did not run
                if (mob.ranTicks != mob.notes().ranBefore) {
                    mob.notes().ranBefore = mob.ranTicks;
                    continue;
                }
                mob.tickCount--; // already counted by the level
            }
            clearMixinHaltFlags(mob);
            try {
                level.tickNonPassenger(mob);
            } catch (Throwable t) {
            }
            mob.notes().ranBefore = mob.ranTicks;
        }
    }

    /** True when this body stands in for one that was erased: nobody may veto its joining. */
    public final boolean isLedgerRevival() {
        SlotRecord rec = this.recordId > 0L && !this.managedEnded ? LEDGER().get(this.recordId) : null;
        return rec != null && (rec.generation > 0L || rec.body == this);
    }

    /**
     * Puts a body back into every structure of the level it was cut out of from outside. The body
     * never left in an orderly way, so it simply goes on: no replacement, no waiting time. Even when
     * its tie to the level was cut as well, that tie is made anew. A replacement would be worse off:
     * some mods go on removing whatever of the same kind appears near the place for a while.
     *
     * @return true when something was missing
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean reseatSelfDriven(ServerLevel level, GenericSparringMob mob) {
        unmask(mob);
        if (mob.managedEnded || unloadLike(mob.removalReason) || DeathRegistry.contains(mob)) {
            return false;
        }
        boolean untied = untied(mob);
        SlotRecord owner = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        if (owner != null && owner.outside && owner.body == mob) {
            keepOutside(level, owner, mob);
            return false;
        }
        if (untied && (owner == null || owner.body != mob || mob.ranTicks == 0 && !closedDoor)) {
            return false;
        }
        recallPosition(owner, mob);
        try {
            boolean thrown = mob.hasSafePos && !mob.ownJump && mob.isForeignJump(mob.getX(), mob.getY(), mob.getZ());
            double x = thrown ? mob.safeX : mob.getX();
            double y = thrown ? mob.safeY : mob.getY();
            double z = thrown ? mob.safeZ : mob.getZ();
            if (!sanePosition(x, y, z) || !settled(level, x, y, z)) {
                return false;
            }
            net.minecraft.world.level.entity.PersistentEntitySectionManager manager =
                    com.hmbre.util.LevelAccess.entities(level);
            var tracked = level.getChunkSource().chunkMap.entityMap;
            var cb = untied ? null
                    : (net.minecraft.world.level.entity.PersistentEntitySectionManager.Callback) mob.levelCallback;
            if (untied) {
                long key = net.minecraft.core.SectionPos.asLong(net.minecraft.core.BlockPos.containing(x, y, z));
                cb = manager.new Callback(mob, key, manager.sectionStorage.getOrCreateSection(key));
                mob.levelCallback = cb;
                if (HMB_TICK().get() - mob.notes().untiedAt < UNTIED_AGAIN && ++mob.notes().untiedTimes % UNTIED_RENEW == 0) {
                    renewIdentity(level, owner, mob); // it is being looked for by its UUID
                }
                mob.notes().untiedAt = HMB_TICK().get();
            }
            boolean ticks = level.isPositionEntityTicking(net.minecraft.core.BlockPos.containing(x, y, z));
            net.minecraft.world.level.entity.EntitySection section = cb.currentSection;
            boolean inSection = section.getEntities().anyMatch(e -> e == mob);
            boolean cut = ticks && !ownTick && !level.entityTickList.contains(mob);
            if (cut) {
                ownTick = true;
            }
            if (ownTick && level.entityTickList.contains(mob)) {
                level.entityTickList.remove(mob);
            }
            boolean lost = cut || !inSection || manager.visibleEntityStorage.byId.get(mob.getId()) != mob
                    || manager.visibleEntityStorage.byUuid.get(mob.getUUID()) != mob
                    || !manager.knownUuids.contains(mob.getUUID());
            if (!lost && !thrown && mob.removalReason == null && tracked.containsKey(mob.getId())) {
                return false;
            }
            mob.notes().reseats++;
            mob.removalReason = null;
            if (!inSection) {
                section.add(mob);
            }
            if (thrown) {
                moveKept(mob::restoreSafePosition, tracked.containsKey(mob.getId()));
            }
            // vanilla moves it to the right section and registers what that implies
            moveKept(cb::onMove, tracked.containsKey(mob.getId()));
            manager.visibleEntityStorage.byId.put(mob.getId(), mob);
            manager.visibleEntityStorage.byUuid.put(mob.getUUID(), mob);
            manager.knownUuids.add(mob.getUUID());
            if (ownTick && level.entityTickList.contains(mob)) {
                level.entityTickList.remove(mob); // onMove() may have put it back
            }
            if (!tracked.containsKey(mob.getId())) {
                level.getChunkSource().addEntity(mob);
            }
            if (lost) {
                mob.onRemovalRefused("EntityLookup.remove()");
                if (owner != null && owner.body == mob && mob.ranTicks > 0) {
                    noteCut(level, owner, mob);
                }
            }
            return true;
        } catch (Throwable t) {
            if (!reseatFailed) {
                reseatFailed = true;
            }
            return false;
        }
    }

    private static boolean untied(GenericSparringMob mob) {
        return !(mob.levelCallback
                instanceof net.minecraft.world.level.entity.PersistentEntitySectionManager.Callback);
    }

    /** The body's own note of where it stood may be wiped at any time; the ledger has another. */
    private static void recallPosition(SlotRecord rec, GenericSparringMob mob) {
        if (rec != null && !mob.hasSafePos && mob.selfDriven() && sanePosition(rec.x, rec.y, rec.z)
                && !isOrigin(rec.x, rec.y, rec.z)) {
            mob.adoptSafePosition(rec.x, rec.y, rec.z);
        }
    }

    /**
     * A body that was cut out everywhere but is still shown to the players: the level refuses to
     * start showing it a second time and stops halfway. What is left to do follows right after.
     */
    private static void moveKept(Runnable move, boolean shown) {
        try {
            move.run();
        } catch (IllegalStateException e) {
            if (!shown) {
                throw e;
            }
        }
    }

    private static boolean reseatFailed;
    private static final long UNTIED_AGAIN = 20L;
    private static final int UNTIED_RENEW = 5;
    private static final int UNSEATED_LIMIT = 2;
    private static final int SOUND_AGAIN = 10;
    private static final int WORN_LIMIT = 5;
    private static final long WORN_PAUSE = 20L;

    /** True when putting this body back leads to nothing: it is out again before it can tick. */
    private boolean beyondRepair(ServerLevel level, SlotRecord rec) {
        int tick = level.getServer().getTickCount();
        if (tick == this.notes().judgedAt) {
            return false; // the ledger passes several times in a tick, the body ticks once
        }
        this.notes().judgedAt = tick;
        boolean ran = this.ranTicks != this.notes().ranAtPass;
        boolean putBack = this.notes().reseats != this.notes().reseatsBefore;
        this.notes().ranAtPass = this.ranTicks;
        this.notes().reseatsBefore = this.notes().reseats;
        this.notes().ranInRow = ran && !putBack ? this.notes().ranInRow + 1 : 0;
        this.notes().putBackInRow = disowned() ? this.notes().putBackInRow + 1 : 0;
        if (this.notes().putBackInRow >= WORN_LIMIT && tick - rec.wornAt > WORN_PAUSE
                && mayReviveAt(level, rec) && !DeathRegistry.contains(this)) {
            rec.wornAt = tick;
            return true; // for everyone else this very body is gone, whatever is done for it
        }
        if (ran && this.notes().ranInRow < SOUND_AGAIN) {
            return false; // a tick now and then does not make it sound
        }
        if (ran || level.players().isEmpty() || !mayReviveAt(level, rec) || DeathRegistry.contains(this)
                || this.ranTicks == 0 && !closedDoor) {
            this.notes().unseated = 0;
            return false;
        }
        if (putBack || !registeredExactly(level, this) || !sanePosition(this.getX(), this.getY(), this.getZ())) {
            this.notes().unseated++;
        }
        return this.notes().unseated >= UNSEATED_LIMIT;
    }

    /** Gives a body that is in no list at the moment a UUID nobody has noted down. */
    private static void renewIdentity(ServerLevel level, SlotRecord rec, GenericSparringMob mob) {
        java.util.UUID old = mob.getUUID();
        java.util.UUID made = managedUuid(rec.id, GLOBAL_GEN().incrementAndGet());
        renewIdentity(level, rec, mob, old, made);
    }

    private static void renewIdentity(ServerLevel level, SlotRecord rec, GenericSparringMob mob,
                                      java.util.UUID old, java.util.UUID made) {
        var manager = com.hmbre.util.LevelAccess.entities(level);
        manager.knownUuids.remove(old);
        manager.visibleEntityStorage.byUuid.remove(old);
        level.getChunkSource().removeEntity(mob);
        mob.byOwnHand(() -> mob.setUUID(made));
        synchronized (rec) {
            linkBody(rec, mob);
        }
        com.hmbre.util.ProtectedIds.add(made);
        mob.onIdentityRenewed(old, made);
    }

    protected void onIdentityRenewed(java.util.UUID old, java.util.UUID now) {
    }

    /** Undoes foreign writes without touching anything the body controls itself. */
    private void repairSelfDriven() {
        if (this.getSharedFlag(5)) {
            this.setInvisible(false);
        }
        if (this.entityData.get(DATA_SILENT)) {
            this.setSilent(false);
        }
        if (this.dead) {
            this.dead = false;
        }
        if (this.noPhysics) {
            this.noPhysics = false;
        }
        clearMixinHaltFlags(this);
        restoreMaxHealth();
    }

    /**
     * Decides which body backs a self-driven record.
     *
     * @return false when {@code mob} needs no further treatment this tick
     */
    private static boolean prepareSelfDriven(ServerLevel level, GenericSparringMob mob, long now) {
        if (mob.managedEnded) {
            LIVE().remove(mob);
            return false;
        }
        unmask(mob);
        SlotRecord mine = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        if (mine != null && mine.body == mob && mine.outside) {
            keepOutside(level, mine, mob);
            return false;
        }
        if (mine != null && mine.body == mob && mob.ranTicks == 0 && mob.removalReason != null
                && !closedDoor && !unloadLike(mob.removalReason) && !unwanted(mob)
                && (untied(mob) || !registeredExactly(level, mob))) {
            // Its entry may be left over: whoever refuses removals from outside stops this one halfway.
            struckAtDoor(mine, mob, now, "was removed in the moment it joined the level");
            com.hmbre.kill.CompleteRemover.remove(level, mob);
            return false;
        }
        if (mob.recordId > 0L && Long.valueOf(mob.recordNonce).equals(ENDED().get(mob.recordId))) {
            discardSelfDriven(level, mob);
            return false;
        }
        if (unloadLike(mob.removalReason)) {
            // Left with its chunk (the saved copy takes over when it loads), or an erase that
            // pretends to be an unload. The revive gate tells them apart: it needs a loaded chunk.
            LIVE().remove(mob);
            for (SlotRecord rec : LEDGER().values()) {
                synchronized (rec) {
                    if (rec.body == mob) {
                        rec.body = null;
                        tellBodyless(rec, 2);
                        rec.pending = true;
                        rec.nextSpawnAt = now;
                        rec.lifecycle = STATE_RECOVERING;
                        if (!settled(level, rec.x, rec.y, rec.z)) {
                            rec.previous = null; // do not pin an unloaded body
                        }
                    }
                }
            }
            if (registeredExactly(level, mob) && settled(level, mob.getX(), mob.getY(), mob.getZ())) {
                // Marked as gone, but one of the lists still has it: it would be taken for the body
                // of its record again and again, and none would ever come instead of it.
                com.hmbre.kill.CompleteRemover.remove(level, mob);
            }
            return false;
        }
        reseatSelfDriven(level, mob);
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        boolean owned = rec != null && rec.body == mob;
        if (owned && mob.beyondRepair(level, rec)) {
            // whatever is written to it is refused or undone: this body is lost, the next one is not
            struckAtDoor(rec, mob, now, "could not be put back into the level");
            com.hmbre.kill.CompleteRemover.remove(level, mob);
            return false;
        }
        if (!owned && (!registeredExactly(level, mob) || DeathRegistry.contains(mob))) {
            // never joined the level, or already replaced: not a body to take care of
            boolean owner = false;
            for (SlotRecord cand : LEDGER().values()) {
                owner |= cand.body == mob;
            }
            if (!owner) {
                LIVE().remove(mob);
                return false;
            }
        }
        rec = ensureRecord(level, mob);
        if (rec == null) {
            return true;
        }
        GenericSparringMob current;
        synchronized (rec) {
            current = rec.body;
        }
        if (current != mob) {
            boolean banished = rec.level != null && rec.level.dimension() != level.dimension();
            boolean duplicate = current != null && current.level() instanceof ServerLevel cl
                    && current.removalReason == null && registeredExactly(cl, current);
            if (banished || duplicate) {
                // carried off to another dimension, or a second copy of a living body
                discardSelfDriven(level, mob);
                return false;
            }
            synchronized (rec) {
                linkBody(rec, mob);
            }
        }
        if (mob.removalReason == null && !level.getChunkSource().chunkMap.entityMap.containsKey(mob.getId())
                && com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage.byId.get(mob.getId()) == mob) {
            // still in the level but cut off from the clients
            try {
                level.getChunkSource().addEntity(mob);
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private static void discardSelfDriven(ServerLevel level, GenericSparringMob mob) {
        mob.managedEnded = true;
        LIVE().remove(mob);
        if (registeredExactly(level, mob)) {
            com.hmbre.kill.CompleteRemover.remove(level, mob);
        }
    }

    /** A body that is somebody of its own stands in the world, or is about to again. */
    public static boolean anySelfDriven() {
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.selfDriven) {
                return true;
            }
        }
        return false;
    }

    /** Records counted against the cap. */
    private static int benchRecords() {
        int n = 0;
        for (SlotRecord rec : LEDGER().values()) {
            if (!rec.selfDriven) {
                n++;
            }
        }
        return n;
    }

    /** A body in pieces must not break the saving of the world. */
    private net.minecraft.nbt.CompoundTag saved(net.minecraft.nbt.CompoundTag tag) {
        for (int i = 0; selfDriven() && i < 3; i++) {
            try {
                return super.saveWithoutId(tag);
            } catch (RuntimeException e) {
                mendIfBroken();
            }
        }
        return super.saveWithoutId(tag);
    }

    /**
     * Persist the Managed ID (HMB_architecture.md: Managed ID is the stable identity, the UUID is
     * only a per-generation placeholder). A body saved to a chunk by a boss's "save & vanish"
     * removal (observed as UNLOADED_TO_CHUNK while the section is still ticking) is a DISK COPY:
     * when the section re-activates it reloads, and without the tag it would construct a BRAND-NEW
     * ledger record - the logical dummy would multiply (observed: hundreds of records, one proxy
     * each). With the tag the reload re-adopts the original record or is discarded as a duplicate.
     */
    @Override
    public net.minecraft.nbt.CompoundTag saveWithoutId(net.minecraft.nbt.CompoundTag tag) {
        net.minecraft.nbt.CompoundTag out = saved(tag);
        if (this.recordId > 0L && !this.level().isClientSide) {
            out.putLong("HMBRecId", this.recordId);
            if (selfDriven()) {
                out.putLong("HMBRecNonce", this.recordNonce);
            }
        }
        return out;
    }

    /**
     * Verification bodies are EPHEMERAL: they are never written to disk. A boss "saving" a live
     * body to a chunk used to leave a disk copy that re-activated later and multiplied the ledger
     * into hundreds of records/bodies (the watchdog-kick incident). Refusing the save keeps the
     * world clean regardless of how the body is removed.
     */
    @Override
    public boolean shouldBeSaved() {
        return selfDriven() && !this.managedEnded && super.shouldBeSaved();
    }

    @Override
    public void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
        if (isForeignDeed()) {
            return;
        }
        super.readAdditionalSaveData(tag);
        if (this.level().isClientSide || this.visualProxy) {
            return;
        }
        if (selfDriven()) {
            // Saved with its world: it takes its record over again once it joins the level.
            this.recordNonce = tag.getLong("HMBRecNonce");
            this.recordId = this.recordNonce != 0L ? tag.getLong("HMBRecId") : 0L;
            return;
        }
        // Chunk-load copies: every body saved during an attack churn carries its Managed ID both
        // in the HMBRecId tag and - because the revival UUIDs are DERIVED from the Managed ID -
        // encoded in its own UUID. The UUID also decodes copies saved before the tag existed.
        // The tag wins when present: a never-died dummy (random UUID) is only identifiable by it.
        long uuidId = managedIdOf(this.getUUID());
        long tagId = tag.contains("HMBRecId") ? tag.getLong("HMBRecId") : 0L;
        long saved = tagId > 0L ? tagId : uuidId;
        if (saved <= 0L || saved == this.recordId) {
            this.staleDiskCopy = true;
            return;
        }
        SlotRecord rec = LEDGER().get(saved);
        if (rec == null) {
            // Cross-session identity comes from the agent-side VerifySlab store, NOT from entity
            // NBT: verify bodies must never be on disk in the first place (shouldBeSaved=false).
            // A body that DID reach disk is pollution from an older build - re-establishing a
            // record for it would keep the pollution alive. Register the id (so the ledger does
            // not mint a fresh one for the same identity) but refuse to adopt the body: it is
            // flagged stale below and reassert purges it structurally.
            rec = new SlotRecord();
            rec.id = saved;
            rec.level = (ServerLevel) this.level();
            rec.type = (EntityType<GenericSparringMob>) this.getType();
            rec.body = null;
            tellBodyless(rec, 3);
            rec.nextSpawnAt = 0L;
            LEDGER().put(saved, rec);
            RECORD_IDS().atLeast(saved);
            SlotRecord junk = this.recordId > 0L && this.recordId != saved
                    ? LEDGER().get(this.recordId) : null;
            if (junk != null && junk.body == this) {
                LEDGER().remove(this.recordId);
            }
            this.recordId = saved;
            this.staleDiskCopy = true;
            return;
        }
        // In-session: the record's markDead/revive loop is the SOLE owner of the dummy's
        // transitions. A disk copy (a boss "saved" the body to the chunk to make it vanish; the
        // section re-activates it mid-fight) must NEVER hijack the record - not even while the
        // current body is transiently dead. Hijacking suppressed markDead, so the body stopped
        // reviving. The copy is garbage here; remove its constructor junk record immediately so
        // no phantom record lingers until the 30s sweep.
        SlotRecord junk2 = this.recordId > 0L && this.recordId != saved
                ? LEDGER().get(this.recordId) : null;
        if (junk2 != null && junk2.body == this) {
            LEDGER().remove(this.recordId);
        }
        this.recordId = saved;
        this.staleDiskCopy = true;
    }

    /**
     * Extracts the Managed ID that {@link #managedUuid} encoded into a generation UUID.
     * Returns 0 for any foreign UUID
     * (a never-died dummy keeps its original random UUID and is its own new identity).
     */
    private static long managedIdOf(java.util.UUID uuid) {
        return com.hmbre.agent.BodyIds.record(uuid);
    }

    /** The stable logical identity (Managed ID) of this dummy, constant across revivals. */
    public long managedId() {
        return this.recordId;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, BASE_MAX_HEALTH)
                .add(Attributes.ARMOR, 30.0D)
                .add(Attributes.ARMOR_TOUGHNESS, 20.0D)
                .add(Attributes.ATTACK_DAMAGE, 8.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(Attributes.FOLLOW_RANGE, 48.0D);
    }

    /** Counts as a tick although the ordinary one is left out. */
    protected final void skipTick() {
        this.ranTicks++;
    }

    @Override
    public void tick() {
        this.ranTicks++;
        super.tick();
        if (this.level().isClientSide) {
            // Never show the death animation locally: some weapons send the death event even
            // though the server body is still alive, which made the dummy look erased.
            if (this.deathTime != 0) {
                this.deathTime = 0;
            }
            // Do NOT clear removal reasons here: the server's remove packet sets DISCARDED, and
            // resurrecting it every tick left an unremovable ghost copy for every revived body.
            return;
        }
        repair();
    }

    /**
     * Killers such as ArcaneVortex write {@code removalReason} directly (reflection/Unsafe). The
     * agent already makes {@code isRemoved()} report alive, and this clears the poisoned field so
     * vanilla bookkeeping (ticking, tracking, saving) keeps treating the body as present.
     */
    private void clearHijackedRemoval() {
        // Client-side entities must respect the server's remove packet; clearing it there
        // resurrected every removed body and piled up unremovable ghost copies.
        if (this.level().isClientSide) {
            return;
        }
        RemovalReason reason = this.removalReason;
        if (reason == null
                || reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION) {
            return;
        }
        // A mod may clear LIVE too, so the old `!LIVE.contains(this)` early-return made this
        // poison-heal a no-op exactly when it was needed most. Use the WORLD truth instead: the
        // body is a zombie only while it is still registered; a genuinely gone one is left alone.
        if (actuallyGoneFromWorld()) {
            return;
        }
        this.removalReason = null;
        onRemovalRefused("Entity.removalReason");
    }

    @Override
    public boolean isInvisible() {
        // HMB_architecture.md 竭｣: the in-world body is a logic-only "荳ｭ霄ｫ" and must NEVER be drawn;
        // only the Presentation proxy is. So the real body reports invisible to the renderer, while
        // the render-only proxy reports visible.
        return !this.visualProxy;
    }

    @Override
    public boolean isInvisibleTo(Player player) {
        return isInvisible();
    }

    @Override
    public void handleEntityEvent(byte id) {
        if (id == 3) {
            return;
        }
        super.handleEntityEvent(id);
    }

    /** Keeps the body at full health even if a mod writes the synced health slot directly. */
    private void repair() {
        // Must run before any removal check: killers write removalReason directly, and with the
        // field poisoned isRemoved() lies - an early return would freeze the poison in place.
        clearHijackedRemoval();
        // Only a body that is genuinely gone from the world is left alone; a poisoned-but-present
        // body must still have its flags (noAi / gravity / health) restored here.
        if (actuallyGoneFromWorld()) {
            return;
        }
        if (selfDriven()) {
            repairSelfDriven();
            return;
        }
        trackPosition();
        this.deathTime = 0;
        this.hurtTime = 0;
        if (this.dead) {
            this.dead = false;
        }
        // Do NOT force setInvisible(false) on the real body: isInvisible() above keeps it hidden
        // from the renderer (Presentation draws the proxy instead). The data flag is irrelevant.
        if (this.isNoGravity() && !this.incubating) {
            this.setNoGravity(false);
        }
        if (this.isSilent()) {
            this.setSilent(false);
        }
        if (this.noPhysics) {
            this.noPhysics = false;
        }
        if (this.hasImpulse) {
            this.hasImpulse = false;
        }
        clearMixinHaltFlags(this);
        restoreMaxHealth();
        float target = Math.max(BASE_MAX_HEALTH, super.getMaxHealth());
        if (super.getHealth() < target) {
            super.setHealth(target);
        }
        // Mods write notes on a body, such as the health it had at their last blow, and punish one that
        // does not get weaker. HMB keeps nothing there itself, so nothing is left there: a check that
        // finds no note starts anew every time.
        try {
            net.minecraft.nbt.CompoundTag notes = this.getPersistentData();
            if (!notes.isEmpty()) {
                notes.getAllKeys().clear();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * ArcaneVortex-style killers teleport the victim with reflection before erasing it, which no
     * {@code setPos} guard can see. Remember the last sane position and snap back if the body
     * jumps more than 32 blocks in one tick (a dummy never teleports on its own).
     */
    private void trackPosition() {
        double x = this.getX();
        double y = this.getY();
        double z = this.getZ();
        // The body's own position is NOT the canonical state: Movement owns it (tickLedgerMovement
        // advances rec.x/z, and writePosDirect places the body). Adopting the body position here let
        // a boss's knockback/fling corrupt the canonical position (the dummy teleported with the
        // fling). So never learn from the body; only correct an INSANE body position. Initial
        // adoption is done by reassert (hasSafePos == false).
        if (hasSafePos && !sanePosition(x, y, z)) {
            restoreSafePosition();
        }
    }

    static {
        try {
            // ADDITIVE registration: the built-in dummy already owns the single head/tail,
            // tickEntities and position-fix sinks. Adding listeners lets this full copy run its
            // own ledger/movement/repair pipeline without replacing (or weakening) that path.
            com.hmbre.agent.BodyGuard.addEntityPositionFixListener(
                    GenericSparringMob::fixPositionBeforeTracking);
            com.hmbre.agent.BodyGuard.addTickEntitiesListener(GenericSparringMob::tickEntitiesTail);
            com.hmbre.agent.BodyGuard.addLevelTickHeadListener(GenericSparringMob::levelTickHead);
            com.hmbre.agent.BodyGuard.addLevelTickTailListener(GenericSparringMob::levelTickTail);
            // Own durable store + own watchdog thread (the built-in one owns LedgerSlab).
            com.hmbre.agent.VerifySlab.setRestoreHook((Runnable) GenericSparringMob::watchdogRestore);
            com.hmbre.agent.VerifySlab.startWatchdog();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Watchdog entry (independent thread): rebuild anything the attacker deleted. Runs server-side
     * operations, so it hops onto the server thread when possible; when the server tick itself is
     * stalled the rebuild is still done synchronously (atomic container writes only).
     */
    private static void watchdogRestore() {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                com.hmbre.agent.VerifySlab.loadDiskIfEmpty();
                return;
            }
            com.hmbre.agent.VerifySlab.heartbeat();
            srv.execute(() -> {
                try {
                    for (ServerLevel lvl : srv.getAllLevels()) {
                        restoreLedger(lvl);
                        if (viewNeedsHeal()) {
                            selfHealBodies(lvl);
                        }
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** True when the in-memory view has fewer records than the durable canonical store. */
    private static boolean viewNeedsHeal() {
        return LEDGER().size() < com.hmbre.agent.VerifySlab.count();
    }

    /** L6: ServerLevel.tick HEAD (event-free). Un-poison bodies before vanilla walks the tick list. */
    public static void levelTickHead(Object levelObj) {
        if (levelObj instanceof ServerLevel level) {
            pretick(level);
            sweepPassive(level);
        }
    }

    /** L6: ServerLevel.tick TAIL (event-free). Promote, advance the ledger, re-assert. */
    public static void levelTickTail(Object levelObj) {
        if (levelObj instanceof ServerLevel level) {
            promoteToActive(level);
            tickLedgerMovement(level);
            reassert(level);
        }
    }

    /** L6 timing: after entity ticks (resets by other mods done), before tracking sends to clients. */
    public static void tickEntitiesTail(Object levelObj) {
        if (levelObj instanceof ServerLevel level) {
            promoteToActive(level);
            tickLedgerMovement(level);
        }
    }

    /**
     * A freshly added body lands in EntityTickList.passive and only reaches the ACTIVE map on the
     * next forEach() pass - a window in which the boss removes it before it ever ticks. Promote
     * every LIVE body on this level into the active map directly (add() puts it in passive, so also
     * remove from passive afterwards) so `contains()` answers true immediately.
     */
    private static void promoteToActive(ServerLevel level) {
        try {
            var list = level.entityTickList;
            Object iterated = list.iterated;
            if (iterated == list.active) {
                return; // never mutate the map currently being iterated
            }
            for (GenericSparringMob mob : LIVE()) {
                if (mob.level() != level || mob.isRemoved()) {
                    continue;
                }
                if (list.active.containsKey(mob.getId())) {
                    continue;
                }
                list.active.put(mob.getId(), mob);
                if (list.passive != iterated) {
                    list.passive.remove(mob.getId());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void fixPositionBeforeTracking(Object e) {
        if (!(e instanceof GenericSparringMob mob) || mob.level().isClientSide) {
            return;
        }
        boolean insane = !sanePosition(mob.getX(), mob.getY(), mob.getZ());
        if (insane && mob.hasSafePos) {
            mob.restoreSafePosition();
        }
        long now = System.nanoTime();
    }

    private static boolean sanePosition(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) < 3.0E7D && Math.abs(z) < 3.0E7D
                && y > -512.0D && y < 4096.0D;
    }

    /** The constructor origin (0,0,0) - never a real dummy position. */
    /** True if the body is in PESM's raw storage (not filtered by adversarial lookup overrides). */
    private static boolean rawRegistered(ServerLevel level, GenericSparringMob body) {
        try {
            net.minecraft.world.level.entity.PersistentEntitySectionManager mgr = com.hmbre.util.LevelAccess.entities(level);
            if (mgr == null) {
                return false;
            }
            try {
                if (mgr.knownUuids.contains(body.getUUID())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (mgr.visibleEntityStorage.byId.get(body.getId()) == body) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (mgr.visibleEntityStorage.byUuid.get(body.getUUID()) == body) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // Section storage (getAllInstances) is a raw ClassInstanceMultiMap scan.
            Census c = new Census();
            try {
                addRawSectionStorage(c, level, -1L, null);
            } catch (Throwable ignored) {
            }
            return c.bodies.contains(body);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isOrigin(double x, double y, double z) {
        return x == 0.0D && y == 0.0D && z == 0.0D;
    }

    /**
     * The end of a tick of its own that began at this place. Farther than a body can go in one is
     * not its own way, whoever it was that moved it on the way.
     */
    protected final void ownStep(double x, double y, double z) {
        if (this.ownJump || nearby(x, y, z)) {
            this.ownJump = false;
            return;
        }
        setPos(x, y, z);
        setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
    }

    private void adoptSafePosition(double x, double y, double z) {
        if (selfDriven() && !OwnHand.called()) {
            return;
        }
        safeX = x;
        safeY = y;
        safeZ = z;
        safeYRot = this.getYRot();
        safeXRot = this.getXRot();
        hasSafePos = true;
    }

    /**
     * Forced movement that does not rely on {@code Entity.move()}: directly {@code setPos} the body
     * one small step toward the nearest player, with the position guard bypassed. It is re-applied
     * at LevelTick END (after every entity - including a mod-spawned boss - has ticked), so whatever
     * an attacker does to the body's motion or position during its own tick, the dummy still moves.
     */
    private static void forceMoveToward(ServerLevel level, GenericSparringMob mob) {
        if (mob.incubating || mob.selfDriven()) {
            return;
        }
        net.minecraft.world.entity.player.Player target = level.getNearestPlayer(mob, 64.0D);
        if (target == null || !target.isAlive() || target.isSpectator()) {
            return;
        }
        // Force the AI to actually chase/attack the player (NearestAttackableTargetGoal skips a
        // creative/spectator player, so the dummy would otherwise just wander). Movement below is
        // independent of this, but this makes the chase behaviour real.
        if (mob.aggressive && mob.getTarget() != target) {
            mob.setTarget(target);
        }
        // Step from the CANONICAL (safe) position, not the raw one: a living boss writes 1e9 into the
        // raw position every tick, and basing the step on getX() would then "advance" from 1e9 and
        // stay stuck there. Using safeX/Y/Z advances the real position regardless.
        double baseX = mob.hasSafePos ? mob.safeX : mob.getX();
        double baseY = mob.hasSafePos ? mob.safeY : mob.getY();
        double baseZ = mob.hasSafePos ? mob.safeZ : mob.getZ();
        double dx = target.getX() - baseX;
        double dz = target.getZ() - baseZ;
        double d2 = dx * dx + dz * dz;
        if (d2 < 4.0D) {
            return;
        }
        double d = Math.sqrt(d2);
        double step = Math.min(0.18D, d - 2.0D);
        if (step <= 0.0D) {
            return;
        }
        double nx = baseX + dx / d * step;
        double nz = baseZ + dz / d * step;
        double beforeX = baseX;
        double beforeY = baseY;
        double beforeZ = baseZ;
        com.hmbre.agent.BodyGuard.pushPosBypass();
        try {
            mob.setPos(nx, baseY, nz);
            mob.setOldPosAndRot();
        } finally {
            com.hmbre.agent.BodyGuard.popPosBypass();
        }
        // Adopt the advanced position as HMB's canonical state so the rewritten getX/getY/getZ
        // return the moving position (a boss's poisoned write is ignored).
        mob.adoptSafePosition(nx, beforeY, nz);
        com.hmbre.agent.BodyGuard.setCanonicalPos(mob, mob.safeX, mob.safeY, mob.safeZ);
        long now = System.nanoTime();
    }

    private static volatile java.lang.reflect.Field POSITION_FIELD;
    private static volatile java.lang.reflect.Field DELTA_FIELD;
    private static volatile boolean POS_FIELDS_LOOKED_UP;

    /**
     * Layer 1: write the position by directly setting the entity's
     * private {@code position}/{@code deltaMovement} Vec3 fields and the public previous-position
     * fields, WITHOUT calling setPos/setPosRaw/setDeltaMovement (which the boss's mixins intercept).
     * prev == current and delta == 0 keeps the "anomaly / large-move" detection from firing.
     */
    private void writePosDirect(double x, double y, double z) {
        if (selfDriven() && !OwnHand.called()) {
            return;
        }
        if (!POS_FIELDS_LOOKED_UP) {
            synchronized (GenericSparringMob.class) {
                if (!POS_FIELDS_LOOKED_UP) {
                    try {
                        for (java.lang.reflect.Field f : net.minecraft.world.entity.Entity.class
                                .getDeclaredFields()) {
                            if (f.getType() != net.minecraft.world.phys.Vec3.class) {
                                continue;
                            }
                            String n = f.getName();
                            if ("f_19825_".equals(n) || "position".equals(n)) {
                                f.setAccessible(true);
                                POSITION_FIELD = f;
                            } else if ("f_19827_".equals(n) || "deltaMovement".equals(n)) {
                                f.setAccessible(true);
                                DELTA_FIELD = f;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    POS_FIELDS_LOOKED_UP = true;
                }
            }
        }
        try {
            if (POSITION_FIELD != null) {
                POSITION_FIELD.set(this, new net.minecraft.world.phys.Vec3(x, y, z));
            }
            if (DELTA_FIELD != null) {
                DELTA_FIELD.set(this, net.minecraft.world.phys.Vec3.ZERO);
            }
        } catch (Throwable ignored) {
        }
        this.xo = x;
        this.yo = y;
        this.zo = z;
        this.xOld = x;
        this.yOld = y;
        this.zOld = z;
        try {
            this.onGround = true;
        } catch (Throwable ignored) {
        }
        try {
            this.setBoundingBox(this.makeBoundingBox());
        } catch (Throwable ignored) {
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private void restoreSafePosition() {
        if (!hasSafePos) {
            return;
        }
        byOwnHand(() -> {
            com.hmbre.agent.BodyGuard.pushPosBypass();
            try {
                this.setPos(safeX, safeY, safeZ);
            } finally {
                com.hmbre.agent.BodyGuard.popPosBypass();
            }
            this.setYRot(safeYRot);
            this.setXRot(safeXRot);
        });
    }

    /**
     * Mods that drive "true damage" often destroy HEALTH by adding a negative attribute modifier,
     * so the body would clamp every repair back to zero. Rebuild the vanilla maximum instead.
     */
    private void restoreMaxHealth() {
        var max = this.getAttribute(Attributes.MAX_HEALTH);
        if (max == null) {
            return;
        }
        float base = baseMaxHealth();
        if (max.getBaseValue() < base) {
            max.setBaseValue(base);
        }
        if (max.getValue() < base) {
            for (var modifier : new ArrayList<>(max.getModifiers())) {
                max.removeModifier(modifier);
            }
        }
    }

    /**
     * Some mixins add a {@code canUpdate} flag to {@code Entity} and clear it to freeze the body
     * before erasing it. Field name lookup (not a compile-time reference) keeps this agnostic.
     *
     * <p>HMB_v10_instructions.md §3 作業V: the same "strip the Forge/entity flags" attack also
     * clears {@code isAddedToWorld} / {@code valid} / {@code initialized} / {@code isLazy}. A false
     * {@code isAddedToWorld} makes vanilla SKIP re-adding the body (the join path bails), so the
     * dummy can never be re-registered - the "revival does nothing" symptom. Restore every one of
     * these flags to the value a live body needs, by NAME (no compile-time link).
     */
    private static void clearMixinHaltFlags(GenericSparringMob mob) {
        // canUpdate: mixin-added, freeze flag -> true
        setBoolField(mob, "canUpdate", true);
        // Forge Entity flags that must be true for tracking/ticking/add to proceed.
        setBoolField(mob, "isAddedToWorld", true);
        setBoolField(mob, "valid", true);
        setBoolField(mob, "initialized", true);
        // isLazy is the OPPOSITE: a live, registered body is not lazy.
        setBoolField(mob, "isLazy", false);
    }

    /**
     * Sets a boolean field by name anywhere in the entity's class hierarchy. Silently no-ops when
     * the field is absent (a Forge-version difference or an unmixed field), which keeps this
     * agnostic and cheap. The Field handle is cached per name to avoid a per-tick hierarchy walk.
     */
    private static void setBoolField(GenericSparringMob mob, String name, boolean value) {
        java.lang.reflect.Field f = FLAG_FIELDS.get(name);
        if (f == null) {
            if (FLAG_ABSENT.contains(name)) {
                return; // looked up before and absent
            }
            for (Class<?> c = mob.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field candidate = c.getDeclaredField(name);
                    if (candidate.getType() == boolean.class) {
                        candidate.setAccessible(true);
                        f = candidate;
                        break;
                    }
                } catch (Throwable ignored) {
                    // not on this class; keep walking up
                }
            }
            if (f == null) {
                FLAG_ABSENT.add(name);
                return;
            }
            FLAG_FIELDS.put(name, f);
        }
        try {
            f.setBoolean(mob, value);
        } catch (Throwable ignored) {
        }
    }

    private static final java.util.Map<String, java.lang.reflect.Field> FLAG_FIELDS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<String> FLAG_ABSENT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Guarantee a valid isolated-ledger record for this body. If the body's recordId was corrupted
     * (observed as Long.MIN_VALUE - which made {@code LEDGER.get} return null and silently skipped
     * revival, so the body was lost for good) or its record is missing, a fresh record is created
     * and linked, so the body can always be revived.
     */
    private static SlotRecord ensureRecord(ServerLevel level, GenericSparringMob mob) {
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        if (rec != null && (!mob.selfDriven() || rec.body == mob || rec.nonce == mob.recordNonce)) {
            return rec;
        }
        // Never mint a record for a chunk-load artifact that arrived with no identity (see
        // readAdditionalSaveData "wild"): reassert purges these, but if one is ever seen here
        // first, refuse to create a logical dummy for it. Null is safe - every caller null-checks.
        if (mob.staleDiskCopy && mob.recordId == 0L) {
            return null;
        }
        // A killer corrupts mob.recordId with a direct field write (another mod may do this
        // every second). If a record ALREADY owns this exact body, re-link instead of creating a
        // new logical dummy. Without this every corruption added a phantom record - observed 108
        // records/proxies all following the player, and the true record left orphaned.
        for (SlotRecord cand : LEDGER().values()) {
            synchronized (cand) {
                if (cand.body == mob) {
                    mob.recordId = cand.id;
                    cand.level = level;
                    cand.type = (EntityType<GenericSparringMob>) mob.getType();
                    return cand;
                }
            }
        }
        boolean idTaken = rec != null;
        rec = new SlotRecord();
        if (mob.selfDriven() && !idTaken && mob.recordNonce != 0L && mob.recordId > 0L) {
            rec.id = mob.recordId; // loaded with its world, but the ledger file is gone
            RECORD_IDS().atLeast(rec.id);
        } else {
            rec.id = RECORD_IDS().incrementAndGet();
            mob.recordNonce = 0L;
        }
        rec.level = level;
        rec.type = (EntityType<GenericSparringMob>) mob.getType();
        linkBody(rec, mob);
        rec.nextSpawnAt = 0L;
        if (mob.hasSafePos && sanePosition(mob.safeX, mob.safeY, mob.safeZ)
                && !isOrigin(mob.safeX, mob.safeY, mob.safeZ)) {
            rec.x = mob.safeX;
            rec.y = mob.safeY;
            rec.z = mob.safeZ;
            rec.yRot = mob.safeYRot;
            rec.xRot = mob.safeXRot;
        }
        mob.recordId = rec.id;
        LEDGER().put(rec.id, rec);
        return rec;
    }

    /**
     * Level-tick watchdog. A mod can deregister this entity from PESM / ChunkMap / the tick list
     * directly (bypassing every overridable removal method); such an entity stops ticking, so it
     * cannot repair itself. Detection only marks the isolated ledger record dead - the record,
     * never the entity, is the origin of revival (see {@link #reviveFromLedger}).
     */
    /**
     * Runs at the START of a level tick, BEFORE vanilla iterates the entity tick list. Killers
     * write {@code removalReason} directly (reflection/Unsafe) and vanilla skips a removed entity,
     * so a poisoned body would silently stop ticking and the watchdog would mistake it for a
     * structurally deleted dummy and spawn a replacement - a kill/revive war. Clearing the poison
     * here keeps the SAME body ticking (no new entity, no churn).
     */
    /**
     * The LAST per-tick re-assertion (ServerTickEvent END, after all level ticks). Bosses can write
     * a poisoned position AFTER the level tick's END; restoring and re-moving here is the final word
     * of the tick. Also logs the "true tick end" position/bbox for diagnosis.
     */
    /**
     * Managed movement, independent of the body (divide.md: Managed Identity owns movement). Advance
     * each logical dummy's LEDGER position toward the nearest player every tick, even while its body
     * is erased/frozen by an attacker. The visual proxy reads the ledger position, revival spawns
     * at it, and a live body is placed there. So movement no longer stops when the body is attacked.
     */
    /** Guards against advancing the ledger twice in one server tick (Forge event + agent hook). */
    private static final long LAST_MOVE_NANOS_AT = Shelf.lay();

    private static Shelf<ServerLevel, Long> LAST_MOVE_NANOS() {
        return new Shelf<>(LAST_MOVE_NANOS_AT);
    }

    /** The level the logical dummy belongs to: the level the nearest player is in. */
    private static ServerLevel homeLevelNear(ServerLevel ticked, double x, double y, double z) {
        if (!ticked.players().isEmpty()) {
            return ticked;
        }
        net.minecraft.server.MinecraftServer srv = ticked.getServer();
        if (srv == null) {
            return ticked;
        }
        ServerLevel best = null;
        double bestD = Double.MAX_VALUE;
        for (ServerLevel lvl : srv.getAllLevels()) {
            net.minecraft.world.entity.player.Player p = lvl.getNearestPlayer(x, y, z, -1.0D, false);
            if (p == null) {
                continue;
            }
            double d = p.distanceToSqr(x, y, z);
            if (d < bestD) {
                bestD = d;
                best = lvl;
            }
        }
        // No player ANYWHERE (all levels empty - e.g. a headless test server between batches, or
        // everyone logged out): returning `ticked` would re-home every record to whatever
        // empty dimension happened to tick (observed: records dragged to minecraft:the_end,
        // then skipped forever with skipLevel). Keep the CURRENT record level instead - the
        // caller compares home != rec.level and only re-homes on a real change.
        if (best == null) {
            return null;
        }
        return best;
    }

    /**
     * Re-home a record to the player's level and discard a body that was banished elsewhere.
     * Another mod may remove a dummy by exiling its body to another dimension; the logical
     * dummy must never follow the body there (that froze movement and hid the proxy).
     */
    private static void rehomeRecord(SlotRecord rec, ServerLevel home, GenericSparringMob body) {
        long id;
        boolean discarded = body != null && body.level() != home;
        synchronized (rec) {
            id = rec.id;
            if (discarded) {
                rec.body = null;
                tellBodyless(rec, 4);
                rec.pending = true;
                rec.nextSpawnAt = 0L;
                rec.lifecycle = STATE_RECOVERING;
                rec.updateNumber++;
            }
            rec.level = home;
        }
        if (discarded) {
            if (body.level() instanceof ServerLevel bl) {
                try {
                    com.hmbre.kill.CompleteRemover.remove(bl, body);
                } catch (Throwable ignored) {
                }
            }
            LIVE().remove(body);
        }
    }

    public static void tickLedgerMovement(ServerLevel level) {
        // NANOTIME, never game time: a boss that freezes or rewinds the world clock ("Silence")
        // made the old game-time guard skip every tick forever - the ledger froze completely.
        long nowNanos = System.nanoTime();
        Long prev = LAST_MOVE_NANOS().get(level);
        if (prev != null && nowNanos - prev.longValue() >= 0L
                && nowNanos - prev.longValue() < 2_000_000L) {
            return;
        }
        LAST_MOVE_NANOS().put(level, nowNanos);
        HMB_TICK().incrementAndGet();
        com.hmbre.agent.VerifySlab.heartbeat();
        // First contact: point the durable store at the world directory so its disk replica can
        // survive a full in-JVM wipe (Ledger.md ﾂｧ3).
        ensureLedgerDiskPath(level);
        // Self-heal: another mod may clear the static LEDGER/LIVE via reflection. The
        // canonical store (primitive arrays / direct buffer / disk) survives that; rebuild any
        // record the attacker deleted.
        com.hmbre.agent.VerifySlab.loadDiskIfEmpty();
        restoreLedger(level);
        // Re-attach bodies that survived a LIVE wipe (the attack clears the Sets, not the world).
        selfHealBodies(level);
        if (LEDGER().isEmpty()) {
            return;
        }
        int recs = 0;
        int advanced = 0;
        int skippedLevel = 0;
        int skippedInsane = 0;
        int skippedTarget = 0;
        int skippedClose = 0;
        double lastDist = -1.0D;
        for (SlotRecord rec : LEDGER().values()) {
            recs++;
            if (rec == null) {
                skippedLevel++;
                continue;
            }
            if (rec.selfDriven) {
                if (rec.level == level) {
                    followSelfDriven(level, rec);
                }
                continue;
            }
            // --- Dimension clamp (against exile to another dimension) ---
            // A boss can "silence" a dummy by banishing its BODY to another dimension (observed:
            // the_end) instead of killing it. The old code let the record follow the body: its
            // `level` pointer moved there, movement found no player and froze, and the visual
            // filter (record dimension != client dimension) hid the proxy. The logical dummy
            // belongs to the PLAYER's world: re-home the record to the player's level and
            // discard any body that is in another level (it revives at the ledger position).
            ServerLevel home = homeLevelNear(level, rec.x, rec.y, rec.z);
            GenericSparringMob bodyNow;
            synchronized (rec) {
                bodyNow = rec.body;
            }
            // home == null: no level has a player right now. Keep the record anchored where it
            // is; re-homing to whichever empty dimension happened to tick is the "banished to
            // the_end" freeze (records drifted, then skipLevel++ forever).
            boolean bodyBanished = home != null && bodyNow != null && bodyNow.level() != home;
            if (home != null && home != rec.level || bodyBanished) {
                rehomeRecord(rec, home, bodyNow);
            }
            if (rec.level != level) {
                skippedLevel++;
                continue;
            }
            net.minecraft.world.entity.player.Player target;
            double rx;
            double ry;
            double rz;
            synchronized (rec) {
                // Seed the canonical position on first sight. The constructor leaves rec at
                // (0,0,0); the visual layer skips the origin, so without this the proxy is not
                // drawn until the first death writes a real position.
                if (isOrigin(rec.x, rec.y, rec.z)) {
                    GenericSparringMob seed = rec.body;
                    if (seed != null && seed.hasSafePos
                            && sanePosition(seed.safeX, seed.safeY, seed.safeZ)
                            && !isOrigin(seed.safeX, seed.safeY, seed.safeZ)) {
                        rec.x = seed.safeX;
                        rec.y = seed.safeY;
                        rec.z = seed.safeZ;
                        rec.yRot = seed.safeYRot;
                        rec.xRot = seed.safeXRot;
                        rec.updateNumber++;
                    }
                }
                rx = rec.x;
                ry = rec.y;
                rz = rec.z;
            }
            if (!sanePosition(rx, ry, rz) || isOrigin(rx, ry, rz)) {
                skippedInsane++;
                continue;
            }
            // No distance leash: the logical dummy must follow the player even across a boss
            // knockback / teleport. Waiting beyond 64 blocks left it stuck far away ("frozen").
            target = level.getNearestPlayer(rx, ry, rz, -1.0D, false);
            if (target == null || !target.isAlive() || target.isSpectator()) {
                skippedTarget++;
                continue;
            }
            double dx = target.getX() - rx;
            double dz = target.getZ() - rz;
            double d2 = dx * dx + dz * dz;
            lastDist = Math.sqrt(d2);
            if (d2 < 4.0D) {
                skippedClose++;
                continue;
            }
            double d = Math.sqrt(d2);
            // Catch up quickly when displaced far (knockback / teleport): snap to within 4 blocks
            // in one tick; move smoothly (0.18/tick) at normal distances.
            double step = (d > 32.0D) ? (d - 4.0D) : Math.min(0.18D, d - 2.0D);
            if (step <= 0.0D) {
                skippedClose++;
                continue;
            }
            rx += dx / d * step;
            rz += dz / d * step;
            advanced++;
            GenericSparringMob body;
            synchronized (rec) {
                rec.x = rx;
                rec.z = rz;
                body = rec.body;
            }
            if (body != null && body.level() == level && !body.isRemoved()) {
                body.writePosDirect(rx, ry, rz);
                body.adoptSafePosition(rx, ry, rz);
                com.hmbre.agent.BodyGuard.setCanonicalPos(body, rx, ry, rz);
            }
        }
        snapshotLedger();
    }

    /**
     * Mirror the essential ledger state into {@link com.hmbre.agent.VerifySlab} (primitive arrays).
     * A "wipe all static collections" attack cannot clear it, so it is the recovery source.
     */
    private static void snapshotLedger() {
        try {
            int n = 0;
            for (SlotRecord rec : LEDGER().values()) {
                if (rec == null || n >= com.hmbre.agent.VerifySlab.CAPACITY) {
                    continue;
                }
                synchronized (rec) {
                    if (rec.level == null || rec.type == null) {
                        continue;
                    }
                    if (rec.typeCacheRef != rec.type) {
                        rec.typeCacheRef = rec.type;
                        rec.typeIdCache = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                                .getKey(rec.type).toString();
                    }
                    if (rec.levelCacheRef != rec.level) {
                        rec.levelCacheRef = rec.level;
                        rec.dimKeyCache = rec.level.dimension().location().toString();
                    }
                    int base = n * com.hmbre.agent.VerifySlab.ROW;
                    com.hmbre.agent.VerifySlab.data()[base] = rec.id;
                    com.hmbre.agent.VerifySlab.data()[base + 1] = Double.doubleToRawLongBits(rec.x);
                    com.hmbre.agent.VerifySlab.data()[base + 2] = Double.doubleToRawLongBits(rec.y);
                    com.hmbre.agent.VerifySlab.data()[base + 3] = Double.doubleToRawLongBits(rec.z);
                    com.hmbre.agent.VerifySlab.data()[base + 4] = Float.floatToRawIntBits(rec.yRot);
                    com.hmbre.agent.VerifySlab.data()[base + 5] = Float.floatToRawIntBits(rec.xRot);
                    com.hmbre.agent.VerifySlab.data()[base + 6] = (rec.pending ? 1L : 0L)
                            | (rec.selfDriven ? 2L : 0L);
                    com.hmbre.agent.VerifySlab.state()[n] = rec.selfDriven ? packState(rec) : null;
                    com.hmbre.agent.VerifySlab.dim()[n] = rec.dimKeyCache;
                    com.hmbre.agent.VerifySlab.type()[n] = rec.typeIdCache;
                    // Keep the body reference in a plain Object[] (not a Collection), so the
                    // "clear every static collection" attack cannot erase the ability to re-link.
                    // NOTE: do NOT filter on isRemoved() here. An attacker writes the
                    // removalReason FIELD directly, which makes isRemoved() lie while
                    // the body object is still perfectly alive and registered; dropping it made
                    // the store report "no body" and the revive loop spawned one per tick.
                    GenericSparringMob b = rec.body;
                    com.hmbre.agent.VerifySlab.keep(n, b);
                    // Persist the linked body's UUID (block_duping_v3.md ﾂｧ1): the original body has
                    // a RANDOM uuid, so this string is the only identity that survives a wipe or a
                    // restart. Also keep it fresh from rec.bodyUuid when body is null.
                    java.util.UUID bu = b != null ? b.getUUID() : rec.bodyUuid;
                    com.hmbre.agent.VerifySlab.bodyUuid()[n] = bu == null ? null : bu.toString();
                    n++;
                }
            }
            // Ledger.md ﾂｧ4: never let a WIPED view overwrite the good canonical copy. commit()
            // refuses a shrink unless a legitimate deletion was recorded (monotonic `deletions`),
            // and bumps `epoch` for every accepted write.
            com.hmbre.agent.VerifySlab.noteView(n);
            com.hmbre.agent.VerifySlab.commit(n);
        } catch (Throwable ignored) {
        }
    }

    private static byte[] packState(SlotRecord rec) {
        try {
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putLong("Nonce", rec.nonce);
            if (rec.state != null) {
                tag.put("State", rec.state);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(256);
            net.minecraft.nbt.NbtIo.write(tag, new java.io.DataOutputStream(out));
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void unpackState(SlotRecord rec, byte[] data) {
        if (data == null || data.length == 0) {
            return;
        }
        try {
            net.minecraft.nbt.CompoundTag tag = net.minecraft.nbt.NbtIo.read(
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(data)));
            rec.nonce = tag.getLong("Nonce");
            if (tag.contains("State")) {
                rec.state = tag.getCompound("State");
            }
        } catch (Throwable ignored) {
        }
    }

    /** Records a LEGITIMATE deletion so the durable store accepts a shrinking snapshot. */
    private static void noteLegitDeletion() {
        com.hmbre.agent.VerifySlab.noteDeletion();
    }

    private static volatile boolean ledgerDiskConfigured;

    /** One-time: bind the durable store's disk replica to this world's directory. */
    private static void ensureLedgerDiskPath(ServerLevel level) {
        if (ledgerDiskConfigured) {
            return;
        }
        try {
            net.minecraft.server.MinecraftServer srv = level.getServer();
            java.nio.file.Path root = srv.getWorldPath(
                    net.minecraft.world.level.storage.LevelResource.ROOT);
            java.io.File dir = root.resolve("hmbre").toFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            com.hmbre.agent.VerifySlab.setDiskPath(new java.io.File(dir, "verify-ledger.bin").getAbsolutePath());
            com.hmbre.agent.VerifySlab.reopen(level.getGameTime());
            ledgerDiskConfigured = true;
        } catch (Throwable ignored) {
        }
    }

    private static long lastSelfHealTick;

    /**
     * Re-attach dummy bodies that are alive in the world but no longer in LIVE (the attack clears
     * the static Sets). A body that survived is re-linked to its record by managed id, or - if the
     * id was also corrupted - to the bodyless restored record nearest to it (the ledger position
     * of the body is exactly where it stands). Never spawns a second body.
     */
    private static void selfHealBodies(ServerLevel level) {
        long t = HMB_TICK().get();
        if (t - lastSelfHealTick < 20L) {
            return;
        }
        lastSelfHealTick = t;
        try {
            java.util.List<GenericSparringMob> found = new java.util.ArrayList<>();
            for (net.minecraft.world.entity.player.Player p : level.players()) {
                for (GenericSparringMob m : level.getEntitiesOfClass(GenericSparringMob.class,
                        p.getBoundingBox().inflate(256.0D))) {
                    if (!found.contains(m)) {
                        found.add(m);
                    }
                }
            }
            // A mod may hide an entity it considers dead from getEntitiesOfClass/getEntity
            // (getFilteredById / safeGetAllEntities overrides), so the player-radius scan alone
            // never re-tracked a LIVE-wiped body: it sat invisible AND unwatched until the
            // whole dummy froze. The raw section storage is not one of the filtered lookups -
            // scan it too and adopt every non-proxy body that is still registered there
            // (production log: [CENSUS] count=1 removed=true inLookup=false survived only
            // through this path).
            try {
                Census raw = new Census();
                addRawSectionStorage(raw, level, -1L, null);
                for (GenericSparringMob m : raw.bodies) {
                    if (!m.isVisualProxy() && rawRegistered(level, m) && !found.contains(m)) {
                        found.add(m);
                    }
                }
            } catch (Throwable ignored) {
            }
            int healed = 0;
            for (GenericSparringMob m : found) {
                if (m.selfDriven()) {
                    if (!m.managedEnded && !m.isVisualProxy() && registeredExactly(level, m)
                            && !DeathRegistry.contains(m)) {
                        LIVE().add(m); // reassert links it to its record
                    }
                    continue;
                }
                if (m.level() != level || m.isRemoved() || m.isVisualProxy() || LIVE().contains(m)) {
                    continue;
                }
                if (!m.hasSafePos) {
                    double bx = m.getX();
                    double by = m.getY();
                    double bz = m.getZ();
                    if (sanePosition(bx, by, bz) && !isOrigin(bx, by, bz)) {
                        m.adoptSafePosition(bx, by, bz);
                    }
                }
                SlotRecord rec = null;
                if (m.recordId > 0L) {
                    SlotRecord byId = LEDGER().get(m.recordId);
                    if (byId != null && byId.body == null) {
                        rec = byId;
                    }
                }
                if (rec == null) {
                    // Managed-identity hint: the churn bodies created during a ledger wipe carry
                    // managed UUIDs, so their original record id can be recovered from the UUID
                    // without trusting the (corruptible) recordId field.
                    long uuidId = managedIdOf(m.getUUID());
                    if (uuidId > 0L) {
                        SlotRecord byUuid = LEDGER().get(uuidId);
                        if (byUuid != null && byUuid.body == null) {
                            rec = byUuid;
                        }
                    }
                }
                if (rec == null) {
                    // Positional reattachment: a bodyless record of the same type, in the same
                    // level, within 16 blocks of the body - that IS this body's logical dummy.
                    for (SlotRecord cand : LEDGER().values()) {
                        if (cand.body != null || cand.level != level || cand.type != m.getType()) {
                            continue;
                        }
                        double dx = cand.x - m.getX();
                        double dy = cand.y - m.getY();
                        double dz = cand.z - m.getZ();
                        if (dx * dx + dy * dy + dz * dz <= 16.0D * 16.0D) {
                            rec = cand;
                            break;
                        }
                    }
                }
                if (rec == null) {
                    rec = ensureRecord(level, m);
                }
                if (rec != null) {
                    linkBody(rec, m);
                    rec.level = level;
                    rec.type = (EntityType<GenericSparringMob>) m.getType();
                    rec.nextSpawnAt = 0L;
                    rec.updateNumber++;
                }
                LIVE().add(m);
                healed++;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Rebuild ledger records the attacker deleted. Runs before any movement/revival decision, so
     * a "silenced" (cleared) ledger heals on the very next tick - no need to summon another dummy.
     */
    private static void restoreLedger(ServerLevel level) {
        try {
            int count = com.hmbre.agent.VerifySlab.count();
            if (count <= 0 || count > com.hmbre.agent.VerifySlab.CAPACITY) {
                return;
            }
            // Cap agreement (see enforceCaps): the durable slab can hold CAPACITY rows, but the
            // live ledger is capped at MAX_RECORDS. Without this, restore re-added every slab row
            // that enforceCaps had just dropped, the two layers fought every tick, and the record
            // churn never settled (VCENSUS showed ledger=32 while slab stayed full at 128).
            // No size-based fast path: the ledger may hold FEWER records than the slab while other
            // ids were re-created by concurrent activity, and their recovered entries would be
            // skipped. The per-row containsKey check below is the correct (and cheap) test.
            net.minecraft.server.MinecraftServer srv = level.getServer();
            for (int i = 0; i < count; i++) {
                int base = i * com.hmbre.agent.VerifySlab.ROW;
                long id = com.hmbre.agent.VerifySlab.data()[base];
                if (id <= 0L || LEDGER().containsKey(id) || ENDED().containsKey(id)) {
                    continue;
                }
                boolean rowSelfDriven = (com.hmbre.agent.VerifySlab.data()[base + 6] & 2L) != 0L;
                if (!rowSelfDriven && benchRecords() >= MAX_RECORDS) {
                    continue;
                }
                String typeId = com.hmbre.agent.VerifySlab.type()[i];
                String dimKey = com.hmbre.agent.VerifySlab.dim()[i];
                if (typeId == null || dimKey == null || srv == null) {
                    continue;
                }
                ServerLevel home = null;
                for (ServerLevel lvl : srv.getAllLevels()) {
                    if (lvl.dimension().location().toString().equals(dimKey)) {
                        home = lvl;
                        break;
                    }
                }
                if (home == null) {
                    home = level;
                }
                EntityType<?> t = Kinds.byId(typeId);
                if (t == null) {
                    // The slab is written by us, so the id is trusted to name a dummy type; only
                    // "not registered (yet)" can happen here.
                    continue;
                }
                @SuppressWarnings("unchecked")
                EntityType<GenericSparringMob> type = (EntityType<GenericSparringMob>) t;
                SlotRecord rec = new SlotRecord();
                rec.id = id;
                rec.level = home;
                rec.type = type;
                rec.x = Double.longBitsToDouble(com.hmbre.agent.VerifySlab.data()[base + 1]);
                rec.y = Double.longBitsToDouble(com.hmbre.agent.VerifySlab.data()[base + 2]);
                rec.z = Double.longBitsToDouble(com.hmbre.agent.VerifySlab.data()[base + 3]);
                rec.yRot = Float.intBitsToFloat((int) com.hmbre.agent.VerifySlab.data()[base + 4]);
                rec.xRot = Float.intBitsToFloat((int) com.hmbre.agent.VerifySlab.data()[base + 5]);
                rec.selfDriven = rowSelfDriven;
                if (rowSelfDriven) {
                    unpackState(rec, com.hmbre.agent.VerifySlab.state()[i]);
                }
                // Re-link to the live body recorded in the slab FIRST. The body is a plain Object[]
                // entry, so it survived the attack that wiped both LEDGER and LIVE. Without this
                // the record came back "pending" while the real body was still alive, and the
                // revive loop spawned one duplicate per tick (150+ bodies in a few seconds).
                GenericSparringMob survivor = null;
                Object slabBody = com.hmbre.agent.VerifySlab.body(i);
                if (slabBody instanceof GenericSparringMob sb && bodyUsableForRelink(level, sb)
                        && sb.level() == home && !isOwnedByAnyRecord(sb)) {
                    survivor = sb;
                }
                if (survivor == null && slabBody instanceof GenericSparringMob sb && sb.selfDriven()
                        && sb.recordId == id && sb.level() == home && !sb.managedEnded && !isBlacklisted(sb)
                        && !unloadLike(sb.removalReason) && !DeathRegistry.contains(sb) && !isOwnedByAnyRecord(sb)) {
                    survivor = sb; // cut out of the level as well: it is put back where it was
                }
                if (survivor == null) {
                    String uuidStr = com.hmbre.agent.VerifySlab.bodyUuid()[i];
                    if (uuidStr != null && !uuidStr.isEmpty()) {
                        try {
                            survivor = findBodyByUuid(home, java.util.UUID.fromString(uuidStr));
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (survivor == null) {
                    // UUID-independent census: catches the player-spawned ORIGINAL body (random
                    // UUID) too, which the old managed-UUID-only match missed - the root cause of
                    // the duplicates (block_duping_v3.md ﾂｧ1).
                    for (GenericSparringMob m : censusBodies(home, id)) {
                        if (bodyUsableForRelink(home, m) && !isOwnedByAnyRecord(m)) {
                            survivor = m;
                            break;
                        }
                    }
                }
                if (survivor != null) {
                    linkBody(rec, survivor);
                    rec.retryCount = 0;
                    LIVE().add(survivor);
                    try {
                        survivor.repair();
                    } catch (Throwable ignored) {
                    }
                } else {
                    // block_duping_v5.md ﾂｧ4: do NOT set pending=true right after restore. The
                    // lookup may not have caught up yet, so an immediate revive double-spawns.
                    // Keep pending=false and record the restore time; the revive loop only
                    // requests a revive after a grace period, when census is CONFIRMED ZERO.
                    rec.pending = false;
                    rec.restoredAtNanos = System.nanoTime();
                    rec.lifecycle = STATE_RECOVERING;
                    if (rowSelfDriven) {
                        // Nothing to wait for: a second body of the same record is told apart and
                        // sent away, and an unloaded chunk is waited for by the revive itself.
                        if (slabBody instanceof GenericSparringMob sb && !sb.managedEnded) {
                            rec.previous = sb;
                        }
                        rec.pending = true;
                        retryNow(rec, HMB_TICK().get());
                    }
                }
                LEDGER().put(id, rec);
                RECORD_IDS().atLeast(id);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void reassertPositions(net.minecraft.server.MinecraftServer server) {
        if (server == null) {
            return;
        }
        long now = System.nanoTime();
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level().isClientSide || mob.isRemoved()) {
                continue;
            }
            if (!sanePosition(mob.getX(), mob.getY(), mob.getZ()) && mob.hasSafePos) {
                mob.restoreSafePosition();
            }
            if (!mob.isRemoved() && mob.level() instanceof ServerLevel sl) {
                forceMoveToward(sl, mob);
            }
        }
    }

    public static void pretick(ServerLevel level) {
        setAllRight();
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() != level || DeathRegistry.contains(mob)) {
                continue;
            }
            if (mob.selfDriven()) {
                unmask(mob);
                if (mob.removalReason == null || !unloadLike(mob.removalReason)) {
                    // Here and not in the body's own tick: with canUpdate cleared that never comes.
                    clearMixinHaltFlags(mob);
                }
                reseatSelfDriven(level, mob); // cut out between two ticks: it must not miss this one
            }
            // A boss can write a poisoned position (1e9) BETWEEN ticks; fix it at the very start of
            // the tick, before vanilla uses the position for movement / tracking.
            if (!sanePosition(mob.getX(), mob.getY(), mob.getZ()) && mob.hasSafePos) {
                mob.restoreSafePosition();
            }
            RemovalReason reason = mob.removalReason;
            if (reason == null) {
                continue;
            }
            if (reason == RemovalReason.UNLOADED_TO_CHUNK
                    || reason == RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == RemovalReason.CHANGED_DIMENSION) {
                continue;
            }
            mob.repair();
        }
    }

    /**
     * 譯・: keep a LIVE dummy alive even when an attacker removed it from the ACTIVE tick map but
     * left it lingering in PASSIVE (the "half-removed" state, which is also what leaked memory).
     * Before the level promotes passive entries to active, repair every LIVE body found there
     * (clear poison, restore max-health/health), and drop passive entries that are no longer LIVE
     * so replaced ghosts cannot accumulate. Pure repair: it never creates or re-registers a body.
     */
    public static void sweepPassive(ServerLevel level) {
        try {
            net.minecraft.world.level.entity.EntityTickList list = level.entityTickList;
            Object iterated = list.iterated;
            it.unimi.dsi.fastutil.ints.Int2ObjectMap<net.minecraft.world.entity.Entity> passive =
                    list.passive;
            if (passive == null || passive == iterated) {
                return; // never mutate the map the level is currently iterating
            }
            for (Object o : passive.values().toArray()) {
                if (!(o instanceof GenericSparringMob mob) || mob.level() != level) {
                    continue;
                }
                if (LIVE().contains(mob)) {
                    mob.repair(); // restore attributes/health/poison before it is activated
                } else {
                    passive.remove(mob.getId()); // ghost of a replaced body: stop the leak
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Client-side: undo a hostile remove of a dummy whose server twin is still alive, and put the
     * SAME instance back into the client level. Never spawns a copy; stale bodies are dropped.
     *
     * <p>{@code overrideUnload} also resurrects unload-like removals: while the chunk at the
     * body's position is LOADED on the client, an "unload" removal cannot be real - it is a
     * packet-level erase. A_removed husk that is re-added without clearing its reason stays
     * FROZEN forever (it follows nothing), so the removal must be actually cleared.
     */
    public void forceClientPresent(boolean overrideUnload) {
        if (!this.level().isClientSide) {
            return;
        }
        RemovalReason reason = this.removalReason;
        if (!overrideUnload && (reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION)) {
            return;
        }
        if (selfDriven()) {
            // its own animation, interpolation and health display stay untouched
            this.removalReason = null;
            this.dead = false;
            if (!sanePosition(this.getX(), this.getY(), this.getZ())) {
                resyncFromServer();
            }
            return;
        }
        boolean needed = reason != null || this.deathTime != 0 || this.dead
                || super.getHealth() < BASE_MAX_HEALTH;
        if (reason != null) {
            this.removalReason = null;
        }
        this.deathTime = 0;
        this.hurtTime = 0;
        if (this.dead) {
            this.dead = false;
        }
        restoreMaxHealth();
        float target = Math.max(BASE_MAX_HEALTH, super.getMaxHealth());
        if (super.getHealth() < target) {
            super.setHealth(target);
        }
        resyncFromServer();
    }

    /**
     * The attacker teleports the CLIENT copy to the kill sentinel (-999999 / 1e9 / NaN) with a
     * direct field write, which no position-method guard can see. The server twin stays at the
     * real coordinates, so the dummy is alive but drawn far outside the world (the "it vanished
     * but is not dead" symptom). Singleplayer shares this JVM, so we can read the authoritative
     * server body and snap the client copy back. This is normal-sync repair (菴懈姶C stage 3),
     * not a re-registration: the same instance, same UUID, no packet.
     */
    private void resyncFromServer() {
        GenericSparringMob twin = serverTwin();
        if (twin == null) {
            return;
        }
        double sx = twin.getX();
        double sy = twin.getY();
        double sz = twin.getZ();
        if (!sanePosition(sx, sy, sz) || isOrigin(sx, sy, sz)) {
            return;
        }
        double dx = this.getX() - sx;
        double dy = this.getY() - sy;
        double dz = this.getZ() - sz;
        // Closely follow the authoritative server twin every client tick (singleplayer shares the
        // JVM). This makes the client body track the server movement even if the movement packet is
        // lost/filtered/replaced; only an insane client position or >0.3 blocks divergence snaps.
        boolean off = !sanePosition(this.getX(), this.getY(), this.getZ())
                || (dx * dx + dy * dy + dz * dz) > 0.09D;
        if (!off) {
            return;
        }
        com.hmbre.agent.BodyGuard.pushPosBypass();
        try {
            this.moveTo(sx, sy, sz, twin.getYRot(), twin.getXRot());
            // Rendering interpolates from the PREVIOUS position (xo/yo/zo AND xOld/yOld/zOld,
            // yRotO/xRotO). Set every one of them to the new value so lerp(a, a, t) == a and the
            // drawn position follows (setOldPosAndRot alone did not cover the field the renderer
            // actually reads, so the dummy stayed visually frozen).
            this.setOldPosAndRot();
            this.xo = sx;
            this.yo = sy;
            this.zo = sz;
            this.xOld = sx;
            this.yOld = sy;
            this.zOld = sz;
            this.yRotO = twin.getYRot();
            this.xRotO = twin.getXRot();
            this.setDeltaMovement(0.0D, 0.0D, 0.0D);
        } finally {
            com.hmbre.agent.BodyGuard.popPosBypass();
        }
    }

    /** The server-side body with the same UUID in the same dimension, if any. */
    private GenericSparringMob serverTwin() {
        for (GenericSparringMob m : LIVE()) {
            if (!m.level().isClientSide
                    && m.getUUID().equals(this.getUUID())
                    && m.level().dimension().equals(this.level().dimension())) {
                return m;
            }
        }
        return null;
    }

    /**
     * Safety valve: the verification bodies are few, so a runaway record/body count is
     * never legitimate. Left unbounded, a churn loop filled the ledger with 17k records and the
     * level with 500+ bodies, which stalled the server until the watchdog kicked the player.
     */
    private static final int MAX_RECORDS = 32;
    private static final int MAX_BODIES = 64;

    /** Purges the oldest surplus records/bodies. Returns how many records were dropped. */
    private static int enforceCaps(ServerLevel level) {
        int dropped = 0;
        try {
            // 1) Records: keep the newest MAX_RECORDS ids.
            if (LEDGER().size() > MAX_RECORDS && benchRecords() > MAX_RECORDS) {
                java.util.List<Long> ids = new java.util.ArrayList<>();
                for (SlotRecord rec : LEDGER().values()) {
                    if (!rec.selfDriven) {
                        ids.add(rec.id);
                    }
                }
                ids.sort(java.util.Comparator.naturalOrder());
                int surplus = ids.size() - MAX_RECORDS;
                for (int i = 0; i < surplus && i < ids.size(); i++) {
                    SlotRecord rec = LEDGER().remove(ids.get(i));
                    if (rec != null) {
                        dropped++;
                        synchronized (rec) {
                            rec.body = null;
                            tellBodyless(rec, 5);
                        }
                    }
                }
                noteLegitDeletion();
            }
            // 2) Bodies: no level should hold more than MAX_BODIES bodies.
            java.util.List<GenericSparringMob> bodies = new java.util.ArrayList<>();
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                if (e instanceof GenericSparringMob m && !m.isVisualProxy() && !m.selfDriven()) {
                    bodies.add(m);
                }
            }
            if (bodies.size() > MAX_BODIES) {
                bodies.sort(java.util.Comparator.comparingInt(net.minecraft.world.entity.Entity::getId));
                int surplus = bodies.size() - MAX_BODIES;
                for (int i = 0; i < surplus; i++) {
                    GenericSparringMob victim = bodies.get(i);
                    LIVE().remove(victim);
                    try {
                        com.hmbre.kill.CompleteRemover.remove(level, victim);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return dropped;
    }

    /** Level-tick entry point: enforces the safety caps first, then the normal re-assert. */
    public static void reassert(ServerLevel level) {
        enforceCaps(level);
        reassertInternal(level);
    }

    /**
     * Re-points records whose cached {@link SlotRecord#level} reference no longer equals the
     * currently ticking level for the same dimension. The revive/sweep loops all compare
     * {@code rec.level != level}; a stale reference (new ServerLevel instance after a save/load or
     * structure teardown) made the record invisible to EVERY level, so it stayed bodyless and
     * pending forever ("revival just never happens"). The dimension key is stable, so it is a safe
     * way to re-bind. Only re-points records we actually own (a live body on that dimension, or a
     * plain dimension match), never steals another level's record.
     */
    private static void refreshLevelRefs(ServerLevel level) {
        String key = null;
        try {
            key = level.dimension().location().toString();
        } catch (Throwable ignored) {
            return;
        }
        try {
            for (SlotRecord rec : LEDGER().values()) {
                if (rec.level == level || rec.level == null) {
                    if (rec.level == null) {
                        synchronized (rec) {
                            rec.level = level;
                        }
                    }
                    continue;
                }
                String recKey;
                synchronized (rec) {
                    if (rec.dimKeyCache == null && rec.level != null) {
                        try {
                            rec.dimKeyCache = rec.level.dimension().location().toString();
                        } catch (Throwable ignored) {
                        }
                    }
                    recKey = rec.dimKeyCache;
                }
                if (key.equals(recKey)) {
                    synchronized (rec) {
                        rec.level = level;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void reassertInternal(ServerLevel level) {
        setAllRight();
        long now = HMB_TICK().get();
        // Re-bind records whose cached level reference is stale (a chunk save/load, a GameTest
        // structure teardown, or a level re-creation gives a NEW ServerLevel object for the SAME
        // dimension). The revive loop keys off `rec.level != level`, so a stale reference made the
        // record invisible to EVERY level - it sat bodyless and pending forever ("revival just
        // never happens"). Match by dimension key, which is stable across instances.
        refreshLevelRefs(level);
        admitRefused(level, now);
        // Re-adopt record-owned bodies first. An attacker wiping the LIVE set (static field
        // clear) used to orphan a perfectly registered body: reassert never saw it again, the
        // record pointed at it forever (pending=false, body!=null) and the dummy froze -
        // production "hidden kill" deadlock. LIVE is OUR registry; rebuild it from the ledger
        // every tick. The associated zombie/gone logic below then heals or purges as usual.
        try {
            for (SlotRecord rec : LEDGER().values()) {
                GenericSparringMob owned;
                synchronized (rec) {
                    owned = rec.body;
                }
                if (owned != null && owned.level() == level
                        && !owned.isVisualProxy() && !LIVE().contains(owned)) {
                    LIVE().add(owned);
                }
                if (owned != null && owned.level() == level && !owned.isVisualProxy()) {
                    com.hmbre.util.ProtectedIds.add(owned.getUUID());
                    if (!owned.isRemoved() && owned.isAddedToWorld()) {
                        com.hmbre.defense.HostileLists.alive(level.getServer(), "record " + rec.id, owned.getUUID(),
                                owned.getClass(), owned.getClass().getName());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        boolean anyLive = false;
        for (GenericSparringMob mob : LIVE()) {
            if (mob.level() != level) {
                continue;
            }
            if (mob.selfDriven() && !prepareSelfDriven(level, mob, now)) {
                continue;
            }
            if (mob.staleDiskCopy) {
                // A stale disk copy (see readAdditionalSaveData): it must never revive or mark its
                // record dead - the record's markDead/revive loop owns the transition. Remove it
                // structurally, exactly once, together with any record still pointing at it (belt:
                // readAdditionalSaveData already removed the constructor's junk record).
                SlotRecord jr = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
                if (jr != null && jr.body == mob) {
                    LEDGER().remove(jr.id);
                }
                com.hmbre.kill.CompleteRemover.remove(level, mob);
                LIVE().remove(mob);
                continue;
            }
            // block_duping.md ﾂｧ2: a body whose removalReason was WRITTEN directly while still
            // registered is a ZOMBIE - vanilla stops ticking it, so it freezes, but it is NOT dead.
            // Heal it in place and skip the death judgement for this tick. Without this the frozen
            // test below saw death and revived one body per tick.
            if (mob.healZombie()) {
                LIVE().add(mob);
                SlotRecord healedRec = ensureRecord(level, mob);
                if (healedRec != null) {
                    synchronized (healedRec) {
                        // Only clear pending when the healed body is ACTUALLY alive in a structure.
                        // A "heal" that immediately loses the body again must NOT freeze the record
                        // in pending=false (that permanently stops revival).
                        boolean stillAlive = mob.removalReason == null
                                && (ticked(level, mob)
                                || rawRegistered(level, mob));
                        if (!stillAlive) {
                            healedRec.body = null;
                            healedRec.pending = true;
                            healedRec.nextSpawnAt = now;
                            healedRec.lifecycle = STATE_RECOVERING;
                        } else {
                            if (healedRec.body == null || healedRec.body.isRemoved()) {
                                healedRec.body = mob;
                            }
                            healedRec.level = level;
                            healedRec.pending = false;
                        }
                    }
                }
                anyLive = true;
                continue; // do not run the "gone" watchdog for a just-healed body
            }
            anyLive = true;
            if (!mob.isRemoved()) {
                forceMoveToward(level, mob);
            }
            if (mob.hasSafePos && !mob.selfDriven()) {
                com.hmbre.agent.BodyGuard.setCanonicalPos(mob, mob.safeX, mob.safeY, mob.safeZ);
            }
            SlotRecord rec = ensureRecord(level, mob);
            if (rec != null) {
                GenericSparringMob owner;
                synchronized (rec) {
                    owner = rec.body;
                }
                if (owner != null && owner != mob && !owner.isRemoved()) {
                    // Two live bodies for ONE managed identity (belt for construction paths that
                    // skip NBT): keep the owner, remove the duplicate structurally. Never
                    // markDead here - the logical dummy is alive.
                    com.hmbre.kill.CompleteRemover.remove(level, mob);
                    LIVE().remove(mob);
                    continue;
                }
            }
            recallPosition(rec, mob);
            if (!mob.hasSafePos) {
                double bx = mob.getX();
                double by = mob.getY();
                double bz = mob.getZ();
                // A freshly constructed entity sits at (0,0,0) until the spawn code places it.
                // Never adopt that construction origin as the dummy's position.
                if (sanePosition(bx, by, bz) && (!isOrigin(bx, by, bz) || mob.tickCount > 0)) {
                    mob.adoptSafePosition(bx, by, bz);
                } else {
                    net.minecraft.core.BlockPos spawn = level.getSharedSpawnPos();
                    mob.adoptSafePosition(spawn.getX() + 0.5D, spawn.getY() + 1.0D, spawn.getZ() + 0.5D);
                }
            }
            if (rec != null) {
                synchronized (rec) {
                    rec.body = mob;
                    // Keep the identity fresh so census can always find this exact body, even
                    // across a wipe (block_duping_v3.md ﾂｧ1).
                    rec.bodyUuid = mob.getUUID();
                    rec.bodyEntityId = mob.getId();
                    rec.level = level;
                    rec.type = (EntityType<GenericSparringMob>) mob.getType();
                    // The LEDGER position is authoritative (managed movement advances it in
                    // tickLedgerMovement). Do NOT copy the body position back over it.
                }
            }
            if (DeathRegistry.contains(mob)) {
                continue;
            }
            double cx = mob.safeX;
            double cy = mob.safeY;
            double cz = mob.safeZ;
            if (!level.hasChunkAt(net.minecraft.core.BlockPos.containing(cx, cy, cz))
                    || mob.selfDriven() && !settled(level, cx, cy, cz)) {
                continue;
            }
            // A body that is still registered but has stopped ticking (a mod removed it from the
            // tick list) never advances its tickCount. But a FRESH body in a chunk that is loaded
            // without entity-ticking also never advances, and that is NOT death. So only judge
            // "frozen / missing" AFTER the body has demonstrably ticked at least once.
            boolean frozen = false;
            if (now - mob.lastTickProbe >= 10L) {
                if (mob.tickCountAtProbe >= 0) {
                    if (mob.tickCount != mob.tickCountAtProbe) {
                        mob.hasTicked = true;
                        frozen = false;
                    } else if (mob.hasTicked) {
                        frozen = true;
                    }
                }
                mob.tickCountAtProbe = mob.tickCount;
                mob.lastTickProbe = now;
            }
            if (frozen && mob.selfDriven() && !level.isPositionEntityTicking(mob.blockPosition())) {
                frozen = false; // it stays where it is: the edge of the loaded area does not tick
            }
            boolean inLevel = com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage.byId.containsKey(mob.getId());
            // `visibleEntityStorage.byId` is NOT used as the liveness test: in this pack a body can
            // be alive and ticking while absent from that lookup, which made the watchdog kill
            // healthy dummies every few seconds (a self-made kill/revive loop). Death is: actually
            // removed, tick-frozen after having ticked, or flung to an insane coordinate (the
            // sentinel teleport used by the boss mods).
            //
            // A bare poisoned `removalReason` is NOT death: killers write that field directly and
            // the body keeps its tick-list slot. `EntityTickList.contains` (the active map) is the
            // structural truth - a body that was deregistered is gone from it, a body that was
            // only marked removed is not.
            boolean inTickList = ticked(level, mob);
            boolean lookupSame = inLevel; // registered in the entity storage by id
            // A sentinel teleport (the boss writes 1e9 / NaN into the position) is NEVER death,
            // REGARDLESS of whether the teleport also deregistered the body OR whether it ever
            // managed to tick. Declaring it dead made the revive loop churn: revive at a sane spot
            // -> boss teleports it to 1e9 (the body lands in an unloaded section, so it leaves BOTH
            // the tick list and the lookup and never ticks) -> reassert sees "not in tick list, not
            // in lookup, never ticked" and calls it dead -> revive again. Production: the generic
            // dummy churned died 285 / revived 350 while the built-in one sat calm, because the
            // built-in only ever SNAPS such a body back and never declares it dead. Snap back to
            // the last sane position and re-register so it resumes ticking; only a body that is
            // genuinely gone AT A SANE POSITION is dead. This covers BOTH the ticked and the
            // never-ticked sentinel cases (a teleport can land before the first tick).
            if (!sanePosition(mob.getX(), mob.getY(), mob.getZ())) {
                if (mob.hasSafePos && sanePosition(mob.safeX, mob.safeY, mob.safeZ)) {
                    mob.restoreSafePosition();
                } else if (rec != null && sanePosition(rec.x, rec.y, rec.z)) {
                    mob.adoptSafePosition(rec.x, rec.y, rec.z);
                    mob.restoreSafePosition();
                } else {
                    net.minecraft.core.BlockPos spawn = level.getSharedSpawnPos();
                    mob.adoptSafePosition(spawn.getX() + 0.5D, spawn.getY() + 1.0D,
                            spawn.getZ() + 0.5D);
                    mob.restoreSafePosition();
                }
                reRegisterBody(level, mob);
                continue;
            }
            // block_duping_v2.md ﾂｧ1/ﾂｧ4: the body is "really gone" only if BOTH the tick list AND
            // the entity lookup no longer know it. A body removed from just one of them is a
            // zombie/half-removed state -> treat it, do not revive.
            boolean structurallyGone = mob.hasTicked && !inTickList && !lookupSame;
            boolean freshAborted = !mob.hasTicked && !inTickList && !lookupSame
                    && now - mob.bornGameTime > 40L;
            // A LIVE body that lost BOTH its tick-list and lookup registration without ever dying
            // (observed as "wasn't found in section ... (moving to <far section>)" - the section
            // bookkeeping desynced from the entity's position) is NOT dead: it is a body we can
            // simply RE-SEAT. Killing it started the churn (revive -> deregister -> "dead" ->
            // revive) that the generic dummy suffered (died 285 / revived 350 while the built-in
            // sat at 26 / 7). Re-seat it in place and keep it; only a body we cannot re-seat is dead.
            if ((structurallyGone || freshAborted) && !DeathRegistry.contains(mob)
                    && reRegisterBody(level, mob)) {
                mob.hasTicked = true; // it is registered again; clear the "never ticked" verdict
                continue;
            }
            // block_duping_v2.md ﾂｧ1: `frozen` (tickCount stalled while still registered) is a
            // TREAT signal, NOT death. Reviving on frozen produced one replacement per tick.
            if (frozen && !structurallyGone && !freshAborted) {
                treatFrozen(mob);
                continue;
            }
            boolean gone = structurallyGone || freshAborted;
            if (!gone) {
                continue;
            }
            // Sentinel teleports were already snapped back above and never reach here, so the
            // "thrown" flag is always false at this point (kept for the diagnostic line).
            boolean thrownAway = false;
            RemovalReason reason = mob.removalReason;
            boolean unloadLike = reason == RemovalReason.UNLOADED_TO_CHUNK
                    || reason == RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == RemovalReason.CHANGED_DIMENSION;
            // We only reach here for a body that is still in LIVE on THIS level and whose saved
            // position's chunk is LOADED (the hasChunkAt() guard above). A genuine unload would
            // have taken the body out of LIVE via our remove() override, or the chunk would not be
            // loaded. So an unload-like reason on such a body is a SPOOF written directly by an
            // attacker (the "Sword of Genocide" uses UNLOADED_TO_CHUNK to dodge the watchdog):
            // treat it as a real removal so the body is revived instead of being silently dropped.
            // Still skip when the chunk is genuinely gone - that is a normal unload.
            // Use the LEDGER position (not the raw getX/Y/Z, which a killer may have rewritten to
            // 1e9): the dummy logically lives where the managed movement advanced it, and that
            // chunk IS loaded (the guard above already checked safeX/Y/Z). A poisoned raw
            // coordinate made hasChunkAt false and let the spoof pass as a real unload.
            if (unloadLike && !level.hasChunkAt(
                    net.minecraft.core.BlockPos.containing(mob.safeX, mob.safeY, mob.safeZ))) {
                continue;
            }
            // --- death confirmed: record it in the isolated ledger, never in the entity ---
            // Remember WHERE THE BODY IS at death: the ledger's own movement step stops while the
            // dead body exists, so without this the revival spawns at a stale, far-behind position.
            if (mob.hasSafePos && sanePosition(mob.safeX, mob.safeY, mob.safeZ)) {
                if (rec != null) {
                    synchronized (rec) {
                        rec.x = mob.safeX;
                        rec.y = mob.safeY;
                        rec.z = mob.safeZ;
                        rec.yRot = mob.safeYRot;
                        rec.xRot = mob.safeXRot;
                    }
                }
            }
            try {
                if (DeathRegistry.contains(mob)) {
                    if (rec != null) {
                        noteLegitDeletion();
                        LEDGER().remove(rec.id);
                    }
                    LIVE().remove(mob);
                    continue;
                }
                if (KillEngine.isErasedType(mob)) {
                    KillEngine.clearErasedType(mob.getClass());
                }
                boolean youngDeath = now - mob.bornGameTime < YOUNG_DEATH;
                com.hmbre.kill.CompleteRemover.remove(level, mob);
                LIVE().remove(mob);
                if (rec == null) {
                    continue;
                }
                synchronized (rec) {
                    if (rec.body == mob) {
                        rec.body = null;
                        tellBodyless(rec, 6);
                    }
                    // Record the death spot the way a killer does (rounded coords of
                    // the dying body). The replacement must be added at a DIFFERENT rounded spot.
                    rec.deathRx = Math.round(mob.getX());
                    rec.deathRy = Math.round(mob.getY());
                    rec.deathRz = Math.round(mob.getZ());
                    rec.level = level;
                    rec.type = (EntityType<GenericSparringMob>) mob.getType();
                    // The recorded LEDGER position is authoritative (managed movement keeps it up
                    // to date). Do not overwrite it with the death position; revive where the
                    // logical dummy currently is.
                    rec.lastKillTime = now;
                    // Supervisor: a normal death revives on the same tick; a body that dies
                    // instantly (machine-gun kill) backs off 5 ticks so a continuous erase war
                    // cannot spawn forever at full rate (HMB_architecture.md ﾂｧ7). A body that has
                    // been recovering repeatedly stays in RECOVERING.
                    rec.backoffTicks = youngDeath ? 5L : 0L;
                    rec.nextSpawnAt = now + rec.backoffTicks;
                    rec.pending = true;
                    rec.lifecycle = STATE_RECOVERING;
                    rec.updateNumber++;
                }
            } catch (Throwable t) {
            }
        }
        if (!anyLive) {
            com.hmbre.agent.BodyGuard.noteHardenedPresence(!LEDGER().isEmpty());
        }
        reviveFromLedger(level, now);
    }

    /**
     * Clears a record's cached {@code body} when that body is no longer a live, registered dummy.
     * The revive gate is {@code rec.body == null}; a stale reference therefore blocked revival
     * forever while the census reported {@code bodies=0} (production: {@code ledger=7 bodies=0
     * pending=0 bodyless=0}), so the dummy never came back. "Dangling" = the body is not in LIVE
     * AND is absent from both the tick list and the visible lookup (the same liveness test used
     * everywhere else). Runs every tick; cheap (one synchronized read per record).
     */
    private static void clearDanglingBodies(ServerLevel level) {
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.level != level) {
                continue;
            }
            GenericSparringMob b;
            synchronized (rec) {
                b = rec.body;
            }
            if (b == null || b.isVisualProxy() || rec.outside) {
                continue;
            }
            if (b.selfDriven() && !registeredExactly(level, b) && reseatSelfDriven(level, b)) {
                continue;
            }
            // A structurally-dead body is not a live dummy, even if its reference is still cached.
            // Clear it now or the revive gate (rec.body == null) never fires and the dummy stays
            // gone forever. This also prunes the stale husks my earlier re-seat logic kept around.
            if (b.structurallyDead()) {
                synchronized (rec) {
                    if (rec.body == b) {
                        rec.body = null;
                        tellBodyless(rec, 7);
                        rec.pending = true;
                        rec.nextSpawnAt = 0L;
                        rec.lifecycle = STATE_RECOVERING;
                        rec.bodylessSinceNanos = System.nanoTime();
                    }
                }
                LIVE().remove(b);
                continue;
            }
            if (LIVE().contains(b) && bodyUsableForRelink(level, b)) {
                continue; // genuinely alive and registered: keep it
            }
            // Not live/registered anywhere: the reference is stale. Clear it and mark this record
            // pending so the normal revive path spawns a real body on this tick.
            boolean registered = false;
            try {
                registered = ticked(level, b)
                        || com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage.byId.get(b.getId()) == b;
            } catch (Throwable ignored) {
            }
            if (registered) {
                continue;
            }
            synchronized (rec) {
                if (rec.body == b) {
                    rec.body = null;
                    tellBodyless(rec, 8);
                    rec.pending = true;
                    rec.nextSpawnAt = 0L;
                    rec.lifecycle = STATE_RECOVERING;
                    rec.bodylessSinceNanos = System.nanoTime();
                }
            }
            LIVE().remove(b);
        }
    }

    /** No new body can be made any more. The last one was given up, but it is put right and goes on. */
    private static boolean takeBack(ServerLevel level, SlotRecord rec, GenericSparringMob last) {
        BodyImage i = last == null ? null : BodyImage.of(last);
        if (i == null || !i.ready() || last.managedEnded && !rec.selfDriven) {
            return false;
        }
        RECONCILED_AWAY().remove(last.getUUID());
        last.managedEnded = false;
        synchronized (rec) {
            linkBody(rec, last);
        }
        last.mend();
        if (last.level() != level) {
            return false;
        }
        goOutside(level, rec, null);
        standOutside(last);
        return true;
    }

    private static void reviveFromLedger(ServerLevel level, long now) {
        if (LEDGER().isEmpty()) {
            return;
        }
        // Periodic hygiene: a record whose body left LIVE without dying here (chunk unload,
        // logout, dimension change - all paths that construct a fresh record on reload) is a
        // stale entry and would pin memory forever.
        if (now - lastLedgerSweep >= LEDGER_SWEEP_PERIOD) {
            lastLedgerSweep = now;
            int before = LEDGER().size();
            // Stale = its body left LIVE without dying here. Duplicate = two records pointing at
            // the SAME body (a corrupted recordId made ensure create a second one): keep the
            // LOWEST managed id (the original logical dummy) - recordId corruption cannot fake
            // body identity, so this rule is safe.
            java.util.IdentityHashMap<GenericSparringMob, Long> minId =
                    new java.util.IdentityHashMap<>();
            for (SlotRecord rec : LEDGER().values()) {
                GenericSparringMob b;
                synchronized (rec) {
                    b = rec.body;
                }
                if (b == null || !LIVE().contains(b)) {
                    continue;
                }
                Long cur = minId.get(b);
                if (cur == null || rec.id < cur) {
                    minId.put(b, rec.id);
                }
            }
            java.util.Iterator<SlotRecord> sit = LEDGER().values().iterator();
            while (sit.hasNext()) {
                SlotRecord rec = sit.next();
                GenericSparringMob b;
                synchronized (rec) {
                    b = rec.body;
                }
                if (b == null) {
                    continue;
                }
                if (!LIVE().contains(b)) {
                    sit.remove();
                    noteLegitDeletion();
                    continue;
                }
                Long keep = minId.get(b);
                if (keep != null && rec.id != keep) {
                    sit.remove();
                    noteLegitDeletion();
                }
            }
            int removed = before - LEDGER().size();
            // block_duping_v2.md ﾂｧ3: per-sweep reconcile of already-happened duplication. For each
            // record, keep its recorded body (or the first live candidate) and discard the rest.
            for (SlotRecord rec : LEDGER().values()) {
                if (rec.level != level) {
                    continue;
                }
                java.util.List<GenericSparringMob> group = censusBodies(level, rec.id);
                if (group.size() <= 1) {
                    continue;
                }
                GenericSparringMob keep;
                synchronized (rec) {
                    keep = rec.body;
                }
                boolean keepAlive = false;
                for (GenericSparringMob g : group) {
                    if (g == keep) {
                        keepAlive = true;
                        break;
                    }
                }
                if (!keepAlive) {
                    keep = group.get(0);
                    synchronized (rec) {
                        rec.body = keep;
                        rec.pending = false;
                        keep.recordId = rec.id;
                    }
                    LIVE().add(keep);
                }
                final GenericSparringMob keptBody = keep;
                reconcileBodies(level, rec, keptBody);
            }
        }
        // block_duping_v5.md ﾂｧ4: a record restored from the slab is NOT pending (grace). Once the
        // grace has elapsed AND the census is CONFIRMED ZERO for it, request a revive exactly once.
        promoteRestoredToPending(level);

        // Dangling rec.body repair. A record can hold a body reference that no longer exists in the
        // world (the body was deregistered by a section desync / attack without going through our
        // death bookkeeping). That reference made the record look "alive": ledgerDiagSummary showed
        // `bodyless=0 bodyNonNull=N` and the revive gate (`rec.body == null`) never fired, so the
        // dummy stayed gone forever even though `bodies=0`. Detect it here - the referenced body is
        // not in LIVE and not registered anywhere - and clear it so the record becomes revivable.
        clearDanglingBodies(level);

        boolean anyRevivable = false;
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.level != level) {
                continue;
            }
            synchronized (rec) {
                if (rec.pending && rec.body == null && rec.type != null && now >= rec.nextSpawnAt
                        && mayReviveAt(level, rec)) {
                    anyRevivable = true;
                }
            }
        }
        if (!anyRevivable) {
            return;
        }
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.level != level) {
                continue;
            }
            EntityType<GenericSparringMob> type;
            boolean underAttack;
            double sx;
            double sy;
            double sz;
            float syRot;
            float sxRot;
            boolean adoptOnly = false;
            GenericSparringMob previous = rec.previous;
            if (!mayReviveAt(level, rec)) {
                continue;
            }
            synchronized (rec) {
                if (!rec.pending || rec.body != null || now < rec.nextSpawnAt || rec.type == null) {
                    continue;
                }
                sx = rec.x;
                sy = rec.y;
                sz = rec.z;
                // block_duping_v5.md ﾂｧ2 (single-flight + rate limit + CONFIRMED-ZERO census gate).
                // Independent of the death heuristics: an existing body is ALWAYS re-linked here.
                long nowNanos = System.nanoTime();
                Census[] gateCensus = new Census[1];
                if (!mayRevive(level, rec, nowNanos, gateCensus)) {
                    // mayRevive already re-linked an existing body (rec.body set) or refused.
                    if (rec.body != null) {
                        adoptOnly = true;
                        sx = rec.x;
                        sy = rec.y;
                        sz = rec.z;
                        type = rec.type;
                        underAttack = false;
                        syRot = rec.yRot;
                        sxRot = rec.xRot;
                    } else {
                        continue;
                    }
                } else {
                    rec.spawnLeaseUntilNanos = nowNanos
                            + (rec.selfDriven ? SELF_DRIVEN_REVIVE_NANOS : 2_000_000_000L);
                    rec.lastReviveNanos = nowNanos;
                    GenericSparringMob existing = findBodyForRecord(level, rec, sx, sy, sz, 24.0D);
                    if (existing != null) {
                        existing.recordId = rec.id;
                        rec.body = existing;
                        rec.assignedUuid = existing.getUUID();
                        rec.pending = false;
                        rec.retryCount = 0;
                        rec.lifecycle = STATE_RUNNING;
                        rec.updateNumber++;
                        adoptOnly = true;
                    } else {
                        // Claim the record BEFORE spawning: no second body is created for it.
                        rec.pending = false;
                    }
                    type = rec.type;
                    underAttack = rec.lastKillTime > 0L && now - rec.lastKillTime < PRESSURE_TICKS;
                    syRot = rec.yRot;
                    sxRot = rec.xRot;
                }
            }
            if (adoptOnly) {
                // Reconcile: exactly one body per managed identity. Keep the adopted body, drop
                // any other body carrying the same managed UUID (census-based, whole level).
                GenericSparringMob kept;
                synchronized (rec) {
                    kept = rec.body;
                }
                reconcileBodies(level, rec, kept);
                purgeUnownedNear(level, rec, kept, 4.0D);
                continue;
            }
            if (isOrigin(sx, sy, sz)) {
                // The record never observed a real position (should not happen for a placed body).
                // Fall back to the world spawn instead of the meaningless construction origin.
                net.minecraft.core.BlockPos sp = level.getSharedSpawnPos();
                sx = sp.getX() + 0.5D;
                sy = sp.getY() + 1.0D;
                sz = sp.getZ() + 0.5D;
            }
            if (rec.selfDriven && !rec.outside && previous != null) {
                noteLoss(level, rec);
            }
            GenericSparringMob fresh;
            try {
                // Let the constructor adopt this record directly (no throw-away record, and the
                // replacement is registered against the SAME logical dummy from the first line).
                INHERIT_RECORD.set(rec.id);
                Kinds.mend(type);
                fresh = type.create(level);
            } catch (Throwable t) {
                fresh = null;
            } finally {
                INHERIT_RECORD.remove();
            }
            if (fresh == null && rec.selfDriven && takeBack(level, rec, previous)) {
                continue;
            }
            if (fresh == null) {
                synchronized (rec) {
                    rec.pending = true;
                    rec.nextSpawnAt = now + 20L;
                }
                continue;
            }
            // A killer may record a kill signature = (class, round(x), round(y), round(z))
            // at the death spot and, for all other mods, refuses a same-class entity added within
            // 2 s at the SAME rounded coordinates (and then puts that UUID in its kill set). HMB
            // revives at the exact death spot, so every revival was refused. Spawn the body a few
            // blocks away (rounded coords differ, so the signature can never match) and write it
            // back to the ledger position immediately afterwards; the position is authoritative.
            long offsetGen;
            synchronized (rec) {
                offsetGen = rec.generation;
            }
            double safeX = sx;
            double safeZ = sz;
            try {
                double ang = offsetGen * 2.399963229728653D; // golden angle: a new spot each gen
                safeX = sx + Math.cos(ang) * 6.0D;
                safeZ = sz + Math.sin(ang) * 6.0D;
                // Guarantee the rounded coordinates differ from the death signature, otherwise
                // the killer's signature check refuses the add no matter how the angle landed.
                long spawnRx = Math.round(safeX);
                long spawnRz = Math.round(safeZ);
                long deathRx;
                long deathRz;
                synchronized (rec) {
                    deathRx = rec.deathRx;
                    deathRz = rec.deathRz;
                    if (spawnRx == deathRx && spawnRz == deathRz) {
                        safeX += 3.0D; // deterministic bump; round(3 blocks away) always differs
                        spawnRx = Math.round(safeX);
                    }
                    rec.spawnRx = spawnRx;
                    rec.spawnRy = Math.round(sy);
                    rec.spawnRz = spawnRz;
                }
            } catch (Throwable ignored) {
            }
            double safeY = sy;
            if (fresh.selfDriven()) {
                // The replacement appears exactly where the body was. Upwards, inside the same loaded
                // chunk, only once it was turned away there: some mods keep a note of the place.
                safeX = sx;
                safeZ = sz;
                boolean refused;
                synchronized (rec) {
                    refused = rec.retryCount > 0;
                }
                if (refused) {
                    safeY = sy + 3.0D;
                }
            }
            com.hmbre.agent.BodyGuard.pushPosBypass();
            try {
                fresh.moveTo(safeX, safeY, safeZ, syRot, sxRot);
            } finally {
                com.hmbre.agent.BodyGuard.popPosBypass();
            }
            fresh.adoptSafePosition(sx, sy, sz);
            fresh.setYRot(syRot);
            fresh.setXRot(sxRot);
            // Despawn immunity for the revived body (see the constructor). NOT disk persistence:
            // shouldBeSaved()=false keeps them out of the world save.
            fresh.setPersistenceRequired();
            fresh.restoreMaxHealth();
            fresh.setHealth(fresh.baseMaxHealth());
            // Managed identity: assign a UUID derived from the record id and a GLOBALLY-MONOTONIC
            // generation BEFORE the body is registered. It is unique in the world and never equals
            // the body it replaces. CRITICAL: the generation must come from a global counter, NOT
            // from rec.generation, because rec.generation is reset to 0 whenever the record is
            // re-created (restoreLedger after enforceCaps, a full ledger wipe, a restart). With a
            // per-record counter the revived body was handed the SAME UUID every time
            // ("...-0001" forever), the client accumulated stale copies with that UUID and logged
            // 6000+ "Duplicate entity UUID" per run, and the level's own add path then refused /
            // ghosted the collision - the "revive that never sticks" loop.
            try {
                java.util.UUID assigned;
                synchronized (rec) {
                    long gen = GLOBAL_GEN().incrementAndGet();
                    assigned = managedUuid(rec.id, gen);
                    int guard = 0;
                    while (uuidInUse(level, assigned, fresh) && guard++ < 4096) {
                        assigned = managedUuid(rec.id, GLOBAL_GEN().incrementAndGet());
                    }
                    rec.generation = gen;
                    rec.assignedUuid = assigned;
                }
                fresh.setUUID(assigned);
                com.hmbre.defense.HostileLists.lost(level.getServer(), rec, assigned);
            } catch (Throwable t) {
            }
            if (fresh.selfDriven()) {
                try {
                    fresh.restoreLedgerState(rec.state, previous);
                } catch (Throwable t) {
                }
            }
            // v9 ﾂｧ2.1: the revived body gets a new entity id 窶・keep the protected-id set in sync.
            try {
                com.hmbre.agent.guard.Prot.registerBody(fresh, fresh.getId());
            } catch (Throwable ignored) {
            }
            try {
                com.hmbre.util.ProtectedIds.add(fresh.getUUID());
            } catch (Throwable ignored) {
            }
            if (rec.outside) {
                synchronized (rec) {
                    linkBody(rec, fresh);
                    rec.retryCount = 0;
                    rec.updateNumber++;
                }
                standOutside(fresh);
                continue;
            }
            boolean added;
            boolean viaBypass = false;
            try {
                // Never add a UUID the level already tracks ("Entity is already tracked!" crash).
                if (knowsUuid(level, fresh)) {
                    forgetRegistration(level, fresh);
                }
                final net.minecraft.server.level.ServerLevel addLevel = level;
                final GenericSparringMob addBody = fresh;
                boolean direct = closedDoor && addBody.selfDriven();
                added = direct ? seatDirectly(addLevel, addBody) : addLevel.addFreshEntity(addBody);
                if (!added && !direct) {
                    // Supervisor fallback: a boss can cancel EntityJoinLevelEvent, making
                    // addFreshEntity refuse. Forge's addNewEntityWithoutEvent bypasses that event
                    // (the agent's allowEntityAdd guard still protects other erased types).
                    viaBypass = true;
                    added = tryAddWithoutEvent(addLevel, addBody);
                }
            } catch (Throwable t) {
                added = false;
            }
            // block_duping_v5.md ﾂｧ2-竭/竭｡: VERIFY registration. `addFreshEntity` returning true is
            // not proof: a bypass add can put the body in the tick list without the EntityLookup,
            // i.e. a half-registered ghost that census could not see (the duplication source).
            // Accept the body ONLY if it is genuinely in lookup OR tick-list; otherwise discard it
            // and back off, so a broken registration never becomes a permanent extra dummy.
            boolean inLookupAfter = false;
            boolean inTickAfter = false;
            try {
                inLookupAfter = level.getEntity(fresh.getUUID()) == fresh;
            } catch (Throwable ignored) {
            }
            try {
                inTickAfter = ticked(level, fresh);
            } catch (Throwable ignored) {
            }
            // A mod may hide bodies it considers dead from getEntity/getAllEntities (its
            // getFilteredById/safeGetAllEntities hooks), so the pure lookups above can read false
            // for a perfectly registered body. Fall back to the RAW PESM storages which it does
            // not filter: knownUuids + visibleEntityStorage.byId/byUuid + section storage.
            if (!inLookupAfter && added) {
                inLookupAfter = rawRegistered(level, fresh);
            }
            boolean accepted = added && (inLookupAfter || inTickAfter);
            if (!accepted) {
                // Never let a half-registered ghost linger: structural remove + blacklist.
                RECONCILED_AWAY().add(fresh.getUUID());
                try {
                    com.hmbre.kill.CompleteRemover.remove(level, fresh);
                } catch (Throwable ignored) {
                }
                LIVE().remove(fresh);
                added = false;
            }
            if (!added && fresh.selfDriven() && !closedDoor) {
                struckAtDoor(rec, fresh, now, "was not let into the level");
                rec.previous = previous;
                continue;
            }
            if (!added) {
                int retry;
                int state;
                long backoff;
                synchronized (rec) {
                    if (rec.body == fresh) {
                        rec.body = null;
                        tellBodyless(rec, 9);
                    }
                    rec.retryCount++;
                    retry = rec.retryCount;
                    // Supervisor: staged recovery (0 -> 5 -> 20 -> 60 ticks) with a hard cap so a
                    // permanently-unrecoverable dummy enters FAILED instead of retrying forever
        // (HMB_architecture.md section 7: "do not repeat recovery failure without bound").
                    if (retry <= 1) {
                        backoff = 0L;
                        state = STATE_RECOVERING;
                    } else if (retry == 2) {
                        backoff = 5L;
                        state = STATE_RECOVERING;
                    } else if (retry == 3) {
                        backoff = 20L;
                        state = STATE_RECOVERING;
                    } else {
                        backoff = 60L;
                        state = STATE_FAILED;
                    }
                    rec.lifecycle = state;
                    rec.pending = state != STATE_FAILED;
                    rec.nextSpawnAt = now + backoff;
                }
                rec.previous = previous;
                LIVE().remove(fresh);
                continue;
            }
            synchronized (rec) {
                linkBody(rec, fresh);
                rec.retryCount = 0;
                rec.updateNumber++;
            }
            if (fresh.selfDriven()) {
                LIVE().add(fresh);
                if (safeY != sy) {
                    fresh.restoreSafePosition();
                    fresh.setOldPosAndRot();
                }
            }
            // block_duping_v5.md ﾂｧ5 (final safety valve): if the union now reports 2+ bodies for
            // this record, keep rec.body and discard the rest (regardless of any identity logic).
            reconcileBodies(level, rec, fresh);
        }
    }
    /**
     * Finds a live dummy body of the record's type near the record position that is NOT owned by any
     * ledger record. Used to RE-LINK the original body after the ledger was wiped and restored
     * instead of spawning a duplicate (another mod may clear the ledger every tick).
     */
    /** block_duping_v2.md ﾂｧ3: bodies we removed as duplicates - never re-link/treat them again. */
    private static final long RECONCILED_AWAY_AT = Roll.lay();

    private static Roll<java.util.UUID> RECONCILED_AWAY() {
        return new Roll<>(RECONCILED_AWAY_AT);
    }

    private static boolean isBlacklisted(GenericSparringMob m) {
        return m != null && RECONCILED_AWAY().contains(m.getUUID());
    }

    /**
     * block_duping_v2.md ﾂｧ1: a body whose tickCount stalled while it is still registered is NOT
     * dead - it needs treatment. Clear the removal poison, drop NoAI (a killer may set noAi=true), and
     * push its tickCount/position forward so vanilla keeps it. Never spawns anything.
     */
    private static void treatFrozen(GenericSparringMob mob) {
        try {
            if (mob.removalReason != null && !mob.actuallyGoneFromWorld()) {
                mob.removalReason = null;
            }
            if (mob.isNoAi()) {
                mob.setNoAi(false);
            }
            if (mob.noPhysics) {
                mob.noPhysics = false;
            }
            mob.deathTime = 0;
            mob.hurtTime = 0;
            if (mob.dead) {
                mob.dead = false;
            }
            if (!mob.selfDriven()) {
                mob.setNoGravity(false);
            }
            // Re-seat it in the tick list so vanilla resumes ticking it.
            try {
                if (mob.level() instanceof ServerLevel sl) {
                    if (!ticked(sl, mob)) {
                        sl.entityTickList.add(mob);
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Re-seat a body we just snapped back from a sentinel teleport into the level's structures.
     * The sentinel teleport moved the body to an unloaded section, which removed it from BOTH the
     * tick list and the visible lookup; without re-registration it would sit un-ticking and the
     * reassert watchdog would (correctly, structurally) call it dead on the next pass - the churn.
     * This mirrors what the vanilla add path does, WITHOUT an AddEntity event (a boss cannot veto
     * it). Idempotent and cheap: it no-ops when the body is already registered.
     */
    private static boolean reRegisterBody(ServerLevel level, GenericSparringMob mob) {
        if (level == null || mob == null || mob.level() != level) {
            return false;
        }
        // Never re-seat a genuinely dead body. isDeadOrDying() is structural truth (it only reports
        // dead when removalReason is set AND the body left every live structure), so a killer's
        // direct removalReason write alone cannot fool this check. Without this gate we were
        // re-inserting dead husks into LIVE forever, which is exactly the 200+ body ghost farm and
        // "client re-added verify body" flood seen in production.
        if (mob.isVisualProxy() || mob.structurallyDead()) {
            return false;
        }
        boolean ok = false;
        try {
            // Clear a poisoned removal flag so vanilla considers the body alive again.
            if (mob.removalReason != null && !mob.actuallyGoneFromWorld()) {
                mob.removalReason = null;
            }
            // Re-seat the position from the last sane spot first: the section desync that dropped
            // the registration was caused by a poisoned/sentinel position.
            if (!sanePosition(mob.getX(), mob.getY(), mob.getZ())) {
                if (mob.hasSafePos && sanePosition(mob.safeX, mob.safeY, mob.safeZ)) {
                    mob.restoreSafePosition();
                } else if (sanePosition(recSafeX(mob), recSafeY(mob), recSafeZ(mob))) {
                    mob.adoptSafePosition(recSafeX(mob), recSafeY(mob), recSafeZ(mob));
                    mob.restoreSafePosition();
                }
            }
            // Tick list: the body must tick again for the "never ticked" check to clear.
            if (!ticked(level, mob)) {
                level.entityTickList.add(mob);
                if (ticked(level, mob)) {
                    ok = true;
                }
            } else {
                ok = true;
            }
            // The spatial lookup + known-UUID set: re-insert under the body's CURRENT id.
            var mgr = com.hmbre.util.LevelAccess.entities(level);
            boolean inLookup = false;
            try {
                inLookup = mgr.visibleEntityStorage.byId.get(mob.getId()) == mob;
            } catch (Throwable ignored) {
            }
            if (!inLookup) {
                try {
                    mgr.visibleEntityStorage.byId.put(mob.getId(), mob);
                    mgr.visibleEntityStorage.byUuid.put(mob.getUUID(), mob);
                    inLookup = mgr.visibleEntityStorage.byId.get(mob.getId()) == mob;
                } catch (Throwable ignored) {
                }
            }
            try {
                mgr.knownUuids.add(mob.getUUID());
            } catch (Throwable ignored) {
            }
            // Re-insert into the section at its (now sane) position, so PESM tracking sees it.
            try {
                net.minecraft.core.SectionPos sp = net.minecraft.core.SectionPos.of(mob);
                var section = mgr.sectionStorage.getOrCreateSection(sp.asLong());
                if (section != null) {
                    addToSection(section, mob);
                }
            } catch (Throwable ignored) {
            }
            // Consider the body re-seated when it is back in the tick list OR the lookup.
            return ok || inLookup;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Ledger position of the record that owns this body, or NaN when there is none. */
    private static double recSafeX(GenericSparringMob mob) {
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        return rec != null ? rec.x : Double.NaN;
    }

    private static double recSafeY(GenericSparringMob mob) {
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        return rec != null ? rec.y : Double.NaN;
    }

    private static double recSafeZ(GenericSparringMob mob) {
        SlotRecord rec = mob.recordId > 0L ? LEDGER().get(mob.recordId) : null;
        return rec != null ? rec.z : Double.NaN;
    }

    @SuppressWarnings("unchecked")
    private static void addToSection(Object section, GenericSparringMob mob) {
        try {
            java.lang.reflect.Method add = null;
            for (java.lang.reflect.Method m : section.getClass().getMethods()) {
                if (m.getName().equals("add") && m.getParameterCount() == 1) {
                    add = m;
                    break;
                }
            }
            if (add != null) {
                add.invoke(section, mob);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * block_duping_v2.md ﾂｧ2: unconditional gate in front of every revive. Independent of the death
     * heuristics: single-flight lease + minimum interval + a whole-level census that re-links an
     * existing body instead of spawning.
     */
    /** A self-driven body is missed at once; its bodies are told apart exactly, so none piles up. */
    private static final long SELF_DRIVEN_REVIVE_NANOS = 200_000_000L;
    private static final long MIN_REVIVE_INTERVAL_NANOS = 2_000_000_000L; // 2 s per record

    /**
     * block_duping_v5.md ﾂｧ2/ﾂｧ5: gate in front of every spawn. Returns true ONLY when the census is
     * COMPLETE and CONFIRMED ZERO for this record. Any live/re-linked body, any UNKNOWN census
     * (scan exception) and any active single-flight/rate-limit lease refuses the spawn.
     */
    private static boolean mayRevive(ServerLevel level, SlotRecord rec, long nowNanos,
                                     Census[] outCensus) {
        Census c = census(level, rec.id);
        if (outCensus != null && outCensus.length > 0) {
            outCensus[0] = c;
        }
        if (nowNanos < rec.spawnLeaseUntilNanos) {
            return false; // single-flight
        }
        if (rec.lastReviveNanos != 0L && nowNanos - rec.lastReviveNanos
                < (rec.selfDriven ? SELF_DRIVEN_REVIVE_NANOS : MIN_REVIVE_INTERVAL_NANOS)) {
            return false; // rate limit: at most one revive per record per 2 s
        }
        // ﾂｧ5 hard cap: if the union already holds bodies for this record, adopt instead of spawn.
        if (rec.selfDriven) {
            // its bodies are told apart exactly: one that is in the level goes on, a husk that is
            // still lying about somewhere is no reason to wait
            for (GenericSparringMob m : c.bodies) {
                if (m.recordId == rec.id && !m.managedEnded && !isBlacklisted(m) && registeredExactly(level, m)
                        && !isOwnedByAnyRecord(m, rec)) {
                    linkBody(rec, m);
                    rec.retryCount = 0;
                    LIVE().add(m);
                    return false;
                }
            }
            return true;
        }
        for (GenericSparringMob m : c.bodies) {
            if (isBlacklisted(m)) {
                continue;
            }
            if (bodyUsableForRelink(level, m) && !isOwnedByAnyRecord(m, rec)) {
                linkBody(rec, m);
                rec.retryCount = 0;
                LIVE().add(m);
                return false; // body found: never spawn
            }
        }
        // ﾂｧ2-竭｢: "0 bodies" is only meaningful when every source was scanned successfully.
        return c.confirmedZero();
    }

    /**
     * Finds the still-alive body that BELONGS to this record, checked in order of reliability:
     * <ol>
     *   <li>the slab's body reference (a plain {@code Object[]} that survives wipe attacks) whose
     *       managed UUID decodes to this record id;</li>
     *   <li>any body near the record whose MANAGED UUID decodes to this record id (the UUID is
     *       derived from the managed id, so a corrupted {@code recordId} field cannot fool it);</li>
     *   <li>any unowned body of the same type near the record (churn leftovers).</li>
     * </ol>
     * The UUID identity check is what prevents "one new body per tick": an existing body of the
     * same logical dummy is always found before a spawn is attempted.
     */
    /**
     * Whether a body may be re-linked to its record.
     *
     * <p>{@code isRemoved()} is NOT trusted: killers write the {@code removalReason} FIELD directly
     * (by another mod), so a perfectly alive, still-registered body reports removed. Excluding those was
     * why {@code relinked} never succeeded and the revive loop spawned one body per tick. A body is
     * only unusable when it is genuinely gone from the level's structures (then the normal
     * markDead/revive path owns the transition).
     */
    private static boolean bodyUsableForRelink(ServerLevel level, GenericSparringMob m) {
        if (m == null || m.isVisualProxy() || m.level() != level) {
            return false;
        }
        // A body flung to a sentinel (1e9 / NaN) is NOT usable for relink even though it is still
        // registered: re-adopting it put the record back on the same poisoned body, which the
        // boss then re-teleported and re-killed - the observed "revive never sticks" churn. Snap
        // it back if we have a sane position; otherwise refuse it so a HEALTHY body is spawned.
        if (!sanePosition(m.getX(), m.getY(), m.getZ())) {
            if (m.hasSafePos) {
                m.restoreSafePosition();
            } else {
                return false;
            }
        }
        if (!m.isRemoved()) {
            return true;
        }
        try {
            if (ticked(level, m)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (com.hmbre.util.LevelAccess.entities(level).visibleEntityStorage.byId.containsKey(m.getId())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * block_duping.md ﾂｧ2 census: scans the WHOLE level (not just the entities near one point) for
     * bodies whose managed UUID decodes to {@code rec.id}. Entity storage lookups miss bodies in
     * some states, so {@code getAllEntities()} is used. Returns the bodies found, best first
     * (registered/ticking before zombie).
     */
    /**
     * block_duping_v5.md ﾂｧ2-竭｢: result of a census. {@code complete=true} means EVERY source was
     * scanned without a single exception, so an empty list is a CONFIRMED zero. If any source
     * threw, the answer is UNKNOWN and no revive may run (an exception mid-scan looked like "0
     * bodies" and spawned a duplicate every tick).
     */
    private static final class Census {
        final java.util.List<GenericSparringMob> bodies = new java.util.ArrayList<>(2);
        final java.util.Set<GenericSparringMob> seen =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean complete = true;
        /** Level this census was taken in (for the zombie/fossil test). */
        ServerLevel level;

        boolean confirmedZero() {
            if (!complete) {
                return false;
            }
            // v9 §2.2 side effect: when a kill is "faked" by the guarded collections, the body can
            // remain in the raw section storage as a CORPSE (removalReason set, gone from BOTH the
            // tick list and the visible lookup). Such a fossil is NOT a live body: counting it as
            // "a body exists" made CONFIRMED_ZERO unreachable and permanently blocked revival.
            for (GenericSparringMob m : bodies) {
                if (!isFossil(m)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * A body that cannot be a live dummy: absent from BOTH the tick list and the visible lookup.
     * The removalReason is NOT required to be set: a ghost resurrected by the census via LIVE or
     * the raw section storage while it is in neither live structure blocks CONFIRMED_ZERO forever
     * (production: {@code bodyless=4 pending=0} and the dummy never came back). Being unregistered
     * from both live structures is what makes it a fossil - the reason field is irrelevant.
     */
    private static boolean isFossil(GenericSparringMob m) {
        if (m == null) {
            return false;
        }
        ServerLevel sl = (m.level() instanceof ServerLevel s) ? s : null;
        if (sl == null) {
            return false;
        }
        try {
            if (ticked(sl, m)) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (com.hmbre.util.LevelAccess.entities(sl).visibleEntityStorage.byId.containsKey(m.getId())) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static java.util.List<GenericSparringMob> censusBodies(ServerLevel level, long recordId) {
        java.util.List<GenericSparringMob> out = census(level, recordId).bodies;
        out.sort((a, b) -> Boolean.compare(b.isZombieBody(), a.isZombieBody()));
        return out;
    }

    /**
     * Union of every place a body can hide: the spatial entity storage, the tick list (active +
     * passive, read directly so a concurrent-iteration exception cannot truncate the scan), and the
     * mod's own LIVE set. Any exception marks the whole result UNKNOWN.
     */
    private static Census census(ServerLevel level, long recordId) {
        Census c = new Census();
        SlotRecord rec = recordId > 0L ? LEDGER().get(recordId) : null;
        if (level == null) {
            // Cannot verify anything: UNKNOWN (never "confirmed zero").
            c.complete = false;
            return c;
        }

        // 1) Spatial entity storage (what getAllEntities/getEntitiesOfClass use).
        try {
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                addCensus(c, e, recordId, rec);
            }
        } catch (Throwable t) {
            c.complete = false;
        }
        // 2) Tick list. Read the two maps directly with iteration; never use forEach (it throws
        // "Only one concurrent iteration supported" if the server is mid-tick, truncating the scan).
        try {
            addTickListMap(c, level.entityTickList.active, recordId, rec);
        } catch (Throwable t) {
            c.complete = false;
        }
        try {
            addTickListMap(c, level.entityTickList.passive, recordId, rec);
        } catch (Throwable t) {
            c.complete = false;
        }
        // 3) The mod's own LIVE body set.
        try {
            for (GenericSparringMob m : LIVE()) {
                if (m.level() == level) {
                    addCensus(c, m, recordId, rec);
                }
            }
        } catch (Throwable t) {
            c.complete = false;
        }
        // 4) RAW PESM section storage. A mod may rewrite getAllEntities / EntityLookup (getFilteredById,
        // safeGetAllEntities) to hide entities it considers dead, which made our census report
        // "0 bodies" while the body was still alive and registered. EntitySection.storage (a
        // ClassInstanceMultiMap) is NOT one of the methods hooked there, so this raw scan sees them.
        try {
            addRawSectionStorage(c, level, recordId, rec);
        } catch (Throwable t) {
            c.complete = false;
        }
        return c;
    }

    private static void addRawSectionStorage(Census c, ServerLevel level, long recordId,
                                             SlotRecord rec) {
        net.minecraft.world.level.entity.PersistentEntitySectionManager mgr = com.hmbre.util.LevelAccess.entities(level);
        if (mgr == null || mgr.sectionStorage == null || mgr.sectionStorage.sections == null) {
            return;
        }
        for (Object o : mgr.sectionStorage.sections.values()) {
            if (!(o instanceof net.minecraft.world.level.entity.EntitySection<?> section)) {
                continue;
            }
            try {
                if (SECTION_STORAGE_FIELD == null) {
                    return;
                }
                Object storage = SECTION_STORAGE_FIELD.get(section);
                if (!(storage instanceof net.minecraft.util.ClassInstanceMultiMap<?> mmp)) {
                    continue;
                }
                for (Object e : mmp.getAllInstances()) {
                    addCensus(c, e, recordId, rec);
                }
            } catch (Throwable ignored) {
                // A single malformed section must not abort the whole scan.
            }
        }
    }

    private static final java.lang.reflect.Field SECTION_STORAGE_FIELD = sectionStorageField();

    private static java.lang.reflect.Field sectionStorageField() {
        try {
            java.lang.reflect.Field f = net.minecraft.world.level.entity.EntitySection.class
                    .getDeclaredField("storage");
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            try {
                java.lang.reflect.Field f = net.minecraft.world.level.entity.EntitySection.class
                        .getDeclaredField("f_157642_");
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static void addTickListMap(Census c,
                                       it.unimi.dsi.fastutil.ints.Int2ObjectMap<
                                               net.minecraft.world.entity.Entity> map,
                                       long recordId, SlotRecord rec) {
        if (map == null) {
            return;
        }
        for (net.minecraft.world.entity.Entity e : map.values()) {
            addCensus(c, e, recordId, rec);
        }
    }

    private static void addCensus(Census c, Object e, long recordId, SlotRecord rec) {
        if (e instanceof GenericSparringMob m && !m.isVisualProxy()
                && belongsToRecord(m, recordId, rec) && c.seen.add(m)) {
            c.bodies.add(m);
        }
    }

    /**
     * block_duping_v3.md ﾂｧ1: decide whether a body belongs to a record WITHOUT trusting the
     * Managed-UUID marker. Priority order (an early match wins):
     * <ol>
     *   <li>reference identity with {@code rec.body};</li>
     *   <li>the UUID recorded on the record when the body was linked ({@code rec.bodyUuid}) - this
     *       covers the player-spawned ORIGINAL body carrying a random UUID;</li>
     *   <li>the body's {@code recordId} field (corruptible, so it is only third);</li>
     *   <li>the recorded entity id ({@code rec.bodyEntityId});</li>
     *   <li>the Managed UUID decodes to this record id.</li>
     * </ol>
     */
    /** Finds a live body in this level by UUID via the level's entity lookup (any loader-safe path). */
    private static GenericSparringMob findBodyByUuid(ServerLevel level, java.util.UUID uuid) {
        if (uuid == null) {
            return null;
        }
        try {
            net.minecraft.world.entity.Entity e = level.getEntity(uuid);
            if (e instanceof GenericSparringMob m && bodyUsableForRelink(level, m)) {
                return m;
            }
        } catch (Throwable ignored) {
        }
        try {
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                if (e instanceof GenericSparringMob m && uuid.equals(m.getUUID())
                        && bodyUsableForRelink(level, m)) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean belongsToRecord(GenericSparringMob m, long recordId, SlotRecord rec) {
        if (isBlacklisted(m)) {
            return false;
        }
        if (rec != null) {
            boolean sameRef;
            java.util.UUID recUuid;
            int recEid;
            synchronized (rec) {
                sameRef = rec.body == m;
                recUuid = rec.bodyUuid;
                recEid = rec.bodyEntityId;
            }
            if (sameRef) {
                return true;
            }
            if (recUuid != null && recUuid.equals(m.getUUID())) {
                return true;
            }
            if (recEid >= 0 && recEid == m.getId()) {
                return true;
            }
        }
        if (recordId > 0L && m.recordId == recordId) {
            return true;
        }
        return managedIdOf(m.getUUID()) == recordId;
    }

    /** Records the identity of the body just linked to this record (block_duping_v3.md ﾂｧ1). */
    private static void linkBody(SlotRecord rec, GenericSparringMob body) {
        if (rec.body != body) {
            tellBodyless(rec, 11);
        }
        rec.body = body;
        rec.bodyUuid = body == null ? null : body.getUUID();
        rec.bodyEntityId = body == null ? -1 : body.getId();
        rec.assignedUuid = body == null ? null : body.getUUID();
        rec.pending = false;
        rec.lifecycle = STATE_RUNNING;
        rec.bodylessSinceNanos = 0L;
        if (body != null) {
            body.recordId = rec.id;
            if (body.selfDriven()) {
                rec.selfDriven = true;
                rec.previous = body;
                if (rec.nonce == 0L) {
                    rec.nonce = body.recordNonce != 0L ? body.recordNonce
                            : java.util.concurrent.ThreadLocalRandom.current().nextLong() | 1L;
                }
                body.recordNonce = rec.nonce;
            }
        }
    }

    /**
     * block_duping.md ﾂｧ2 reconcile: if more than one body exists for a record, keep the healthiest
     * one (registered, not a zombie, ticking) and discard the rest structurally.
     */
    private static void reconcileBodies(ServerLevel level, SlotRecord rec, GenericSparringMob keep) {
        for (GenericSparringMob m : censusBodies(level, rec.id)) {
            if (m == keep) {
                continue;
            }
            // Blacklist BEFORE removing so healZombie/selfHealBodies never re-link this body.
            RECONCILED_AWAY().add(m.getUUID());
            com.hmbre.kill.CompleteRemover.remove(level, m);
            LIVE().remove(m);
        }
    }

    /** Grace before a restored record may request a revive (nanos). */
    private static final long RESTORE_GRACE_NANOS = 750_000_000L;

    /**
     * block_duping_v5.md ﾂｧ4: restored records stay non-pending for a grace period, then request a
     * revive ONLY if the census is COMPLETE and CONFIRMED ZERO. This removes the "restore 竊・pending
     * 竊・spawn" race where the entity lookup had not caught up yet.
     */
    private static void promoteRestoredToPending(ServerLevel level) {
        long nowNanos = System.nanoTime();
        for (SlotRecord rec : LEDGER().values()) {
            if (rec.level != level) {
                continue;
            }
            long since;
            long restoredAt;
            if (!mayReviveAt(level, rec)) {
                continue; // its chunk (and the saved body in it) is not loaded
            }
            synchronized (rec) {
                if (rec.pending || rec.body != null) {
                    continue;
                }
                // "Bodyless since" anchor: a record with no body and no pending must NOT stay
                // frozen forever (the production "全く復活できない": pending=false/body=null was
                // never re-armed once the healed body vanished again). Anchor on the restore time
                // if present, otherwise on the first time we observed it bodyless.
                if (rec.bodylessSinceNanos == 0L) {
                    rec.bodylessSinceNanos = rec.restoredAtNanos != 0L
                            ? rec.restoredAtNanos : nowNanos;
                }
                since = rec.bodylessSinceNanos;
                restoredAt = rec.restoredAtNanos;
            }
            // Grace applies to a freshly restored record; a long-standing bodyless record uses the
            // same short grace so it cannot hang, but is not revived while a body still exists.
            if (nowNanos - since < RESTORE_GRACE_NANOS) {
                continue; // still inside the grace window
            }
            Census c = census(level, rec.id);
            if (!c.confirmedZero()) {
                // A body exists (or the scan is UNKNOWN): re-link / keep waiting, never revive.
                boolean anyUsable = false;
                for (GenericSparringMob m : c.bodies) {
                    if (!isBlacklisted(m) && bodyUsableForRelink(level, m)) {
                        anyUsable = true;
                        if (!isOwnedByAnyRecord(m, rec)) {
                            linkBody(rec, m);
                            LIVE().add(m);
                        }
                        break;
                    }
                }
                if (!anyUsable && !c.bodies.isEmpty() && c.complete && rec.body == null) {
                    // Fossil field (production log 16:19:15-18): the census only finds
                    // GHOST bodies - removed from the tick list AND the lookup AND LIVE, seen
                    // solely through the raw section storage or a stale record reference. They
                    // can never be re-linked, so waiting forever (extending the grace) left the
                    // record pending=false/body=null FOREVER - the dummy did not come back.
                    // Feed every fossil to the LIVE watchdog instead: reassert classifies a
                    // structurally-gone body, does the removal bookkeeping and marks the record
                    // pending, so the normal revive loop can run.
                    for (GenericSparringMob m : c.bodies) {
                        LIVE().add(m);
                    }
                    continue;
                }
                synchronized (rec) {
                    if (rec.body == null) {
                        rec.bodylessSinceNanos = nowNanos; // extend grace while UNKNOWN
                    }
                }
                continue;
            }
            synchronized (rec) {
                if (rec.body == null && !rec.pending) {
                    rec.pending = true;
                    rec.nextSpawnAt = 0L;
                    rec.lifecycle = STATE_RECOVERING;
                }
                rec.restoredAtNanos = 0L;
            }
        }
    }

    private static GenericSparringMob findBodyForRecord(ServerLevel level, SlotRecord rec,
                                                    double x, double y, double z, double radius) {
        // 1) Slab reference.
        try {
            int count = Math.min(com.hmbre.agent.VerifySlab.count(),
                    com.hmbre.agent.VerifySlab.CAPACITY);
            for (int i = 0; i < count; i++) {
                Object o = com.hmbre.agent.VerifySlab.body(i);
                if (o instanceof GenericSparringMob m && bodyUsableForRelink(level, m)
                        && belongsToRecord(m, rec.id, rec) && !isOwnedByAnyRecord(m)) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) Identity match near the record (UUID-independent: covers the random-UUID original).
        try {
            double r2 = radius * radius;
            for (GenericSparringMob m : level.getEntitiesOfClass(GenericSparringMob.class,
                    new net.minecraft.world.phys.AABB(x - radius, y - radius, z - radius,
                            x + radius, y + radius, z + radius))) {
                if (!bodyUsableForRelink(level, m)) {
                    continue;
                }
                if (m.getType() != rec.type || isOwnedByAnyRecord(m)) {
                    continue;
                }
                if (belongsToRecord(m, rec.id, rec) && m.distanceToSqr(x, y, z) <= r2) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        // 3) Any unowned body of the same type nearby.
        return findUnownedBodyNear(level, rec, x, y, z, radius);
    }

    private static GenericSparringMob findUnownedBodyNear(ServerLevel level, SlotRecord rec,
                                                      double x, double y, double z, double radius) {
        try {
            if (rec.type == null) {
                return null;
            }
            double r2 = radius * radius;
            GenericSparringMob best = null;
            double bestD = Double.MAX_VALUE;
            for (GenericSparringMob m : level.getEntitiesOfClass(GenericSparringMob.class,
                    new net.minecraft.world.phys.AABB(x - radius, y - radius, z - radius,
                            x + radius, y + radius, z + radius))) {
                if (!bodyUsableForRelink(level, m)) {
                    continue;
                }
                if (m.getType() != rec.type) {
                    continue;
                }
                if (isOwnedByAnyRecord(m)) {
                    continue;
                }
                double d = m.distanceToSqr(x, y, z);
                if (d <= r2 && d < bestD) {
                    bestD = d;
                    best = m;
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** True when any ledger record already claims this body (live or not). */
    private static boolean isOwnedByAnyRecord(GenericSparringMob mob) {
        return isOwnedByAnyRecord(mob, null);
    }

    /** Ownership check ignoring {@code except} (the record currently being reconciled). */
    private static boolean isOwnedByAnyRecord(GenericSparringMob mob, SlotRecord except) {
        for (SlotRecord rec : LEDGER().values()) {
            if (rec == except) {
                continue;
            }
            synchronized (rec) {
                if (rec.body == mob) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Removes stray unowned bodies of the same type near the record that piled up because the
     * ledger was wiped every tick (one spawn per tick). Keeps {@code keep} and any body owned by
     * another record.
     */
    private static void purgeUnownedNear(ServerLevel level, SlotRecord rec, GenericSparringMob keep,
                                         double radius) {
        try {
            double x;
            double y;
            double z;
            synchronized (rec) {
                x = rec.x;
                y = rec.y;
                z = rec.z;
            }
            int removed = 0;
            for (GenericSparringMob m : level.getEntitiesOfClass(GenericSparringMob.class,
                    new net.minecraft.world.phys.AABB(x - radius, y - radius, z - radius,
                            x + radius, y + radius, z + radius))) {
                if (m == keep || m.level() != level || m.isRemoved() || m.isVisualProxy()) {
                    continue;
                }
                if (rec.type != null && m.getType() != rec.type) {
                    continue;
                }
                if (isOwnedByAnyRecord(m)) {
                    continue;
                }
                com.hmbre.kill.CompleteRemover.remove(level, m);
                LIVE().remove(m);
                removed++;
            }
        } catch (Throwable ignored) {
        }
    }

    /** Best-effort record id for a live body (UUID-independent; used only for the census line). */
    private static long recordOf(GenericSparringMob m) {
        long mid = managedIdOf(m.getUUID());
        if (mid > 0L) {
            return mid;
        }
        if (m.recordId > 0L) {
            return m.recordId;
        }
        for (SlotRecord rec : LEDGER().values()) {
            synchronized (rec) {
                if (rec.body == m) {
                    return rec.id;
                }
            }
        }
        return 0L;
    }

    /** Attempts the Forge bypass registration (addNewEntityWithoutEvent) reflectively. */
    private static boolean tryAddWithoutEvent(ServerLevel level, GenericSparringMob fresh) {
        try {
            Object mgr = com.hmbre.util.LevelAccess.entities(level);
            java.lang.reflect.Method m = null;
            for (java.lang.reflect.Method x : mgr.getClass().getMethods()) {
                if (x.getParameterCount() == 1 && "addNewEntityWithoutEvent".equals(x.getName())) {
                    m = x;
                    break;
                }
            }
            if (m == null) {
                for (java.lang.reflect.Method x : mgr.getClass().getDeclaredMethods()) {
                    if (x.getParameterCount() == 1
                            && "addNewEntityWithoutEvent".equals(x.getName())) {
                        x.setAccessible(true);
                        m = x;
                        break;
                    }
                }
            }
            if (m == null) {
                return false;
            }
            m.setAccessible(true);
            Object r = m.invoke(mgr, fresh);
            boolean ok = !(r instanceof Boolean) || (Boolean) r;
            if (ok) {
                try {
                    level.entityTickList.add(fresh);
                } catch (Throwable ignored) {
                }
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean knowsUuid(ServerLevel level, GenericSparringMob mob) {
        try {
            return com.hmbre.util.LevelAccess.entities(level).knownUuids.contains(mob.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Fully unregister the body before re-adding it. Without this, {@code addNewEntity} rejects
     * the UUID ("UUID of added entity already exists") and the dummy becomes an untracked ghost.
     * All calls originate in this class, so the agent's deny-by-default structural guards allow
     * them (they only refuse foreign mod frames).
     */
    private static void forgetRegistration(ServerLevel level, GenericSparringMob mob) {
        try {
            if (mob.levelCallback != EntityInLevelCallback.NULL) {
                mob.setRemoved(RemovalReason.DISCARDED);
            }
        } catch (Throwable ignored) {
            // Section already gone - the explicit cleanup below still runs.
        }
        var manager = com.hmbre.util.LevelAccess.entities(level);
        try {
            level.entityTickList.remove(mob);
        } catch (Throwable ignored) {
        }
        try {
            manager.visibleEntityStorage.byId.remove(mob.getId());
            manager.visibleEntityStorage.byUuid.remove(mob.getUUID());
        } catch (Throwable ignored) {
        }
        try {
            manager.knownUuids.remove(mob.getUUID());
        } catch (Throwable t) {
            try {
                for (Class<?> c = manager.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                        if (!java.util.Set.class.isAssignableFrom(f.getType())) {
                            continue;
                        }
                        String n = f.getName();
                        if (!"f_157491_".equals(n) && !"knownUuids".equals(n)) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object value = f.get(manager);
                        if (value instanceof java.util.Set<?> set) {
                            set.remove(mob.getUUID());
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            level.getChunkSource().chunkMap.entityMap.remove(mob.getId());
        } catch (Throwable ignored) {
        }
    }

    /** H ability: no damage source is accepted, not even void or generic kill. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return true;
    }

    /**
     * Direct health writes from mods (an instant-kill path) are refused.
     * Only after HMB's structural erase marked this entity removed may health reach 0.
     */
    @Override
    public void setHealth(float health) {
        // A hardened body never reaches zero, not even while a structural removal is in flight:
        // the flickering 0/1 window was exactly when a follow-up hit could finish it off.
        if (health < 1.0F) {
            return;
        }
        super.setHealth(health);
    }

    @Override
    public float getHealth() {
        return Math.max(1.0F, super.getHealth());
    }

    @Override
    public boolean isDeadOrDying() {
        return structurallyDead();
    }

    /** The world's answer, whatever a subclass reports through {@link #isDeadOrDying()}. */
    private boolean structurallyDead() {
        return removalReason != null && actuallyGoneFromWorld();
    }

    @Override
    public boolean isAlive() {
        return !isDeadOrDying();
    }

    /**
     * True only when this body is genuinely gone from the level's structures (deregistered from
     * the tick list AND the entity storage). A killer writing {@code removalReason} directly
     * (by another mod) makes {@code isRemoved()} lie; the body is still alive and registered, so it must
     * NOT be treated as dead (that is what spawned one replacement body per tick).
     */
    private boolean actuallyGoneFromWorld() {
        if (level().isClientSide) {
            return false; // client copies follow the server's packets; never "resurrect" here
        }
        if (!(level() instanceof ServerLevel sl)) {
            return true;
        }
        if (removalReason == null) {
            return false;
        }
        RemovalReason reason = removalReason;
        if (reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION) {
            return true; // genuine unload/teleport: the body is leaving this level legitimately
        }
        try {
            if (ticked(sl, this)) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (com.hmbre.util.LevelAccess.entities(sl).visibleEntityStorage.byId.containsKey(getId())) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        // Some kills hide the body from the tick list AND the visible lookup while it is still
        // present in the section storage (production: inTick=false inLookup=false but the raw
        // ClassInstanceMultiMap still returns it). That body is a GHOST, not gone - treat it as
        // present so healZombie un-poisons it instead of declaring it dead.
        try {
            if (rawRegistered(sl, this)) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /**
     * Ledger.md / block_duping.md ﾂｧ2: a body whose {@code removalReason} was WRITTEN directly while
     * it is still registered is a ZOMBIE. Vanilla skips it (it is "removed"), so it freezes. Clear
     * the poisoned field so it ticks again - no replacement body is needed at all.
     *
     * @return true when a poison was healed by this call
     */
    private boolean healZombie() {
        if (level().isClientSide) {
            return false;
        }
        RemovalReason reason = this.removalReason;
        if (reason == null) {
            return false;
        }
        if (reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION) {
            return false;
        }
        boolean gone = actuallyGoneFromWorld();
        ServerLevel sl = (level() instanceof ServerLevel s) ? s : null;
        if (gone) {
            // v9 §5: "revive is only for bodies that CANNOT be brought back by treatment".
            // A body that is still in the section storage but hidden from the lookup can be
            // reseated; a body that is gone from EVERY structure must be revived by the caller's
            // gone-watchdog, NOT reported as "healed" (reporting healed here set pending=false and
            // permanently stopped revival).
            if (rawRegistered(sl, this)) {
                try {
                    if (sl != null && !ticked(sl, this)) {
                        sl.entityTickList.add(this);
                    }
                } catch (Throwable ignored) {
                }
                this.deathTime = 0;
                this.hurtTime = 0;
                if (this.dead) {
                    this.dead = false;
                }
                this.removalReason = null;
                onRemovalRefused("Entity.removalReason");
                return true;
            }
            return false; // genuinely gone: let the gone watchdog mark it dead and revive
        }
        // Reseat into the tick list BEFORE clearing the flag: EntityTickList.add / section
        // bookkeeping can re-touch the entity, so the removalReason must be the FINAL write.
        try {
            if (level() instanceof ServerLevel sl0 && !ticked(sl0, this)) {
                sl0.entityTickList.add(this);
            }
        } catch (Throwable ignored) {
        }
        this.deathTime = 0;
        this.hurtTime = 0;
        if (this.dead) {
            this.dead = false;
        }
        // FINAL: clear the poison last so nothing above can re-set it.
        this.removalReason = null;
        onRemovalRefused("Entity.removalReason");
        return true;
    }

    public boolean isZombieBody() {
        if (level().isClientSide || this.removalReason == null) {
            return false;
        }
        RemovalReason r = this.removalReason;
        if (r == RemovalReason.UNLOADED_TO_CHUNK || r == RemovalReason.UNLOADED_WITH_PLAYER
                || r == RemovalReason.CHANGED_DIMENSION) {
            return false;
        }
        return !actuallyGoneFromWorld();
    }

    @Override
    public void die(DamageSource source) {
        // Absolute H: never run the vanilla death pipeline.
    }

    /**
     * Refuses mod-driven removal on the server (KILLED / DISCARDED), while keeping normal
     * unloads and client-side removal packets working. HMB's eraser never calls this method.
     */
    @Override
    public void remove(RemovalReason reason) {
        if (!this.managedEnded && this.isAddedToWorld && !DeathRegistry.contains(this) && pretends(this, reason)) {
            onRemovalRefused("Entity.remove()");
            return;
        }
        if (this.level().isClientSide || allowedRemoval(reason)) {
            // A legitimately unloading/dimension-moving body is saved to disk and comes back
            // as a FRESH instance when the chunk reloads (the constructor re-registers it).
            // Keeping the stale object in LIVE would pin an entire ServerLevel in memory.
            if (!this.level().isClientSide && allowedRemoval(reason)) {
                // Spoof detector: an unload-like removal while the chunk at the body's sane
                // position is STILL LOADED cannot be a real unload - a boss calls the vanilla
                // path directly to "save & vanish" the body. Removing it from LIVE silently
                // pinned the record's body pointer to a dead body, so markDead never ran and
                // the dummy STOPPED REVIVING. Hand the record to the revive loop immediately.
                double px = this.hasSafePos ? this.safeX : this.getX();
                double py = this.hasSafePos ? this.safeY : this.getY();
                double pz = this.hasSafePos ? this.safeZ : this.getZ();
                if (this.hasSafePos || sanePosition(this.getX(), this.getY(), this.getZ())) {
                    if (this.level().hasChunkAt(
                            net.minecraft.core.BlockPos.containing(px, py, pz))) {
                        SlotRecord rec = this.recordId > 0L ? LEDGER().get(this.recordId) : null;
                        if (rec != null) {
                            long now = HMB_TICK().get();
                            synchronized (rec) {
                                if (rec.body == this) {
                                    rec.body = null;
                                    tellBodyless(rec, 10);
                                }
                                rec.pending = true;
                                rec.lastKillTime = now;
                                rec.nextSpawnAt = now;
                                rec.lifecycle = STATE_RECOVERING;
                                rec.updateNumber++;
                            }
                        }
                    }
                }
                LIVE().remove(this);
            }
            super.remove(reason);
        }
    }

    private static boolean allowedRemoval(RemovalReason reason) {
        return reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.CHANGED_DIMENSION;
    }

    @Override
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean causeFallDamage(float fallDistance, float multiplier, DamageSource source) {
        return false;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    protected void dropCustomDeathLoot(DamageSource source, int looting, boolean recentlyHit) {
        // Test tool: no loot.
    }

    @Override
    protected void dropExperience() {
        // Test tool: no XP.
    }

    @Override
    public boolean canBeCollidedWith() {
        return true;
    }
}

