package com.hmbre.nullworld;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * One way through the Null world: a 3-wide road floating over the Phase 0 abyss, from the arrival
 * point through several turns to an OVERRIDE zone. The road is a list of axis-aligned legs
 * (centre line cells, in order); the Null can wall it off (the rest is erased and a new road is
 * grown from in front of the wall) or break a stretch into stepping stones.
 */
public final class NullRun {

    /** Road blocks: black fill, white edges. */
    private static final BlockState FILL = Blocks.BLACK_CONCRETE.defaultBlockState();
    private static final BlockState EDGE = Blocks.WHITE_CONCRETE.defaultBlockState();
    private static final BlockState WALL = Blocks.BLACK_CONCRETE.defaultBlockState();
    private static final int START_HALF = 2;

    public int sx;
    public int sz;
    public int zx;
    public int zz;
    public float d0;
    public boolean reached;
    public int walls;
    /** {x0, z0, x1, z1} centre-line legs, start to zone. */
    public final List<int[]> legs = new ArrayList<>();
    /** Temporary gaps in the road: restored at the given game time (kept across saves). */
    public final List<Gap> gaps = new ArrayList<>();

    public record Gap(long restoreAt, List<long[]> cells) {}

    /** Puts back every gap whose time has come. */
    public boolean tickGaps(ServerLevel level, long now) {
        boolean any = false;
        for (int i = this.gaps.size() - 1; i >= 0; i--) {
            Gap g = this.gaps.get(i);
            if (now >= g.restoreAt()) {
                putBack(level, g.cells());
                this.gaps.remove(i);
                any = true;
            }
        }
        return any;
    }

    /** Every block this run placed (to clear it again). */
    public final LongOpenHashSet blocks = new LongOpenHashSet();

    public long startId() {
        return NullWorld.id(this.sx, this.sz);
    }

    public long zoneId() {
        return NullWorld.id(this.zx, this.zz);
    }

    private static int y() {
        return NullWorld.PATH_Y - 1;
    }

    // =====================================================================================
    // Creation
    // =====================================================================================

    public static NullRun create(ServerLevel level, RandomSource r, int sx, int sz) {
        NullRun run = new NullRun();
        run.sx = sx;
        run.sz = sz;
        double a = r.nextDouble() * Math.PI * 2.0D;
        double d = 150.0D + r.nextDouble() * 40.0D;
        run.zx = sx + (int) Math.round(Math.cos(a) * d);
        run.zz = sz + (int) Math.round(Math.sin(a) * d);
        run.d0 = (float) Math.hypot(run.zx - sx, run.zz - sz);
        int ddx = run.zx - sx;
        int ddz = run.zz - sz;
        int dx = Math.abs(ddx) >= Math.abs(ddz) ? Integer.signum(ddx) : 0;
        int dz = dx == 0 ? Integer.signum(ddz) : 0;
        run.legs.addAll(route(r, sx, sz, dx, dz, 8 + r.nextInt(5), run.zx, run.zz, 6));
        run.platform(level, sx, sz, START_HALF);
        run.carve(level, run.legs);
        run.platform(level, run.zx, run.zz, NullWorld.SECTOR_HALF);
        return run;
    }

    /**
     * Axis-aligned road from (x, z): a first leg along (dx, dz), then alternating-axis legs that
     * wander towards the target ({@code middle} of them), and two legs that land exactly on it.
     */
    static List<int[]> route(RandomSource r, int x, int z, int dx, int dz, int firstLen, int tx, int tz, int middle) {
        List<int[]> out = new ArrayList<>();
        int cx = x + dx * firstLen;
        int cz = z + dz * firstLen;
        out.add(new int[]{x, z, cx, cz});
        boolean alongX = dx == 0;
        for (int i = 0; i < middle + 2; i++) {
            int remaining = alongX ? tx - cx : tz - cz;
            int move;
            if (i < middle) {
                move = (int) Math.round(remaining * (0.3D + r.nextDouble() * 0.4D));
                if (Math.abs(move) < 7) {
                    int sign = remaining != 0 ? Integer.signum(remaining) : (r.nextBoolean() ? 1 : -1);
                    move = sign * (7 + r.nextInt(5));
                }
            } else {
                move = remaining;
            }
            if (move != 0) {
                int nx = alongX ? cx + move : cx;
                int nz = alongX ? cz : cz + move;
                out.add(new int[]{cx, cz, nx, nz});
                cx = nx;
                cz = nz;
            }
            alongX = !alongX;
        }
        return out;
    }

