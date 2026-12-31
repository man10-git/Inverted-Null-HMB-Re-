package com.hmbre.nullworld;

import com.hmbre.network.ModPackets;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Null's interference while a player travels a road through the Null world. The body never
 * shows up: only its eyes (small, right in front of the player, or huge in the sky) and what it
 * does - strikes on the road, stretches broken into stepping stones, walls that cut the road (a
 * new one grows from in front of them). Everything stops once the OVERRIDE zone is reached.
 */
public final class NullGauntlet {

    private static final class State {
        long next;
        final List<double[]> strikes = new ArrayList<>(); // {x, y, z, gameTime}
        /** {cx, cz, dirX, dirZ, y, low, fireTime} */
        final List<double[]> beams = new ArrayList<>();
        final List<java.util.Set<UUID>> beamHits = new ArrayList<>();
        /** {x, y, z, start, end} */
        double[] pull;
        /** {s0, s1, takeTime} */
        final List<double[]> gaps = new ArrayList<>();

        void clear() {
            this.strikes.clear();
            this.beams.clear();
            this.beamHits.clear();
            this.pull = null;
            this.gaps.clear();
        }
    }

    private static final long STATES_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, State>>lay(new HashMap<UUID, State>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, State>> STATES() {
        return new com.hmbre.agent.Vault.Cell<>(STATES_AT);
    }

    private static final float STRIKE_R = 2.0F;
    private static final float STRIKE_DAMAGE = 6.0F;
    private static final int BEAM_LEN = 8;

    private NullGauntlet() {}

    static void reset(ServerPlayer sp) {
        STATES().get().remove(sp.getUUID());
    }

    private static void fx(ServerPlayer sp, byte type, Vec3 pos, Vec3 aux, int dur) {
        // the near eyes float in front of this player's own view only
        PacketDistributor.PacketTarget to = type == NullRunFxPacket.EYES_NEAR || type == NullRunFxPacket.HALT
                ? PacketDistributor.PLAYER.with(() -> sp)
                : PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> sp);
        ModPackets.CHANNEL.send(to, new NullRunFxPacket(type, pos, aux, dur));
    }

