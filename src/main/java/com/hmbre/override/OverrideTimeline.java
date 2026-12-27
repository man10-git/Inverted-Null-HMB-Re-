package com.hmbre.override;

import com.hmbre.nullboss.NullEase;

/**
 * Timeline of the OVERRIDE debug-space sequence (ticks). Shared by the server (optional real
 * erase) and the client visuals.
 *
 * <pre>
 * 0  .. CHARGE      black / green digital effect bursts from the sword
 * .. expandEnd      the debug space unfolds (a cube, not a sphere: managed and regular).
 *                   With a Null present it is slower and eats the Null space tile by tile.
 * .. analyze        every mob is isolated: wire cage, axes, ENTITY_ID, coordinates
 * deleteAt(i)       REMOVING... -> scan-line deletion -> ENTITY DELETED
 *                   a Null is deleted last and resists (NULL_STRUGGLE ticks) before it goes
 * release .. end    the debug space folds back into the sword
 * </pre>
 *
 * Held by the sword's right click it stands still at {@link #holdAt()}, the space deployed and
 * nothing touched, until {@link #resume}.
 */
public final class OverrideTimeline {
    public static final int CHARGE = 12;
    public static final int DELETE_GAP = 2;
    public static final int DELETE_LEN = 14;
    /** The body disappears this many ticks after its deletion starts (scan line finished). */
    public static final int DELETE_HIDE = 7;
    /** A Null fights the deletion this long before it disappears. */
    public static final int NULL_STRUGGLE = 46;
    /** Extra expansion time when the debug space has to break a Null space. */
    public static final int NULL_EXPAND_EXTRA = 26;
    /** Ticks the green takeover of the Null needs once the space is fully deployed. */
    public static final int DOMINATE_LEN = 14;
    /** Half size of the visual debug cube when fully deployed. */
    public static final float SPACE_HALF = 230.0F;
    /** With a Null present the front advances in whole tiles of this size. */
    public static final float TILE = 6.0F;
    public static final int MAX_TARGETS = 64;

    /** A Null space has to be broken on the way out. Settled when the space starts to unfold. */
    public final boolean slow;
    /** A Null is among the targets. */
    private boolean nullPresent;
    private final int shift;
    private boolean held;
    private long resumedAt;
    private int resumedTo;

    public OverrideTimeline(boolean nullPresent) {
        this.slow = nullPresent;
        this.nullPresent = nullPresent;
        this.shift = nullPresent ? NULL_EXPAND_EXTRA : 0;
        this.resumedAt = this.resumedTo = holdAt();
    }

    // ---- the clock

    public void hold() {
        this.held = true;
    }

    public boolean held() {
        return this.held;
    }

    /** The space is deployed and waits here while the item is held. */
    public int holdAt() {
        return expandEnd();
    }

    /**
     * The item was let go {@code raw} ticks after the start. A space that is still unfolding is
     * waited for. Cancelled: nothing is deleted, the space folds back.
     */
    public void resume(long raw, boolean nullPresent, boolean cancelled) {
        this.held = false;
        this.nullPresent = nullPresent;
        this.resumedAt = Math.max(raw, holdAt());
        this.resumedTo = cancelled ? release() : holdAt();
    }

    /** Place on the timeline, {@code raw} ticks after the start. */
    public float at(float raw) {
        return this.held || raw <= this.resumedAt ? Math.min(raw, holdAt())
                : this.resumedTo + (raw - this.resumedAt);
    }

    public boolean nullPresent() {
        return this.nullPresent;
    }

    private int extra() {
        return this.shift + (this.nullPresent ? NULL_STRUGGLE + 6 : 0);
    }

    public int expandEnd() {
        return 34 + this.shift;
    }

    public int isolate() {
        return 34 + this.shift;
    }

    public int analyze() {
        return 46 + this.shift;
    }

    public int deleteStart() {
        return 72 + this.shift;
    }

    /** Deletion start of target i; a Null (always sorted last) waits for the others. */
    public int deleteAt(int index, boolean isNull) {
        int at = deleteStart() + Math.min(index, 14) * DELETE_GAP;
        return isNull ? at + 6 : at;
    }

    /** Tick at which the body is gone. */
    public int hideAt(int index, boolean isNull) {
        return deleteAt(index, isNull) + (isNull ? NULL_STRUGGLE : DELETE_HIDE);
    }

    /** Tick at which the label / cage of the target has finished disappearing. */
    public int goneAt(int index, boolean isNull) {
        return hideAt(index, isNull) + (DELETE_LEN - DELETE_HIDE);
    }

    public int summary() {
        return 102 + extra();
    }

    public int release() {
        return 120 + extra();
    }

    public int end() {
        return 142 + extra();
    }

    /** Half size of the debug cube at time t: expansion ease-out, release ease-in. */
    public float spaceHalf(float t) {
        if (t < CHARGE) {
            return 0.0F;
        }
        if (t < release()) {
            float u = (t - CHARGE) / (expandEnd() - CHARGE);
            if (!this.slow) {
                return SPACE_HALF * NullEase.outCubic(u);
            }
            // against a Null space: slower near the user, advancing in whole tiles
            float raw = SPACE_HALF * NullEase.inOutCubic(Math.min(1.0F, u)) + 1.0F;
            float steps = (float) Math.floor(raw / TILE);
            float f = raw / TILE - steps;
            float snap = NullEase.smooth(0.55F, 1.0F, f);
            return Math.min(SPACE_HALF, (steps + snap) * TILE);
        }
        return SPACE_HALF * (1.0F - NullEase.inCubic((t - release()) / (end() - release())));
    }

    /** 0..1: how far the Null is taken over (all its colours turn green). */
    public float dominance(float t) {
        if (!this.nullPresent) {
            return 0.0F;
        }
        float in = NullEase.smooth(expandEnd(), expandEnd() + DOMINATE_LEN, t);
        float out = 1.0F - NullEase.smooth(release(), release() + 10, t);
        return in * out;
    }

}
