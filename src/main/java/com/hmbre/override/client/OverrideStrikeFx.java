package com.hmbre.override.client;

import com.hmbre.client.item.OverrideTint;
import com.hmbre.HmbRe;
import com.hmbre.nullboss.NullEase;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullboss.client.NullParticles;
import com.hmbre.override.OverrideTargets;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * OVERRIDE left click: the single-target form of the debug-space isolation. A search beam
 * locks onto the one aimed mob, a green wire cage snaps around it with ENTITY_ID / TYPE / POS,
 * REMOVING... runs fast, a scan plane sweeps it away and ENTITY DELETED remains. A target that
 * is still there when the scan ends refused the deletion: the cage turns red and breaks.
 * Presentation only: the erase itself is the usual left-click request.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class OverrideStrikeFx {

    private static final float[] RED = {1.0F, 0.2F, 0.45F};
    private static final int RED_RGB = 0xFF3A7A;

    // green, or purple while the player has the sword switched to the thorough erase
    private static float[] GREEN;
    private static float[] TEAL;
    private static float[] X_AXIS;
    private static float[] Y_AXIS;
    private static int GREEN_RGB;
    private static int WHITE_RGB;
    private static boolean full;

    static {
        tint(false);
    }

    private static void tint(boolean purple) {
        full = purple;
        GREEN = OverrideTint.of(purple, 0.16F, 1.0F, 0.42F);
        TEAL = OverrideTint.of(purple, 0.15F, 0.85F, 0.75F);
        X_AXIS = OverrideTint.of(purple, 0.6F, 1.0F, 0.3F);
        Y_AXIS = OverrideTint.of(purple, 0.85F, 1.0F, 0.85F);
        GREEN_RGB = OverrideTint.rgb(0x2BFF6B, purple);
        WHITE_RGB = OverrideTint.rgb(0xE8FFF0, purple);
    }

    // timeline (ticks)
    private static final int LOCK = 5;
    private static final int SCAN = 9;
    private static final int GONE = 15;
    private static final int END = 34;
    private static final int MAX = 6;

    private static final class Strike {
        int id;
        String type;
        String hex;
        Vec3 pos;
        float width;
        float height;
        long start;
        boolean isNull;
        /** Decided when the scan ends: the body is still there or the server denied it. */
        Boolean refused;
        /** The server reported that the target denied a removal while this strike ran. */
        boolean denied;
    }

    private static final long LIST_AT =
            com.hmbre.agent.Vault.Cell.<List<Strike>>lay(new ArrayList<Strike>());

    private static com.hmbre.agent.Vault.Cell<List<Strike>> LIST() {
        return new com.hmbre.agent.Vault.Cell<>(LIST_AT);
    }

    private OverrideStrikeFx() {}

    /** Called by the left click with the aimed target, before the erase request is sent. */
    public static void start(Entity e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || e == null) {
            return;
        }
        // clicking the same body again restarts its lock instead of stacking a second cage
        LIST().get().removeIf(s -> s.id == e.getId());
        Strike s = new Strike();
        s.id = e.getId();
        ResourceLocation key = ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
        s.type = key != null ? key.toString() : e.getType().toShortString();
        s.hex = String.format(Locale.ROOT, "0x%06X", (e.getId() * 2654435761L) & 0xFFFFFFL);
        s.pos = e.position();
        s.width = e.getBbWidth();
        s.height = e.getBbHeight();
        s.start = mc.level.getGameTime();
        s.isNull = OverrideTargets.isNull(e);
        LIST().get().add(s);
        while (LIST().get().size() > MAX) {
            LIST().get().remove(0);
        }
        tint(OverrideTint.full());
        NullFx.addShake(0.12F);
    }

    /**
     * The server says the body refused a removal (e.g. a Null's OPERATION DENIED). The client
     * already dropped its copy of the body, so this is the only way the strike learns of it.
     */
    public static void denied(int entityId) {
        for (Strike s : LIST().get()) {
            if (s.id == entityId && s.refused == null) {
                s.denied = true;
            }
        }
    }

    private static float time(Strike s, float partial) {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? 0 : (mc.level.getGameTime() - s.start) + partial;
    }

    /** The body as the client sees it, or null once it is gone. */
    private static Entity body(Strike s) {
        Minecraft mc = Minecraft.getInstance();
        Entity e = mc.level == null ? null
                : com.hmbre.nullboss.client.NullPresence.find(mc.level, s.id);
        return e != null && e.isAlive() && !e.isRemoved() ? e : null;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || LIST().get().isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            LIST().get().clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        Random r = new Random();
        int density = com.hmbre.config.HmbClientConfig.performance() ? 2 : 1;
        for (Iterator<Strike> it = LIST().get().iterator(); it.hasNext(); ) {
            Strike s = it.next();
            int t = (int) time(s, 0);
            if (t > END) {
                it.remove();
                continue;
            }
            Entity e = body(s);
            if (e != null && t < GONE) {
                s.pos = e.position();
            }
            if (t == GONE && s.refused == null) {
                s.refused = e != null || s.denied;
                Vec3 c = s.pos.add(0, s.height * 0.5, 0);
                if (s.refused) {
                    NullFx.addShake(0.35F);
                    NullParticles.shatter(c, 30 / density, 0.5F, 0.07F, RED, true);
                } else {
                    NullFx.addShake(0.2F);
                    NullParticles.shatter(c, 24 / density, 0.35F, 0.06F, GREEN, true);
                }
            }
            if (t >= SCAN && t < GONE && s.refused == null) {
                // voxels peeled off by the scan line
                float k = NullEase.inCubic((t - SCAN) / (float) (GONE - SCAN));
                double y = s.pos.y + s.height * (1.0 - k);
                for (int i = 0; i < 4 / density; i++) {
                    Vec3 p = new Vec3(s.pos.x + (r.nextDouble() - 0.5) * s.width, y,
                            s.pos.z + (r.nextDouble() - 0.5) * s.width);
                    NullParticles.P pp = NullParticles.spawn(NullParticles.Kind.CUBE, p,
                            new Vec3((r.nextDouble() - 0.5) * 0.03, 0.04 + r.nextDouble() * 0.06,
                                    (r.nextDouble() - 0.5) * 0.03),
                            0.04F + r.nextFloat() * 0.05F, GREEN[0], GREEN[1], GREEN[2], 16 + r.nextInt(8));
                    pp.dark = r.nextFloat() < 0.4F;
                    pp.drag = 0.95F;
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------

    static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return !LIST().get().isEmpty();
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            for (Strike s : LIST().get()) {
                render(s, partial);
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }

    /** The sword in the local player's hand (the strike is always the local player's). */
    private static Vec3 hand(float partial) {
        Minecraft mc = Minecraft.getInstance();
        Camera cam = mc.gameRenderer.getMainCamera();
        if (mc.player == null) {
            return cam.getPosition();
        }
        if (mc.options.getCameraType().isFirstPerson()) {
            Vec3 look = new Vec3(cam.getLookVector());
            Vec3 up = new Vec3(cam.getUpVector());
            Vec3 left = new Vec3(cam.getLeftVector());
            return cam.getPosition().add(look.scale(0.6)).subtract(left.scale(0.32)).subtract(up.scale(0.26));
        }
        float yaw = Mth.rotLerp(partial, mc.player.yBodyRotO, mc.player.yBodyRot) * Mth.DEG_TO_RAD;
        Vec3 fwd = new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
        Vec3 right = new Vec3(-Mth.cos(yaw), 0, -Mth.sin(yaw));
        return mc.player.getPosition(partial).add(0, 1.2, 0).add(fwd.scale(0.45)).add(right.scale(0.38));
    }

    private static void square(Vec3 c, Vec3 u, Vec3 v, double half, float width, float[] col, float a) {
        Vec3 p0 = c.add(u.scale(-half)).add(v.scale(-half));
        Vec3 p1 = c.add(u.scale(half)).add(v.scale(-half));
        Vec3 p2 = c.add(u.scale(half)).add(v.scale(half));
        Vec3 p3 = c.add(u.scale(-half)).add(v.scale(half));
        NullDraw.line(true, p0, p1, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p1, p2, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p2, p3, width, col[0], col[1], col[2], a);
        NullDraw.line(true, p3, p0, width, col[0], col[1], col[2], a);
    }

    private static void render(Strike s, float partial) {
        float t = time(s, partial);
        if (t > END) {
            return;
        }
        Entity e = body(s);
        Vec3 pos = s.pos;
        if (e != null && t < GONE) {
            pos = e.getPosition(partial);
        }
        boolean refused = Boolean.TRUE.equals(s.refused);
        float hw = s.width * 0.5F + 0.12F;
        float h = s.height + 0.12F;
        Vec3 c = pos.add(0, h * 0.5, 0);
        float out = 1.0F - NullEase.span(END - 8, END, t);

        // ---- search: a beam from the sword finds the target, a reticle closes on it
        float find = NullEase.span(0, LOCK, t);
        if (t < LOCK + 4) {
            float a = 1.0F - NullEase.span(LOCK, LOCK + 4, t);
            Vec3 from = hand(partial);
            Vec3 to = from.add(c.subtract(from).scale(NullEase.outCubic(find)));
            NullDraw.line(true, from, to, 0.03F, GREEN[0], GREEN[1], GREEN[2], 0.9F * a);
            Vec3 dir = c.subtract(NullDraw.cam).normalize();
            Vec3 up = Math.abs(dir.y) > 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
            Vec3 u = dir.cross(up).normalize();
            Vec3 v = u.cross(dir).normalize();
            double rs = Math.max(hw, h * 0.5) * (2.4 - 1.3 * NullEase.outCubic(find));
            square(c, u, v, rs, 0.04F, WHITE_TRIPLE, a * find);
            NullDraw.text("TARGET LOCK", c.add(v.scale(rs + 0.25)), 0.14F, GREEN_RGB, a * find, true, null, true);
        }

        // ---- isolation cage (the debug-space cage, one target)
        float snap = NullEase.outCubic((t - 2.0F) / 5.0F);
        if (snap <= 0.0F) {
            return;
        }
        float gone = NullEase.inCubic(NullEase.span(GONE, GONE + 8, t));
        float scale = (1.7F - 0.7F * snap) * (refused ? 1.0F + 0.25F * gone : 1.0F - gone);
        float a = snap * (1.0F - gone) * out;
        double hx = hw * scale;
        double hy = h * 0.5 * scale;
        if (refused && t < GONE + 8) {
            // shoved from the inside before it breaks
            Random jr = new Random(s.id * 31L + (int) (t * 2.0F));
            c = c.add((jr.nextFloat() - 0.5) * 0.3, (jr.nextFloat() - 0.5) * 0.1, (jr.nextFloat() - 0.5) * 0.3);
        }
        float[] cage = refused ? RED : GREEN;
        if (a > 0.01F) {
            NullDraw.wireBox(c, null, hx, hy, hx, 0.03F, cage[0], cage[1], cage[2], a);
            for (int i = 0; i < 8; i++) {
                Vec3 corner = c.add((i & 1) == 0 ? -hx : hx, (i & 2) == 0 ? -hy : hy, (i & 4) == 0 ? -hx : hx);
                NullDraw.line(true, corner.add(-0.06, 0, 0), corner.add(0.06, 0, 0), 0.05F, 1, 1, 1, a);
                NullDraw.line(true, corner.add(0, -0.06, 0), corner.add(0, 0.06, 0), 0.05F, 1, 1, 1, a);
            }
            if (t < GONE) {
                NullDraw.flatQuad(true, c.x - hx, c.z - hx, c.x + hx, c.z + hx, pos.y + 0.02,
                        cage[0], cage[1], cage[2], 0.12F * a);
            }
            // coordinate axes at the feet
            Vec3 feet = new Vec3(pos.x, pos.y + 0.02, pos.z);
            float axis = 0.7F * snap * (1.0F - gone);
            NullDraw.line(true, feet, feet.add(axis, 0, 0), 0.035F, X_AXIS[0], X_AXIS[1], X_AXIS[2], a);
            NullDraw.line(true, feet, feet.add(0, axis, 0), 0.035F, Y_AXIS[0], Y_AXIS[1], Y_AXIS[2], a);
            NullDraw.line(true, feet, feet.add(0, 0, axis), 0.035F, TEAL[0], TEAL[1], TEAL[2], a);
        }
        // scan plane, head to feet
        float del = NullEase.span(SCAN, GONE, t);
        if (del > 0.0F && del < 1.0F && s.refused == null) {
            double y = pos.y + h * (1.0 - NullEase.inCubic(del));
            square(new Vec3(c.x, y, c.z), new Vec3(1, 0, 0), new Vec3(0, 0, 1), hx * 1.15, 0.06F, WHITE_TRIPLE, 1.0F);
            NullDraw.flatQuad(true, c.x - hx, c.z - hx, c.x + hx, c.z + hx, y, GREEN[0], GREEN[1], GREEN[2], 0.35F);
        }

        // ---- labels
        float an = NullEase.span(3, 8, t);
        if (an <= 0.0F) {
            return;
        }
        Vec3 lab = pos.add(0, h * Math.max(1.0F, scale) + 0.45, 0);
        String[] lines = {
                "ENTITY_ID " + s.hex,
                "TYPE " + s.type,
                String.format(Locale.ROOT, "POS %.1f, %.1f, %.1f", pos.x, pos.y, pos.z)
        };
        float la = out * (refused ? 1.0F : 1.0F - 0.6F * gone);
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            int shown = Math.min(l.length(), (int) (an * l.length() * 1.3F));
            NullDraw.text(l.substring(0, shown), lab.add(0, 0.24 * (lines.length - i), 0), 0.13F,
                    i == 0 ? WHITE_RGB : GREEN_RGB, la, true, null, true);
        }
        String status;
        int color = GREEN_RGB;
        if (t < SCAN) {
            status = bar(NullEase.span(4, SCAN, t));
        } else if (s.refused == null) {
            status = "DELETING...";
            color = WHITE_RGB;
        } else if (refused) {
            status = ((int) (t * 3.0F)) % 3 == 0 ? "ERR: ENTITY REFUSES TERMINATION" : "ACCESS DENIED";
            color = RED_RGB;
        } else {
            status = "ENTITY DELETED";
            color = WHITE_RGB;
        }
        boolean blink = t >= SCAN && t < GONE && ((int) (t * 2)) % 3 == 0;
        NullDraw.text(status, lab, 0.15F, color, la * (blink ? 0.5F : 1.0F), true, null, true);
    }

    private static final float[] WHITE_TRIPLE = {1.0F, 1.0F, 1.0F};

    private static String bar(float prog) {
        int bars = Math.round(prog * 10);
        StringBuilder sb = new StringBuilder("REMOVING... [");
        for (int i = 0; i < 10; i++) {
            sb.append(i < bars ? '#' : '-');
        }
        return sb.append("] ").append(Math.round(prog * 100)).append('%').toString();
    }
}
