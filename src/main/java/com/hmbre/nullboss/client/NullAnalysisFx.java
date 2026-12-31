package com.hmbre.nullboss.client;

import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAnalysisPacket;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Interference analysis display. Each nullified interference is first visualised by its
 * nature (value / vector / method name), held inside a green analysis frame, then broken
 * apart pixel by pixel, and finally a small verdict (INVALIDATED / NULLIFIED / DENIED) remains.
 */
public final class NullAnalysisFx {

    private static final int GREEN = 0x39FF7A;
    private static final int WHITE = 0xF2F6FF;
    private static final int RED = 0xFF2A6A;
    private static final String GLITCH_CHARS = "#%&$@!?/\\|<>[]{}=+*^~01";

    private static final class Popup {
        int entityId;
        byte kind;
        float value;
        Vec3 vec;
        String text;
        int age;
        int slot;
        long seed;
        int life;
        String[] lines;
        String verdict;
        /** Orientation frozen at spawn: faces the player once, then keeps its direction. */
        org.joml.Quaternionf orient;
        Vec3 right;
        Vec3 up;
        /** Interferences this one display stands for (spammed hits are merged into it). */
        int count;
        /** Distinct methods merged into a CRITICAL display, most recent last. */
        final java.util.LinkedHashSet<String> methods = new java.util.LinkedHashSet<>();
        /** Age at the last merge (drives the counter pulse). */
        int mergedAt = -100;
    }

    private static final long LIST_AT =
            com.hmbre.agent.Vault.Cell.<List<Popup>>lay(new ArrayList<Popup>());

    private static com.hmbre.agent.Vault.Cell<List<Popup>> LIST() {
        return new com.hmbre.agent.Vault.Cell<>(LIST_AT);
    }

    private static int slotCounter;

    private NullAnalysisFx() {}

    public static void receive(NullAnalysisPacket p) {
        if (p.kind == NullAnalysisPacket.BREACH) {
            NullBreachFx.receive(p);
            return;
        }
        if (p.kind == NullAnalysisPacket.CRITICAL) {
            NullForceFx.noteMethod(p.text);
            com.hmbre.override.client.OverrideStrikeFx.denied(p.entityId);
        }
        // a display of the same kind that is still being shown absorbs the new notice: a spammed
        // attack keeps ONE analysis that counts up instead of stacking dozens of them
        for (Popup q : LIST().get()) {
            if (q.entityId == p.entityId && q.kind == p.kind && q.age < crumbleStart(q) - 2) {
                q.count += p.count;
                q.value += p.value;
                if (p.kind == NullAnalysisPacket.KNOCKBACK) {
                    q.vec = new Vec3(p.vx, p.vy, p.vz);
                }
                if (!p.text.isEmpty()) {
                    q.methods.remove(p.text);
                    q.methods.add(p.text);
                }
                q.mergedAt = q.age;
                build(q);
                if (p.kind == NullAnalysisPacket.CRITICAL) {
                    NullFx.addShake(0.12F);
                }
                return;
            }
        }
        Popup pp = new Popup();
        pp.entityId = p.entityId;
        pp.kind = p.kind;
        pp.value = p.value;
        pp.vec = new Vec3(p.vx, p.vy, p.vz);
        pp.text = p.text;
        pp.count = p.count;
        if (!p.text.isEmpty()) {
            pp.methods.add(p.text);
        }
        pp.slot = slotCounter++ & 3;
        pp.seed = System.nanoTime();
        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        pp.orient = new org.joml.Quaternionf(cam.rotation());
        Vector3f left = cam.getLeftVector();
        Vector3f upv = cam.getUpVector();
        pp.right = new Vec3(-left.x, -left.y, -left.z);
        pp.up = new Vec3(upv.x, upv.y, upv.z);
        pp.life = switch (p.kind) {
            case NullAnalysisPacket.DAMAGE, NullAnalysisPacket.KNOCKBACK -> 56;
            case NullAnalysisPacket.METHOD -> 60;
            case NullAnalysisPacket.CRITICAL -> 80;
            default -> 26;
        };
        if (p.kind == NullAnalysisPacket.CRITICAL) {
            NullFx.addShake(0.6F);
            NullFx.addScreenGlitch(0.5F);
        }
        build(pp);
        LIST().get().add(pp);
        while (LIST().get().size() > 10) {
            LIST().get().remove(0);
        }
    }