    // =====================================================================================
    // Blocks
    // =====================================================================================

    private void place(ServerLevel level, int x, int y, int z, BlockState st) {
        BlockPos p = new BlockPos(x, y, z);
        level.setBlock(p, st, 2);
        this.blocks.add(p.asLong());
    }

    private void erase(ServerLevel level, int x, int y, int z) {
        BlockPos p = new BlockPos(x, y, z);
        if (this.blocks.remove(p.asLong())) {
            level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private void platform(ServerLevel level, int cx, int cz, int half) {
        for (int x = -half; x <= half; x++) {
            for (int z = -half; z <= half; z++) {
                boolean rim = Math.abs(x) == half || Math.abs(z) == half;
                place(level, cx + x, y(), cz + z, rim ? EDGE : FILL);
            }
        }
    }

    private static void cells(int[] leg, List<int[]> out) {
        int dx = Integer.signum(leg[2] - leg[0]);
        int dz = Integer.signum(leg[3] - leg[1]);
        int n = Math.abs(leg[2] - leg[0]) + Math.abs(leg[3] - leg[1]);
        for (int k = 0; k <= n; k++) {
            out.add(new int[]{leg[0] + dx * k, leg[1] + dz * k});
        }
    }

    private void carve(ServerLevel level, List<int[]> newLegs) {
        LongOpenHashSet centre = new LongOpenHashSet();
        List<int[]> line = new ArrayList<>();
        for (int[] leg : newLegs) {
            cells(leg, line);
        }
        for (int[] c : line) {
            centre.add(BlockPos.asLong(c[0], 0, c[1]));
        }
        for (int[] c : line) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    int x = c[0] + ox;
                    int z = c[1] + oz;
                    long key = new BlockPos(x, y(), z).asLong();
                    boolean mid = centre.contains(BlockPos.asLong(x, 0, z));
                    if (this.blocks.contains(key) && !mid) {
                        continue; // never turn existing road into an edge
                    }
                    place(level, x, y(), z, mid ? FILL : EDGE);
                }
            }
        }
    }

    public void clear(ServerLevel level) {
        for (long l : this.blocks.toLongArray()) {
            level.setBlock(BlockPos.of(l), Blocks.AIR.defaultBlockState(), 2);
        }
        this.blocks.clear();
    }

    private boolean inPlatform(int x, int z) {
        return (Math.abs(x - this.zx) <= NullWorld.SECTOR_HALF && Math.abs(z - this.zz) <= NullWorld.SECTOR_HALF)
                || (Math.abs(x - this.sx) <= START_HALF && Math.abs(z - this.sz) <= START_HALF);
    }

    // =====================================================================================
    // Polyline
    // =====================================================================================

    private static int len(int[] leg) {
        return Math.abs(leg[2] - leg[0]) + Math.abs(leg[3] - leg[1]);
    }

    public double length() {
        double s = 0;
        for (int[] l : this.legs) {
            s += len(l);
        }
        return s;
    }

    /** Arc length of the road point nearest to (x, z). */
    public double project(double x, double z) {
        double best = Double.MAX_VALUE;
        double arc = 0;
        double s0 = 0;
        for (int[] l : this.legs) {
            int n = len(l);
            double ax = l[0] + 0.5D;
            double az = l[1] + 0.5D;
            double dx = Integer.signum(l[2] - l[0]);
            double dz = Integer.signum(l[3] - l[1]);
            double t = Mth.clamp((x - ax) * dx + (z - az) * dz, 0, n);
            double px = ax + dx * t;
            double pz = az + dz * t;
            double d = (px - x) * (px - x) + (pz - z) * (pz - z);
            if (d < best) {
                best = d;
                arc = s0 + t;
            }
            s0 += n;
        }
        return arc;
    }

    /** Horizontal distance from (x, z) to the road centre line. */
    public double distanceToRoad(double x, double z) {
        double[] p = at(project(x, z));
        return Math.hypot(p[0] - x, p[1] - z);
    }

    /** {x, z, dirX, dirZ, legIndex, cellOffset} of the road at arc length s (block centres). */
    public double[] at(double s) {
        double s0 = 0;
        for (int i = 0; i < this.legs.size(); i++) {
            int[] l = this.legs.get(i);
            int n = len(l);
            if (s <= s0 + n || i == this.legs.size() - 1) {
                double t = Mth.clamp(s - s0, 0, n);
                double dx = Integer.signum(l[2] - l[0]);
                double dz = Integer.signum(l[3] - l[1]);
                return new double[]{l[0] + 0.5D + dx * t, l[1] + 0.5D + dz * t, dx, dz, i, Math.floor(t)};
            }
            s0 += n;
        }
        return new double[]{this.sx + 0.5D, this.sz + 0.5D, 1, 0, 0, 0};
    }

    private boolean solid(ServerLevel level, int x, int z) {
        BlockPos p = new BlockPos(x, y(), z);
        return this.blocks.contains(p.asLong()) && !level.getBlockState(p).isAir();
    }

    /**
     * Standing position on real road at or before arc length {@code s}: the centre cell and the
     * cells just before and after it along the road must all be there (so not a stepping stone,
     * not the edge of a gap). Falls back to the start platform.
     */
    public BlockPos safeSpot(ServerLevel level, double s) {
        for (double u = Math.floor(s); u >= 1.0D; u -= 1.0D) {
            double[] p = at(u);
            int x = Mth.floor(p[0]);
            int z = Mth.floor(p[1]);
            int dx = (int) p[2];
            int dz = (int) p[3];
            if (solid(level, x, z) && solid(level, x - dx, z - dz) && solid(level, x + dx, z + dz)
                    && solid(level, x - dz, z + dx) && solid(level, x + dz, z - dx)) {
                return new BlockPos(x, NullWorld.PATH_Y, z);
            }
        }
        return new BlockPos(this.sx, NullWorld.PATH_Y, this.sz);
    }

    // =====================================================================================
    // Null interference on the road
    // =====================================================================================

    /** Result of a wall: where it stands and which way the road ran into it. */
    public record Wall(int x, int z, int dx, int dz) {}

    /**
     * A wall a few blocks ahead of {@code s}; the road beyond is erased and a new one grows
     * sideways from just in front of the wall towards the zone. Null when there is no room.
     */
    public Wall wallOff(ServerLevel level, RandomSource r, double s) {
        double total = length();
        if (total - s < 26.0D) {
            return null;
        }
        double sb = s + 5.0D;
        int leg;
        int k;
        while (true) {
            double[] p = at(sb);
            leg = (int) p[4];
            k = (int) p[5];
            int n = len(this.legs.get(leg));
            if (k + 3 <= n) {
                break;
            }
            if (leg + 1 >= this.legs.size()) {
                return null;
            }
            sb = Math.floor(sb) + (n - k) + 1.0D;
            if (total - sb < 20.0D) {
                return null;
            }
        }
        int[] l = this.legs.get(leg);
        int dx = Integer.signum(l[2] - l[0]);
        int dz = Integer.signum(l[3] - l[1]);
        int bx = l[0] + dx * k;
        int bz = l[1] + dz * k;
        int wx = bx + dx * 2;
        int wz = bz + dz * 2;

        // what stays: legs before, and this leg up to B
        List<int[]> kept = new ArrayList<>(this.legs.subList(0, leg));
        if (k > 0) {
            kept.add(new int[]{l[0], l[1], bx, bz});
        }
        List<int[]> gone = new ArrayList<>();
        gone.add(new int[]{bx, bz, l[2], l[3]});
        gone.addAll(this.legs.subList(leg + 1, this.legs.size()));
        LongOpenHashSet keep = new LongOpenHashSet();
        List<int[]> tmp = new ArrayList<>();
        for (int[] kl : kept) {
            cells(kl, tmp);
        }
        tmp.add(new int[]{bx, bz});
        for (int[] c : tmp) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    keep.add(BlockPos.asLong(c[0] + ox, 0, c[1] + oz));
                }
            }
        }
        tmp.clear();
        for (int[] gl : gone) {
            cells(gl, tmp);
        }
        for (int[] c : tmp) {
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    int x = c[0] + ox;
                    int z = c[1] + oz;
                    if (!keep.contains(BlockPos.asLong(x, 0, z)) && !inPlatform(x, z)) {
                        erase(level, x, y(), z);
                    }
                }
            }
        }
        // the wall
        int px = -dz;
        int pz = dx;
        for (int j = -3; j <= 3; j++) {
            for (int h = 0; h <= 6; h++) {
                place(level, wx + px * j, y() + h, wz + pz * j, WALL);
            }
        }
        // a new road, sideways towards the zone
        int side = Integer.signum(px * (this.zx - bx) + pz * (this.zz - bz));
        if (side == 0) {
            side = r.nextBoolean() ? 1 : -1;
        }
        List<int[]> fresh = route(r, bx, bz, px * side, pz * side, 7 + r.nextInt(4), this.zx, this.zz,
                2 + r.nextInt(2));
        this.legs.clear();
        this.legs.addAll(kept);
        this.legs.addAll(fresh);
        carve(level, fresh);
        this.walls++;
        return new Wall(wx, wz, dx, dz);
    }

    /**
     * Breaks the road ahead of {@code s} into stepping stones (an obstacle course). Returns the
     * centres of the erased stretch for effects, or null when there is no room.
     */
    public List<BlockPos> breakIntoStones(ServerLevel level, RandomSource r, double s) {
        double total = length();
        // the course stays on one straight leg, so every jump is measured along a line
        double s0 = Math.floor(s) + 3.0D;
        double avail = 0;
        for (int tries = 0; tries < 2; tries++) {
            double[] p0 = at(s0);
            int n = len(this.legs.get((int) p0[4]));
            avail = n - p0[5] - 2.0D;
            if (avail >= 10.0D) {
                break;
            }
            s0 = s0 + (n - p0[5]) + 2.0D;
        }
        if (avail < 10.0D) {
            return null;
        }
        double s1 = s0 + Math.min(avail, 10.0D + r.nextInt(5));
        if (s1 > total - 9.0D) {
            return null;
        }
        List<BlockPos> fx = new ArrayList<>();
        for (double u = s0; u <= s1; u += 1.0D) {
            double[] p = at(u);
            int cx = Mth.floor(p[0]);
            int cz = Mth.floor(p[1]);
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (!inPlatform(cx + ox, cz + oz)) {
                        erase(level, cx + ox, y(), cz + oz);
                    }
                }
            }
            if (((int) u) % 3 == 0) {
                fx.add(new BlockPos(cx, y(), cz));
            }
        }
        // the road now ends at s0 - 2 and resumes at s1 + 2. Stones are 2 long with 2 empty
        // cells between them (and to both road ends): no jump is longer than 3 blocks.
        int lat = 0;
        int h = 0;
        double u = s0 + 1.0D;
        while (true) {
            for (int k = 0; k <= 1; k++) {
                double[] p = at(u + k);
                int x = Mth.floor(p[0]) + (int) (-p[3]) * lat;
                int z = Mth.floor(p[1]) + (int) (p[2]) * lat;
                place(level, x, y() + h, z, k == 0 ? EDGE : FILL);
            }
            double end = u + 1.0D;
            if ((s1 + 2.0D) - end - 1.0D <= 2.0D) {
                break;
            }
            u = end + 3.0D;
            if (u + 1.0D >= s1 + 2.0D) {
                // only one cell left before the road: shorten the last step instead
                u = s1;
            }
            lat = Mth.clamp(lat + r.nextInt(3) - 1, -1, 1);
            h = r.nextInt(3) == 0 ? (h == 0 ? 1 : 0) : h;
        }
        return fx;
    }

    /**
     * Takes the road out between arc lengths s0 and s1 (a temporary gap). Returns the removed
     * blocks as {pos, isFill} so they can be put back, or null when there is no room.
     */
    public List<long[]> takeOut(ServerLevel level, double s0, double s1) {
        if (s1 > length() - 8.0D) {
            return null;
        }
        List<long[]> out = new ArrayList<>();
        for (double u = s0; u <= s1; u += 1.0D) {
            double[] p = at(u);
            int cx = Mth.floor(p[0]);
            int cz = Mth.floor(p[1]);
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    int x = cx + ox;
                    int z = cz + oz;
                    if (inPlatform(x, z)) {
                        continue;
                    }
                    BlockPos bp = new BlockPos(x, y(), z);
                    if (this.blocks.contains(bp.asLong())) {
                        boolean fill = level.getBlockState(bp).is(Blocks.BLACK_CONCRETE);
                        erase(level, x, y(), z);
                        out.add(new long[]{bp.asLong(), fill ? 1 : 0});
                    }
                }
            }
        }
        return out;
    }

    /** Puts a gap made by {@link #takeOut} back. */
    public void putBack(ServerLevel level, List<long[]> cells) {
        for (long[] c : cells) {
            BlockPos bp = BlockPos.of(c[0]);
            if (level.getBlockState(bp).isAir()) {
                place(level, bp.getX(), bp.getY(), bp.getZ(), c[1] == 1 ? FILL : EDGE);
            }
        }
    }

    // =====================================================================================
    // NBT
    // =====================================================================================

    public CompoundTag save() {
        CompoundTag t = new CompoundTag();
        t.putInt("sx", this.sx);
        t.putInt("sz", this.sz);
        t.putInt("zx", this.zx);
        t.putInt("zz", this.zz);
        t.putFloat("d0", this.d0);
        t.putBoolean("reached", this.reached);
        t.putInt("walls", this.walls);
        ListTag legs = new ListTag();
        for (int[] l : this.legs) {
            CompoundTag lt = new CompoundTag();
            lt.putIntArray("l", l);
            legs.add(lt);
        }
        t.put("legs", legs);
        t.putLongArray("blocks", this.blocks.toLongArray());
        ListTag gl = new ListTag();
        for (Gap g : this.gaps) {
            CompoundTag gt = new CompoundTag();
            gt.putLong("at", g.restoreAt());
            long[] flat = new long[g.cells().size() * 2];
            for (int i = 0; i < g.cells().size(); i++) {
                flat[i * 2] = g.cells().get(i)[0];
                flat[i * 2 + 1] = g.cells().get(i)[1];
            }
            gt.putLongArray("cells", flat);
            gl.add(gt);
        }
        t.put("gaps", gl);
        return t;
    }

    public static NullRun load(CompoundTag t) {
        NullRun run = new NullRun();
        run.sx = t.getInt("sx");
        run.sz = t.getInt("sz");
        run.zx = t.getInt("zx");
        run.zz = t.getInt("zz");
        run.d0 = t.getFloat("d0");
        run.reached = t.getBoolean("reached");
        run.walls = t.getInt("walls");
        for (Tag lt : t.getList("legs", Tag.TAG_COMPOUND)) {
            int[] l = ((CompoundTag) lt).getIntArray("l");
            if (l.length == 4) {
                run.legs.add(l);
            }
        }
        for (long b : t.getLongArray("blocks")) {
            run.blocks.add(b);
        }
        for (Tag gtag : t.getList("gaps", Tag.TAG_COMPOUND)) {
            CompoundTag gt = (CompoundTag) gtag;
            long[] flat = gt.getLongArray("cells");
            List<long[]> cells = new ArrayList<>();
            for (int i = 0; i + 1 < flat.length; i += 2) {
                cells.add(new long[]{flat[i], flat[i + 1]});
            }
            run.gaps.add(new Gap(gt.getLong("at"), cells));
        }
        return run;
    }
}
