package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAnalysisPacket;
import com.hmbre.nullboss.NullEase;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The large nullification: a field / memory level write to the Null was refused. Presentation
 * only - it shows whatever text the {@link NullAnalysisPacket#BREACH} notice carries.
 *
 * <pre>
 * 0  .. STAB    inverted frame; a wall of memory (hex dump) rises around the Null
 * STAB .. CATCH red write accesses stab at it from every side
 * CATCH         a lattice shell closes and stops them dead; colour drains
 * .. BREAK      ROLLBACK: the value is rolled back
 * BREAK .. END  everything shatters outwards: WRITE REVERTED
 * </pre>
 * Writes arriving while it runs only raise its counter.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class NullBreachFx {

    private static final int STAB = 12;
    private static final int CATCH = 30;
    private static final int BREAK = 60;
    private static final int END = 125;
    private static final int SPEARS = 12;

    private static final int RED_RGB = 0xFF2A4A;
    private static final int WHITE_RGB = 0xF6F8FF;
    private static final int CYAN_RGB = 0x5FEFFF;

    private static final class Run {
        int age;
        int count;
        int mergedAt = -100;
        final LinkedHashSet<String> targets = new LinkedHashSet<>();
        long seed;
        Vec3[] dirs;
    }

    /** Screen pass inputs. */
    static final class Screen {
        float impact, invert, gray, chroma, glitch, burst, sphR, sphS;
    }

    private static final long RUNS_AT =
            com.hmbre.agent.Vault.Cell.<Map<Integer, Run>>lay(new HashMap<Integer, Run>());

    private static com.hmbre.agent.Vault.Cell<Map<Integer, Run>> RUNS() {
        return new com.hmbre.agent.Vault.Cell<>(RUNS_AT);
    }

    private NullBreachFx() {}

    static void receive(NullAnalysisPacket p) {
        Run r = RUNS().get().get(p.entityId);
        if (r == null) {
            r = new Run();
            r.seed = System.nanoTime();
            r.dirs = new Vec3[SPEARS];
            Random rnd = new Random(r.seed);
            for (int i = 0; i < SPEARS; i++) {
                double a = (i + rnd.nextDouble() * 0.6) * Math.PI * 2 / SPEARS;
                double y = -0.05 + rnd.nextDouble() * 0.75;
                r.dirs[i] = new Vec3(Math.cos(a), y, Math.sin(a)).normalize();
            }
            RUNS().get().put(p.entityId, r);
        } else {
            r.mergedAt = r.age;
        }
        r.count += p.count;
        if (!p.text.isEmpty() && (r.targets.size() < 3 || r.targets.contains(p.text))) {
            r.targets.add(p.text);
        }
    }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || RUNS().get().isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            RUNS().get().clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        RUNS().get().entrySet().removeIf(en -> {
            Run r = en.getValue();
            Entity e = NullPresence.find(mc.level, en.getKey());
            if (++r.age > END || !(e instanceof InvertedNullEntity)) {
                return true;
            }
            tick(mc, r, e);
            return false;
        });
    }

    private static void tick(Minecraft mc, Run r, Entity e) {
        boolean perf = com.hmbre.config.HmbClientConfig.performance();
        Vec3 c = e.position().add(0, e.getBbHeight() * 0.5, 0);
        switch (r.age) {
            case 1 -> {
                NullFx.addShake(1.0F);
                NullFx.addScreenGlitch(0.9F);
                sound(mc, c, SoundEvents.BEACON_DEACTIVATE, 2.0F, 0.5F);
            }
            case CATCH -> {
                NullFx.addShake(0.9F);
                sound(mc, c, SoundEvents.ANVIL_LAND, 1.2F, 0.5F);
                for (Vec3 d : r.dirs) {
                    NullParticles.shatter(c.add(d.scale(2.0)), perf ? 2 : 5, 0.25F, 0.06F,
                            new float[]{1.0F, 0.2F, 0.3F}, true);
                }
            }
            case BREAK -> {
                NullFx.addShake(2.2F);
                NullFx.addScreenGlitch(1.2F);
                NullFx.addImpact(e.position());
                NullParticles.shatter(c, perf ? 50 : 150, 1.1F, 0.12F, new float[]{1.0F, 0.25F, 0.4F}, true);
                NullParticles.shatter(c, perf ? 30 : 90, 0.6F, 0.1F, new float[]{1.0F, 1.0F, 1.0F}, true);
                sound(mc, c, SoundEvents.WARDEN_SONIC_BOOM, 2.5F, 0.6F);
                sound(mc, c, SoundEvents.GLASS_BREAK, 2.0F, 0.5F);
            }
            default -> {
                if (r.age > CATCH && r.age < BREAK) {
                    NullFx.addShake(0.05F);
                    // the held write leaks digits
                    Vec3 d = r.dirs[r.age % SPEARS];
                    NullParticles.P p = NullParticles.spawn(NullParticles.Kind.GLYPH, c.add(d.scale(2.0)),
                            d.scale(0.12), 0.1F, 1.0F, 0.25F, 0.35F, 16);
                    p.drag = 0.9F;
                }
            }
        }
    }

    private static void sound(Minecraft mc, Vec3 c, SoundEvent s, float vol, float pitch) {
        mc.level.playLocalSound(c.x, c.y, c.z, s, SoundSource.HOSTILE, vol, pitch, false);
    }

    // ---------------------------------------------------------------- screen

    static Screen screen(InvertedNullEntity e, float partial) {
        Run r = e == null ? null : RUNS().get().get(e.getId());
        if (r == null) {
            return null;
        }
        float t = r.age + partial;
        Screen s = new Screen();
        if (t < 3.0F) {
            s.impact = 1.0F;
            s.invert = 1.0F;
        } else if (t >= CATCH && t < CATCH + 2) {
            s.impact = 1.0F;
        } else if (t >= BREAK && t < BREAK + 4) {
            s.impact = 1.0F;
            s.invert = t < BREAK + 2 ? 1.0F : 0.0F;
        }
        if (t >= CATCH && t < BREAK) {
            s.gray = 0.75F;
        }
        if (t < CATCH) {
            s.chroma = 0.5F;
            s.glitch = 0.35F;
        }
        if (t >= BREAK) {
            float u = NullEase.span(BREAK, BREAK + 30, t);
            s.sphR = 0.6F + 64.0F * NullEase.outCubic(u);
            s.sphS = 1.0F - u;
            s.burst = 1.0F - NullEase.span(BREAK, BREAK + 14, t);
            s.chroma = 1.0F - u;
            s.gray = 0.75F * (1.0F - NullEase.span(BREAK, BREAK + 10, t));
        }
        return s;
    }

    // ---------------------------------------------------------------- world

    static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return !RUNS().get().isEmpty();
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) {
                return;
            }
            for (Map.Entry<Integer, Run> en : RUNS().get().entrySet()) {
                Entity e = NullPresence.find(mc.level, en.getKey());
                if (e != null) {
                    render(en.getValue(), e, cam, en.getValue().age + partial, partial, glow);
                }
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }

    private static float hash(long seed, int a, int b) {
        int h = (int) (seed ^ (seed >>> 32)) + a * 374761393 + b * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (float) 0x1000000;
    }

    private static void render(Run r, Entity e, Vec3 cam, float t, float partial, boolean glow) {
        Vec3 feet = e.getPosition(partial);
        Vec3 c = feet.add(0, e.getBbHeight() * 0.5, 0);
        float burst = NullEase.span(BREAK, BREAK + 28, t);
        memoryWall(r, c, t, burst, glow);
        spears(r, c, t, burst);
        shell(c, t, burst);
        if (t >= BREAK) {
            shock(feet, t);
        }
        labels(r, c, cam, t);
    }

    /** Rows of a hex dump around the Null; one cell is the field that is being written. */
    private static void memoryWall(Run r, Vec3 c, float t, float burst, boolean glow) {
        if (burst >= 1.0F) {
            return;
        }
        int rows = 5;
        int cols = com.hmbre.config.HmbClientConfig.performance() ? 7 : 12;
        float out = NullEase.outCubic(burst);
        int tick = (int) t;
        for (int row = 0; row < rows; row++) {
            float in = NullEase.outCubic((t - 2.0F - row * 2.0F) / 8.0F);
            if (in <= 0.0F) {
                continue;
            }
            float dir = row % 2 == 0 ? 1.0F : -1.0F;
            for (int col = 0; col < cols; col++) {
                boolean hot = row == 2 && col % 4 == 0;
                if (glow && !hot) {
                    continue; // only the attacked cells light up
                }
                // the wall turns, and stands still once the write has been caught
                double a = col * Math.PI * 2 / cols + dir * 0.02 * Math.min(t, CATCH) + row * 0.3;
                double rad = 6.0 + out * (6.0 + 6.0 * hash(r.seed, row, col));
                double y = (row - 2) * 0.75 * in + out * (hash(r.seed, col, row) - 0.3) * 4.0;
                int roll = t > CATCH && t < BREAK ? tick : tick / 4;
                int bytes = (int) (hash(r.seed + roll, row * 31 + col, 5) * 0xFFFFFF);
                String s = hot && t >= CATCH && t < BREAK ? "[READ-ONLY]"
                        : String.format("%04X: %02X %02X %02X", 0x7F00 + row * 0x100 + col * 8, bytes >> 16 & 255,
                        bytes >> 8 & 255, bytes & 255);
                NullDraw.text(s, c.add(Math.cos(a) * rad, y, Math.sin(a) * rad), hot ? 0.34F : 0.24F,
                        hot ? RED_RGB : row % 2 == 0 ? WHITE_RGB : CYAN_RGB, in * (1.0F - burst) * (hot ? 1.0F : 0.6F),
                        true, null, true);
            }
        }
    }

    /** Red write accesses: straight into the Null, held at the shell, then broken apart. */
    private static void spears(Run r, Vec3 c, float t, float burst) {
        if (t < STAB || burst >= 1.0F) {
            return;
        }
        for (int i = 0; i < SPEARS; i++) {
            Vec3 d = r.dirs[i];
            float u = NullEase.inCubic(NullEase.span(STAB + i * 0.4F, CATCH, t));
            double tip = Mth.lerp(u, 16.0, 2.0);
            double tail = tip + 6.0 + 4.0 * hash(r.seed, i, 40);
            if (burst <= 0.0F) {
                double shiver = t > CATCH ? 0.06 * Math.sin(t * 5.0 + i * 2.0) : 0.0;
                Vec3 p0 = c.add(d.scale(tip + shiver));
                NullDraw.glowLine(p0, c.add(d.scale(tail)), 0.07F, 1.0F, 0.12F, 0.22F, 0.95F);
                NullDraw.text("WRITE", c.add(d.scale(tail + 0.3)), 0.22F, RED_RGB, 0.9F, true, null, true);
                if (t > CATCH) {
                    // the point where the shell stops it
                    Vec3 u1 = d.cross(new Vec3(0, 1, 0)).normalize();
                    float ring = (t * 0.07F + i * 0.3F) % 1.0F;
                    NullDraw.ring(true, p0, u1, d.cross(u1), 0.15 + ring * 0.7, 6, 0.03F, 1.0F, 0.5F, 0.6F, 1.0F - ring);
                }
                continue;
            }
            for (int k = 0; k < 6; k++) {
                double s0 = Mth.lerp(k / 6.0, tip, tail) + burst * (4.0 + 10.0 * hash(r.seed, i, k));
                Vec3 off = new Vec3(hash(r.seed, i, k + 50) - 0.5, hash(r.seed, i, k + 60) - 0.5,
                        hash(r.seed, i, k + 70) - 0.5).scale(5.0 * burst);
                Vec3 p = c.add(d.scale(s0)).add(off);
                NullDraw.line(true, p, p.add(d.add(off.scale(0.3)).scale(0.7)), 0.07F, 1.0F, 0.3F, 0.4F, 1.0F - burst);
            }
        }
    }

    /** The lattice that closes around the Null and refuses the write. */
    private static void shell(Vec3 c, float t, float burst) {
        float in = NullEase.outCubic((t - (CATCH - 7)) / 7.0F);
        if (in <= 0.0F || burst >= 1.0F) {
            return;
        }
        for (int k = 0; k < 3; k++) {
            double h = (1.05 + k * 0.28) * (1.0 + 3.0 * (1.0 - in)) * (1.0 + burst * (3.0 + k * 2.0));
            float spin = t * 0.03F * (k % 2 == 0 ? 1 : -1) + k;
            Quaternionf q = new Quaternionf().rotateY(spin).rotateX(spin * 0.7F).rotateZ(k * 0.5F);
            float a = in * (1.0F - burst) * (1.0F - k * 0.2F);
            NullDraw.wireBox(c, q, h, h, h, 0.05F, 1.0F, 1.0F, 1.0F, a);
            if (t >= CATCH && t < CATCH + 8) {
                NullDraw.wireBox(c, q, h * 1.05, h * 1.05, h * 1.05, 0.12F, 1.0F, 0.2F, 0.35F,
                        a * (1.0F - (t - CATCH) / 8.0F));
            }
        }
    }

    /** Floor squares and a column of light when everything shatters. */
    private static void shock(Vec3 feet, float t) {
        for (int k = 0; k < 4; k++) {
            float u = NullEase.span(BREAK + k * 3.0F, BREAK + 26 + k * 3.0F, t);
            if (u <= 0.0F || u >= 1.0F) {
                continue;
            }
            double h = 1.0 + 22.0 * NullEase.outCubic(u);
            double y = feet.y + 0.06;
            Vec3[] p = {new Vec3(feet.x - h, y, feet.z - h), new Vec3(feet.x + h, y, feet.z - h),
                    new Vec3(feet.x + h, y, feet.z + h), new Vec3(feet.x - h, y, feet.z + h)};
            for (int i = 0; i < 4; i++) {
                NullDraw.glowLine(p[i], p[(i + 1) % 4], 0.16F * (1.0F - u) + 0.03F, 1.0F, k % 2 == 0 ? 1.0F : 0.2F,
                        k % 2 == 0 ? 1.0F : 0.35F, 1.0F - u);
            }
        }
        float u = NullEase.span(BREAK, BREAK + 22, t);
        if (u < 1.0F) {
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4;
                double rad = 0.3 + 2.5 * NullEase.outCubic(u);
                Vec3 p = feet.add(Math.cos(a) * rad, 0, Math.sin(a) * rad);
                NullDraw.glowLine(p, p.add(0, 46, 0), 0.12F * (1.0F - u), 1.0F, 1.0F, 1.0F, 1.0F - u);
            }
        }
    }

    private static void labels(Run r, Vec3 c, Vec3 cam, float t) {
        // readable from anywhere in the arena
        float k = (float) Mth.clamp(cam.distanceTo(c) / 10.0, 1.0, 4.0);
        Vec3 at = c.add(0, 2.0 + 0.6 * k, 0);
        float fade = 1.0F - NullEase.span(END - 14, END, t);
        String target = r.targets.isEmpty() ? "UNKNOWN_FIELD" : String.join(" / ", List.copyOf(r.targets));
        int tick = (int) t;
        if (t < CATCH) {
            boolean blink = tick % 4 == 0;
            NullDraw.text("!! DIRECT MEMORY WRITE DETECTED !!", at.add(0, 0.6 * k, 0), 0.42F * k, RED_RGB,
                    blink ? 0.4F : 1.0F, true, null, true);
            int shown = Math.min(target.length(), (int) (t * 2.0F));
            NullDraw.text(target.substring(0, shown), at, 0.34F * k, WHITE_RGB, 1.0F, true, null, true);
        } else if (t < BREAK) {
            float u = NullEase.span(CATCH + 3, BREAK - 4, t);
            StringBuilder sb = new StringBuilder("ROLLBACK [");
            for (int i = 0; i < 12; i++) {
                sb.append(i < Math.round(u * 12) ? '#' : '-');
            }
            sb.append("] ").append(Math.round(u * 100)).append('%');
            NullDraw.text("WRITE INTERCEPTED", at.add(0, 0.6 * k, 0), 0.46F * k, WHITE_RGB, 1.0F, true, null, true);
            NullDraw.text(target, at, 0.3F * k, RED_RGB, 1.0F, true, null, true);
            NullDraw.text(sb.toString(), at.add(0, -0.45 * k, 0), 0.28F * k, CYAN_RGB, 1.0F, true, null, true);
        } else {
            float pop = 1.0F + 1.2F * (1.0F - NullEase.outCubic((t - BREAK) / 9.0F));
            boolean tear = t < BREAK + 12 || hash(r.seed, tick / 3, 80) > 0.85F;
            Vec3 head = at.add(0, 0.6 * k, 0);
            if (tear) {
                Vec3 side = head.subtract(cam).cross(new Vec3(0, 1, 0)).normalize()
                        .scale(0.12 * k * (hash(r.seed, tick, 81) + 0.4));
                NullDraw.text("WRITE REVERTED", head.add(side), 0.8F * k * pop, RED_RGB, 0.6F * fade, true, null, true);
                NullDraw.text("WRITE REVERTED", head.subtract(side), 0.8F * k * pop, CYAN_RGB, 0.6F * fade, true, null, true);
            }
            NullDraw.text("WRITE REVERTED", head, 0.8F * k * pop, WHITE_RGB, fade, true, null, true);
            NullDraw.text(target + " :: READ-ONLY", at.add(0, -0.25 * k, 0), 0.3F * k, CYAN_RGB, fade, true, null, true);
        }
        if (r.count > 1) {
            float pulse = Mth.clamp(1.0F - (t - r.mergedAt) / 6.0F, 0.0F, 1.0F);
            NullDraw.text("x" + r.count, at.add(0, 1.35 * k, 0), (0.42F + 0.2F * pulse) * k, RED_RGB, fade, true, null, true);
        }
    }
}
