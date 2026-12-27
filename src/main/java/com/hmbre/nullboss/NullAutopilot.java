package com.hmbre.nullboss;

import net.minecraft.util.Mth;

/**
 * Keeps the Null looking alive while its brain is out of order. It asks nobody anything: no level,
 * no entity, no target. All it has is what was noted down while the brain was working - the places
 * the body has just been to, how fast it went and which spot it was looking at. It wanders back and
 * forth along those places (they are known to be free, so no collision has to be looked up) and
 * plays the look of attacks. Nothing here can hit anyone; {@link InvertedNullEntity} only copies
 * the result to the body.
 */
public final class NullAutopilot {

    /** Places kept, and how far apart they are. */
    private static final int PLACES = 64;
    private static final double SPACING = 0.35D;
    /** Farther than this between two ticks was a blink: nothing is known about the way between. */
    private static final double GAP = 2.5D;

    /** Attacks that look complete without anybody they are aimed at. */
    private static final NullAttack[] SHOWS = {
            NullAttack.GLITCH_BURST, NullAttack.DATA_SPIKE, NullAttack.BINARY_BEAM, NullAttack.BINARY_ORBIT};

    // ---- noted while the brain works ----
    private final double[][] places = new double[PLACES][];
    private int known;
    private double pace = 0.2D;
    private double lookX;
    private double lookY;
    private double lookZ;
    private boolean looking;

    // ---- where it is now ----
    private double x;
    private double y;
    private double z;
    private float yaw;
    private int clock;
    private int phase;
    /** Place it is heading for and the one it wants to end up at. */
    private int next;
    private int goal;
    private double speed;
    private double homeX;
    private double homeZ;
    private double angle;

    // ---- attacks on show, one per slot ----
    private final NullAttack[] attack = new NullAttack[InvertedNullEntity.ATTACK_SLOTS];
    private final int[] start = new int[InvertedNullEntity.ATTACK_SLOTS];
    private final int[] windup = new int[InvertedNullEntity.ATTACK_SLOTS];
    private final float[][] pos = new float[InvertedNullEntity.ATTACK_SLOTS][3];
    private final float[][] dir = new float[InvertedNullEntity.ATTACK_SLOTS][3];
    private int slots = 1;
    private int launchIn;

    private long seed;

    public NullAutopilot(long seed) {
        this.seed = seed * 0x9E3779B97F4A7C15L | 1L;
        java.util.Arrays.fill(this.attack, NullAttack.NONE);
    }

    // =====================================================================================
    // Taking notes
    // =====================================================================================

    /** The body got here by itself. */
    public void remember(double px, double py, double pz) {
        if (!Double.isFinite(px + py + pz)) {
            return;
        }
        if (this.known > 0) {
            double[] last = this.places[this.known - 1];
            double d = Math.sqrt(Mth.square(px - last[0]) + Mth.square(py - last[1]) + Mth.square(pz - last[2]));
            if (d > GAP) {
                this.known = 0;
            } else if (d < SPACING) {
                return;
            }
        }
        if (this.known == PLACES) {
            System.arraycopy(this.places, 1, this.places, 0, PLACES - 1);
            this.known--;
        }
        this.places[this.known++] = new double[]{px, py, pz};
    }

    public void rememberPace(double perTick) {
        if (perTick > 0.02D && perTick < 1.0D) {
            this.pace = this.pace * 0.9D + perTick * 0.1D;
        }
    }

    /** The spot (at the feet) it was fighting. */
    public void rememberFocus(double px, double py, double pz) {
        if (Double.isFinite(px + py + pz)) {
            this.lookX = px;
            this.lookY = py;
            this.lookZ = pz;
            this.looking = true;
        }
    }

    // =====================================================================================
    // Standing in
    // =====================================================================================

    /** Takes over from here. */
    public void begin(double px, double py, double pz, float yRot, int time, int phaseNow, int slotCount) {
        this.x = px;
        this.y = py;
        this.z = pz;
        this.homeX = px;
        this.homeZ = pz;
        this.yaw = yRot;
        this.clock = time;
        this.phase = phaseNow;
        this.slots = Mth.clamp(slotCount, 1, this.attack.length);
        java.util.Arrays.fill(this.attack, NullAttack.NONE);
        this.launchIn = 8 + random(12);
        remember(px, py, pz);
        this.next = this.known - 1;
        if (this.next < 0 || distance(this.places[this.next]) > GAP) {
            this.known = 0;
        }
        pickGoal();
    }

    /** An attack the brain had begun: its look goes on to the end. */
    public void adopt(int slot, NullAttack kind, int begun, int wind) {
        this.attack[slot] = kind;
        this.start[slot] = begun;
        this.windup[slot] = wind;
    }

    /** One tick. {@code moving} is false where the fight does not move either (held, emerging). */
    public void step(boolean moving, boolean attacking, boolean rooted) {
        this.clock++;
        boolean busy = false;
        for (int i = 0; i < this.slots; i++) {
            NullAttack a = this.attack[i];
            if (a != NullAttack.NONE && this.clock - this.start[i] >= this.windup[i] + a.active) {
                this.attack[i] = NullAttack.NONE;
                this.launchIn = this.slots > 1 ? 3 : 14 + random(22);
            }
            busy |= this.attack[i] != NullAttack.NONE;
        }
        if (attacking && --this.launchIn <= 0) {
            launch();
        }
        if (moving && !(busy && rooted)) {
            wander();
        }
        turn();
    }