    /** Text of a display from what it stands for (one interference or a merged batch). */
    private static void build(Popup pp) {
        int n = pp.count;
        boolean many = n > 1;
        String times = many ? " x" + n : "";
        switch (pp.kind) {
            case NullAnalysisPacket.DAMAGE -> {
                pp.lines = new String[]{"DAMAGE DETECTED" + times,
                        (many ? "TOTAL_VALUE: " : "DAMAGE_VALUE: ") + fmt(pp.value)};
                pp.verdict = many ? n + " HITS INVALIDATED" : "INVALIDATED";
            }
            case NullAnalysisPacket.KNOCKBACK -> {
                pp.lines = new String[]{"KNOCKBACK DETECTED" + times,
                        String.format(Locale.ROOT, "VECTOR: (%.1f, %.1f, %.1f)", pp.vec.x, pp.vec.y, pp.vec.z)};
                pp.verdict = many ? n + " VECTORS NULLIFIED" : "VECTOR NULLIFIED";
            }
            case NullAnalysisPacket.METHOD -> {
                pp.lines = new String[]{"METHOD DETECTED" + times, latest(pp, pp.text)};
                pp.verdict = many ? n + " EXECUTIONS BLOCKED" : "EXECUTION BLOCKED";
            }
            case NullAnalysisPacket.CRITICAL -> {
                String main = latest(pp, "Entity.remove()");
                pp.lines = new String[]{"CRITICAL OPERATION DETECTED" + times, main, "Entity.discard()", "Entity.kill()"};
                // the other lines list the other methods that were merged, else the usual suspects
                java.util.List<String> others = new java.util.ArrayList<>(pp.methods);
                others.remove(main);
                java.util.Collections.reverse(others);
                String[] fill = {"Entity.discard()", "Entity.kill()", "Entity.remove()"};
                int fi = 0;
                for (int li = 2; li < 4; li++) {
                    if (li - 2 < others.size()) {
                        pp.lines[li] = others.get(li - 2);
                    } else {
                        while (fi < fill.length && (fill[fi].equals(main) || others.contains(fill[fi]))) {
                            fi++;
                        }
                        pp.lines[li] = fi < fill.length ? fill[fi++] : "";
                    }
                }
                if (others.size() > 2) {
                    pp.lines[3] = pp.lines[3] + "  +" + (others.size() - 2);
                }
                pp.verdict = many ? n + " OPERATIONS DENIED" : "OPERATION DENIED";
            }
            default -> {
                pp.lines = new String[]{"ANALYZED " + pp.text + times, "SAMPLE: " + fmt(pp.value)};
                pp.verdict = "";
            }
        }
    }

    private static String latest(Popup pp, String fallback) {
        String last = fallback;
        for (String m : pp.methods) {
            last = m;
        }
        return last == null || last.isEmpty() ? fallback : last;
    }

