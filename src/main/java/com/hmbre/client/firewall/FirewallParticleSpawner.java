package com.hmbre.client.firewall;

import com.hmbre.item.HmbItems;
import com.hmbre.network.FirewallVisualPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.world.entity.EquipmentSlot;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Spawns real Minecraft particles around the accessory instead of rendering attached particle cubes. */
final class FirewallParticleSpawner {
    private static final long NEXT_SPAWN_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Long>>lay(new HashMap<UUID, Long>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Long>> NEXT_SPAWN() {
        return new com.hmbre.agent.Vault.Cell<>(NEXT_SPAWN_AT);
    }

    static void tick(Minecraft minecraft) {
        if (minecraft.level == null) {
            NEXT_SPAWN().get().clear();
            return;
        }
        long gameTime = minecraft.level.getGameTime();
        float time = gameTime + minecraft.getFrameTime();
        for (AbstractClientPlayer player : minecraft.level.players()) {
            UUID id = player.getUUID();
            if (!player.getItemBySlot(EquipmentSlot.CHEST).is(HmbItems.FIREWALL.get())) {
                NEXT_SPAWN().get().remove(id);
                continue;
            }
            long next = NEXT_SPAWN().get().getOrDefault(id, 0L);
            if (gameTime < next) continue;
            FirewallEffect effect = FirewallClientEffects.get(id, time);
            boolean strong = effect != null && effect.type == FirewallVisualPacket.Type.STRONGATTACK;
            NEXT_SPAWN().get().put(id, gameTime + (strong ? 2L : effect == null ? 3L : 2L));
            int count = strong ? 6 : effect == null ? 3 : 4;
            for (int index = 0; index < count; index++) {
                spawn(minecraft, player);
            }
        }
    }

    private static void spawn(Minecraft minecraft, AbstractClientPlayer player) {
        float yaw = (float) Math.toRadians(player.yBodyRot);
        double backX = Math.sin(yaw) * 0.35D;
        double backZ = Math.cos(yaw) * 0.35D;
        double angle = minecraft.level.random.nextDouble() * Math.PI * 2.0D;
        double radius = 0.45D + minecraft.level.random.nextDouble() * 0.45D;
        double offsetX = Math.cos(angle) * radius;
        double offsetZ = Math.sin(angle) * radius;
        double offsetY = (minecraft.level.random.nextDouble() - 0.25D) * 0.85D;
        double x = player.getX() + backX + offsetX;
        double y = player.getY() + 0.85D + offsetY;
        double z = player.getZ() + backZ + offsetZ;
        double xSpeed = offsetX * 0.025D;
        double ySpeed = 0.006D + minecraft.level.random.nextDouble() * 0.018D;
        double zSpeed = offsetZ * 0.025D;
        boolean cyan = minecraft.level.random.nextBoolean();
        Vector3f color = new Vector3f(cyan ? 0.35F : 0.15F, 1.0F, cyan ? 0.9F : 0.45F);
        DustParticleOptions particle = new DustParticleOptions(color,
                0.45F + minecraft.level.random.nextFloat() * 0.35F);
        minecraft.level.addParticle(particle, x, y, z, xSpeed, ySpeed, zSpeed);
    }

    private FirewallParticleSpawner() {}
}