    private void wander() {
        if (this.known >= 4) {
            double left = this.speed;
            for (int guard = 0; guard < 6 && left > 1.0E-4D; guard++) {
                double[] p = this.places[this.next];
                double d = distance(p);
                if (d > left) {
                    double k = left / d;
                    this.x += (p[0] - this.x) * k;
                    this.y += (p[1] - this.y) * k;
                    this.z += (p[2] - this.z) * k;
                    return;
                }
                this.x = p[0];
                this.y = p[1];
                this.z = p[2];
                left -= d;
                if (this.next == this.goal) {
                    pickGoal();
                }
                this.next += Integer.signum(this.goal - this.next);
            }
            return;
        }
        // it has hardly been anywhere yet: sway on the spot
        this.angle += 0.16D;
        double wantX = this.homeX + Math.cos(this.angle) * 0.35D;
        double wantZ = this.homeZ + Math.sin(this.angle * 0.7D) * 0.35D;
        this.x += Mth.clamp(wantX - this.x, -0.09D, 0.09D);
        this.z += Mth.clamp(wantZ - this.z, -0.09D, 0.09D);
    }

    private void pickGoal() {
        this.speed = Mth.clamp(this.pace, 0.12D, 0.45D) * (0.75D + random(50) / 100.0D);
        if (this.known < 4) {
            return;
        }
        this.next = Mth.clamp(this.next, 0, this.known - 1);
        int g = random(this.known - 1);
        this.goal = g >= this.next ? g + 1 : g;
    }

    private void turn() {
        if (this.looking) {
            float want = (float) (Mth.atan2(this.lookZ - this.z, this.lookX - this.x) * Mth.RAD_TO_DEG) - 90.0F;
            this.yaw = Mth.approachDegrees(this.yaw, want, 12.0F);
        } else {
            this.yaw += (float) Math.sin(this.clock * 0.09D) * 2.5F;
        }
    }

    private void launch() {
        int free = -1;
        for (int i = 0; i < this.slots; i++) {
            if (this.attack[i] == NullAttack.NONE) {
                free = i;
                break;
            }
        }
        if (free < 0) {
            return;
        }
        NullAttack a;
        do {
            a = SHOWS[random(SHOWS.length)];
        } while (a.minPhase > this.phase);
        for (NullAttack running : this.attack) {
            if (running == a) {
                this.launchIn = 2; // the same kind twice would share its layout
                return;
            }
        }
        double rad = (this.yaw + 90.0F) * Mth.DEG_TO_RAD;
        double ax = this.looking ? this.lookX : this.x + Math.cos(rad) * 5.0D;
        double ay = this.looking ? this.lookY : this.y;
        double az = this.looking ? this.lookZ : this.z + Math.sin(rad) * 5.0D;
        this.attack[free] = a;
        this.start[free] = this.clock;
        this.windup[free] = Math.max(4, Math.round(a.windup * NullAttack.windupScale(this.phase)));
        switch (a) {
            case GLITCH_BURST -> aim(free, this.x, this.y, this.z, 0, 0, 1);
            case DATA_SPIKE -> aim(free, ax, ay, az, 2.6D, 0, 0);
            case BINARY_ORBIT -> aim(free, ax, ay + 1.2D, az, this.phase >= 4 ? 8 : 6, 0, 0);
            default -> {
                double dx = ax - this.x;
                double dy = ay + 1.0D - (this.y + 1.62D);
                double dz = az - this.z;
                double n = Math.max(1.0E-3D, Math.sqrt(dx * dx + dy * dy + dz * dz));
                aim(free, this.x, this.y, this.z, dx / n, dy / n, dz / n);
            }
        }
        this.launchIn = this.slots > 1 ? 5 + random(8) : 14 + random(22);
    }

    private void aim(int i, double px, double py, double pz, double dx, double dy, double dz) {
        this.pos[i][0] = (float) px;
        this.pos[i][1] = (float) py;
        this.pos[i][2] = (float) pz;
        this.dir[i][0] = (float) dx;
        this.dir[i][1] = (float) dy;
        this.dir[i][2] = (float) dz;
    }

    private double distance(double[] p) {
        return Math.sqrt(Mth.square(p[0] - this.x) + Mth.square(p[1] - this.y) + Mth.square(p[2] - this.z));
    }

    /** Its own dice, not those of the body or the level. */
    private int random(int bound) {
        this.seed ^= this.seed << 13;
        this.seed ^= this.seed >>> 7;
        this.seed ^= this.seed << 17;
        return bound <= 1 ? 0 : (int) Math.floorMod(this.seed, (long) bound);
    }

    // =====================================================================================
    // What the body copies
    // =====================================================================================

    public double x() {
        return this.x;
    }

    public double y() {
        return this.y;
    }

    public double z() {
        return this.z;
    }

    public float yaw() {
        return this.yaw;
    }

    public int clock() {
        return this.clock;
    }

    public NullAttack attack(int slot) {
        return this.attack[slot];
    }

    public int start(int slot) {
        return this.start[slot];
    }

    public int windup(int slot) {
        return this.windup[slot];
    }

    public float[] pos(int slot) {
        return this.pos[slot];
    }

    public float[] dir(int slot) {
        return this.dir[slot];
    }
}
