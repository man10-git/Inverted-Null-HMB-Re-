package com.hmbre.nullboss;

import com.hmbre.network.ModPackets;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.BossEvent;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Inverted Null. A presence that is not registered to the world: it tears the border between
 * the real world and the underlying layer and overwrites the surroundings into cyber space.
 *
 * <p>All visual timing is derived on the client from the synced state/attack start times, so
 * the server only drives the timeline and the gameplay (damage, capture, pull).</p>
 */
public class InvertedNullEntity extends com.hmbre.verify.GenericSparringMob {

    private static final EntityDataAccessor<Byte> STATE =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Integer> STATE_START =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Byte> PHASE =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Integer> PHASE_START =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);
    /** Attacks that can run at the same time; a plain Null only uses slot 0. */
    public static final int ATTACK_SLOTS = 5;
    private static final List<EntityDataAccessor<Byte>> ATTACK = perSlot(EntityDataSerializers.BYTE);
    private static final List<EntityDataAccessor<Integer>> ATTACK_START = perSlot(EntityDataSerializers.INT);
    private static final List<EntityDataAccessor<Integer>> ATTACK_WINDUP = perSlot(EntityDataSerializers.INT);
    private static final List<EntityDataAccessor<Vector3f>> ATTACK_POS = perSlot(EntityDataSerializers.VECTOR3);
    private static final List<EntityDataAccessor<Vector3f>> ATTACK_DIR = perSlot(EntityDataSerializers.VECTOR3);
    private static final EntityDataAccessor<BlockPos> ORIGIN =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.BLOCK_POS);
    /** Remaining integrity triangles (the boss bar mosaic). Only Bane of Null removes them. */
    private static final EntityDataAccessor<Integer> INTEGRITY =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);
    /** Held still by an OVERRIDE sequence. */
    private static final EntityDataAccessor<Byte> HELD =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.BYTE);
    /** Running force attack ({@link com.hmbre.nullboss.force.NullForce}) and its start tick. */
    private static final EntityDataAccessor<Byte> FORCE =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Integer> FORCE_START =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);

    /** Number of triangles in the integrity mosaic. */
    public static final int TRIANGLES = 240;

    /** Entity event: glitch blink (teleport). */
    public static final byte EVENT_BLINK = 61;

    public static final float MAX_HEALTH = 800.0F;

    /** Chase speed multiplier per phase: calm at first, relentless at the end. */
    private static final float[] SPEED = {0.85F, 1.0F, 1.25F, 1.6F, 2.05F};
    /** Preferred distance to the target per phase. */
    protected static final double[] DESIRED = {5.0D, 6.0D, 6.0D, 4.0D, 3.0D};

    /** Handed on to a replacement body, so the bar never disappears. */
    private ServerBossEvent bossEvent = newBar();

    private static ServerBossEvent newBar() {
        return new ServerBossEvent(Component.translatable("entity.hmbre.inverted_null"),
                BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.NOTCHED_10);
    }

    // ---- server-only state ----
    private boolean originSet;
    /** Game time it was called. */
    private long born;
    private boolean allowRemoval;
    private float threat;
    /** The phase that illegitimate attacks have earned, whatever is left of the integrity. */
    private int earnedPhase;
    protected int fightTicks;
    private int cooldown = 40;
    protected int phaseShift;
    private int blinkCooldown = 160;
    private int dashCooldown = 60;
    private int dashTicks;
    private Vec3 dashDir = Vec3.ZERO;
    private int knockbackNoticeCooldown;
    private int sampleNoticeCooldown;
    protected int overwriteReadyAt;
    private NullAttack[] recent = {NullAttack.NONE, NullAttack.NONE};
    private List<Set<UUID>> hitOnce = new ArrayList<>();
    private List<List<UUID>> captured = new ArrayList<>();
    /** Attack slot the attack accessors and {@link #tickAttack} currently refer to. */
    private int slot;
    /** DATA RAIN pending strikes: {x, y, z, strikeGameTime}. */
    private List<double[]> rainPending = new ArrayList<>();
    private int strafeDir = 1;
    /** Flight (phase 3+): orbit angle / height around the target and when to pick a new slot. */
    private double flyAngle;
    private double flyHeight = 3.0D;
    private double flyRadius = 4.0D;
    private int flyRetarget;
    @Nullable
    private Vec3 lastTargetPos;
    private double lastTargetDist;
    private float targetSpeed;
    private float targetRecede;
    private int lastBaneHit = -100;
    private float stripCarry;
    /** Integrity was exhausted by Bane of Null: the halo is left behind. */
    private boolean baneDefeat;
    /** Answers illegitimate removal attempts with force attacks (server only). */
    private com.hmbre.nullboss.force.NullForceController forceCtl = newForceControl();

    private com.hmbre.nullboss.force.NullForceController newForceControl() {
        return new com.hmbre.nullboss.force.NullForceController(new com.hmbre.nullboss.force.NullForceController.Host() {
                @Override
                public InvertedNullEntity self() {
                    return InvertedNullEntity.this;
                }

                @Override
                public com.hmbre.nullboss.force.NullForce force() {
                    return getForce();
                }

                @Override
                public int forceStart() {
                    return entityData.get(FORCE_START);
                }

                @Override
                public void setForce(com.hmbre.nullboss.force.NullForce kind, int start) {
                    entityData.set(FORCE, (byte) kind.ordinal());
                    entityData.set(FORCE_START, start);
                }

                @Override
                public boolean canForce() {
                    return getState() == NullState.FIGHT && !isHeld() && !isRemoved();
                }

                @Override
                public void interrupt() {
                    endAllAttacks();
                    rainPending.clear();
                    dashTicks = 0;
                    getNavigation().stop();
                    setDeltaMovement(Vec3.ZERO);
                }

                @Override
                public int now() {
                    return InvertedNullEntity.this.now();
                }

                @Override
                public int phase() {
                    return getPhase();
                }

                @Override
                public com.hmbre.nullboss.force.NullForceController.Memory memory() {
                    return pulse().force;
                }
            });
    }

    // ---- client-only bookkeeping (read by the renderer) ----
    public int clientBlinkTick = -1000;
    public double clientBlinkX;
    public double clientBlinkY;
    public double clientBlinkZ;

    public InvertedNullEntity(EntityType<? extends InvertedNullEntity> type, Level level) {
        super(type, level, false);
        for (int i = 0; i < ATTACK_SLOTS; i++) {
            this.hitOnce.add(new HashSet<>());
            this.captured.add(new ArrayList<>());
        }
        this.xpReward = 500;
        this.setPersistenceRequired();
        this.bossEvent.setVisible(false);
    }

    private static <T> List<EntityDataAccessor<T>> perSlot(
            net.minecraft.network.syncher.EntityDataSerializer<T> serializer) {
        List<EntityDataAccessor<T>> out = new ArrayList<>();
        for (int i = 0; i < ATTACK_SLOTS; i++) {
            out.add(SynchedEntityData.defineId(InvertedNullEntity.class, serializer));
        }
        return List.copyOf(out);
    }

    // ---- variants (see DebugNullEntity) ----

    /** Number of attack slots in use. */
    public int attackSlots() {
        return 1;
    }

    /** Selects the slot the attack accessors refer to. Loops must leave it at 0. */
    public final void selectSlot(int i) {
        this.slot = i;
    }

    /** The body takes no pose and does not stop for its attacks. */
    public boolean attacksWithoutMotion() {
        return false;
    }

    /** Colours follow a slowly turning, muted rainbow instead of the phase palette. */
    public boolean rainbow() {
        return false;
    }

    /** Only OVERRIDE can end it, not even Bane of Null. */
    public boolean overrideOnly() {
        return false;
    }

    /** The ledger records of the Nulls in this level, also of those without a body right now. */
    public static List<SelfDrivenRecord> records(ServerLevel level) {
        List<SelfDrivenRecord> out = new ArrayList<>();
        for (SelfDrivenRecord rec : selfDrivenRecords()) {
            if (rec.dimension() == level.dimension()
                    && (rec.type() == NullBoss.INVERTED_NULL.get() || rec.type() == NullBoss.DEBUG_NULL.get())) {
                out.add(rec);
            }
        }
        return out;
    }

    /**
     * OVERRIDE deletes the Null of this record. It goes by the ledger, not by a search in the
     * level: the body may be cut out of it, or missing between two revivals, at this very tick.
     */
    public static void overrideEnd(ServerLevel level, long record) {
        for (SelfDrivenRecord rec : records(level)) {
            if (rec.id() == record && rec.body() instanceof InvertedNullEntity n) {
                n.purge();
            }
        }
        endRecord(record);
    }

    /** State a freshly placed Null begins in. */
    protected NullState firstState() {
        return NullState.EMERGE;
    }

    protected final void startIn(NullState state, int phase) {
        this.entityData.set(STATE, (byte) state.ordinal());
        this.entityData.set(PHASE, (byte) phase);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, MAX_HEALTH)
                .add(Attributes.ARMOR, 8.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.32D)
                .add(Attributes.ATTACK_DAMAGE, 9.0D)
                .add(Attributes.FOLLOW_RANGE, 64.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(STATE, (byte) NullState.EMERGE.ordinal());
        this.entityData.define(STATE_START, 0);
        this.entityData.define(PHASE, (byte) 0);
        this.entityData.define(PHASE_START, -10000);
        for (int i = 0; i < ATTACK_SLOTS; i++) {
            this.entityData.define(ATTACK.get(i), (byte) 0);
            this.entityData.define(ATTACK_START.get(i), 0);
            this.entityData.define(ATTACK_WINDUP.get(i), 0);
            this.entityData.define(ATTACK_POS.get(i), new Vector3f());
            this.entityData.define(ATTACK_DIR.get(i), new Vector3f(0, 0, 1));
        }
        this.entityData.define(ORIGIN, BlockPos.ZERO);
        this.entityData.define(INTEGRITY, TRIANGLES);
        this.entityData.define(HELD, (byte) 0);
        this.entityData.define(FORCE, (byte) 0);
        this.entityData.define(FORCE_START, 0);
        this.entityData.define(SKEW, 0);
        this.entityData.define(BEAT, 0);
    }

    @Override
    protected void registerGoals() {
        // Fully scripted: no vanilla goals.
    }

    // =====================================================================================
    // Accessors (both sides)
    // =====================================================================================

    public NullState getState() {
        return NullState.byId(this.entityData.get(STATE));
    }

    public int getPhase() {
        return this.entityData.get(PHASE);
    }

    public NullAttack getAttack() {
        return attackIn(this.slot);
    }

    public final NullAttack attackIn(int slot) {
        return NullAttack.byId(this.entityData.get(ATTACK.get(slot)));
    }

    public int getAttackWindup() {
        return this.entityData.get(ATTACK_WINDUP.get(this.slot));
    }

    public Vec3 getAttackPos() {
        Vector3f v = this.entityData.get(ATTACK_POS.get(this.slot));
        return new Vec3(v.x, v.y, v.z);
    }

    public Vec3 getAttackDir() {
        Vector3f v = this.entityData.get(ATTACK_DIR.get(this.slot));
        return new Vec3(v.x, v.y, v.z);
    }

    public int getIntegrity() {
        return this.entityData.get(INTEGRITY);
    }

    /** 0..1 share of the integrity mosaic that is left. */
    public float integrity() {
        return Mth.clamp(getIntegrity() / (float) TRIANGLES, 0.0F, 1.0F);
    }

    public boolean isHeld() {
        return this.entityData.get(HELD) != 0;
    }

    public BlockPos getOrigin() {
        return this.entityData.get(ORIGIN);
    }

    public int getAttackStart() {
        return this.entityData.get(ATTACK_START.get(this.slot));
    }

    public com.hmbre.nullboss.force.NullForce getForce() {
        return com.hmbre.nullboss.force.NullForce.byId(this.entityData.get(FORCE));
    }

    /** Ticks (with partial) since the running force attack began. */
    public float forceTime(float partial) {
        return Math.max(0.0F, (now() - this.entityData.get(FORCE_START)) + partial);
    }

    /** Starts a force attack right away (debug: /hmbnull force). */
    public void triggerForce(com.hmbre.nullboss.force.NullForce kind) {
        byOwnHand(() -> triggerForce0(kind));
    }

    private void triggerForce0(com.hmbre.nullboss.force.NullForce kind) {
        this.forceCtl.trigger(kind);
    }

    /**
     * An operation that can only mean deleting the Null outside of Bane of Null was refused.
     * The Null goes to the phase in which it kills the same way itself, and repeated attempts are
     * answered with a force attack.
     *
     * @param phase one of the ways in {@link NullWrath}
     */
    public void reportViolation(String method, int phase) {
        reportViolation(method, phase, null);
    }

    /** @param by who did it, null when that has to be found out */
    private void reportViolation(String method, int phase, @Nullable LivingEntity by) {
        byOwnHand(() -> reportViolation0(method, phase, by));
    }

    private void reportViolation0(String method, int phase, @Nullable LivingEntity by) {
        earnPhase(phase);
        if (!this.level().isClientSide && this.tickCount > 0) {
            if (by != null) {
                pulse().grudge.offendedBy(by, now());
            } else {
                pulse().grudge.offendedNow(now());
            }
        }
        if (this.forceCtl == null) {
            return; // called while the body is being built, or after its fields were wiped
        }
        if (!this.level().isClientSide) {
            this.forceCtl.report(method, Math.min(phase, com.hmbre.nullboss.force.NullViolations.THRESHOLD));
        }
    }

    /** A guard refused an operation on this body before any method of the Null heard of it. */
    public void guardRefused(String operation) {
        if (this.level().isClientSide || this.tickCount <= 0) {
            return;
        }
        switch (operation) {
            case "SynchedEntityData.set()", "LivingEntity.setHealth()", "LivingEntity.die()" ->
                    reportViolation(operation, NullWrath.DEATH_WRITTEN);
            case "Entity.remove()" -> reportViolation(operation, NullWrath.REMOVED);
            default -> {
                // pushes and throws are no attempt on its life
            }
        }
    }

    /** A blow of this Null has reached somebody, whatever came of it. */
    public void noteStruck(LivingEntity victim, boolean deadly, float before) {
        if (victim instanceof ServerPlayer sp) {
            pulse().grudge.struck(sp, deadly, before, now());
        }
    }

    private void earnPhase(int phase) {
        if (!this.level().isClientSide && phase > this.earnedPhase) {
            this.earnedPhase = Math.min(4, phase);
        }
    }

    /** Straight to the phase that was earned, in the middle of an attack as well. */
    private void answerViolations() {
        if (this.earnedPhase <= getPhase()) {
            return;
        }
        this.entityData.set(PHASE, (byte) this.earnedPhase);
        this.entityData.set(PHASE_START, now());
        playSound(SoundEvents.ELDER_GUARDIAN_CURSE, 3.0F, 0.4F + this.earnedPhase * 0.1F);
    }

    /** Added to the time of the world; not 0 only when that time does not run as it should. */
    private static final EntityDataAccessor<Integer> SKEW =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);
    /** What the clock of the server showed a moment ago, for a client whose world time is useless. */
    private static final EntityDataAccessor<Integer> BEAT =
            SynchedEntityData.defineId(InvertedNullEntity.class, EntityDataSerializers.INT);
    private static final int BEAT_EVERY = 10;
    private static final int OFF = 5;
    private int beatSeen;
    private int beatBase;

    public int now() {
        if (this.level().isClientSide) {
            int beat = this.entityData.get(BEAT);
            if (beat != 0) {
                if (beat != this.beatSeen) {
                    this.beatSeen = beat;
                    if (Math.abs(this.tickCount + this.beatBase - beat) > OFF) {
                        this.beatBase = beat - this.tickCount;
                    }
                }
                return this.tickCount + this.beatBase;
            }
        }
        return (int) this.level().getGameTime() + this.entityData.get(SKEW);
    }

    /**
     * The time of the world can be stopped, set back or thrown far ahead. All that the Null does has
     * its hour, so it goes by the number of its own ticks when the two no longer fit together.
     */
    private void keepTime(NullPulse p) {
        int due = p.lastNow + 1;
        if (p.timed && Math.abs((long) now() - due) > OFF) {
            this.entityData.set(SKEW, due - (int) this.level().getGameTime());
            p.lastNow = due;
        } else {
            p.lastNow = now();
            p.timed = true;
        }
        if (this.entityData.get(SKEW) != 0) {
            if (this.tickCount % BEAT_EVERY == 0) {
                this.entityData.set(BEAT, p.lastNow == 0 ? 1 : p.lastNow);
            }
        } else if (this.entityData.get(BEAT) != 0) {
            this.entityData.set(BEAT, 0);
        }
    }

    /** Ticks (with partial) since the current state began. */
    public float stateTime(float partial) {
        return Math.max(0.0F, (now() - this.entityData.get(STATE_START)) + partial);
    }

    /** Ticks (with partial) since the current attack began. */
    public float attackTime(float partial) {
        return Math.max(0.0F, (now() - this.entityData.get(ATTACK_START.get(this.slot))) + partial);
    }

    /** Ticks (with partial) since the last phase change. */
    public float phaseTime(float partial) {
        return Math.max(0.0F, (now() - this.entityData.get(PHASE_START)) + partial);
    }

    // =====================================================================================
    // Spawning / persistence
    // =====================================================================================

    @Override
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor level, DifficultyInstance difficulty,
                                        MobSpawnType reason, @Nullable SpawnGroupData data,
                                        @Nullable CompoundTag tag) {
        SpawnGroupData result = super.finalizeSpawn(level, difficulty, reason, data, tag);
        if (reason == MobSpawnType.SPAWN_EGG || reason == MobSpawnType.COMMAND || reason == MobSpawnType.DISPENSER) {
            expectJoin();
        }
        initOrigin();
        Player p = this.level().getNearestPlayer(this, 32.0D);
        if (p != null) {
            float yaw = (float) (Mth.atan2(p.getZ() - getZ(), p.getX() - getX()) * Mth.RAD_TO_DEG) - 90.0F;
            setYRot(yaw);
            this.yBodyRot = yaw;
            this.yHeadRot = yaw;
        }
        return result;
    }

    private void initOrigin() {
        if (this.originSet) {
            return;
        }
        this.originSet = true;
        this.born = now();
        BlockPos pos = BlockPos.containing(getX(), Math.ceil(getY() - 0.01D), getZ());
        this.entityData.set(ORIGIN, pos);
        setPos(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
        setState(firstState());
    }

    /** Client-only display copy (inventory preview): standing, idle, no emergence. */
    public void setPreviewPose() {
        setState(NullState.FIGHT);
    }

    private void setState(NullState state) {
        this.entityData.set(STATE, (byte) state.ordinal());
        this.entityData.set(STATE_START, now());
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        writeNullState(tag);
    }

    private void writeNullState(CompoundTag tag) {
        tag.putBoolean("NullOriginSet", this.originSet);
        BlockPos o = getOrigin();
        tag.putIntArray("NullOrigin", new int[]{o.getX(), o.getY(), o.getZ()});
        tag.putByte("NullState", this.entityData.get(STATE));
        tag.putInt("NullStateElapsed", now() - this.entityData.get(STATE_START));
        tag.putByte("NullPhase", this.entityData.get(PHASE));
        tag.putFloat("NullThreat", this.threat);
        tag.putByte("NullEarnedPhase", (byte) this.earnedPhase);
        tag.putInt("NullFightTicks", this.fightTicks);
        tag.putInt("NullIntegrity", getIntegrity());
        tag.putLong("NullBorn", this.born);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        if (isForeignDeed()) {
            return;
        }
        super.readAdditionalSaveData(tag);
        readNullState(tag);
        if (hasCustomName()) {
            this.bossEvent.setName(getDisplayName());
        }
    }

    private void readNullState(CompoundTag tag) {
        this.originSet = tag.getBoolean("NullOriginSet");
        int[] o = tag.getIntArray("NullOrigin");
        if (o.length == 3) {
            this.entityData.set(ORIGIN, new BlockPos(o[0], o[1], o[2]));
        }
        NullState st = NullState.byId(tag.getByte("NullState"));
        if (st == NullState.DYING) {
            st = NullState.FIGHT;
        }
        this.entityData.set(STATE, (byte) st.ordinal());
        this.entityData.set(STATE_START, now() - tag.getInt("NullStateElapsed"));
        this.entityData.set(PHASE, tag.getByte("NullPhase"));
        this.threat = tag.getFloat("NullThreat");
        this.earnedPhase = Mth.clamp(tag.getByte("NullEarnedPhase"), 0, 4);
        this.fightTicks = tag.getInt("NullFightTicks");
        this.born = tag.getLong("NullBorn");
        if (tag.contains("NullIntegrity")) {
            this.entityData.set(INTEGRITY, Mth.clamp(tag.getInt("NullIntegrity"), 1, TRIANGLES));
        }
    }

    // =====================================================================================
    // Defence: the ledger, guards and revival of the sparring bodies (GenericSparringMob).
    // The Null moves and heals itself; a body that was erased anyway continues where it was.
    // =====================================================================================

    /** This body replaces an erased one: answered as a removal attempt on its first tick. */
    private boolean replacedErased;

    @Override
    public final boolean selfDriven() {
        return true;
    }

    @Override
    protected float baseMaxHealth() {
        return MAX_HEALTH;
    }

    @Override
    protected CompoundTag captureLedgerState() {
        CompoundTag tag = new CompoundTag();
        writeNullState(tag);
        tag.putInt("NullPhaseElapsed", now() - this.entityData.get(PHASE_START));
        tag.putBoolean("NullBaneDefeat", this.baneDefeat);
        tag.putByte("NullForce", this.entityData.get(FORCE));
        tag.putInt("NullForceElapsed", now() - this.entityData.get(FORCE_START));
        if (hasCustomName()) {
            tag.putString("NullName", Component.Serializer.toJson(getCustomName()));
        }
        return tag;
    }

    @Override
    protected void restoreLedgerState(@Nullable CompoundTag tag,
                                      @Nullable com.hmbre.verify.GenericSparringMob previous) {
        if (previous instanceof InvertedNullEntity p) {
            if (p.bossEvent != null) {
                this.bossEvent = p.bossEvent;
            }
            if (Float.isFinite(p.stripCarry)) {
                this.stripCarry = p.stripCarry;
            }
            this.overwriteReadyAt = p.overwriteReadyAt;
            this.blinkCooldown = p.blinkCooldown;
            com.hmbre.override.OverrideSequence.replaceTarget(p.getUUID(), getUUID());
        }
        NullPulse time = pulse();
        if (time.timed && Math.abs((long) now() - time.lastNow) > OFF) {
            this.entityData.set(SKEW, time.lastNow - now()); // the hours of the state are told in this time
        }
        if (tag == null) {
            initOrigin();
            return;
        }
        applyLedgerState(tag);
        if (tag.contains("NullName")) {
            setCustomName(Component.Serializer.fromJson(tag.getString("NullName")));
        }
        NullPulse pulse = pulse();
        this.replacedErased = !pulse.ownReplacement;
        pulse.ownReplacement = false;
    }

    /** Also used by the client's stand-in, which has no body to copy from. */
    public void applyLedgerState(CompoundTag tag) {
        readNullState(tag);
        this.entityData.set(STATE, tag.getByte("NullState")); // DYING goes on as well
        this.entityData.set(PHASE_START, now() - tag.getInt("NullPhaseElapsed"));
        this.baneDefeat = tag.getBoolean("NullBaneDefeat");
        this.entityData.set(FORCE_START, now() - tag.getInt("NullForceElapsed"));
        this.entityData.set(FORCE, tag.getByte("NullForce")); // goes on in the new body
    }

    @Override
    protected void onIdentityRenewed(UUID old, UUID now) {
        com.hmbre.override.OverrideSequence.replaceTarget(old, now);
    }

    @Override
    protected void onRemovalRefused(String what) {
        byOwnHand(() -> onRemovalRefused0(what));
    }

    private void onRemovalRefused0(String what) {
        notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, what);
        reportViolation(what, NullWrath.REMOVED);
    }

    @Override
    public void teleportTo(double x, double y, double z) {
        if (carriedOff("Entity.teleportTo()")) {
            return;
        }
        noteOwnJump();
        super.teleportTo(x, y, z);
    }

    @Override
    public boolean teleportTo(net.minecraft.server.level.ServerLevel level, double x, double y, double z,
                              Set<net.minecraft.world.entity.RelativeMovement> relative, float yaw, float pitch) {
        if (carriedOff("Entity.teleportTo()")) {
            return false;
        }
        noteOwnJump();
        return super.teleportTo(level, x, y, z, relative, yaw, pitch);
    }

    /** Somebody else is taking it somewhere. It stays, and says so. */
    private boolean carriedOff(String how) {
        if (!isForeignDeed()) {
            return false;
        }
        if (this.getServer() != null && this.getServer().isSameThread()) {
            byOwnHand(() -> {
                if (this.sampleNoticeCooldown <= 0) {
                    this.sampleNoticeCooldown = 10;
                    notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, how);
                }
            });
        }
        return true;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean requiresCustomPersistence() {
        return true;
    }

    @Override
    public void checkDespawn() {
        // Not registered to the world: never despawns.
    }

    // =====================================================================================
    // Tick
    // =====================================================================================

    /** Ticks in a row without a working brain before its memory / the whole body is made anew. */
    private static final int FORGET_AFTER = 2;
    private static final int REPLACE_AFTER = 20;
    private static final int REPLACE_AGAIN = 100;
    /** Ticks in a row it wanted to move and did not. */
    private static final int LIMP_AFTER = 4;
    /** Less than this in a tick is no step. */
    private static final double MOVING = 0.01D;

    /** Attack slots (bits) that are only shown: they run to their end and hit nobody. */
    private int showOnly;

    /** Kept outside the body (see {@link NullPulse}). */
    private NullPulse pulse() {
        return NullPulse.of(ledgerId() > 0L ? ledgerId() : -getId());
    }

    static void prunePulses() {
        NullPulse.prune(com.hmbre.verify.GenericSparringMob::isRecorded);
    }

    /**
     * Some mods empty the fields of what they kill (lists, objects, numbers). The Null goes on with
     * that body, so its own tick has to cope: working lists are made anew, an exception ends the
     * attack and never the server, and a body that is beyond repair is left to the ledger, which
     * puts a new one in its place with the same state. Until the brain works again the
     * {@link NullAutopilot} has the body, from the very tick it stopped.
     */
    @Override
    public void tick() {
        if (this.tickCount < 0) {
            this.tickCount = 0;
        }
        if (this.level() == null || !this.level().isClientSide) {
            try {
                keepImage(false);
                byOwnHand(this::tickServer);
                keepImage(false);
            } catch (OutOfMemoryError | ThreadDeath e) {
                throw e;
            } catch (Throwable e) {
                torn(e);
            }
            return;
        }
        mendIfBroken();
        int left = this.lerpSteps;
        try {
            tickBody(false);
        } catch (RuntimeException | LinkageError e) {
        }
        if (left > 0 && this.lerpSteps == left) {
            followServer();
        }
        keepImage(true);
    }

    private void tickServer() {
        NullPulse p = pulse();
        keepTime(p);
        NullWatch.fromBody((ServerLevel) this.level());
        double x = getX();
        double y = getY();
        double z = getZ();
        boolean alone = p.alone > 0;
        try {
            repairWorkState();
            tickBody(alone);
            if (!isRemoved()) {
                brainWorked(x, y, z);
                ownStep(x, y, z);
            }
            if (alone && --p.alone == 0) {
                p.wary = true;
            } else if (!alone) {
                p.wary = false;
            }
        } catch (Throwable e) {
            startOver();
            this.slot = 0;
            if (!alone) {
                // the ordinary tick of the game runs through code of others: for a while without it
                p.aloneFor = p.wary ? Math.min(p.aloneFor * 2, ALONE_MAX) : ALONE_MIN;
                p.alone = p.aloneFor;
            }
            brainStopped();
        }
    }

    private static final int ALONE_MIN = 100;
    private static final int ALONE_MAX = 2400;

    /** Whether the walking of the game came as far as moving the body in this tick. */
    private boolean stepped;

    @Override
    public void move(net.minecraft.world.entity.MoverType type, Vec3 way) {
        Vec3 from = this.position;
        super.move(type, way);
        if (type != net.minecraft.world.entity.MoverType.SELF || this.level().isClientSide) {
            return;
        }
        this.stepped = true;
        if (this.position == from && way.lengthSqr() > 1.0E-6D) {
            // against a wall there is no way here either; otherwise the step was called off
            Vec3 free = collideBoundingBox(this, way, getBoundingBox(), this.level(), List.of());
            if (free.lengthSqr() > 1.0E-6D) {
                setPos(from.x + free.x, from.y + free.y, from.z + free.z);
            }
        }
    }

    /** What the ordinary tick does for this body, without asking anyone. */
    private void moveAlone() {
        if (this.invulnerableTime > 0) {
            this.invulnerableTime--;
        }
        Vec3 motion = getDeltaMovement();
        if (!isNoGravity()) {
            motion = motion.add(0.0D, -0.08D, 0.0D);
        }
        double x = getX();
        double y = getY();
        double z = getZ();
        try {
            move(net.minecraft.world.entity.MoverType.SELF, motion);
        } catch (RuntimeException e) {
            setPos(x + motion.x, y + (onGround() ? 0.0D : motion.y), z + motion.z);
        }
        setDeltaMovement(getDeltaMovement().scale(0.91D));
    }

    /** The way to where the server has it, when whatever should have gone it was called off. */
    private void followServer() {
        double k = 1.0D / this.lerpSteps;
        setPos(Mth.lerp(k, getX(), this.lerpX), Mth.lerp(k, getY(), this.lerpY), Mth.lerp(k, getZ(), this.lerpZ));
        setYRot(getYRot() + (float) (Mth.wrapDegrees(this.lerpYRot - getYRot()) * k));
        setXRot(getXRot() + (float) ((this.lerpXRot - getXRot()) * k));
        this.lerpSteps--;
    }

    /** The brain got through this tick. Notes for the autopilot are taken; the legs are looked at. */
    private void brainWorked(double x, double y, double z) {
        NullPulse p = pulse();
        p.standIn = false;
        p.failures = 0;
        if (getState() != NullState.FIGHT || isHeld() || this.phaseShift > 0
                || getForce() != com.hmbre.nullboss.force.NullForce.NONE) {
            p.stalled = 0;
            p.limp = false;
            return;
        }
        double moved = Math.sqrt(distanceToSqr(x, y, z));
        LivingEntity target = getTarget();
        boolean stands = target == null || getAttack() != NullAttack.NONE && !attacksWithoutMotion();
        if (moved > MOVING) {
            p.stalled = 0;
            p.limp = false;
        } else if (!stands && ++p.stalled >= LIMP_AFTER && !p.limp) {
            p.limp = true;
            p.limps++;
            p.pilot.begin(getX(), getY(), getZ(), getYRot(), now(), getPhase(), attackSlots());
        }
        if (target != null) {
            p.pilot.rememberFocus(target.getX(), target.getY(), target.getZ());
        }
        if (p.limp) {
            if (!stands) {
                p.bridged++;
                if (walkByHand(target)) {
                    p.pilot.begin(getX(), getY(), getZ(), getYRot(), now(), getPhase(), attackSlots());
                } else {
                    p.pilot.step(true, false, false);
                    setPos(p.pilot.x(), p.pilot.y(), p.pilot.z());
                }
            }
            return;
        }
        p.pilot.remember(getX(), getY(), getZ());
        p.pilot.rememberPace(moved);
    }

    /**
     * One step towards the target, or around it when it is near enough, without the walking of
     * vanilla: something keeps that from moving the body.
     *
     * @return false when there is no way on
     */
    private boolean walkByHand(LivingEntity target) {
        double dx = target.getX() - getX();
        double dz = target.getZ() - getZ();
        double far = Math.sqrt(dx * dx + dz * dz);
        if (!(far > 1.0E-3D) || far > 128.0D) {
            return false;
        }
        dx /= far;
        dz /= far;
        double side = (this.pulse().limps & 1) == 0 ? 1.0D : -1.0D;
        boolean near = far < DESIRED[Mth.clamp(getPhase(), 0, 4)];
        double[][] ways = near
                ? new double[][]{{-dz * side, dx * side}, {dz * side, -dx * side}, {-dx, -dz}}
                : new double[][]{{dx, dz}, {dx - dz * side, dz + dx * side}, {dx + dz * side, dz - dx * side}};
        for (double[] way : ways) {
            double k = STEP / Math.sqrt(way[0] * way[0] + way[1] * way[1]);
            for (int up = 0; up <= 1; up++) {
                var there = getBoundingBox().move(way[0] * k, up, way[1] * k);
                if (this.level().noCollision(this, there)) {
                    double y = up;
                    if (up == 0 && !isNoGravity() && this.level().noCollision(this, there.move(0.0D, -FALL, 0.0D))) {
                        y = -FALL;
                    }
                    setPos(getX() + way[0] * k, getY() + y, getZ() + way[1] * k);
                    return true;
                }
            }
        }
        return false;
    }

    private static final double STEP = 0.2D;
    private static final double FALL = 0.4D;

    /** The level or whoever ticks it left this body out. */
    @Override
    protected void onTickMissed() {
        byOwnHand(() -> onTickMissed0());
    }

    private void onTickMissed0() {
        if (!isRemoved()) {
            setOldPosAndRot();
            answerUnticked();
            takeOver(pulse());
        }
    }

    /** Keeping its brain from running does not save anyone from the answer. */
    private void answerUnticked() {
        try {
            if (this.forceCtl != null && getState() == NullState.FIGHT && !isHeld()) {
                answerViolations();
                this.forceCtl.tick();
            }
        } catch (RuntimeException | LinkageError e) {
        }
    }

    /** The brain failed in this tick: the autopilot has the body, and the brain is put right. */
    private void brainStopped() {
        NullPulse p = pulse();
        p.failures++;
        takeOver(p);
        if (p.failures >= FORGET_AFTER) {
            forgetEverything(p.failures >= REPLACE_AFTER / 2);
        }
        if (p.failures == REPLACE_AFTER || p.failures > REPLACE_AFTER && p.failures % REPLACE_AGAIN == 0) {
            p.ownReplacement = true;
            giveUpBody();
        }
    }

    /**
     * One tick by the autopilot. Reads this body and nothing else - no level, no other entity - and
     * hits nobody: what it puts into the attack slots is for the eye.
     */
    private void takeOver(NullPulse p) {
        try {
            boolean fight = getState() == NullState.FIGHT && !isHeld();
            if (!p.standIn) {
                p.standIn = true;
                p.limp = false;
                p.stops++;
                startPilot(p.pilot, now());
            }
            p.bridged++;
            var force = getForce();
            if (force != com.hmbre.nullboss.force.NullForce.NONE
                    && p.pilot.clock() - this.entityData.get(FORCE_START) >= force.duration) {
                this.entityData.set(FORCE, (byte) 0);
                force = com.hmbre.nullboss.force.NullForce.NONE;
            }
            boolean free = fight && force == com.hmbre.nullboss.force.NullForce.NONE;
            p.pilot.step(free, free, !attacksWithoutMotion());
            followPilot(p.pilot, free);
            setDeltaMovement(Vec3.ZERO);
            this.bossEvent.setProgress(integrity());
        } catch (RuntimeException e) {
        }
    }

    /** Hands the body to the pilot as it is; attacks under way go on for the eye. Both sides. */
    public final void startPilot(NullAutopilot pilot, int time) {
        pilot.begin(getX(), getY(), getZ(), getYRot(), time, getPhase(), attackSlots());
        for (int i = 0; i < attackSlots(); i++) {
            NullAttack a = attackIn(i);
            if (a != NullAttack.NONE) {
                pilot.adopt(i, a, this.entityData.get(ATTACK_START.get(i)), this.entityData.get(ATTACK_WINDUP.get(i)));
            }
        }
    }

    /** Copies place, direction and shown attacks from the pilot. Both sides. */
    public final void followPilot(NullAutopilot pilot, boolean move) {
        if (move) {
            setPos(pilot.x(), pilot.y(), pilot.z());
            setYRot(pilot.yaw());
            this.yBodyRot = pilot.yaw();
            this.yHeadRot = pilot.yaw();
        }
        for (int i = 0; i < attackSlots(); i++) {
            NullAttack a = pilot.attack(i);
            NullAttack mine = attackIn(i);
            this.showOnly |= 1 << i;
            if (a == NullAttack.NONE) {
                if (mine != NullAttack.NONE) {
                    this.entityData.set(ATTACK.get(i), (byte) 0);
                }
            } else if (mine != a || this.entityData.get(ATTACK_START.get(i)) != pilot.start(i)) {
                float[] at = pilot.pos(i);
                float[] to = pilot.dir(i);
                this.entityData.set(ATTACK_START.get(i), pilot.start(i));
                this.entityData.set(ATTACK_WINDUP.get(i), pilot.windup(i));
                this.entityData.set(ATTACK_POS.get(i), new Vector3f(at[0], at[1], at[2]));
                this.entityData.set(ATTACK_DIR.get(i), new Vector3f(to[0], to[1], to[2]));
                this.entityData.set(ATTACK.get(i), (byte) a.ordinal());
            }
        }
    }

    /** Resets the brain to that of a Null that has just begun to fight; progress is kept. */
    private void forgetEverything(boolean everything) {
        try {
            this.cooldown = 20;
            this.phaseShift = 0;
            this.dashTicks = 0;
            this.dashCooldown = 60;
            this.blinkCooldown = 160;
            this.flyRetarget = 0;
            this.targetSpeed = 0.0F;
            this.targetRecede = 0.0F;
            this.lastTargetPos = null;
            this.hitOnce = null;
            this.captured = null;
            this.rainPending = null;
            this.recent = null;
            this.dashDir = null;
            if (everything) {
                this.forceCtl = null;
                this.notices = null;
            }
            repairWorkState();
            aim(null);
            getNavigation().stop();
        } catch (RuntimeException e) {
        }
    }

    /**
     * It flies from phase 3 on. Derived instead of written: the flag can be cleared from outside,
     * and the guards refuse every synced TRUE on a protected body, the Null's own ones included.
     */
    @Override
    public boolean isNoGravity() {
        NullState state = getState();
        return (state == NullState.FIGHT || state == NullState.DYING) && getPhase() >= 3
                || state == NullState.FIGHT && (this.overVoid || this.wings > 0);
    }

    /** The ground was taken away: nothing but the void below. It flies until there is some again. */
    /** What it is after. Only itself decides that: others may write to the target every mob has. */
    @Nullable
    private LivingEntity prey;

    private void aim(@Nullable LivingEntity target) {
        this.prey = target;
        if (super.getTarget() != target) {
            super.setTarget(target); // for those who want to know
        }
    }

    @Override
    @Nullable
    public LivingEntity getTarget() {
        return this.prey;
    }

    @Override
    public void setTarget(@Nullable LivingEntity target) {
    }

    private boolean overVoid;
    /** Ticks it goes on flying although its phase would let it walk. */
    private int wings;

    /** What is up in the air, or on top of something, cannot be reached on foot. */
    private void lookUp(@Nullable LivingEntity target) {
        if (target instanceof NullFoe || target != null && target.getY() - groundUnder(this) > 4.0D) {
            this.wings = 60;
        } else if (this.wings > 0) {
            this.wings--;
        }
    }

    private void lookBelow() {
        if (onGround() || !this.overVoid && getY() >= getOrigin().getY() - 1.0D) {
            this.overVoid = false;
            return;
        }
        double down = getY() - this.level().getMinBuildHeight();
        this.overVoid = down <= 0.0D
                || this.level().noCollision(this, getBoundingBox().expandTowards(0.0D, -down, 0.0D));
    }

    private void repairWorkState() {
        if (this.hitOnce == null || this.hitOnce.size() != ATTACK_SLOTS || this.hitOnce.contains(null)) {
            this.hitOnce = new ArrayList<>();
            for (int i = 0; i < ATTACK_SLOTS; i++) {
                this.hitOnce.add(new HashSet<>());
            }
        }
        if (this.captured == null || this.captured.size() != ATTACK_SLOTS || this.captured.contains(null)) {
            this.captured = new ArrayList<>();
            for (int i = 0; i < ATTACK_SLOTS; i++) {
                this.captured.add(new ArrayList<>());
            }
        }
        if (this.rainPending == null) {
            this.rainPending = new ArrayList<>();
        }
        if (this.recent == null || this.recent.length != 2) {
            this.recent = new NullAttack[]{NullAttack.NONE, NullAttack.NONE};
        }
        if (this.dashDir == null) {
            this.dashDir = Vec3.ZERO;
        }
        if (this.notices == null) {
            this.notices = new NullNoticeBatch();
        }
        if (this.forceCtl == null) {
            this.forceCtl = newForceControl();
        }
        if (this.bossEvent == null) {
            this.bossEvent = newBar();
        }
        if (!Float.isFinite(this.threat)) {
            this.threat = 0.0F;
        }
        if (!Float.isFinite(this.stripCarry)) {
            this.stripCarry = 0.0F;
        }
        if (!Double.isFinite(this.flyAngle + this.flyHeight + this.flyRadius)) {
            this.flyAngle = 0.0D;
            this.flyHeight = 3.0D;
            this.flyRadius = 4.0D;
        }
    }

    /** @param alone without the ordinary tick of the game, which somebody else keeps from working */
    private void tickBody(boolean alone) {
        if (this.level().isClientSide) {
            super.tick();
        } else {
            shedEffects();
            shedGoals();
            this.stepped = false;
            if (alone) {
                skipTick();
            } else {
                super.tick();
            }
            if (!this.stepped && !isRemoved()) {
                moveAlone();
            }
        }
        if (getState() == NullState.DYING) {
            this.deathTime = Math.min(NullState.DYING.duration, (int) stateTime(0.0F));
        } else {
            this.deathTime = 0;
        }
        if (!this.level().isClientSide) {
            this.notices.flush(this.tickCount, this::sendNotice);
            updateBarViewers();
            if (this.replacedErased && this.tickCount >= 2) {
                this.replacedErased = false;
                onRemovalRefused("Level.removeEntity()");
            }
            if (super.getHealth() < getMaxHealth() && this.tickCount > 1) {
                // the health is never lowered by the Null itself: someone wrote it directly
                this.entityData.set(DATA_HEALTH_ID, getMaxHealth());
                notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, "SynchedEntityData.set(HEALTH)");
                reportViolation("SynchedEntityData.set(HEALTH)", NullWrath.DEATH_WRITTEN);
            }
            boolean held = com.hmbre.override.OverrideSequence.isHeld(this);
            if (held != isHeld()) {
                this.entityData.set(HELD, (byte) (held ? 1 : 0));
            }
            if (held) {
                holdStill();
                return;
            }
            serverTick();
        }
    }

    /** OVERRIDE holds the Null: no movement, no attack, no state progress. */
    private void holdStill() {
        setDeltaMovement(Vec3.ZERO);
        getNavigation().stop();
        endAllAttacks();
        this.rainPending.clear();
        this.dashTicks = 0;
        // freeze the timelines: shift every start forward by one tick
        this.entityData.set(STATE_START, this.entityData.get(STATE_START) + 1);
        this.entityData.set(PHASE_START, this.entityData.get(PHASE_START) + 1);
        this.entityData.set(FORCE_START, this.entityData.get(FORCE_START) + 1);
        this.bossEvent.setProgress(integrity());
    }

    @Override
    protected boolean isImmobile() {
        return isHeld() || getState() != NullState.FIGHT || this.phaseShift > 0 || super.isImmobile();
    }

    @Override
    protected void customServerAiStep() {
        // FIGHT logic lives in serverTick (needs to run even while an attack locks movement).
    }

    private void serverTick() {
        if (!this.originSet) {
            if (this.tickCount > 5) {
                this.originSet = true; // cleared from outside: no second emergence
            } else {
                initOrigin();
            }
        }
        BlockPos origin = getOrigin();
        if (getY() < this.level().getMinBuildHeight() - 8) {
            teleportTo(origin.getX() + 0.5D, origin.getY() + 1, origin.getZ() + 0.5D);
            notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, "Entity.outOfWorld()");
        }
        lookBelow();
        if (this.knockbackNoticeCooldown > 0) {
            this.knockbackNoticeCooldown--;
        }
        if (this.sampleNoticeCooldown > 0) {
            this.sampleNoticeCooldown--;
        }

        NullState state = getState();
        if (state != NullState.DYING && NullMercy.leaves(this, pulse().grudge, now(), this.born)) {
            depart();
            return;
        }
        int t = now() - this.entityData.get(STATE_START);
        switch (state) {
            case EMERGE -> {
                acquireTarget(); // everyone near is an enemy from the moment it is summoned
                holdAtOrigin(origin);
                if (t == 1 || t == NullState.EM_EYES || t == NullState.EM_HANDS) {
                    playSound(SoundEvents.WARDEN_EMERGE, 2.0F, 0.6F + t * 0.002F);
                }
                if (t >= NullState.EMERGE.duration) {
                    setState(NullState.EXPAND);
                    playSound(SoundEvents.WARDEN_SONIC_BOOM, 4.0F, 0.5F);
                    playSound(SoundEvents.GENERIC_EXPLODE, 3.0F, 0.4F);
                }
            }
            case EXPAND -> {
                acquireTarget();
                holdAtOrigin(origin);
                if (t >= NullState.EXPAND.duration) {
                    setState(NullState.CORRUPT);
                }
            }
            case CORRUPT -> {
                acquireTarget();
                holdAtOrigin(origin);
                if (t >= NullState.CO_REVEAL && t <= NullState.CO_FULL) {
                    NullDomain.sweep(this, NullState.revealRadius(t));
                }
                if (t == NullState.CO_GLITCH) {
                    playSound(SoundEvents.BEACON_DEACTIVATE, 4.0F, 0.5F);
                }
                if (t == NullState.CO_REVEAL) {
                    playSound(SoundEvents.WARDEN_SONIC_BOOM, 4.0F, 0.6F);
                    playSound(SoundEvents.GENERIC_EXPLODE, 3.0F, 0.5F);
                }
                if (t >= NullState.CORRUPT.duration) {
                    setState(NullState.FIGHT);
                    this.entityData.set(PHASE_START, now());
                    playSound(SoundEvents.BEACON_ACTIVATE, 4.0F, 0.5F);
                    this.cooldown = 30;
                }
            }
            case FIGHT -> {
                answerViolations();
                if (this.forceCtl.tick()) {
                    forceHold();
                } else {
                    fightTick();
                }
            }
            case DYING -> {
                if (!this.baneDefeat || overrideOnly()) {
                    setState(NullState.FIGHT); // written from outside: it was not defeated
                    return;
                }
                setDeltaMovement(Vec3.ZERO);
                if (t >= NullState.DYING.duration) {
                    finish(true);
                    return;
                }
            }
        }

        this.bossEvent.setVisible(state == NullState.FIGHT || state == NullState.DYING && t < 30);
        this.bossEvent.setProgress(integrity());
        this.bossEvent.setColor(switch (getPhase()) {
            case 0, 1 -> BossEvent.BossBarColor.WHITE;
            case 2 -> BossEvent.BossBarColor.BLUE;
            case 3 -> BossEvent.BossBarColor.PINK;
            default -> BossEvent.BossBarColor.PURPLE;
        });
    }

    /** Beaten is who it came for: it lets go, and is gone a moment later. */
    private void depart() {
        if (now() < pulse().grudge.leaveAt) {
            aim(null);
            setDeltaMovement(Vec3.ZERO);
            getNavigation().stop();
            endAllAttacks();
            this.rainPending.clear();
            this.dashTicks = 0;
            return;
        }
        this.level().broadcastEntityEvent(this, EVENT_BLINK);
        playSound(SoundEvents.BEACON_DEACTIVATE, 4.0F, 0.5F);
        finish(false);
    }

    /** During a force attack the Null stops dead and only turns to watch. */
    protected void forceHold() {
        setDeltaMovement(Vec3.ZERO);
        getNavigation().stop();
        Player p = this.level().getNearestPlayer(this, 64.0D);
        if (p != null) {
            getLookControl().setLookAt(p, 4.0F, 4.0F);
        }
    }

    private void holdAtOrigin(BlockPos origin) {
        setDeltaMovement(Vec3.ZERO);
        if (distanceToSqr(origin.getX() + 0.5D, origin.getY(), origin.getZ() + 0.5D) > 0.01D) {
            noteOwnJump();
            setPos(origin.getX() + 0.5D, origin.getY(), origin.getZ() + 0.5D);
        }
        Player p = this.level().getNearestPlayer(this, 48.0D);
        if (p != null) {
            // AI is frozen while restricted: head and body turn together, slowly
            double dx = p.getX() - getX();
            double dz = p.getZ() - getZ();
            double dy = p.getEyeY() - getEyeY();
            float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            float pitch = (float) (-(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG));
            float n = Mth.approachDegrees(this.yBodyRot, yaw, 2.5F);
            setYRot(n);
            this.yHeadRot = n;
            this.yBodyRot = n;
            setXRot(Mth.approach(getXRot(), Mth.clamp(pitch, -30.0F, 30.0F), 2.0F));
        }
    }

    // =====================================================================================
    // Combat
    // =====================================================================================

    protected void fightTick() {
        this.fightTicks++;
        this.threat = Math.max(0.0F, this.threat - 0.03F);
        updatePhase();
        tickRainStrikes();

        if (this.phaseShift > 0) {
            this.phaseShift--;
            setDeltaMovement(Vec3.ZERO);
            getNavigation().stop();
            return;
        }

        acquireTarget();
        LivingEntity target = getTarget();
        trackTarget(target);

        NullAttack attack = getAttack();
        if (attack != NullAttack.NONE) {
            getNavigation().stop();
            if (target != null) {
                getLookControl().setLookAt(target, 30.0F, 30.0F);
            }
            tickAttack(attack, target);
            return;
        }

        if (target == null) {
            roam();
            return;
        }
        getLookControl().setLookAt(target, 30.0F, 30.0F);
        movement(target);

        if (this.cooldown > 0) {
            this.cooldown--;
        } else {
            startAttack(chooseAttack(target), target);
        }
    }

    /** Farther from its origin than this it does not go by itself. */
    private static final double TERRITORY = 26.0D;
    /** Where it goes while there is nobody to fight. */
    @Nullable
    private Vec3 way;
    private int wayTicks;

    /** Nobody to fight: it walks about its space, or drifts through it in the phases in which it flies. */
    protected void roam() {
        int phase = Mth.clamp(getPhase(), 0, 4);
        lookUp(null);
        boolean flies = phase >= 3 || this.overVoid || this.wings > 0 || attacksWithoutMotion();
        this.wayTicks--;
        if (this.way == null) {
            if (!flies) {
                getNavigation().stop();
            }
            if (this.wayTicks <= 0) {
                this.way = pickWay(flies);
                this.wayTicks = this.way == null ? 20 : flies ? 140 : 200;
                if (this.way != null && !flies && !getNavigation().moveTo(this.way.x, this.way.y, this.way.z, SPEED[phase] * 0.7D)) {
                    this.way = null;
                    this.wayTicks = 10;
                }
            }
        }
        boolean over = this.way != null && (this.wayTicks <= 0
                || (flies ? this.way.distanceToSqr(position()) < 4.0D
                || this.wayTicks < 120 && (this.horizontalCollision || this.verticalCollision && this.way.y > getY()) : getNavigation().isDone()));
        if (over) {
            this.way = null;
            this.wayTicks = flies ? 0 : 20 + this.random.nextInt(50); // it stands and looks for a while
        }
        if (!flies) {
            if (this.way != null) {
                getLookControl().setLookAt(this.way.x, this.way.y + getEyeHeight(), this.way.z, 10.0F, 10.0F);
            }
            return;
        }
        getNavigation().stop();
        Vec3 to = this.way == null ? Vec3.ZERO : this.way.subtract(position());
        double len = to.length();
        Vec3 want = len < 0.05D ? Vec3.ZERO : to.scale(Math.min(0.13D * speedScale(phase), len * 0.2D) / len);
        want = want.add(0, Math.sin(this.tickCount * 0.12D) * 0.02D, 0);
        Vec3 v = getDeltaMovement();
        setDeltaMovement(v.add(want.subtract(v).scale(0.12D)));
        this.hasImpulse = true;
        if (len > 1.0D) {
            float yaw = Mth.approachDegrees(getYRot(), (float) (Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG) - 90.0F, 8.0F);
            setYRot(yaw);
            this.yBodyRot = yaw;
            this.yHeadRot = yaw;
        }
    }

    @Nullable
    private Vec3 pickWay(boolean flies) {
        BlockPos o = getOrigin();
        for (int i = 0; i < 8; i++) {
            double a = this.random.nextDouble() * Math.PI * 2.0D;
            double r = 5.0D + this.random.nextDouble() * (TERRITORY - 5.0D);
            int x = Mth.floor(o.getX() + Math.cos(a) * r);
            int z = Mth.floor(o.getZ() + Math.sin(a) * r);
            if (Math.hypot(x - getX(), z - getZ()) < 4.0D || !this.level().hasChunk(x >> 4, z >> 4)) {
                continue;
            }
            if (flies) {
                Vec3 floor = standing(x, o.getY(), z);
                return new Vec3(x + 0.5D, (floor == null ? o.getY() : floor.y) + 2.5D + this.random.nextDouble() * 6.0D, z + 0.5D);
            }
            Vec3 floor = standing(x, getBlockY(), z);
            if (floor != null) {
                return floor;
            }
        }
        return null;
    }

    /** Room to stand near this height. Not the top of the column: there may be a roof over it. */
    @Nullable
    private Vec3 standing(int x, int near, int z) {
        for (int y = near + 6; y >= near - 8; y--) {
            AABB box = getDimensions(getPose()).makeBoundingBox(x + 0.5D, y, z + 0.5D);
            if (this.level().noCollision(this, box) && !this.level().noCollision(this, box.move(0.0D, -1.0D, 0.0D))) {
                return new Vec3(x + 0.5D, y, z + 0.5D);
            }
        }
        return null;
    }

    /** Players are looked for this far away, everything else as well as long as it can be seen. */
    private static final double SIGHT = 64.0D;
    /** What is hidden behind blocks is only noticed this near. */
    private static final double HEARING = 20.0D;

    private boolean isEnemy(LivingEntity e) {
        return isVictim(e) && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand)
                && e.level() == this.level() && distanceToSqr(e) <= SIGHT * SIGHT;
    }

    /**
     * Everything alive is an enemy. Whoever attacks it by illegitimate means comes first, then whoever
     * has just hit it. Otherwise the nearest one is chosen, one in plain sight before one behind
     * blocks, and it stays with its choice until another is clearly nearer.
     */
    protected void acquireTarget() {
        LivingEntity now = getTarget();
        LivingEntity first = pulse().grudge.offender(this, now());
        if (first == null) {
            first = pulse().grudge.attacker(this, now());
        }
        if (first != null) {
            aim(first);
            return;
        }
        LivingEntity foe = NullFoes.nearest(this);
        boolean lost = now instanceof NullFoe ? now != foe : now != null && !isEnemy(now);
        if (!lost && this.tickCount % 10 != 0) {
            return;
        }
        List<LivingEntity> near = this.level().getEntitiesOfClass(LivingEntity.class,
                getBoundingBox().inflate(SIGHT), this::isEnemy);
        near.sort(java.util.Comparator.comparingDouble(this::distanceToSqr));
        LivingEntity best = null;
        double least = Double.MAX_VALUE;
        for (LivingEntity e : near) {
            double dist = distanceTo(e);
            if (dist * 0.6D >= least) {
                break; // the rest is farther still
            }
            boolean seen = hasLineOfSight(e);
            if (!seen && dist > HEARING && !(e instanceof Player)) {
                continue;
            }
            double score = dist * (seen ? 1.0D : 2.0D) * (e == now ? 0.6D : 1.0D);
            if (score < least) {
                least = score;
                best = e;
            }
        }
        best = NullFoes.between(this, foe, best);
        if (best != now) {
            aim(best);
        }
    }

    /**
     * The forced target, else whoever attacks it by illegitimate means, else whoever has just hit it,
     * else the nearest player that can be fought.
     */
    /** A look across half the world, or at a place that is none, never ends. */
    @Override
    public boolean hasLineOfSight(Entity other) {
        double far = other == null ? Double.NaN : distanceToSqr(other.getX(), other.getEyeY(), other.getZ());
        return far <= 128.0D * 128.0D && Double.isFinite(getEyeY()) && super.hasLineOfSight(other);
    }

    /** Measures how the target moves: speed and whether it is running away. */
    protected void trackTarget(@Nullable LivingEntity target) {
        if (target == null) {
            this.lastTargetPos = null;
            return;
        }
        Vec3 p = target.position();
        double dist = distanceTo(target);
        if (this.lastTargetPos != null) {
            double sp = Math.hypot(p.x - this.lastTargetPos.x, p.z - this.lastTargetPos.z);
            this.targetSpeed = this.targetSpeed * 0.85F + (float) sp * 0.15F;
            this.targetRecede = this.targetRecede * 0.85F + (float) (dist - this.lastTargetDist) * 0.15F;
        }
        this.lastTargetPos = p;
        this.lastTargetDist = dist;
    }

    private void updatePhase() {
        float hp = integrity();
        int hpPhase = hp > 0.8F ? 0 : hp > 0.6F ? 1 : hp > 0.4F ? 2 : hp > 0.2F ? 3 : 4;
        int threatPhase = this.threat >= 220 ? 3 : this.threat >= 130 ? 2 : this.threat >= 55 ? 1 : 0;
        int timePhase = Math.min(2, this.fightTicks / 1200);
        int want = Math.max(hpPhase, Math.max(threatPhase, timePhase));
        int phase = getPhase();
        if (want > phase && this.phaseShift == 0 && getAttack() == NullAttack.NONE) {
            this.entityData.set(PHASE, (byte) (phase + 1));
            this.entityData.set(PHASE_START, now());
            this.phaseShift = 36;
            this.cooldown = 20;
            playSound(SoundEvents.ELDER_GUARDIAN_CURSE, 3.0F, 0.5F + phase * 0.1F);
        }
    }

    private void movement(LivingEntity target) {
        int phase = Mth.clamp(getPhase(), 0, 4);
        double desired = DESIRED[phase];
        float speed = SPEED[phase];
        double dist = distanceTo(target);
        lookUp(target);
        if (phase >= 3 || this.overVoid || this.wings > 0) {
            flyMovement(target, phase, desired, dist);
            return;
        }

        // late phases: straight-line dashes that close the gap instantly
        if (this.dashTicks > 0) {
            this.dashTicks--;
            double v = 0.7D + 0.18D * (phase - 3);
            setDeltaMovement(this.dashDir.x * v, getDeltaMovement().y, this.dashDir.z * v);
            this.hasImpulse = true;
            if (dist < desired) {
                this.dashTicks = 0;
            }
            return;
        }
        if (phase >= 3 && --this.dashCooldown <= 0 && dist > desired + 4.0D) {
            Vec3 d = target.position().subtract(position());
            this.dashDir = new Vec3(d.x, 0, d.z).normalize();
            this.dashTicks = 6;
            this.dashCooldown = phase >= 4 ? 34 : 52;
            playSound(SoundEvents.ENDERMAN_TELEPORT, 1.0F, 1.6F);
            this.level().broadcastEntityEvent(this, EVENT_BLINK);
            return;
        }

        if (dist > desired + 2.0D) {
            getNavigation().moveTo(target, speed);
        } else if (dist < desired - 2.0D && phase < 3) {
            Vec3 away = position().subtract(target.position()).normalize().scale(4.0D).add(position());
            getNavigation().moveTo(away.x, away.y, away.z, speed);
        } else {
            getNavigation().stop();
            if (this.tickCount % 60 == 0) {
                this.strafeDir = this.random.nextBoolean() ? 1 : -1;
            }
            getMoveControl().strafe(phase >= 3 ? 0.35F : 0.0F, this.strafeDir * (0.45F + phase * 0.12F));
        }

        if (phase >= 2) {
            if (--this.blinkCooldown <= 0) {
                this.blinkCooldown = switch (phase) {
                    case 2 -> 160 + this.random.nextInt(120);
                    case 3 -> 110 + this.random.nextInt(90);
                    default -> 60 + this.random.nextInt(60);
                };
                blink(target, desired);
            }
        }
    }

    /**
     * Phase 3+: free flight. The Null circles the target in the air at a changing slot (angle,
     * radius, height), and keeps diving straight at it.
     */
    protected void flyMovement(LivingEntity target, int phase, double desired, double dist) {
        getNavigation().stop();
        Vec3 aim = target.getEyePosition().subtract(0, 0.5D, 0);
        if (this.dashTicks > 0) {
            this.dashTicks--;
            double v = 0.95D + 0.25D * Math.max(0, phase - 3);
            setDeltaMovement(this.dashDir.scale(v));
            this.hasImpulse = true;
            faceTowards(aim);
            if (dist < 2.2D) {
                this.dashTicks = 0;
                setDeltaMovement(getDeltaMovement().scale(0.2D));
            }
            return;
        }
        if (--this.flyRetarget <= 0) {
            this.flyRetarget = 20 + this.random.nextInt(phase >= 4 ? 20 : 35);
            this.flyAngle = this.random.nextDouble() * Math.PI * 2.0D;
            this.flyRadius = desired + this.random.nextDouble() * (phase >= 4 ? 2.5D : 4.0D);
            this.flyHeight = (phase >= 4 ? 1.0D : 2.0D) + this.random.nextDouble() * 4.5D;
            if (this.random.nextFloat() < 0.35F) {
                this.strafeDir = -this.strafeDir;
            }
        }
        if (--this.dashCooldown <= 0 && dist > 3.5D) {
            // dive: straight at the target, a little past where it is now
            Vec3 lead = aim.add(target.getDeltaMovement().scale(4.0D));
            this.dashDir = lead.subtract(position().add(0, getBbHeight() * 0.5D, 0)).normalize();
            this.dashTicks = Math.min(12, (int) (dist / 0.9D) + 2);
            this.dashCooldown = phase >= 4 ? 22 + this.random.nextInt(14) : 36 + this.random.nextInt(20);
            playSound(SoundEvents.ENDERMAN_TELEPORT, 1.0F, 1.6F);
            this.level().broadcastEntityEvent(this, EVENT_BLINK);
            return;
        }
        this.flyAngle += this.strafeDir * (0.035D + phase * 0.008D);
        Vec3 want = target.position().add(Math.cos(this.flyAngle) * this.flyRadius, this.flyHeight,
                Math.sin(this.flyAngle) * this.flyRadius);
        // never sink into the ground below the slot
        double ground = this.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(want.x), Mth.floor(want.z));
        if (want.y < ground + 1.0D) {
            want = new Vec3(want.x, ground + 1.0D, want.z);
        }
        Vec3 to = want.subtract(position());
        double len = to.length();
        double max = 0.22D * speedScale(phase);
        Vec3 desiredVel = len > 0.05D ? to.scale(Math.min(max, len * 0.3D) / len) : Vec3.ZERO;
        // a slow bob so it never hangs perfectly still
        desiredVel = desiredVel.add(0, Math.sin(this.tickCount * 0.12D) * 0.02D, 0);
        Vec3 v = getDeltaMovement();
        setDeltaMovement(v.add(desiredVel.subtract(v).scale(0.3D)));
        this.hasImpulse = true;
        faceTowards(aim);
        if (--this.blinkCooldown <= 0) {
            this.blinkCooldown = phase >= 4 ? 70 + this.random.nextInt(60) : 110 + this.random.nextInt(80);
            blink(target, desired);
        }
    }

    private static float speedScale(int phase) {
        return SPEED[Mth.clamp(phase, 0, 4)];
    }

    private void faceTowards(Vec3 p) {
        double dx = p.x - getX();
        double dz = p.z - getZ();
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        setYRot(yaw);
        this.yBodyRot = yaw;
        this.yHeadRot = yaw;
    }

    private void blink(LivingEntity target, double distance) {
        if (isNoGravity()) {
            // airborne: reappear anywhere around the target, above it
            for (int i = 0; i < 12; i++) {
                double a = this.random.nextDouble() * Math.PI * 2.0D;
                double x = target.getX() + Math.cos(a) * distance;
                double z = target.getZ() + Math.sin(a) * distance;
                double y = target.getY() + 1.5D + this.random.nextDouble() * 3.5D;
                AABB box = getDimensions(getPose()).makeBoundingBox(x, y, z);
                if (!this.level().noCollision(this, box)) {
                    continue;
                }
                this.level().broadcastEntityEvent(this, EVENT_BLINK);
                teleportTo(x, y, z);
                playSound(SoundEvents.ENDERMAN_TELEPORT, 1.5F, 0.4F);
                return;
            }
            return;
        }
        for (int i = 0; i < 12; i++) {
            double a = this.random.nextDouble() * Math.PI * 2.0D;
            double x = target.getX() + Math.cos(a) * distance;
            double z = target.getZ() + Math.sin(a) * distance;
            int y = this.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(x), Mth.floor(z));
            if (Math.abs(y - target.getY()) > 4) {
                continue;
            }
            AABB box = getDimensions(getPose()).makeBoundingBox(x, y, z);
            if (!this.level().noCollision(this, box)) {
                continue;
            }
            this.level().broadcastEntityEvent(this, EVENT_BLINK);
            teleportTo(x, y, z);
            playSound(SoundEvents.ENDERMAN_TELEPORT, 1.5F, 0.4F);
            return;
        }
    }

    @Override
    public void handleEntityEvent(byte id) {
        if (id == EVENT_BLINK) {
            this.clientBlinkTick = this.tickCount;
            this.clientBlinkX = getX();
            this.clientBlinkY = getY();
            this.clientBlinkZ = getZ();
            return;
        }
        super.handleEntityEvent(id);
    }

    /**
     * Height the plane attacks (DIMENSIONAL GRID, REALITY OVERWRITE) unfold at: the Null space
     * floor, or the target's own height when it is in the air - they reach it up there too.
     */
    private double attackPlane(@Nullable LivingEntity target) {
        double floor = getOrigin().getY();
        if (target == null) {
            return isNoGravity() ? Math.max(floor, getY() - 1.0D) : floor;
        }
        double g = groundUnder(target);
        boolean airborne = target.getY() - g > 1.5D;
        return airborne ? target.getY() : Math.max(floor, Math.min(g, target.getY()));
    }

    private double groundUnder(Entity e) {
        int h = this.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, e.getBlockX(), e.getBlockZ());
        return Math.min(h, e.getY());
    }

    /**
     * Situational attack choice: distance, whether the target is airborne, moving fast or
     * running away all shift the weights.
     */
    private NullAttack chooseAttack(LivingEntity target) {
        int phase = getPhase();
        double dist = distanceTo(target);
        boolean airborne = !target.onGround() && target.getY() - groundUnder(target) > 1.0D;
        boolean fast = this.targetSpeed > 0.18F;
        boolean fleeing = this.targetRecede > 0.08F;
        boolean still = this.targetSpeed < 0.04F;
        int crowd = this.level().getEntitiesOfClass(Player.class, getBoundingBox().inflate(24.0D),
                p -> !p.isSpectator() && p.isAlive()).size();

        List<NullAttack> pool = new ArrayList<>();
        List<Integer> weights = new ArrayList<>();
        for (NullAttack a : NullAttack.values()) {
            if (a == NullAttack.NONE || a.minPhase > phase) {
                continue;
            }
            int w = switch (a) {
                case MELEE -> dist < 3.2D ? 9 : (isNoGravity() && dist < 5.0D ? 5 : 0);
                case GLITCH_BURST -> dist < 5.0D ? 7 : (dist < 9.0D ? 3 : 0);
                case DATA_SPIKE -> (airborne ? 8 : 4) + (dist > 4.0D && dist < 16.0D ? 2 : 0) + (still ? 2 : 0);
                case BINARY_BEAM -> (dist > 7.0D ? 6 : 1) + (still ? 3 : 0) + (airborne ? 2 : 0);
                case BINARY_ORBIT -> (dist > 5.0D && dist < 22.0D ? 5 : 1) + (fast ? 4 : 0) + (airborne ? 2 : 0);
                case DATA_PRISON -> fast ? 6 : 3;
                case WORLD_CORRUPTION -> (airborne ? 1 : 4) + (crowd > 1 ? 3 : 0);
                case DIMENSIONAL_GRID -> (dist > 8.0D ? 4 : 2) + (crowd > 1 ? 2 : 0) + (airborne ? 2 : 0);
                case DATA_RAIN -> (dist > 10.0D ? 5 : 2) + (fleeing ? 4 : 0) + (crowd > 1 ? 2 : 0);
                case NULL_FIELD -> dist < 8.0D ? 5 : (fleeing ? 3 : 1);
                case REALITY_OVERWRITE -> this.fightTicks >= this.overwriteReadyAt ? 4 : 0;
                default -> 0;
            };
            if (a != NullAttack.MELEE && (a == this.recent[0] || a == this.recent[1])) {
                w = w / 3;
            }
            if (w > 0) {
                pool.add(a);
                weights.add(w);
            }
        }
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        if (total <= 0) {
            return NullAttack.GLITCH_BURST;
        }
        int roll = this.random.nextInt(total);
        for (int i = 0; i < pool.size(); i++) {
            roll -= weights.get(i);
            if (roll < 0) {
                return pool.get(i);
            }
        }
        return pool.get(0);
    }

    /** Starts an attack. Public for the debug command. */
    public void startAttack(NullAttack attack, @Nullable LivingEntity target) {
        if (attack == NullAttack.NONE) {
            return;
        }
        int windup = Math.max(4, Math.round(attack.windup * NullAttack.windupScale(getPhase())));
        Vec3 pos = position();
        Vec3 eye = getEyePosition();
        Vec3 dir = target != null ? target.getEyePosition().subtract(eye).normalize() : getLookAngle();
        switch (attack) {
            case GLITCH_BURST -> pos = target != null && distanceTo(target) < 10.0D ? target.position() : position();
            case DATA_PRISON, DATA_RAIN -> pos = target != null ? target.position() : position();
            case DIMENSIONAL_GRID -> {
                Vec3 c = target != null ? target.position() : position();
                float half = NullAttack.GRID_N * NullAttack.GRID_CELL * 0.5F;
                pos = new Vec3(Math.floor(c.x - half), attackPlane(target), Math.floor(c.z - half));
            }
            case DATA_SPIKE -> {
                LivingEntity t = target != null ? target : this;
                double ground = groundUnder(t);
                pos = new Vec3(t.getX(), ground, t.getZ());
                double height = Math.max(2.6D, (t.getY() - ground) + 1.8D);
                dir = new Vec3(height, 0, 0);
            }
            case BINARY_ORBIT -> {
                pos = target != null ? target.getEyePosition().subtract(0, 0.4, 0) : eye.add(getLookAngle().scale(6));
                dir = new Vec3(getPhase() >= 4 ? 8 : 6, 0, 0);
            }
            case REALITY_OVERWRITE -> {
                Vec3 c = target != null && target.distanceTo(this) < 14.0D ? target.position() : position();
                pos = new Vec3(c.x, attackPlane(target), c.z);
                this.overwriteReadyAt = this.fightTicks + 700;
            }
            default -> { }
        }
        this.showOnly &= ~(1 << this.slot);
        this.entityData.set(ATTACK.get(this.slot), (byte) attack.ordinal());
        this.entityData.set(ATTACK_START.get(this.slot), now());
        this.entityData.set(ATTACK_WINDUP.get(this.slot), windup);
        this.entityData.set(ATTACK_POS.get(this.slot), new Vector3f((float) pos.x, (float) pos.y, (float) pos.z));
        this.entityData.set(ATTACK_DIR.get(this.slot), new Vector3f((float) dir.x, (float) dir.y, (float) dir.z));
        repairWorkState();
        this.hitOnce.get(this.slot).clear();
        this.captured.get(this.slot).clear();
        this.recent[1] = this.recent[0];
        this.recent[0] = attack;
        if (attack == NullAttack.MELEE) {
            swing(InteractionHand.MAIN_HAND);
        }
        if (attack == NullAttack.REALITY_OVERWRITE) {
            playSound(SoundEvents.BEACON_DEACTIVATE, 4.0F, 0.4F);
        }
    }

    private void endAllAttacks() {
        for (int i = 0; i < ATTACK_SLOTS; i++) {
            this.slot = i;
            if (getAttack() != NullAttack.NONE) {
                endAttack(getAttack());
            }
        }
        this.slot = 0;
    }

    private void endAttack(NullAttack attack) {
        this.entityData.set(ATTACK.get(this.slot), (byte) 0);
        int phase = getPhase();
        this.cooldown = Math.max(10, Math.round(attack.cooldown * (1.0F - phase * 0.12F)));
        if (phase >= 3) {
            this.cooldown = Math.round(this.cooldown * 0.7F);
        }
        if (phase >= 4 && this.random.nextFloat() < 0.5F) {
            this.cooldown = 8;
        }
        this.captured.get(this.slot).clear();
    }

    protected void tickAttack(NullAttack attack, @Nullable LivingEntity target) {
        int t = now() - this.entityData.get(ATTACK_START.get(this.slot));
        int w = getAttackWindup();
        if ((this.showOnly & 1 << this.slot) != 0) {
            // begun by the autopilot: it only runs out
            if (!attacksWithoutMotion()) {
                setDeltaMovement(0, isNoGravity() ? getDeltaMovement().y * 0.6D : getDeltaMovement().y, 0);
            }
            if (t < 0 || t >= w + attack.active) {
                endAttack(attack);
            }
            return;
        }
        if (attacksWithoutMotion()) {
            // attacks never touch its movement
        } else if (attack != NullAttack.MELEE) {
            setDeltaMovement(0, isNoGravity() ? getDeltaMovement().y * 0.6D : getDeltaMovement().y, 0);
        } else if (isNoGravity() && target != null) {
            // airborne melee: lunge into reach
            Vec3 to = target.getEyePosition().subtract(0, 0.6D, 0).subtract(position());
            if (to.length() > 1.6D) {
                setDeltaMovement(to.normalize().scale(0.45D));
            }
        }
        Vec3 pos = getAttackPos();
        switch (attack) {
            case MELEE -> {
                if (t == w && target != null && distanceTo(target) < (isNoGravity() ? 4.2D : 3.4D)) {
                    NullWrath.strike(this, target, 9.0F);
                }
            }
            case GLITCH_BURST -> {
                if (t == w) {
                    playSound(SoundEvents.GENERIC_EXPLODE, 1.6F, 1.6F);
                    for (LivingEntity e : victims(pos, 4.5D)) {
                        NullWrath.strike(this, e, 9.0F);
                        Vec3 push = e.position().subtract(pos).normalize();
                        e.knockback(1.1D, -push.x, -push.z);
                    }
                }
            }
            case BINARY_BEAM -> tickBeam(t, w, target);
            case DATA_PRISON -> tickPrison(t, w, pos, attack);
            case WORLD_CORRUPTION -> {
                if (t >= w) {
                    double r = corruptionRadius(t, w);
                    for (LivingEntity e : victims(pos, r + 2.0D)) {
                        double hd = Math.sqrt(e.distanceToSqr(pos.x, e.getY(), pos.z));
                        boolean grounded = e.onGround() || e.getY() - getOrigin().getY() < 0.6D;
                        if (Math.abs(hd - r) < 1.1D && grounded && this.hitOnce.get(this.slot).add(e.getUUID())) {
                            NullWrath.strike(this, e, 10.0F);
                            e.setDeltaMovement(e.getDeltaMovement().add(0, 0.55D, 0));
                            e.hurtMarked = true;
                        }
                    }
                }
            }
            case DIMENSIONAL_GRID -> {
                for (int k = 0; k < NullAttack.GRID_WAVES; k++) {
                    if (t == w + k * NullAttack.GRID_WAVE_GAP) {
                        collapseGridWave(pos, k);
                    }
                }
            }
            case NULL_FIELD -> tickField(t, w, pos);
            case DATA_SPIKE -> tickSpikes(t, w, pos);
            case BINARY_ORBIT -> tickOrbit(t, w, target);
            case DATA_RAIN -> tickRain(t, w, pos, target);
            case REALITY_OVERWRITE -> tickOverwrite(t, w, pos, attack);
            default -> { }
        }
        if (t >= w + attack.active) {
            endAttack(attack);
        }
    }

    private void tickBeam(int t, int w, @Nullable LivingEntity target) {
        Vec3 eye = getEyePosition();
        if (t < w - 8 && target != null) {
            Vec3 want = target.getEyePosition().subtract(eye).normalize();
            Vec3 cur = getAttackDir();
            Vec3 dir = cur.scale(0.75D).add(want.scale(0.25D)).normalize();
            this.entityData.set(ATTACK_DIR.get(this.slot), new Vector3f((float) dir.x, (float) dir.y, (float) dir.z));
        }
        if (t == w - 8 || (t < w - 8 && t % 2 == 0)) {
            Vec3 dir = getAttackDir();
            double len = 40.0D;
            if (dir.y < -0.01D) {
                double tp = (getOrigin().getY() - eye.y) / dir.y;
                if (tp > 0 && tp < len) {
                    len = tp;
                }
            }
            Vec3 hit = eye.add(dir.scale(len));
            this.entityData.set(ATTACK_POS.get(this.slot), new Vector3f((float) hit.x, (float) hit.y, (float) hit.z));
        }
        if (t == w) {
            playSound(SoundEvents.WARDEN_SONIC_BOOM, 3.0F, 1.4F);
        }
        if (t >= w && t < w + 26 && (t - w) % 4 == 0) {
            Vec3 end = getAttackPos();
            double grow = Math.min(1.0D, (t - w + 1) / 4.0D);
            Vec3 tip = eye.add(end.subtract(eye).scale(grow));
            AABB box = new AABB(eye, tip).inflate(1.6D);
            for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
                if (distToSegment(e.getBoundingBox().getCenter(), eye, tip) < 1.4D) {
                    NullWrath.strike(this, e, 6.0F);
                }
            }
        }
        if (t == w + 24) {
            Vec3 end = getAttackPos();
            for (LivingEntity e : victims(end, 4.5D)) {
                NullWrath.strike(this, e, 10.0F);
            }
            playSound(SoundEvents.GENERIC_EXPLODE, 2.5F, 0.7F);
        }
    }

    private void tickPrison(int t, int w, Vec3 pos, NullAttack attack) {
        if (t == w) {
            for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class,
                    new AABB(pos, pos).inflate(2.6D, 3.0D, 2.6D), this::isVictim)) {
                if (Math.hypot(e.getX() - pos.x, e.getZ() - pos.z) < 2.6D) {
                    this.captured.get(this.slot).add(e.getUUID());
                }
            }
            playSound(SoundEvents.IRON_DOOR_CLOSE, 2.0F, 0.5F);
        }
        if (t > w && !this.captured.get(this.slot).isEmpty() && this.level() instanceof ServerLevel sl) {
            for (UUID id : this.captured.get(this.slot)) {
                Entity e = sl.getEntity(id);
                if (!(e instanceof LivingEntity le) || !le.isAlive()) {
                    continue;
                }
                if (Math.hypot(le.getX() - pos.x, le.getZ() - pos.z) > 0.8D) {
                    le.teleportTo(pos.x, le.getY(), pos.z);
                }
                le.setDeltaMovement(0, Math.min(0, le.getDeltaMovement().y), 0);
                le.hurtMarked = true;
                if (t == w + attack.active - 4) {
                    NullWrath.strike(this, le, 13.0F);
                }
            }
        }
    }

    private void collapseGridWave(Vec3 corner, int wave) {
        long[] bits = NullAttack.gridWave(this.entityData.get(ATTACK_START.get(this.slot)), wave);
        float cell = NullAttack.GRID_CELL;
        int n = NullAttack.GRID_N;
        AABB box = new AABB(corner.x, corner.y - 2, corner.z, corner.x + n * cell, corner.y + 6, corner.z + n * cell);
        for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
            int cx = Mth.floor((e.getX() - corner.x) / cell);
            int cz = Mth.floor((e.getZ() - corner.z) / cell);
            if (cx < 0 || cz < 0 || cx >= n || cz >= n) {
                continue;
            }
            if (NullAttack.gridHas(bits, cz * n + cx)) {
                NullWrath.strike(this, e, 12.0F);
                e.setDeltaMovement(e.getDeltaMovement().add(0, 0.7D, 0));
                e.hurtMarked = true;
            }
        }
        playSound(SoundEvents.GLASS_BREAK, 2.5F, 0.5F + wave * 0.15F);
    }

    /** Radius of the WORLD CORRUPTION wave (expansion: ease-out). Shared with the client. */
    public static float corruptionRadius(float t, int w) {
        if (t < w) {
            return 0.0F;
        }
        float u = NullEase.clamp01((t - w) / NullAttack.WORLD_CORRUPTION.active);
        return 40.0F * (1.0F - (1.0F - u) * (1.0F - u));
    }

    /**
     * Radius of NULL FIELD at the given attack time. Shared with the client.
     * Expansion eases out, contraction eases in.
     */
    public static float fieldRadius(float t, int w) {
        if (t < w) {
            return 0.0F;
        }
        float u = t - w;
        if (u < 30) {
            return 11.0F * NullEase.outCubic(u / 30.0F);
        }
        if (u < 70) {
            return 11.0F;
        }
        return 11.0F * (1.0F - NullEase.inCubic((u - 70) / 26.0F));
    }

    private void tickField(int t, int w, Vec3 pos) {
        float r = fieldRadius(t, w);
        if (r <= 0.1F) {
            return;
        }
        for (LivingEntity e : victims(pos, r)) {
            Vec3 to = pos.subtract(e.position());
            double d = to.length();
            if (d > 0.3D) {
                e.setDeltaMovement(e.getDeltaMovement().add(to.normalize().scale(0.045D)));
                e.hurtMarked = true;
            }
            if (t % 10 == 0) {
                NullWrath.strike(this, e, d < 2.5D ? 5.0F : 3.0F);
            }
        }
    }

    // ---- DATA SPIKE ----

    private void tickSpikes(int t, int w, Vec3 base) {
        float[][] layout = NullAttack.spikeLayout(this.entityData.get(ATTACK_START.get(this.slot)));
        float mainH = (float) getAttackDir().x;
        for (int k = 0; k < layout.length; k++) {
            int erupt = w + (int) layout[k][2];
            if (t != erupt + 1) {
                continue;
            }
            double x = base.x + layout[k][0];
            double z = base.z + layout[k][1];
            double h = mainH * layout[k][3];
            AABB box = new AABB(x - 0.9, base.y - 0.5, z - 0.9, x + 0.9, base.y + h, z + 0.9);
            for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
                if (this.hitOnce.get(this.slot).add(e.getUUID())) {
                    NullWrath.strike(this, e, 9.0F);
                    e.setDeltaMovement(e.getDeltaMovement().add(0, 0.6D, 0));
                    e.hurtMarked = true;
                }
            }
            if (k == 0) {
                playSound(SoundEvents.AMETHYST_CLUSTER_BREAK, 2.0F, 0.6F);
            }
        }
    }

    // ---- BINARY ORBIT ----

    private void tickOrbit(int t, int w, @Nullable LivingEntity target) {
        if (t < w && target != null) {
            // the orbs follow the target while circling it; the point is locked at the windup end
            Vec3 p = target.getEyePosition().subtract(0, 0.4, 0);
            this.entityData.set(ATTACK_POS.get(this.slot), new Vector3f((float) p.x, (float) p.y, (float) p.z));
        }
        if (t == w) {
            playSound(SoundEvents.ILLUSIONER_CAST_SPELL, 2.0F, 1.4F);
        }
        if (t == w + NullAttack.ORBIT_TRAVEL) {
            Vec3 c = getAttackPos();
            for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class,
                    new AABB(c, c).inflate(2.0D), this::isVictim)) {
                if (e.getBoundingBox().getCenter().distanceTo(c) < 2.0D) {
                    NullWrath.strike(this, e, 13.0F);
                    Vec3 push = e.position().subtract(position()).normalize();
                    e.knockback(0.8D, -push.x, -push.z);
                }
            }
            playSound(SoundEvents.GENERIC_EXPLODE, 1.5F, 1.5F);
        }
    }

    // ---- DATA RAIN ----

    private void tickRain(int t, int w, Vec3 center, @Nullable LivingEntity target) {
        int seed = this.entityData.get(ATTACK_START.get(this.slot));
        for (int k = 0; k < NullAttack.RAIN_STRIKES; k++) {
            int issue = w - NullAttack.RAIN_WARN + k * NullAttack.RAIN_GAP;
            if (t != issue) {
                continue;
            }
            Random r = new Random(seed * 17L + k * 101L);
            Vec3 focus = target != null ? target.position() : center;
            double x;
            double z;
            if (k % 3 == 0) {
                // aimed: where the target is now
                x = focus.x;
                z = focus.z;
            } else {
                Vec3 base = center.add(focus.subtract(center).scale(0.6));
                double a = r.nextDouble() * Math.PI * 2.0;
                double d = 2.0 + r.nextDouble() * 10.0;
                x = base.x + Math.cos(a) * d;
                z = base.z + Math.sin(a) * d;
            }
            double y = getOrigin().getY();
            this.rainPending.add(new double[]{x, y, z, now() + NullAttack.RAIN_WARN});
            toViewers(new NullFxPacket(getId(), NullFxPacket.RAIN_STRIKE, (float) x, (float) y, (float) z,
                            NullAttack.RAIN_WARN));
        }
    }

    protected void tickRainStrikes() {
        if (this.rainPending.isEmpty()) {
            return;
        }
        int now = now();
        for (int i = this.rainPending.size() - 1; i >= 0; i--) {
            double[] s = this.rainPending.get(i);
            if (now < s[3]) {
                continue;
            }
            this.rainPending.remove(i);
            AABB box = new AABB(s[0] - NullAttack.RAIN_RADIUS, s[1] - 2, s[2] - NullAttack.RAIN_RADIUS,
                    s[0] + NullAttack.RAIN_RADIUS, s[1] + 6, s[2] + NullAttack.RAIN_RADIUS);
            for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
                if (Math.hypot(e.getX() - s[0], e.getZ() - s[2]) < NullAttack.RAIN_RADIUS) {
                    NullWrath.strike(this, e, 8.0F);
                    e.setDeltaMovement(e.getDeltaMovement().add(0, 0.4D, 0));
                    e.hurtMarked = true;
                }
            }
            this.level().playSound(null, s[0], s[1], s[2], SoundEvents.AMETHYST_BLOCK_BREAK, SoundSource.HOSTILE, 1.6F, 0.5F);
        }
    }

    // ---- REALITY OVERWRITE ----

    private void tickOverwrite(int t, int w, Vec3 center, NullAttack attack) {
        float[][] regions = NullAttack.overwriteRegions(this.entityData.get(ATTACK_START.get(this.slot)));
        int shiftMid = w + NullAttack.OW_SHIFT + NullAttack.OW_SHIFT_LEN / 2;
        int collapse = w + attack.active - NullAttack.OW_COLLAPSE;
        if (t == w + NullAttack.OW_SHIFT) {
            playSound(SoundEvents.ENDERMAN_TELEPORT, 3.0F, 0.3F);
        }
        if (t == shiftMid) {
            // whoever stands inside a rewritten region is moved with it
            for (float[] r : regions) {
                double cx = center.x + r[0];
                double cz = center.z + r[1];
                AABB box = new AABB(cx - r[2], center.y - 3, cz - r[3], cx + r[2], center.y + 8, cz + r[3]);
                for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
                    double lx = e.getX() - cx;
                    double lz = e.getZ() - cz;
                    int q = (int) r[6];
                    for (int i = 0; i < q; i++) {
                        double tmp = lx;
                        lx = -lz;
                        lz = tmp;
                    }
                    e.teleportTo(cx + r[4] + lx, e.getY() + 0.2, cz + r[5] + lz);
                    NullWrath.strike(this, e, 6.0F);
                }
            }
        }
        if (t == collapse) {
            playSound(SoundEvents.WITHER_BREAK_BLOCK, 3.0F, 0.5F);
        }
        if (t == collapse + 6) {
            for (float[] r : regions) {
                double cx = center.x + r[0] + r[4];
                double cz = center.z + r[1] + r[5];
                boolean odd = ((int) r[6] & 1) == 1;
                double hw = odd ? r[3] : r[2];
                double hd = odd ? r[2] : r[3];
                AABB box = new AABB(cx - hw, center.y - 3, cz - hd, cx + hw, center.y + 8, cz + hd);
                for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class, box, this::isVictim)) {
                    if (this.hitOnce.get(this.slot).add(e.getUUID())) {
                        NullWrath.strike(this, e, 16.0F);
                        e.setDeltaMovement(e.getDeltaMovement().add(0, 0.8D, 0));
                        e.hurtMarked = true;
                    }
                }
            }
            playSound(SoundEvents.GENERIC_EXPLODE, 4.0F, 0.4F);
        }
    }

    private boolean isVictim(LivingEntity e) {
        if (e == this || e instanceof InvertedNullEntity || !e.isAlive()) {
            return false;
        }
        return !(e instanceof Player p) || !p.isSpectator()
                && (!p.isCreative() || pulse().grudge.involves(p.getUUID(), now()));
    }

    private List<LivingEntity> victims(Vec3 center, double radius) {
        List<LivingEntity> out = new ArrayList<>();
        for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class,
                new AABB(center, center).inflate(radius, radius + 2.0D, radius), this::isVictim)) {
            if (e.position().distanceTo(center) <= radius + e.getBbWidth() * 0.5D) {
                out.add(e);
            }
        }
        return out;
    }

    private static double distToSegment(Vec3 p, Vec3 a, Vec3 b) {
        Vec3 ab = b.subtract(a);
        double len2 = ab.lengthSqr();
        double u = len2 < 1e-6 ? 0 : Mth.clamp(p.subtract(a).dot(ab) / len2, 0, 1);
        return p.distanceTo(a.add(ab.scale(u)));
    }

    // =====================================================================================
    // Interference analysis (damage / knockback / removal)
    // =====================================================================================

    /** Spammed interferences leave as one counted notice per window (see NullNoticeBatch). */
    private NullNoticeBatch notices = new NullNoticeBatch();

    private void notice(byte kind, float value, Vec3 v, String text) {
        if (this.level().isClientSide) {
            return;
        }
        this.notices.post(this.tickCount, kind, value, v, text == null ? "" : text, this::sendNotice);
    }

    protected final void showBlocked(float amount) {
        notice(NullAnalysisPacket.DAMAGE, amount, Vec3.ZERO, "");
    }

    private static String clip(String s) {
        return s == null ? "" : s.length() > 80 ? s.substring(0, 80) : s;
    }

    /** Those who see it; the level does not know who that is while it is outside of its lists. */
    private void toViewers(Object packet) {
        if (!isOutside() || !(this.level() instanceof ServerLevel sl)) {
            ModPackets.CHANNEL.send(PacketDistributor.TRACKING_ENTITY.with(() -> this), packet);
            return;
        }
        for (ServerPlayer p : sl.players()) {
            if (inBarRange(p)) {
                ModPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), packet);
            }
        }
    }

    @Override
    protected void onOutside() {
        com.hmbre.agent.guard.Prot.registerBody(this, getId());
        GUARDED().add(this);
    }

    private void sendNotice(byte kind, int count, float value, Vec3 v, String text) {
        toViewers(new NullAnalysisPacket(getId(), kind, value, (float) v.x, (float) v.y, (float) v.z, text, count));
    }

    /**
     * The same refusal as HMB's hardened sparring bodies (H ability): no damage source is
     * accepted, not even void / generic kill. The single exception is a direct hit with a Bane of
     * Null weapon, which strips integrity triangles instead of touching the vanilla health.
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean[] out = new boolean[1];
        byOwnHand(() -> out[0] = hurt0(source, amount));
        return out[0];
    }

    private boolean hurt0(DamageSource source, float amount) {
        if (this.level().isClientSide) {
            return false;
        }
        if (getState() == NullState.DYING || isHeld()) {
            return false;
        }
        Entity attacker = source.getEntity();
        LivingEntity who = attacker instanceof LivingEntity l && !(l instanceof InvertedNullEntity) ? l : null;
        if (who != null) {
            pulse().grudge.hitBy(who, now());
        }
        if (attacker instanceof LivingEntity le && source.getDirectEntity() == attacker
                && NullEnchantments.baneLevel(le) > 0) {
            return baneHit(le, amount);
        }
        // refused: show the analysis of the interference
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            String m = source.getMsgId().contains("kill") ? "Entity.kill()" : "Entity.hurt(" + source.getMsgId() + ")";
            notice(NullAnalysisPacket.CRITICAL, amount, Vec3.ZERO, m);
            if (!source.is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)) {
                reportViolation(m, NullWrath.KILL, who);
            }
        } else if (!(amount <= 0) && attacker != null) {
            // every refused hit is counted; spam is merged into one display by the batch
            notice(NullAnalysisPacket.DAMAGE, amount, Vec3.ZERO, "");
            if (!(amount < NullWrath.ABSURD)) {
                // no weapon of the game does that; as much as a kill command, or no number at all
                reportViolation("LivingEntity.hurt(" + (amount < 1.0E7F ? String.valueOf((int) amount) : String.valueOf(amount))
                        + ")", amount < Float.MAX_VALUE * 0.5F ? NullWrath.ABSURD_DAMAGE : NullWrath.KILL, who);
            }
            if (this.invulnerableTime <= 0) {
                this.invulnerableTime = 10;
                if (getState() == NullState.FIGHT) {
                    this.threat += 4.0F;
                }
            }
        }
        return false;
    }

    protected boolean baneHit(LivingEntity attacker, float amount) {
        if (getState() != NullState.FIGHT || this.phaseShift > 0) {
            notice(NullAnalysisPacket.DAMAGE, amount, Vec3.ZERO, "");
            return false;
        }
        if (this.tickCount - this.lastBaneHit < 10) {
            return false;
        }
        this.lastBaneHit = this.tickCount;
        double weapon = NullEnchantments.weaponDamage(attacker);
        // the attack cooldown is already folded into amount: a spammed hit takes less
        float charge = Mth.clamp(amount / (float) weapon, 0.25F, 1.0F);
        // the fraction is kept for the next hit, so weak weapons gain from every level as well
        this.stripCarry += (float) weapon * NullEnchantments.stripPerDamage(NullEnchantments.baneLevel(attacker))
                * charge;
        int strip = (int) this.stripCarry;
        this.stripCarry -= strip;
        int left = Math.max(0, getIntegrity() - strip);
        this.entityData.set(INTEGRITY, left);
        this.threat += strip * 0.8F;
        this.level().broadcastDamageEvent(this, damageSources().mobAttack(attacker));
        playSound(SoundEvents.AMETHYST_BLOCK_BREAK, 2.0F, 0.6F + this.random.nextFloat() * 0.3F);
        playSound(SoundEvents.GLASS_BREAK, 1.2F, 0.5F);
        setLastHurtByMob(attacker);
        this.bossEvent.setProgress(integrity());
        if (left <= 0) {
            this.baneDefeat = true;
            startDying();
        }
        return true;
    }

    private void startDying() {
        if (getState() == NullState.DYING) {
            return;
        }
        endAllAttacks();
        this.entityData.set(FORCE, (byte) 0);
        setState(NullState.DYING);
        playSound(SoundEvents.WITHER_DEATH, 4.0F, 0.5F);
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return true;
    }

    /** Direct health writes are refused (the health is never the Null's life; integrity is). */
    @Override
    public void setHealth(float health) {
        if (health < getMaxHealth() && this.tickCount > 0) {
            if (!this.level().isClientSide) {
                notice(NullAnalysisPacket.CRITICAL, health, Vec3.ZERO, "LivingEntity.setHealth()");
                reportViolation("LivingEntity.setHealth(" + health + ")", NullWrath.DEATH_WRITTEN);
            }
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
        return false;
    }

    @Override
    public boolean isAlive() {
        return !this.isRemoved() || !this.allowRemoval && !this.level().isClientSide;
    }

    @Override
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean isSilent() {
        return false;
    }

    @Override
    public boolean isInvisible() {
        return false;
    }

    @Override
    public boolean isInvisibleTo(Player player) {
        return false;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < 256.0D * 256.0D;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    /** No potion slows it down, lifts it off or wears it out. */
    @Override
    public boolean canBeAffected(net.minecraft.world.effect.MobEffectInstance effect) {
        return false;
    }

    /** What was laid on it past {@link #canBeAffected}, and on the values it moves by. */
    /** It has none of the game's goals; what is in there was put in by others. */
    private void shedGoals() {
        if (!this.goalSelector.getAvailableGoals().isEmpty()) {
            this.goalSelector.getAvailableGoals().clear();
        }
        if (!this.targetSelector.getAvailableGoals().isEmpty()) {
            this.targetSelector.getAvailableGoals().clear();
        }
    }

    private void shedEffects() {
        if (!getActiveEffectsMap().isEmpty()) {
            removeAllEffects();
            getActiveEffectsMap().clear();
        }
        shedModifiers(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        shedModifiers(net.minecraftforge.common.ForgeMod.ENTITY_GRAVITY.get());
    }

    private void shedModifiers(net.minecraft.world.entity.ai.attributes.Attribute kind) {
        var value = getAttribute(kind);
        if (value != null && !value.getModifiers().isEmpty()) {
            for (var modifier : new ArrayList<>(value.getModifiers())) {
                value.removeModifier(modifier);
            }
        }
    }

    @Override
    public void knockback(double strength, double x, double z) {
        byOwnHand(() -> knockback0(strength, x, z));
    }

    private void knockback0(double strength, double x, double z) {
        if (this.level().isClientSide || strength <= 0.0D) {
            return;
        }
        if (this.knockbackNoticeCooldown <= 0) {
            this.knockbackNoticeCooldown = 8;
            Vec3 v = new Vec3(-x, 0.0D, -z).normalize().scale(strength * 10.0D).add(0, strength * 4.0D, 0);
            notice(NullAnalysisPacket.KNOCKBACK, (float) strength, v, "");
        }
        // Vector nullified: no motion applied.
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    @Override
    public boolean causeFallDamage(float distance, float multiplier, DamageSource source) {
        return false;
    }

    @Override
    public void kill() {
        byOwnHand(() -> kill0());
    }

    private void kill0() {
        notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, "Entity.kill()");
        reportViolation("Entity.kill()", NullWrath.KILL);
    }

    @Override
    public void remove(RemovalReason reason) {
        boolean lethal = reason == RemovalReason.KILLED || reason == RemovalReason.DISCARDED;
        if (!this.level().isClientSide && lethal) {
            if (!this.allowRemoval) {
                String m = reason == RemovalReason.KILLED ? "Entity.remove()" : "Entity.discard()";
                notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, m);
                reportViolation(m, NullWrath.REMOVED);
                return;
            }
            // HMB's guard refuses KILLED / DISCARDED for a protected body whoever asks; the
            // legitimate end leaves the level the way a dimension change does (not saved).
            reason = RemovalReason.CHANGED_DIMENSION;
        }
        if (!this.allowRemoval && isPretence(reason)) {
            onRemovalRefused("Entity.remove()");
            return;
        }
        if (!this.level().isClientSide && !reason.shouldSave()) {
            unguard();
        }
        super.remove(reason);
    }

    /** The end by OVERRIDE; refused without a ticket of the gate. */
    public void purge() {
        if (!com.hmbre.override.OverrideGate.allowed()) {
            return;
        }
        finish(false);
    }

    /** The only legitimate ends of a Null: integrity exhausted, or OVERRIDE. */
    private void finish(boolean defeated) {
        if (this.level() instanceof ServerLevel here) {
            // the game says so too, but only to those it still counts among its viewers
            ModPackets.CHANNEL.send(PacketDistributor.DIMENSION.with(here::dimension),
                    new NullFxPacket(getId(), NullFxPacket.GONE, 0, 0, 0, 0));
        }
        if (this.isRemoved()) {
            // thrown out of the world by someone else at this moment: the end counts all the same
            endManaged();
            this.bossEvent.removeAllPlayers();
            return;
        }
        this.allowRemoval = true;
        endManaged();
        if (defeated && this.level() instanceof ServerLevel sl) {
            net.minecraft.world.entity.ExperienceOrb.award(sl, position(), this.xpReward);
            if (this.baneDefeat) {
                net.minecraft.world.entity.item.ItemEntity halo = new net.minecraft.world.entity.item.ItemEntity(sl,
                        getX(), getY() + 1.6D, getZ(), new net.minecraft.world.item.ItemStack(NullBoss.NULL_HALO.get()));
                halo.setNoGravity(true); // NullHaloItem lowers it slowly
                halo.setDeltaMovement(Vec3.ZERO);
                halo.setUnlimitedLifetime();
                halo.setInvulnerable(true);
                sl.addFreshEntity(halo);
            }
        }
        this.bossEvent.removeAllPlayers();
        remove(RemovalReason.KILLED);
    }

    // =====================================================================================
    // Hardened body registration (same generic guards as HMB's sparring bodies)
    // =====================================================================================

    private static final long GUARDED_AT = com.hmbre.verify.Roll.lay();

    private static com.hmbre.verify.Roll<InvertedNullEntity> GUARDED() {
        return new com.hmbre.verify.Roll<>(GUARDED_AT);
    }

    @Override
    public void onAddedToWorld() {
        super.onAddedToWorld();
        GUARDED().add(this);
        try {
            com.hmbre.agent.BodyGuard.registerProtectedClass(InvertedNullEntity.class);
            if (!this.level().isClientSide) {
                // entity ids are shared by both sides in singleplayer: only the server body owns it
                com.hmbre.agent.guard.Prot.registerBody(this, getId());
                beginManaged();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onRemovedFromWorld() {
        if (isStillHere()) {
            return;
        }
        super.onRemovedFromWorld();
        if (!this.level().isClientSide && this.removalReason != null && this.removalReason.shouldSave()) {
            this.bossEvent.removeAllPlayers(); // left with its chunk
        }
        unguard();
    }

    private void unguard() {
        GUARDED().remove(this);
        try {
            if (!this.level().isClientSide) {
                com.hmbre.agent.guard.Prot.unregisterBody(this, getId());
            }
            boolean any = false;
            for (InvertedNullEntity e : GUARDED()) {
                any = true;
                break;
            }
            if (!any) {
                com.hmbre.agent.BodyGuard.unregisterProtectedClass(InvertedNullEntity.class);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void die(DamageSource source) {
        byOwnHand(() -> die0(source));
    }

    private void die0(DamageSource source) {
        // Absolute refusal: the vanilla death pipeline never runs. The Null ends only through
        // its integrity (Bane of Null) or OVERRIDE.
        if (!this.level().isClientSide) {
            notice(NullAnalysisPacket.CRITICAL, 0, Vec3.ZERO, "LivingEntity.die()");
            reportViolation("LivingEntity.die()", NullWrath.DEATH_WRITTEN);
        }
    }

    @Override
    protected void tickDeath() {
    }

    // =====================================================================================
    // Boss bar
    // =====================================================================================

    @Override
    public void startSeenByPlayer(ServerPlayer player) {
        super.startSeenByPlayer(player);
        showBarTo(player);
    }

    /**
     * Who sees the bar is a question of distance. The tracker does not decide it: it can be made to
     * drop the body for a moment, and the bar would blink.
     */
    /** Boss bars on screen, by ledger record; server thread only. */
    private static final long BARS_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<ServerBossEvent, Long>>lay(new java.util.WeakHashMap<>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<ServerBossEvent, Long>> BARS() {
        return new com.hmbre.agent.Vault.Cell<>(BARS_AT);
    }

    private static java.util.Map<ServerBossEvent, Long> bars() {
        return BARS().get();
    }

    /** Takes down the bars whose Null was ended while it had no body that could do it. */
    public static void sweepBars() {
        bars().entrySet().removeIf(e -> {
            if (isRecorded(e.getValue())) {
                return false;
            }
            e.getKey().removeAllPlayers();
            return true;
        });
    }

    private void updateBarViewers() {
        if (!(this.level() instanceof ServerLevel sl)) {
            return;
        }
        if (ledgerId() > 0L && isRecorded(ledgerId())) {
            bars().put(this.bossEvent, ledgerId());
        }
        for (ServerPlayer p : new ArrayList<>(this.bossEvent.getPlayers())) {
            if (!sl.players().contains(p) || !inBarRange(p)) {
                this.bossEvent.removePlayer(p);
            }
        }
        for (ServerPlayer p : sl.players()) {
            if (inBarRange(p)) {
                showBarTo(p);
                if (this.tickCount % BAR_AGAIN == 0 && isOutside() && this.bossEvent.isVisible()) {
                    // Who struck it out of the world may have swept the player's screen as well, and the
                    // server is not told. A bar that is still there is only replaced by itself.
                    p.connection.send(
                            net.minecraft.network.protocol.game.ClientboundBossEventPacket.createAddPacket(this.bossEvent));
                }
            }
        }
    }

    private static final int BAR_AGAIN = 40;

    /** In chunks, as registered. */
    static final int TRACKING = 16;

    private boolean inBarRange(ServerPlayer p) {
        double r = TRACKING * 16.0D;
        double dx = p.getX() - getX();
        double dz = p.getZ() - getZ();
        return dx * dx + dz * dz <= r * r;
    }

    private void showBarTo(ServerPlayer player) {
        if (this.bossEvent.getPlayers().contains(player)) {
            return;
        }
        this.bossEvent.addPlayer(player);
        if (!this.bossEvent.getPlayers().contains(player)) {
            // refused by a foreign hook: do what addPlayer does
            this.bossEvent.players.add(player);
            if (this.bossEvent.isVisible()) {
                player.connection.send(
                        net.minecraft.network.protocol.game.ClientboundBossEventPacket.createAddPacket(this.bossEvent));
            }
        }
    }

    @Override
    public void stopSeenByPlayer(ServerPlayer player) {
        // A legitimate untrack (out of range / end of the Null): the client guard refuses foreign
        // removals of a protected body, so announce this one before the remove packet is sent.
        ModPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new NullFxPacket(getId(), NullFxPacket.RELEASE, 0, 0, 0, 0));
        super.stopSeenByPlayer(player);
    }

    @Override
    public void setCustomName(@Nullable Component name) {
        byOwnHand(() -> super.setCustomName(name));
        this.bossEvent.setName(getDisplayName());
    }

    @Override
    protected float getStandingEyeHeight(net.minecraft.world.entity.Pose pose,
                                         net.minecraft.world.entity.EntityDimensions dims) {
        return 1.62F;
    }

    @Override
    public SoundSource getSoundSource() {
        return SoundSource.HOSTILE;
    }

    @Override
    public boolean canBeLeashed(Player player) {
        return false;
    }

    @Override
    public boolean shouldShowName() {
        return false;
    }
}
