package com.hmbre.nullworld.client;

import com.hmbre.nullboss.NullBoss;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullboss.client.NullVfx;
import com.hmbre.nullworld.NullWorld;
import com.hmbre.nullworld.NullWorldPacket;
import com.hmbre.override.client.OverrideFx;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Client side of the Null world: Phase 0 Null space everywhere (see {@link NullFx}), the
 * OVERRIDE sectors (debug-space patch, wire cube, beacon, return rift) and the halo worn by
 * players (the Phase 4 structure, small, behind the head) in every dimension.
 */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = com.hmbre.HmbRe.MODID,
        value = net.minecraftforge.api.distmarker.Dist.CLIENT)
public final class NullWorldClient {

    private record Sector(int x, int z, boolean open) {
        Vec3 center() {
            return new Vec3(this.x + 0.5D, NullWorld.PATH_Y, this.z + 0.5D);
        }
    }

    private static final float[] GREEN = {0.25F, 1.0F, 0.45F};
    @com.hmbre.agent.Firm
    private static volatile List<Sector> sectors = List.of();

    private NullWorldClient() {}

    public static boolean inNullWorld() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.level.dimension() == NullWorld.KEY;
    }

    public static void receive(NullWorldPacket p) {
        List<Sector> list = new ArrayList<>(p.xs.length);
        long[] armed = new long[p.xs.length];
        int n = 0;
        for (int i = 0; i < p.xs.length; i++) {
            list.add(new Sector(p.xs[i], p.zs[i], p.flags[i] != 0));
            if (p.flags[i] == 2) {
                armed[n++] = NullWorld.id(p.xs[i], p.zs[i]);
            }
        }
        sectors = list;
        run = p.run;
        NullWorld.clientArmed = java.util.Arrays.copyOf(armed, n);
    }

    private static volatile NullWorldPacket.Run run;

    /** On the road to the OVERRIDE zone (Null interference running). */
    public static boolean runActive() {
        NullWorldPacket.Run r = run;
        return r != null && r.state() == 1 && inNullWorld();
    }

    /**
     * Phase of the Null space colours here: Phase 0 at the arrival point, advancing towards
     * Phase 4 the closer the player gets to the OVERRIDE zone of their road.
     */
    public static float progressPhase() {
        NullWorldPacket.Run r = run;
        Minecraft mc = Minecraft.getInstance();
        if (r == null || !inNullWorld() || r.d0() <= 1.0F) {
            return 0.0F;
        }
        if (r.state() == 2) {
            return 4.0F;
        }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        double d = Math.hypot(cam.x - (r.zx() + 0.5D), cam.z - (r.zz() + 0.5D));
        float p = Mth.clamp(1.0F - (float) (d / r.d0()), 0.0F, 1.0F);
        return p * 4.0F;
    }

    private static List<Sector> sectors() {
        return inNullWorld() ? sectors : List.of();
    }

    private static Sector nearest(Vec3 cam, double max) {
        Sector best = null;
        double bd = max * max;
        for (Sector s : sectors()) {
            double d = s.center().distanceToSqr(cam.x, NullWorld.PATH_Y, cam.z);
            if (d < bd) {
                bd = d;
                best = s;
            }
        }
        return best;
    }

    // ---- OVERRIDE sectors ---------------------------------------------------------------

    /** Top of the sector cube above the floor. */
    private static final float SECTOR_H = 8.0F;

    private static void sectorShader(Vec3 cam, float partial, RenderTarget main, boolean glow) {
        Sector s = nearest(cam, 140.0D);
        if (s == null) {
            return;
        }
        // Lift: the cube reaches from the floor to Lift + half / 1.2 (shader's vertical metric)
        float half = NullWorld.SECTOR_HALF;
        double lift = SECTOR_H - half / 1.2D;
        Vec3 c = s.center().add(0, lift, 0);
        OverrideFx.runDebugShader(cam, partial, main, c, NullWorld.PATH_Y, half, 0.6F, 0.0F, 14.0F,
                0.0F, false, glow, false, false);
    }

    private static void sectorVfx(Vec3 cam, float partial) {
        float time = NullFx.clientTicks() + partial;
        for (Sector s : sectors()) {
            Vec3 c = s.center();
            double dist = Math.sqrt(c.distanceToSqr(cam.x, c.y, cam.z));
            // beacon: findable from far away
            float beam = (float) Mth.clamp((dist - 12.0D) / 40.0D, 0.0D, 1.0D);
            if (beam > 0.0F && !s.open) {
                NullDraw.line(true, c, c.add(0, 140, 0), 0.5F, GREEN[0], GREEN[1], GREEN[2], 0.22F * beam);
                NullDraw.line(true, c, c.add(0, 140, 0), 0.12F, 1.0F, 1.0F, 1.0F, 0.5F * beam);
            }
            if (dist > 160.0D) {
                continue;
            }
            float h = NullWorld.SECTOR_HALF;
            Quaternionf none = new Quaternionf();
            Vec3 boxC = c.add(0, SECTOR_H / 2.0D, 0);
            NullDraw.wireBox(boxC, none, h, SECTOR_H / 2.0D, h, 0.06F, GREEN[0], GREEN[1], GREEN[2], 0.9F);
            NullDraw.wireBox(boxC, none, h + 0.08, SECTOR_H / 2.0D + 0.08, h + 0.08, 0.02F, 1.0F, 1.0F, 1.0F, 0.6F);
            // a scan plane sweeping up through the cube
            float scan = (time * 0.12F) % SECTOR_H;
            NullDraw.line(true, c.add(-h, scan, -h), c.add(h, scan, -h), 0.04F, GREEN[0], GREEN[1], GREEN[2], 0.7F);
            NullDraw.line(true, c.add(h, scan, -h), c.add(h, scan, h), 0.04F, GREEN[0], GREEN[1], GREEN[2], 0.7F);
            NullDraw.line(true, c.add(h, scan, h), c.add(-h, scan, h), 0.04F, GREEN[0], GREEN[1], GREEN[2], 0.7F);
            NullDraw.line(true, c.add(-h, scan, h), c.add(-h, scan, -h), 0.04F, GREEN[0], GREEN[1], GREEN[2], 0.7F);
            int rgb = NullDraw.rgb(GREEN[0], GREEN[1], GREEN[2]);
            NullDraw.text(s.open ? "SECTOR CLEARED // RETURN PATH OPEN" : "OVERRIDE SECTOR",
                    c.add(0, SECTOR_H + 1.0, 0), 0.5F, rgb, 0.95F, true, null, true);
            NullDraw.text(String.format(Locale.ROOT, "[%d, %d]  10 x 10", s.x, s.z),
                    c.add(0, SECTOR_H + 0.4, 0), 0.25F, rgb, 0.8F, true, null, true);
            if (s.open) {
                rift(c, time);
            }
        }
    }

    /** The way back: a black hole in the floor with a green rim and rising squares. */
    private static void rift(Vec3 c, float time) {
        double r = 1.9D;
        int seg = 40;
        Vec3 base = c.add(0, 0.02, 0);
        for (int i = 0; i < seg; i++) {
            double a0 = i * Math.PI * 2 / seg;
            double a1 = (i + 1) * Math.PI * 2 / seg;
            double wob0 = r * (1.0 + 0.06 * Math.sin(a0 * 5 + time * 0.2));
            double wob1 = r * (1.0 + 0.06 * Math.sin(a1 * 5 + time * 0.2));
            Vec3 p0 = base.add(Math.cos(a0) * wob0, 0, Math.sin(a0) * wob0);
            Vec3 p1 = base.add(Math.cos(a1) * wob1, 0, Math.sin(a1) * wob1);
            NullDraw.quad(false, base, p0, p1, base, 0, 0, 0, 1.0F);
            NullDraw.line(true, p0.add(0, 0.01, 0), p1.add(0, 0.01, 0), 0.08F, GREEN[0], GREEN[1], GREEN[2], 0.95F);
        }
        NullDraw.ring(true, base.add(0, 0.03, 0), new Vec3(1, 0, 0), new Vec3(0, 0, 1), r + 0.35, 48, 0.03F,
                1.0F, 1.0F, 1.0F, 0.5F + 0.3F * Mth.sin(time * 0.3F));
        for (int i = 0; i < 10; i++) {
            float u = ((time * 0.02F + i * 0.1F) % 1.0F);
            double a = i * 2.39996;
            double rr = r * 0.8 * ((i * 37 % 10) / 10.0);
            Vec3 p = base.add(Math.cos(a) * rr, u * 5.0, Math.sin(a) * rr);
            double q = 0.08 + 0.06 * (i % 3);
            NullDraw.quad(true, p.add(-q, 0, 0), p.add(0, q, 0), p.add(q, 0, 0), p.add(0, -q, 0),
                    GREEN[0], GREEN[1], GREEN[2], 0.8F * (1.0F - u));
        }
        NullDraw.text("EXIT // RETURN TO NULL", base.add(0, 2.4, 0), 0.32F, 0xFFFFFF, 0.9F, true, null, true);
    }

    // ---- worn halo ------------------------------------------------------------------------

    private static boolean wears(Player p) {
        return p.getItemBySlot(EquipmentSlot.HEAD).is(NullBoss.NULL_HALO.get());
    }

    private static boolean anyHalo() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return false;
        }
        for (Player p : mc.level.players()) {
            if (wears(p)) {
                return true;
            }
        }
        return false;
    }

    /** The Phase 4 structure, scaled down, hovering behind the wearer's head. */
    private static void halos(float partial) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        float[] acc = NullFx.accent(4.0F);
        float[] acc2 = NullFx.accent2(4.0F);
        for (Player p : mc.level.players()) {
            if (!wears(p) || p.isInvisible()) {
                continue;
            }
            if (p == mc.player && mc.options.getCameraType().isFirstPerson()) {
                continue;
            }
            float time = p.tickCount + partial;
            float yaw = Mth.rotLerp(partial, p.yBodyRotO, p.yBodyRot) * Mth.DEG_TO_RAD;
            Vec3 back = new Vec3(Mth.sin(yaw), 0, -Mth.cos(yaw)).scale(0.42);
            Vec3 pos = p.getPosition(partial);
            Vec3 c = pos.add(0, p.getBbHeight() * 0.86 + 0.15, 0).add(back);
            float rot = time * 0.02F;
            NullVfx.icosahedron(c, 0.42, new Quaternionf().rotateY(rot).rotateX(0.35F), 0.012F,
                    acc[0], acc[1], acc[2], 0.85F);
            NullVfx.icosahedron(c, 0.22, new Quaternionf().rotateY(-rot * 1.7F).rotateZ(0.6F), 0.009F,
                    acc2[0], acc2[1], acc2[2], 0.7F);
            Vec3 axisU = new Vec3(Mth.cos(yaw), 0, Mth.sin(yaw));
            NullDraw.ring(true, c, axisU, new Vec3(0, 1, 0), 0.56, 48, 0.012F, acc[0], acc[1], acc[2], 0.6F);
            NullDraw.ring(true, c, axisU, new Vec3(0, 1, 0), 0.64, 48, 0.007F, acc2[0], acc2[1], acc2[2], 0.5F);
            for (int i = 0; i < 24; i++) {
                double a = i * Math.PI / 12 + rot * 2;
                Vec3 dir = axisU.scale(Math.cos(a)).add(0, Math.sin(a), 0);
                NullDraw.line(true, c.add(dir.scale(0.57)), c.add(dir.scale(i % 3 == 0 ? 0.64 : 0.6)), 0.01F,
                        acc[0], acc[1], acc[2], 0.7F);
            }
        }
    }

    public static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return !sectors().isEmpty() || anyHalo() || NullRunClient.active();
        }

        @Override
        public void beforeEntities(Vec3 cam, float partial, RenderTarget main) {
            sectorShader(cam, partial, main, false);
        }

        @Override
        public void drawGlow(Vec3 cam, float partial, MultiBufferSource.BufferSource buffers, RenderTarget main) {
            com.hmbre.nullboss.client.NullPost.glow.bindWrite(false);
            sectorShader(cam, partial, main, true);
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            sectorVfx(cam, partial);
            halos(partial);
            if (inNullWorld()) {
                NullRunClient.draw(partial);
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onLogout(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
        sectors = List.of();
        run = null;
        NullRunClient.clear();
        NullWorld.clientArmed = new long[0];
    }
}
