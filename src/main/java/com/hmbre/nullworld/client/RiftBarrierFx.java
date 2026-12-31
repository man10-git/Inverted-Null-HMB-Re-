package com.hmbre.nullworld.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullBoss;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.hmbre.nullworld.NullWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Without the Null Halo the open rift does not let the player through: where the player
 * stands on it, a red wireframe floor shows the barrier (only around the feet, only inside
 * the rift outline). Uses the same rift test as the server ({@link NullWorld#inRift}).
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class RiftBarrierFx {

    /** How far around the feet the barrier shows (blocks). */
    private static final double REACH = 1.35D;
    private static final double CELL = 0.5D;

    private static final long RIFT_AT = com.hmbre.agent.Vault.Cell.<InvertedNullEntity>lay(null);

    private static com.hmbre.agent.Vault.Cell<InvertedNullEntity> RIFT() {
        return new com.hmbre.agent.Vault.Cell<>(RIFT_AT);
    }

    private static float fade;

    private RiftBarrierFx() {}

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer me = mc.player;
        InvertedNullEntity found = null;
        if (me != null && mc.level != null && !me.isSpectator()
                && !me.getItemBySlot(EquipmentSlot.HEAD).is(NullBoss.NULL_HALO.get())) {
            for (InvertedNullEntity n : mc.level.getEntitiesOfClass(InvertedNullEntity.class,
                    me.getBoundingBox().inflate(6.0D, 4.0D, 6.0D))) {
                double y = me.getY() - n.getOrigin().getY();
                if (NullWorld.riftOpen(n) && y > -0.3D && y < 0.6D && standsOn(n, me.getX(), me.getZ())) {
                    found = n;
                    break;
                }
            }
        }
        if (found != null) {
            RIFT().set(found);
            fade = Math.min(1.0F, fade + 0.25F);
        } else {
            fade = Math.max(0.0F, fade - 0.12F);
            if (fade <= 0.0F) {
                RIFT().set(null);
            }
        }
    }

    /** Any part of the feet over the rift. */
    private static boolean standsOn(InvertedNullEntity n, double x, double z) {
        double r = 0.3D;
        return NullWorld.inRift(n, x, z, 0.0D) || NullWorld.inRift(n, x + r, z, 0.0D)
                || NullWorld.inRift(n, x - r, z, 0.0D) || NullWorld.inRift(n, x, z + r, 0.0D)
                || NullWorld.inRift(n, x, z - r, 0.0D);
    }

    static final NullFx.Emitter EMITTER = new NullFx.Emitter() {
        @Override
        public boolean active() {
            return RIFT().get() != null && fade > 0.0F;
        }

        @Override
        public void drawVfx(Vec3 cam, float partial, boolean glow) {
            InvertedNullEntity n = RIFT().get();
            Minecraft mc = Minecraft.getInstance();
            if (n == null || mc.player == null) {
                return;
            }
            Vec3 pp = mc.player.getPosition(partial);
            double y = n.getOrigin().getY() + 0.02D;
            float time = (mc.player.tickCount + partial) * 0.15F;
            float pulse = 0.75F + 0.25F * Mth.sin(time);
            double x0 = Math.floor((pp.x - REACH) / CELL) * CELL;
            double z0 = Math.floor((pp.z - REACH) / CELL) * CELL;
            for (double cx = x0; cx < pp.x + REACH; cx += CELL) {
                for (double cz = z0; cz < pp.z + REACH; cz += CELL) {
                    double mx = cx + CELL * 0.5D;
                    double mz = cz + CELL * 0.5D;
                    double d = Math.hypot(mx - pp.x, mz - pp.z);
                    if (d > REACH || !NullWorld.inRift(n, mx, mz, 0.0D)) {
                        continue;
                    }
                    float a = (float) (1.0D - d / REACH) * fade * pulse;
                    Vec3 p00 = new Vec3(cx, y, cz);
                    Vec3 p10 = new Vec3(cx + CELL, y, cz);
                    Vec3 p01 = new Vec3(cx, y, cz + CELL);
                    Vec3 p11 = new Vec3(cx + CELL, y, cz + CELL);
                    float w = 0.022F;
                    NullDraw.line(true, p00, p10, w, 1.0F, 0.12F, 0.18F, a);
                    NullDraw.line(true, p00, p01, w, 1.0F, 0.12F, 0.18F, a);
                    NullDraw.line(true, p10, p11, w, 1.0F, 0.12F, 0.18F, a);
                    NullDraw.line(true, p01, p11, w, 1.0F, 0.12F, 0.18F, a);
                    if (!glow) {
                        NullDraw.quad(false, p00, p10, p11, p01, 0.6F, 0.0F, 0.05F, a * 0.18F);
                    }
                }
            }
            if (!glow) {
                NullDraw.text("HALO REQUIRED // ACCESS DENIED", new Vec3(pp.x, y + 0.08, pp.z).add(
                                Vec3.directionFromRotation(0, mc.player.getYRot()).scale(1.1)),
                        0.22F, 0xFF3344, fade * 0.85F, false, null, true);
            }
        }
    };

    static {
        NullFx.registerEmitter(EMITTER);
    }
}
