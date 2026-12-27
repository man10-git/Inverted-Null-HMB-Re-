package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullEase;
import com.hmbre.nullboss.NullState;
import com.hmbre.nullboss.force.NullForce;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Presentation of the force attacks ({@link NullForce}). Everything here is computed from the
 * synced kind + start tick only; nothing reads or decides the gameplay
 * ({@code force/NullForceEffects}). {@link NullFx} asks {@link #params} for the shader inputs
 * and this class draws its own world VFX (coordinate lines, system messages).
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class NullForceFx {

    /** Shader / screen inputs of the running force attack (neutral values = no effect). */
    public static final class P {
        public NullForce kind = NullForce.NONE;
        public float t;
        // cyber pass (ForceA / ForceB / ForceC)
        public float desat;
        public float eraseR = 1.0E6F;
        public float black;
        public float wire;
        public float hGlow;
        public float hWarp;
        public float flip;
        public float fold;
        public float invert;
        public float rebuildR;
        /** Accent colours driven to white / swapped with each other. */
        public float white;
        public float swap;
        /** Force tick at which the space stops moving (< 0: it runs). */
        public float freezeAt = -1.0F;
        // screen pass
        public float gray;
        public float impact;
        public float scrInvert;
        public float glitch;
    }

    private static final P NEUTRAL = new P();
    private static final Deque<String> METHODS = new ArrayDeque<>();

    private NullForceFx() {}

    /** The Null whose force attack is running (the one the effects follow), or null. */
    public static InvertedNullEntity running() {
        InvertedNullEntity e = NullFx.nearestNull();
        return e != null && e.getState() == NullState.FIGHT && e.getForce() != NullForce.NONE ? e : null;
    }

    /** Detected operation names (fed from the analysis notices), newest last. */
    public static void noteMethod(String m) {
        if (m == null || m.isEmpty()) {
            return;
        }
        METHODS.remove(m);
        METHODS.addLast(m);
        while (METHODS.size() > 4) {
            METHODS.pollFirst();
        }
    }

    public static P params(float partial) {
        InvertedNullEntity e = running();
        if (e == null) {
            return NEUTRAL;
        }
        NullForce k = e.getForce();
        float t = e.forceTime(partial);
        P p = new P();
        p.kind = k;
        p.t = t;
        int s = k.strike;
        switch (k) {
            case WORLD_TERMINATION -> {
                p.white = smooth(NullForce.WT_WHITE, NullForce.WT_WHITE + 10, t) * (1.0F - smooth(s, s + 30, t));
                if (t >= NullForce.WT_FREEZE && t < s) {
                    p.freezeAt = NullForce.WT_FREEZE;
                }
                if (t >= NullForce.WT_BW && t < NullForce.WT_VOID) {
                    p.impact = 1.0F;
                    p.gray = 1.0F;
                }
                if (t >= NullForce.WT_VOID && t < s) {
                    p.black = 1.0F;
                }
                if (t >= s && t < s + 36) {
                    p.rebuildR = 2.0F + 420.0F * NullEase.outCubic((t - s) / 36.0F);
                    p.glitch = 1.0F - (t - s) / 36.0F;
                }
                if (t >= s && t < s + 2) {
                    p.impact = 1.0F;
                    p.scrInvert = 1.0F;
                }
                if (t >= NullForce.WT_CONVERGE && t < NullForce.WT_BW) {
                    p.glitch = Math.max(p.glitch, 0.3F * smooth(NullForce.WT_CONVERGE, NullForce.WT_BW, t));
                }
            }
            case ZERO_DIMENSION -> {
                p.desat = smooth(0, NullForce.ZD_DRAIN, t) * (1.0F - smooth(s, s + 30, t));
                p.gray = p.desat * 0.7F;
                if (t >= NullForce.ZD_ERASE0 && t < s) {
                    float u = NullEase.inCubic(NullEase.span(NullForce.ZD_ERASE0, NullForce.ZD_ERASE1, t));
                    p.eraseR = 420.0F * (1.0F - u);
                } else if (t >= s && t < s + 40) {
                    p.eraseR = 2.0F + 420.0F * NullEase.outCubic((t - s) / 40.0F);
                }
                if (t >= s && t < s + 3) {
                    p.impact = 1.0F;
                    p.scrInvert = t < s + 1 ? 1.0F : 0.0F;
                }
                if (t >= s && t < s + 20) {
                    p.glitch = 1.0F - (t - s) / 20.0F;
                }
            }
            case SYSTEM_OVERRIDE -> {
                int line = (int) (t / NullForce.SO_LINE);
                float since = t - line * NullForce.SO_LINE;
                if (t < NullForce.SO_REWRITE && since < 3) {
                    p.glitch = 0.35F;
                }
                if (t >= NullForce.SO_WIRE && t < s + 6) {
                    // flickers into wireframe, then holds
                    p.wire = t < NullForce.SO_WIRE + 8 ? (((int) t) % 2 == 0 ? 1.0F : 0.0F) : 1.0F;
                }
                if (t >= s && t < s + 3) {
                    p.impact = 1.0F;
                    p.scrInvert = 1.0F;
                }
                if (t >= s) {
                    // the space has been rewritten into another state
                    p.swap = 1.0F - smooth(s + 20, k.duration, t);
                    p.white = 1.0F - smooth(s, s + 14, t);
                    p.glitch = Math.max(p.glitch, 0.8F * (1.0F - smooth(s, s + 16, t)));
                }
            }
            case INVERTED_HORIZON -> {
                p.hGlow = smooth(0, NullForce.IH_GLOW, t) * (1.0F - smooth(s, s + 25, t));
                p.hWarp = smooth(NullForce.IH_WARP0, NullForce.IH_WARP0 + 40, t) * (1.0F - smooth(s, s + 20, t));
                if (t < s) {
                    p.flip = Mth.PI * NullEase.inOutCubic(NullEase.span(NullForce.IH_FLIP0, NullForce.IH_FLIP1, t));
                }
                if (t >= NullForce.IH_FOLD0 && t < s) {
                    p.fold = Mth.lerp(NullEase.inOutCubic(NullEase.span(NullForce.IH_FOLD0, s - 8, t)), 420.0F, 12.0F);
                }
                if (t >= NullForce.IH_INVERT && t < s) {
                    p.invert = 1.0F;
                }
                if (t >= s && t < s + 3) {
                    p.impact = 1.0F;
                    p.scrInvert = 1.0F;
                }
                if (t >= s && t < s + 24) {
                    p.glitch = 1.0F - (t - s) / 24.0F;
                }
            }
            default -> {
                return NEUTRAL;
            }
        }
        return p;
    }

    /** Space animation clock: stands still while the space is frozen. */
    public static float time(float seconds, P p) {
        if (p.freezeAt >= 0.0F && p.t > p.freezeAt) {
            return seconds - (p.t - p.freezeAt) / 20.0F;
        }
        return seconds;
    }

    /** Applies the accent overrides (white / swap) to a pair of accent colours in place. */
    public static void accents(float[] a, float[] a2, P p) {
        if (p.swap > 0.0F) {
            for (int i = 0; i < 3; i++) {
                float x = a[i];
                a[i] = Mth.lerp(p.swap, x, a2[i]);
                a2[i] = Mth.lerp(p.swap, a2[i], x);
            }
        }
        if (p.white > 0.0F) {
            for (int i = 0; i < 3; i++) {
                a[i] = Mth.lerp(p.white, a[i], 1.0F);
                a2[i] = Mth.lerp(p.white, a2[i], 1.0F);
            }
        }
    }

    // =====================================================================================
    // Tick: camera shake / glitch kicks
    // =====================================================================================

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || Minecraft.getInstance().isPaused()) {
            return;
        }
        InvertedNullEntity e = running();
        if (e == null) {
            return;
        }
        NullForce k = e.getForce();
        int t = (int) e.forceTime(0.0F);
        if (t == k.strike) {
            NullFx.addShake(1.6F);
            NullFx.addScreenGlitch(1.0F);
        } else if (t > k.strike && t < k.strike + 20) {
            NullFx.addShake(0.25F);
        } else if (k == NullForce.WORLD_TERMINATION && t > NullForce.WT_CONVERGE && t < NullForce.WT_BW) {
            NullFx.addShake(0.08F);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        METHODS.clear();
    }

    // =====================================================================================
    // World VFX
    // =====================================================================================

    static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return running() != null;
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            InvertedNullEntity e = running();
            if (e == null) {
                return;
            }
            float t = e.forceTime(partial);
            Vec3 np = e.getPosition(partial).add(0, 1.2, 0);
            switch (e.getForce()) {
                case WORLD_TERMINATION -> terminationLines(e, np, t);
                case ZERO_DIMENSION -> zeroLines(e, np, t);
                case SYSTEM_OVERRIDE -> systemMessages(e, cam, t);
                default -> { }
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }

    /** Giant coordinate lines through the whole space that collapse onto the Null. */
    private static void terminationLines(InvertedNullEntity e, Vec3 np, float t) {
        if (t < NullForce.WT_LINES || t >= NullForce.WT_VOID) {
            return;
        }
        BlockPos o = e.getOrigin();
        float appear = smooth(NullForce.WT_LINES, NullForce.WT_LINES + 24, t);
        float conv = NullEase.inCubic(NullEase.span(NullForce.WT_CONVERGE, NullForce.WT_BW - 4, t));
        float len = 30.0F + 420.0F * NullEase.outCubic(appear);
        int n = 42;
        for (int i = 0; i < n; i++) {
            float h1 = hash(i, 11);
            float h2 = hash(i, 23);
            if (t < NullForce.WT_LINES + h1 * 20) {
                continue;
            }
            int axis = i % 3;
            // perpendicular offsets of the line in the space, pulled onto the Null
            double u = (h1 - 0.5) * 320.0;
            double v = (h2 - 0.5) * (axis == 1 ? 320.0 : 90.0);
            Vec3 c;
            Vec3 dir;
            if (axis == 0) {
                c = new Vec3(np.x, o.getY() + 2 + Math.abs(v), o.getZ() + u);
                dir = new Vec3(1, 0, 0);
            } else if (axis == 1) {
                c = new Vec3(o.getX() + u, np.y, o.getZ() + v);
                dir = new Vec3(0, 1, 0);
            } else {
                c = new Vec3(o.getX() + u, o.getY() + 2 + Math.abs(v), np.z);
                dir = new Vec3(0, 0, 1);
            }
            Vec3 onNull = new Vec3(axis == 0 ? c.x : np.x, axis == 1 ? c.y : np.y, axis == 2 ? c.z : np.z);
            c = c.lerp(onNull, conv);
            Vec3 a = c.subtract(dir.scale(len));
            Vec3 b = c.add(dir.scale(len));
            float al = 0.85F * Mth.clamp((t - NullForce.WT_LINES - h1 * 20) / 8.0F, 0, 1);
            float w = 0.06F + 0.12F * conv + (i % 7 == 0 ? 0.1F : 0.0F);
            NullDraw.glowLine(a, b, w, 1.0F, 1.0F, 1.0F, al);
            if (i % 6 == 0 && conv < 0.9F) {
                String label = axis == 0 ? "Z " + (int) Math.round(c.z) : axis == 1 ? "X " + (int) Math.round(c.x)
                        : "X " + (int) Math.round(c.x);
                NullDraw.text(label, c.add(0, 1.5, 0), 3.0F, 0xFFFFFF, al * (1.0F - conv), true, null, true);
            }
        }
        if (conv > 0.0F) {
            String s = String.format("TERMINATE(%d, %d, %d)", Mth.floor(np.x), Mth.floor(np.y), Mth.floor(np.z));
            NullDraw.text(s, np.add(0, 3.2, 0), 1.2F, 0xFFFFFF, conv, true, null, true);
        }
    }

    /** In the erased space only white coordinate lines and the Null are left. */
    private static void zeroLines(InvertedNullEntity e, Vec3 np, float t) {
        int s = NullForce.ZERO_DIMENSION.strike;
        float a = smooth(NullForce.ZD_ERASE1 - 30, NullForce.ZD_ERASE1, t) * (1.0F - smooth(s + 4, s + 24, t));
        if (a <= 0.01F) {
            return;
        }
        BlockPos o = e.getOrigin();
        double y = o.getY() + 0.02;
        int R = 160;
        for (int k = -R; k <= R; k += 16) {
            float fall = 1.0F - Math.abs(k) / (float) R * 0.6F;
            NullDraw.line(true, new Vec3(o.getX() + k, y, o.getZ() - R), new Vec3(o.getX() + k, y, o.getZ() + R),
                    0.05F, 1, 1, 1, a * 0.55F * fall);
            NullDraw.line(true, new Vec3(o.getX() - R, y, o.getZ() + k), new Vec3(o.getX() + R, y, o.getZ() + k),
                    0.05F, 1, 1, 1, a * 0.55F * fall);
        }
        // the three axes through the Null
        NullDraw.glowLine(np.add(-400, 0, 0), np.add(400, 0, 0), 0.08F, 1, 1, 1, a);
        NullDraw.glowLine(np.add(0, -200, 0), np.add(0, 400, 0), 0.08F, 1, 1, 1, a);
        NullDraw.glowLine(np.add(0, 0, -400), np.add(0, 0, 400), 0.08F, 1, 1, 1, a);
        NullDraw.text("(0, 0, 0)", np.add(0, 2.6, 0), 0.9F, 0xFFFFFF, a, true, null, true);
    }

    private static final int RED = 0xFF2A3C;

    /** Giant system messages: one in front of the viewer, copies hanging over the space. */
    private static void systemMessages(InvertedNullEntity e, Vec3 cam, float t) {
        int s = NullForce.SYSTEM_OVERRIDE.strike;
        int dur = NullForce.SYSTEM_OVERRIDE.duration;
        List<String[]> lines = new ArrayList<>();
        lines.add(new String[]{"[WARNING]", "r"});
        lines.add(new String[]{"UNAUTHORIZED ENTITY DETECTED", "w"});
        lines.add(new String[]{"", "w"});
        lines.add(new String[]{"WORLD CONTROL: NULL", "w"});
        lines.add(new String[]{"EXTERNAL INTERFERENCE: DETECTED", "r"});
        for (String m : METHODS) {
            lines.add(new String[]{"  > " + m, "g"});
        }
        lines.add(new String[]{"", "w"});
        if (t >= NullForce.SO_REWRITE) {
            float u = Mth.clamp((t - NullForce.SO_REWRITE) / (s - NullForce.SO_REWRITE), 0, 1);
            int bars = (int) (u * 20);
            lines.add(new String[]{"REWRITING WORLD STATE... [" + "#".repeat(bars) + ".".repeat(20 - bars) + "] "
                    + (int) (u * 100) + "%", "w"});
        }
        if (t >= s) {
            lines.add(new String[]{"", "w"});
            lines.add(new String[]{"NULL OVERRIDE COMPLETE", "w"});
        }
        float fadeOut = 1.0F - smooth(dur - 20, dur, t);
        Minecraft mc = Minecraft.getInstance();
        Vec3 look = Vec3.directionFromRotation(mc.gameRenderer.getMainCamera().getXRot(),
                mc.gameRenderer.getMainCamera().getYRot());
        Vec3 up = new Vec3(0, 1, 0);
        Vec3 center = cam.add(look.scale(22.0));
        float lh = 1.25F;
        float top = (lines.size() - 1) * lh * 0.5F;
        for (int i = 0; i < lines.size(); i++) {
            String[] l = lines.get(i);
            if (l[0].isEmpty()) {
                continue;
            }
            float shown = t - Math.min(i, 6) * NullForce.SO_LINE;
            if (i >= 7 && t < NullForce.SO_REWRITE) {
                shown = t - (6 + (i - 6) * 0.5F) * NullForce.SO_LINE;
            }
            if (l[0].startsWith("REWRITING")) {
                shown = 999;
            }
            if (l[0].startsWith("NULL OVERRIDE")) {
                shown = (t - s) * 3.0F;
            }
            if (shown <= 0) {
                continue;
            }
            int chars = Math.min(l[0].length(), (int) (shown * 2.5F));
            String txt = l[0].substring(0, chars);
            int col = l[1].equals("r") ? RED : l[1].equals("g") ? 0xB8B8B8 : 0xFFFFFF;
            float blink = l[1].equals("r") && ((int) (t / 4)) % 2 == 0 && t < NullForce.SO_REWRITE ? 0.55F : 1.0F;
            float size = i == 0 ? 2.0F : (l[0].startsWith("NULL OVERRIDE") ? 1.8F : 1.0F);
            NullDraw.text(txt, center.add(up.scale(top - i * lh)), size, col, fadeOut * blink, true, null, true);
        }
        // the warning hangs over the whole space too
        BlockPos o = e.getOrigin();
        for (int k = 0; k < 6; k++) {
            if (t < 10 + k * 6) {
                continue;
            }
            double ang = k * Math.PI / 3.0 + 0.3;
            Vec3 p = new Vec3(o.getX() + Math.cos(ang) * 70, o.getY() + 34 + (k % 2) * 10, o.getZ() + Math.sin(ang) * 70);
            String w = t >= s ? "NULL OVERRIDE COMPLETE" : "[WARNING] EXTERNAL INTERFERENCE";
            int col = t >= s ? 0xFFFFFF : RED;
            NullDraw.text(w, p, 9.0F, col, fadeOut * (((int) (t / 3) + k) % 5 == 0 ? 0.4F : 0.9F), true, null, true);
        }
    }

    // ---- helpers --------------------------------------------------------------------------

    private static float smooth(float a, float b, float x) {
        float u = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return u * u * (3.0F - 2.0F * u);
    }

    private static float hash(int i, int salt) {
        int h = i * 374761393 + salt * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (float) 0xFFFFFF;
    }
}