    private static String fmt(float v) {
        if (v >= 1.0E6F || Float.isInfinite(v)) {
            return Float.isInfinite(v) ? "INF" : String.format(Locale.ROOT, "%.3e", v);
        }
        return v == Math.floor(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.2f", v);
    }

    public static void clear() {
        LIST().get().clear();
    }

    // ---------------------------------------------------------------- layout

    private static final class Layout {
        Vec3 origin;
        Vec3 right;
        Vec3 up;
        org.joml.Quaternionf orient;
        float scale;
    }

    private static Layout layout(Popup p, Entity e, float partial) {
        Layout l = new Layout();
        l.right = p.right;
        l.up = p.up;
        l.orient = p.orient;
        double x = Mth.lerp(partial, e.xo, e.getX());
        double y = Mth.lerp(partial, e.yo, e.getY());
        double z = Mth.lerp(partial, e.zo, e.getZ());
        boolean big = p.kind == NullAnalysisPacket.CRITICAL;
        l.scale = big ? 0.32F : (p.kind == NullAnalysisPacket.SAMPLE ? 0.18F : 0.24F);
        double side = (p.slot & 1) == 0 ? 1.0 : -1.0;
        double lift = 1.45 + (p.slot >> 1) * 0.8;
        if (big) {
            side = 0.0;
            lift = 3.0;
        }
        l.origin = new Vec3(x, y + lift, z).add(l.right.scale(side * 2.1));
        return l;
    }

    private static Vec3 at(Layout l, double px, double py) {
        return l.origin.add(l.right.scale(px)).add(l.up.scale(py));
    }

    // ---------------------------------------------------------------- tick

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            LIST().get().clear();
            return;
        }
        for (Iterator<Popup> it = LIST().get().iterator(); it.hasNext(); ) {
            Popup p = it.next();
            p.age++;
            Entity e = NullPresence.find(mc.level, p.entityId);
            if (p.age > p.life || !(e instanceof InvertedNullEntity)) {
                it.remove();
                continue;
            }
            int crumbleStart = crumbleStart(p);
            int crumbleEnd = crumbleStart + 14;
            if (p.age >= crumbleStart && p.age < crumbleEnd && p.kind != NullAnalysisPacket.SAMPLE) {
                Layout l = layout(p, e, 0.0F);
                float charW = l.scale * 0.62F;
                Random r = new Random(p.seed + p.age);
                for (int li = 0; li < p.lines.length; li++) {
                    String s = p.lines[li];
                    int n = s.length();
                    for (int k = 0; k < 2; k++) {
                        int ci = r.nextInt(Math.max(1, n));
                        Vec3 pos = at(l, (ci - n / 2.0) * charW, -li * l.scale * 1.25);
                        Vec3 vel = l.right.scale((r.nextFloat() - 0.5) * 0.06).add(l.up.scale(r.nextFloat() * 0.04))
                                .add((r.nextFloat() - 0.5) * 0.04, 0, (r.nextFloat() - 0.5) * 0.04);
                        NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.SQUARE, pos, vel,
                                l.scale * 0.1F, 0.22F, 1.0F, 0.48F, 12 + r.nextInt(10));
                        pp.gravity = 0.004F;
                        pp.drag = 0.9F;
                    }
                }
            }
        }
    }

    private static int crumbleStart(Popup p) {
        return switch (p.kind) {
            case NullAnalysisPacket.CRITICAL -> 30;
            case NullAnalysisPacket.SAMPLE -> 14;
            default -> 18;
        };
    }

    // ---------------------------------------------------------------- render

    public static void render(float partial) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        for (Popup p : LIST().get()) {
            Entity e = NullPresence.find(mc.level, p.entityId);
            if (e == null) {
                continue;
            }
            Layout l = layout(p, e, partial);
            float t = p.age + partial;
            int cs = crumbleStart(p);
            switch (p.kind) {
                case NullAnalysisPacket.KNOCKBACK -> renderVector(p, l, e, partial, t, cs);
                default -> { }
            }
            renderLines(p, l, t, cs);
        }
    }

    private static void renderLines(Popup p, Layout l, float t, int cs) {
        Random r = new Random(p.seed + (long) (t * 0.5F));
        float charW = l.scale * 0.62F;
        float reveal = t / 5.0F;
        float crumble = Mth.clamp((t - cs) / 14.0F, 0.0F, 1.0F);
        boolean critical = p.kind == NullAnalysisPacket.CRITICAL;
        float fadeIn = Mth.clamp(t / 3.0F, 0.0F, 1.0F);
        float maxW = 0;
        for (int li = 0; li < p.lines.length; li++) {
            String src = p.lines[li];
            maxW = Math.max(maxW, src.length() * charW);
            // typing reveal
            int shown = Math.min(src.length(), (int) (reveal * src.length() * (li == 0 ? 1.0F : 0.7F)));
            if (li > 0 && t < 3.0F) {
                shown = 0;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < shown; i++) {
                char c = src.charAt(i);
                // destruction: chars are replaced by noise, then removed, one by one
                float order = (float) new Random(p.seed * 31 + li * 97 + i).nextFloat();
                if (crumble > 0.0F && order < crumble * 1.25F) {
                    if (order < crumble * 1.25F - 0.3F) {
                        c = ' ';
                    } else {
                        c = GLITCH_CHARS.charAt(r.nextInt(GLITCH_CHARS.length()));
                    }
                }
                sb.append(c);
            }
            String s = sb.toString();
            int color = li == 0 ? (critical ? RED : GREEN) : (critical && li == 1 ? WHITE : GREEN);
            float lineScale = (critical && li == 1) ? l.scale * 1.5F : l.scale;
            double y = -li * l.scale * 1.3 - (critical && li > 1 ? l.scale * 0.6 : 0);
            // horizontal slip while breaking
            double slip = crumble > 0 ? (r.nextFloat() - 0.5) * 0.15 * crumble : 0;
            float alpha = fadeIn * (1.0F - Mth.clamp((crumble - 0.7F) / 0.3F, 0.0F, 1.0F));
            if (alpha > 0.02F && !s.isEmpty()) {
                NullDraw.text(s, at(l, slip, y), lineScale, color, alpha, false, l.orient, true);
                if (crumble > 0.0F && r.nextFloat() < 0.5F) {
                    // RGB split ghost of the breaking line
                    NullDraw.text(s, at(l, slip + 0.03, y), lineScale, 0xFF00D0, alpha * 0.45F, false, l.orient, true);
                }
            }
        }

        // analysis frame: corner brackets around the value line, breaking with the text
        if (p.kind != NullAnalysisPacket.SAMPLE) {
            float frameIn = Mth.clamp((t - 3.0F) / 4.0F, 0.0F, 1.0F);
            float frameA = frameIn * (1.0F - crumble);
            if (frameA > 0.02F) {
                double hw = maxW * 0.55 + 0.08;
                double top = l.scale * 0.75;
                double bottom = -(p.lines.length - 1) * l.scale * 1.3 - l.scale * 0.75 - (critical ? l.scale : 0);
                double c = Math.min(hw, 0.25);
                double spread = crumble * 0.4;
                float lw = 0.014F;
                float g0 = 0.22F, g1 = 1.0F, g2 = 0.48F;
                if (critical) {
                    g0 = 1.0F;
                    g1 = 0.16F;
                    g2 = 0.42F;
                }
                double[][] corners = {{-hw, top, 1, -1}, {hw, top, -1, -1}, {-hw, bottom, 1, 1}, {hw, bottom, -1, 1}};
                for (double[] k : corners) {
                    double ox = k[0] + Math.signum(k[0]) * spread;
                    double oy = k[1] + Math.signum(k[1]) * spread;
                    Vec3 cp = at(l, ox, oy);
                    NullDraw.glowLine(cp, at(l, ox + k[2] * c, oy), lw, g0, g1, g2, frameA);
                    NullDraw.glowLine(cp, at(l, ox, oy + k[3] * c * 0.7), lw, g0, g1, g2, frameA);
                }
                // scan bar sweeping the frame once while holding
                float scan = Mth.clamp((t - 6.0F) / 10.0F, 0.0F, 1.0F);
                if (scan > 0 && scan < 1 && crumble <= 0) {
                    double sy = Mth.lerp(scan, top, bottom);
                    NullDraw.line(true, at(l, -hw, sy), at(l, hw, sy), 0.01F, g0, g1, g2, 0.6F);
                }
            }
        }

        // verdict
        if (!p.verdict.isEmpty()) {
            float vt = t - (cs + 12.0F);
            if (vt > 0) {
                float a = Mth.clamp(vt / 3.0F, 0, 1) * (1.0F - Mth.clamp((t - (p.life - 8.0F)) / 8.0F, 0, 1));
                boolean flick = new Random(p.seed + (long) t).nextFloat() < 0.15F;
                if (!flick) {
                    double y = -(p.lines.length - 1) * l.scale * 0.65;
                    int color = critical ? RED : WHITE;
                    NullDraw.text(p.verdict, at(l, 0, y), l.scale * (critical ? 1.3F : 0.95F), color, a, false, l.orient, true);
                    NullDraw.text("↓", at(l, 0, y + l.scale * 1.2), l.scale * 0.8F, GREEN, a * 0.6F, false, l.orient, true);
                }
            }
        }

        // merged display: a counter beside the frame that pulses on every absorbed notice
        if (p.count > 1) {
            float pulse = Mth.clamp(1.0F - (t - p.mergedAt) / 6.0F, 0.0F, 1.0F);
            float ca = Mth.clamp(t / 3.0F, 0, 1) * (1.0F - Mth.clamp((t - (p.life - 8.0F)) / 8.0F, 0, 1));
            if (ca > 0.02F) {
                double cx = maxW * 0.55 + 0.25 + l.scale * 1.2;
                NullDraw.text("x" + p.count, at(l, cx, -l.scale * 0.3), l.scale * (1.4F + 0.5F * pulse),
                        critical ? RED : WHITE, ca, false, l.orient, true);
            }
        }

        // critical: warning strings scattered around
        if (critical && t < cs + 20) {
            Random wr = new Random(p.seed);
            String[] warn = {"!! WARNING !!", "ACCESS VIOLATION", "REMOVAL REQUEST", "0xDEAD_NULL", "SEGMENT FAULT", "REFERENCE LOST"};
            for (int i = 0; i < warn.length; i++) {
                double ox = (wr.nextFloat() - 0.5) * 3.6;
                double oy = (wr.nextFloat() - 0.5) * 2.2;
                float appear = Mth.clamp((t - i * 1.5F) / 2.0F, 0, 1);
                float blink = ((int) (t * 2) + i) % 3 == 0 ? 0.35F : 1.0F;
                NullDraw.text(warn[i], at(l, ox, oy), l.scale * 0.6F, RED, appear * blink * 0.85F, false, l.orient, true);
            }
        }
    }

    private static void renderVector(Popup p, Layout l, Entity e, float partial, float t, int cs) {
        double x = Mth.lerp(partial, e.xo, e.getX());
        double y = Mth.lerp(partial, e.yo, e.getY()) + 1.0;
        double z = Mth.lerp(partial, e.zo, e.getZ());
        Vec3 base = new Vec3(x, y, z);
        Vec3 v = p.vec;
        double len = v.length();
        if (len < 1e-3) {
            return;
        }
        Vec3 dir = v.scale(1.0 / len);
        double shown = Math.min(1.0, t / 5.0) * Math.min(3.0, 0.8 + len * 0.15);
        Vec3 tip = base.add(dir.scale(shown));
        float crumble = Mth.clamp((t - cs) / 14.0F, 0.0F, 1.0F);
        float a = 1.0F - crumble;
        if (crumble <= 0.0F) {
            NullDraw.glowLine(base, tip, 0.03F, 0.22F, 1.0F, 0.48F, 1.0F);
            // arrow head
            Vec3 side = dir.cross(new Vec3(0, 1, 0));
            if (side.lengthSqr() < 1e-4) {
                side = new Vec3(1, 0, 0);
            }
            side = side.normalize().scale(0.14);
            Vec3 back = tip.subtract(dir.scale(0.25));
            NullDraw.glowLine(tip, back.add(side), 0.03F, 0.22F, 1.0F, 0.48F, 1.0F);
            NullDraw.glowLine(tip, back.subtract(side), 0.03F, 0.22F, 1.0F, 0.48F, 1.0F);
            // XYZ components
            double s = shown / Math.max(len, 1e-3);
            NullDraw.line(true, base, base.add(v.x * s, 0, 0), 0.015F, 1.0F, 0.25F, 0.3F, 0.8F);
            NullDraw.line(true, base, base.add(0, v.y * s, 0), 0.015F, 0.3F, 1.0F, 0.35F, 0.8F);
            NullDraw.line(true, base, base.add(0, 0, v.z * s), 0.015F, 0.3F, 0.5F, 1.0F, 0.8F);
            NullDraw.text(String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", tip.x, tip.y, tip.z),
                    tip.add(0, 0.2, 0), 0.16F, GREEN, Mth.clamp(t / 4.0F, 0, 1), false, l.orient, true);
        } else {
            // the vector is decomposed: segments drift apart and vanish
            int segs = 7;
            Random r = new Random(p.seed);
            for (int i = 0; i < segs; i++) {
                double u0 = i / (double) segs;
                double u1 = (i + 0.6) / segs;
                Vec3 drift = new Vec3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).scale(0.6 * crumble);
                Vec3 s0 = base.add(dir.scale(shown * u0)).add(drift);
                Vec3 s1 = base.add(dir.scale(shown * u1)).add(drift);
                NullDraw.line(true, s0, s1, 0.03F * a, 0.22F, 1.0F, 0.48F, a);
            }
        }
    }
}