    static void tick(ServerPlayer sp, ServerLevel level, NullRun run) {
        State st = STATES().get().computeIfAbsent(sp.getUUID(), k -> new State());
        long now = level.getGameTime();
        if (run.tickGaps(level, now)) {
            NullWorldData.get(level).setDirty();
        }
        if (run.reached) {
            st.clear();
            return;
        }
        resolveStrikes(level, st, now);
        resolveBeams(level, st, now);
        resolvePull(sp, st, now);
        resolveGaps(level, run, st, now);
        // reached the OVERRIDE zone: the Null lets go
        if (Math.abs(sp.getX() - (run.zx + 0.5D)) <= NullWorld.SECTOR_HALF + 0.5D
                && Math.abs(sp.getZ() - (run.zz + 0.5D)) <= NullWorld.SECTOR_HALF + 0.5D
                && sp.getY() > NullWorld.PATH_Y - 1.5D) {
            run.reached = true;
            NullWorldData.get(level).setDirty();
            st.clear();
            Vec3 zc = new Vec3(run.zx + 0.5D, NullWorld.PATH_Y, run.zz + 0.5D);
            fx(sp, NullRunFxPacket.HALT, zc, Vec3.ZERO, 100);
            level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_DEACTIVATE, SoundSource.HOSTILE, 2.0F, 0.6F);
            return;
        }
        if (sp.isSpectator()) {
            return;
        }
        if (st.next == 0L) {
            st.next = now + 50L; // a moment on the start platform first
            return;
        }
        if (now < st.next) {
            return;
        }
        double s = run.project(sp.getX(), sp.getZ());
        double total = run.length();
        float progress = (float) Mth.clamp(s / Math.max(1.0D, total), 0.0D, 1.0D);
        RandomSource r = sp.getRandom();
        // denser and denser towards the end of the road
        st.next = now + 70L - (long) (48 * progress) + r.nextInt(36 - (int) (16 * progress));
        event(sp, level, run, st, now, s, total, progress);
        if (r.nextFloat() < progress * 0.65F) {
            event(sp, level, run, st, now, s, total, progress);
        }
    }

    private static void event(ServerPlayer sp, ServerLevel level, NullRun run, State st, long now, double s,
                              double total, float progress) {
        RandomSource r = sp.getRandom();
        boolean room = total - s > 26.0D;
        int wNear = 3;
        int wSky = room ? 2 : 0;
        int wRain = 3;
        int wBeam = 3 + (int) (progress * 3);
        int wPull = st.pull == null ? 1 + (int) (progress * 3) : 0;
        int wGap = room && run.gaps.isEmpty() && st.gaps.isEmpty() ? 2 + (int) (progress * 2) : 0;
        int wWall = room && run.walls < 3 && run.gaps.isEmpty() && st.gaps.isEmpty() && progress > 0.1F ? 2 : 0;
        int roll = r.nextInt(wNear + wSky + wRain + wBeam + wPull + wGap + wWall);
        if ((roll -= wNear) < 0) {
            eyesNear(sp, level, st, now);
        } else if ((roll -= wSky) < 0) {
            sky(sp, level, run, st, now, s);
        } else if ((roll -= wRain) < 0) {
            rain(sp, level, run, st, now, s);
        } else if ((roll -= wBeam) < 0) {
            beam(sp, level, run, st, now, s, progress);
        } else if ((roll -= wPull) < 0) {
            pull(sp, level, run, st, now, s);
        } else if ((roll -= wGap) < 0) {
            gap(sp, level, st, now, s);
        } else if (!wall(sp, level, run, s)) {
            beam(sp, level, run, st, now, s, progress);
        }
    }

    // ---- side beam ---------------------------------------------------------------------

    /**
     * Eyes open beside the road and fire a beam straight across it: a low one is jumped over,
     * a high one has to be avoided by not standing on its line.
     */
    private static void beam(ServerPlayer sp, ServerLevel level, NullRun run, State st, long now, double s, float progress) {
        RandomSource r = sp.getRandom();
        int count = 1 + (progress > 0.5F && r.nextBoolean() ? 1 : 0);
        for (int i = 0; i < count; i++) {
            double[] p = run.at(s + 2.5D + i * 3.5D + r.nextDouble() * 1.5D);
            boolean low = r.nextBoolean();
            double y = NullWorld.PATH_Y + (low ? 0.35D : 1.25D);
            int side = r.nextBoolean() ? 1 : -1;
            double px = -p[3] * side;
            double pz = p[2] * side;
            Vec3 from = new Vec3(p[0] + px * 11.0D, y, p[1] + pz * 11.0D);
            Vec3 to = new Vec3(p[0] - px * 11.0D, y, p[1] - pz * 11.0D);
            int warn = 24 - (int) (8 * progress) + i * 6;
            st.beams.add(new double[]{p[0], p[1], p[2], p[3], y, low ? 1 : 0, now + warn});
            st.beamHits.add(new java.util.HashSet<>());
            fx(sp, NullRunFxPacket.BEAM, from, to, warn);
        }
        level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_POWER_SELECT, SoundSource.HOSTILE, 1.5F, 0.5F);
    }

    private static void resolveBeams(ServerLevel level, State st, long now) {
        for (int i = st.beams.size() - 1; i >= 0; i--) {
            double[] b = st.beams.get(i);
            long fire = (long) b[6];
            if (now < fire) {
                continue;
            }
            if (now == fire) {
                level.playSound(null, BlockPos.containing(b[0], b[4], b[1]), SoundEvents.WARDEN_SONIC_BOOM,
                        SoundSource.HOSTILE, 1.2F, 1.6F);
            }
            java.util.Set<UUID> hit = st.beamHits.get(i);
            for (ServerPlayer p : level.players()) {
                if (p.isSpectator() || hit.contains(p.getUUID())) {
                    continue;
                }
                double ox = p.getX() - b[0];
                double oz = p.getZ() - b[1];
                double along = Math.abs(ox * b[2] + oz * b[3]);
                double across = Math.abs(-ox * b[3] + oz * b[2]);
                boolean inY = b[5] == 1 ? p.getY() < b[4] + 0.35D && p.getY() > b[4] - 2.0D
                        : p.getY() < b[4] + 0.4D && p.getY() + p.getBbHeight() > b[4] - 0.4D;
                if (along < 0.9D && across < 11.0D && inY) {
                    hit.add(p.getUUID());
                    p.hurt(level.damageSources().magic(), 7.0F);
                    // thrown sideways along the beam
                    double dir = Math.signum(-ox * b[3] + oz * b[2]);
                    p.setDeltaMovement(p.getDeltaMovement().add(-b[3] * dir * 0.35D, 0.35D, b[2] * dir * 0.35D));
                    p.hurtMarked = true;
                }
            }
            if (now >= fire + BEAM_LEN) {
                st.beams.remove(i);
                st.beamHits.remove(i);
            }
        }
    }

    // ---- void pull ---------------------------------------------------------------------

    /** A black void opens beside the road and drags the player towards the edge. */
    private static void pull(ServerPlayer sp, ServerLevel level, NullRun run, State st, long now, double s) {
        double[] p = run.at(s + 3.0D);
        int side = sp.getRandom().nextBoolean() ? 1 : -1;
        Vec3 c = new Vec3(p[0] - p[3] * side * 6.5D, NullWorld.PATH_Y + 0.5D, p[1] + p[2] * side * 6.5D);
        int dur = 80;
        st.pull = new double[]{c.x, c.y, c.z, now + 12, now + dur};
        fx(sp, NullRunFxPacket.PULL, c, Vec3.ZERO, dur);
        level.playSound(null, sp.blockPosition(), SoundEvents.WARDEN_SONIC_CHARGE, SoundSource.HOSTILE, 1.5F, 0.5F);
    }

    private static void resolvePull(ServerPlayer sp, State st, long now) {
        double[] f = st.pull;
        if (f == null) {
            return;
        }
        if (now >= (long) f[4]) {
            st.pull = null;
            return;
        }
        if (now < (long) f[3] || sp.isSpectator() || sp.getAbilities().flying) {
            return;
        }
        double dx = f[0] - sp.getX();
        double dz = f[2] - sp.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d < 0.5D || d > 16.0D) {
            return;
        }
        double k = 0.05D * Math.min(1.0D, 7.0D / d);
        sp.setDeltaMovement(sp.getDeltaMovement().add(dx / d * k, 0, dz / d * k));
        sp.hurtMarked = true;
    }

    // ---- temporary gap -----------------------------------------------------------------

    /** A stretch just ahead is marked, then deleted for a few seconds. */
    private static void gap(ServerPlayer sp, ServerLevel level, State st, long now, double s) {
        NullRun run = NullWorld.runOf(sp);
        if (run == null) {
            return;
        }
        double s0 = Math.floor(s) + 4.0D;
        double s1 = s0 + 3.0D + sp.getRandom().nextInt(3);
        if (s1 > run.length() - 8.0D) {
            return;
        }
        int warn = 18;
        st.gaps.add(new double[]{s0, s1, now + warn});
        double[] a = run.at(s0);
        double[] b = run.at(s1);
        fx(sp, NullRunFxPacket.GAP, new Vec3(a[0], NullWorld.PATH_Y, a[1]), new Vec3(b[0], NullWorld.PATH_Y, b[1]), warn);
        level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_DEACTIVATE, SoundSource.HOSTILE, 1.0F, 1.8F);
    }

    private static void resolveGaps(ServerLevel level, NullRun run, State st, long now) {
        for (int i = st.gaps.size() - 1; i >= 0; i--) {
            double[] g = st.gaps.get(i);
            if (now < (long) g[2]) {
                continue;
            }
            st.gaps.remove(i);
            List<long[]> cells = run.takeOut(level, g[0], g[1]);
            if (cells != null && !cells.isEmpty()) {
                run.gaps.add(new NullRun.Gap(now + 70L, cells));
                NullWorldData.get(level).setDirty();
                level.playSound(null, BlockPos.of(cells.get(0)[0]), SoundEvents.GLASS_BREAK, SoundSource.HOSTILE, 1.5F, 0.6F);
            }
        }
    }

    // ---- events ------------------------------------------------------------------------

    /** Small eyes right in front of the player; whatever they stare at is erased a moment later. */
    private static void eyesNear(ServerPlayer sp, ServerLevel level, State st, long now) {
        fx(sp, NullRunFxPacket.EYES_NEAR, sp.position(), Vec3.ZERO, 34);
        Vec3 p = new Vec3(sp.getX(), NullWorld.PATH_Y, sp.getZ());
        strike(sp, st, now, p, sp.getEyePosition(), 26);
        level.playSound(null, sp.blockPosition(), SoundEvents.WARDEN_HEARTBEAT, SoundSource.HOSTILE, 1.6F, 0.6F);
    }

    /** Huge eyes in the sky: the road ahead breaks into stepping stones and the eyes fire on it. */
    private static void sky(ServerPlayer sp, ServerLevel level, NullRun run, State st, long now, double s) {
        double[] ahead = run.at(s + 18.0D);
        Vec3 eyes = new Vec3(ahead[0], NullWorld.PATH_Y + 26.0D, ahead[1]);
        fx(sp, NullRunFxPacket.EYES_SKY, eyes, Vec3.ZERO, 130);
        List<BlockPos> broken = run.breakIntoStones(level, sp.getRandom(), s);
        if (broken != null) {
            NullWorldData.get(level).setDirty();
            for (BlockPos b : broken) {
                fx(sp, NullRunFxPacket.DISSOLVE, Vec3.atCenterOf(b), Vec3.ZERO, 0);
            }
            level.playSound(null, sp.blockPosition(), SoundEvents.GLASS_BREAK, SoundSource.HOSTILE, 2.0F, 0.5F);
        }
        for (int k = 0; k < 3; k++) {
            double[] p = run.at(s + 2.0D + k * 4.0D);
            strike(sp, st, now, new Vec3(p[0], NullWorld.PATH_Y, p[1]), eyes, 24 + k * 14);
        }
        level.playSound(null, sp.blockPosition(), SoundEvents.ELDER_GUARDIAN_CURSE, SoundSource.HOSTILE, 1.5F, 0.4F);
    }

    /** A volley of strikes walking along the road around the player. */
    private static void rain(ServerPlayer sp, ServerLevel level, NullRun run, State st, long now, double s) {
        RandomSource r = sp.getRandom();
        for (int k = 0; k < 5; k++) {
            double[] p = run.at(s - 2.0D + k * 2.6D);
            double lat = (r.nextDouble() - 0.5D) * 2.0D;
            Vec3 at = new Vec3(p[0] - p[3] * lat, NullWorld.PATH_Y, p[1] + p[2] * lat);
            strike(sp, st, now, at, at.add(0, 30, 0), 16 + k * 6);
        }
        level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_DEACTIVATE, SoundSource.HOSTILE, 1.4F, 1.4F);
    }

    /** The road ahead is walled off and rewritten. */
    private static boolean wall(ServerPlayer sp, ServerLevel level, NullRun run, double s) {
        NullRun.Wall w = run.wallOff(level, sp.getRandom(), s);
        if (w == null) {
            return false;
        }
        NullWorldData.get(level).setDirty();
        fx(sp, NullRunFxPacket.WALL, new Vec3(w.x() + 0.5D, NullWorld.PATH_Y, w.z() + 0.5D),
                new Vec3(w.dx(), 0, w.dz()), 60);
        level.playSound(null, BlockPos.containing(w.x(), NullWorld.PATH_Y, w.z()), SoundEvents.IRON_DOOR_CLOSE,
                SoundSource.HOSTILE, 2.5F, 0.4F);
        level.playSound(null, sp.blockPosition(), SoundEvents.WITHER_BREAK_BLOCK, SoundSource.HOSTILE, 1.0F, 0.5F);
        return true;
    }

    private static void strike(ServerPlayer sp, State st, long now, Vec3 at, Vec3 from, int warn) {
        st.strikes.add(new double[]{at.x, at.y, at.z, now + warn});
        fx(sp, NullRunFxPacket.STRIKE, at, from, warn);
    }

    private static void resolveStrikes(ServerLevel level, State st, long now) {
        for (int i = st.strikes.size() - 1; i >= 0; i--) {
            double[] s = st.strikes.get(i);
            if (now < (long) s[3]) {
                continue;
            }
            st.strikes.remove(i);
            for (ServerPlayer p : level.players()) {
                if (p.isSpectator()) {
                    continue;
                }
                double d = Math.hypot(p.getX() - s[0], p.getZ() - s[2]);
                if (d < STRIKE_R + 0.3D && Math.abs(p.getY() - s[1]) < 3.5D) {
                    p.hurt(level.damageSources().magic(), STRIKE_DAMAGE);
                    p.setDeltaMovement(p.getDeltaMovement().add(0, 0.45D, 0));
                    p.hurtMarked = true;
                }
            }
            level.playSound(null, BlockPos.containing(s[0], s[1], s[2]), SoundEvents.GENERIC_EXPLODE,
                    SoundSource.HOSTILE, 0.8F, 1.6F);
        }
    }
}
