package com.hmbre.nullboss;

import com.hmbre.nullboss.force.NullForce;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Debug Null: at full strength from the first tick. No emergence, always phase 4 flight, several
 * attacks at once without any pose, force attacks on its own (one at a time), rainbow space, and
 * nothing but OVERRIDE ends it.
 */
public class DebugNullEntity extends InvertedNullEntity {

    private static final int PHASE = 4;
    /** Ticks between two attack starts: MIN + random(SPREAD). */
    private static final int LAUNCH_MIN = 5;
    private static final int LAUNCH_SPREAD = 8;
    /** Ticks of ordinary fighting between two force attacks. */
    private static final int FORCE_MIN = 200;
    private static final int FORCE_SPREAD = 100;

    private int launchIn = 10;
    private int forceIn = 120;
    private NullForce lastForce = NullForce.NONE;

    public DebugNullEntity(EntityType<? extends DebugNullEntity> type, Level level) {
        super(type, level);
        startIn(NullState.FIGHT, PHASE);
    }

    @Override
    protected NullState firstState() {
        return NullState.FIGHT;
    }

    @Override
    public int attackSlots() {
        return ATTACK_SLOTS;
    }

    @Override
    public boolean attacksWithoutMotion() {
        return true;
    }

    @Override
    public boolean rainbow() {
        return true;
    }

    @Override
    public boolean overrideOnly() {
        return true;
    }

    /** Bane of Null is refused like any other hit: the integrity never drops. */
    @Override
    protected boolean baneHit(LivingEntity attacker, float amount) {
        showBlocked(amount);
        return false;
    }

    @Override
    protected void fightTick() {
        if (this.fightTicks++ == 0) {
            NullDomain.sweep(this, NullDomain.WHOLE); // its space is there from the start
        }
        this.phaseShift = 0;
        tickRainStrikes();
        LivingEntity target = chase();

        Set<NullAttack> running = EnumSet.noneOf(NullAttack.class);
        int free = -1;
        for (int i = 0; i < attackSlots(); i++) {
            selectSlot(i);
            NullAttack a = getAttack();
            if (a != NullAttack.NONE) {
                tickAttack(a, target);
                a = getAttack();
            }
            if (a == NullAttack.NONE) {
                free = i;
            } else {
                running.add(a);
            }
        }
        selectSlot(0);
        if (target == null) {
            return;
        }

        if (--this.launchIn <= 0 && free >= 0) {
            this.launchIn = LAUNCH_MIN + this.random.nextInt(LAUNCH_SPREAD);
            NullAttack next = pick(running);
            if (next != null) {
                selectSlot(free);
                startAttack(next, target);
                selectSlot(0);
            }
        }
        // this method does not run during a force attack, so two never overlap
        if (--this.forceIn <= 0) {
            this.forceIn = FORCE_MIN + this.random.nextInt(FORCE_SPREAD);
            this.lastForce = pickForce();
            triggerForce(this.lastForce);
        }
    }

    /** It keeps hunting while a force attack runs. */
    @Override
    protected void forceHold() {
        this.phaseShift = 0;
        chase();
    }

    @Nullable
    private LivingEntity chase() {
        acquireTarget();
        LivingEntity target = getTarget();
        if (target != null && !target.isAlive()) {
            target = null;
        }
        trackTarget(target);
        getNavigation().stop();
        if (target == null) {
            roam();
            return null;
        }
        getLookControl().setLookAt(target, 30.0F, 30.0F);
        flyMovement(target, PHASE, DESIRED[PHASE], distanceTo(target));
        return target;
    }

    /** Any attack that is not running yet (the same kind twice would share its layout). */
    @Nullable
    private NullAttack pick(Set<NullAttack> running) {
        List<NullAttack> pool = new ArrayList<>();
        for (NullAttack a : NullAttack.values()) {
            if (a == NullAttack.NONE || a == NullAttack.MELEE || running.contains(a)
                    || a == NullAttack.REALITY_OVERWRITE && this.fightTicks < this.overwriteReadyAt) {
                continue;
            }
            pool.add(a);
        }
        return pool.isEmpty() ? null : pool.get(this.random.nextInt(pool.size()));
    }

    private NullForce pickForce() {
        List<NullForce> pool = new ArrayList<>();
        for (NullForce f : NullForce.values()) {
            if (f != NullForce.NONE && f != this.lastForce) {
                pool.add(f);
            }
        }
        return pool.get(this.random.nextInt(pool.size()));
    }
}
