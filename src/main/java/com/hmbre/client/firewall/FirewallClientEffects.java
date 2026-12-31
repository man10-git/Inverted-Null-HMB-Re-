package com.hmbre.client.firewall;

import com.hmbre.network.FirewallVisualPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Client-only, per-player visual state. It is deliberately independent of HMB defense. */
public final class FirewallClientEffects {
    private static final long EFFECTS_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, FirewallEffect>>lay(new HashMap<UUID, FirewallEffect>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, FirewallEffect>> EFFECTS() {
        return new com.hmbre.agent.Vault.Cell<>(EFFECTS_AT);
    }

    public static void trigger(UUID playerId, FirewallVisualPacket.Type type, Vec3 worldDirection) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        AbstractClientPlayer player = null;
        for (AbstractClientPlayer candidate : minecraft.level.players()) {
            if (candidate.getUUID().equals(playerId)) {
                player = candidate;
                break;
            }
        }
        if (player == null) return;

        float time = minecraft.level.getGameTime() + minecraft.getFrameTime();
        FirewallEffect previous = EFFECTS().get().get(playerId);
        if (previous != null && previous.isExpired(time)) {
            EFFECTS().get().remove(playerId);
            previous = null;
        }
        // Hit again while the barrier stands: it lights up. One that is already falling is built anew.
        if (previous != null && previous.type == FirewallVisualPacket.Type.STRONGATTACK
                && previous.elapsed(time) < FirewallEffect.BARRIER_COLLAPSE_START_TICK) {
            previous.strike(time);
            return;
        }

        float bodyYaw = Mth.rotLerp(minecraft.getFrameTime(), player.yBodyRotO, player.yBodyRot);
        Vector3f direction = new Vector3f((float) worldDirection.x,
                (float) worldDirection.y, (float) worldDirection.z);

        Vector3f[] from = new Vector3f[FirewallAccessoryModel.SMALL_CORE_COUNT];
        for (int index = 0; index < from.length; index++) {
            from[index] = FirewallAnimator.corePosition(index, playerId, previous, time,
                    new Vector3f());
        }
        int selected = FirewallAnimator.closestIdleCore(playerId, direction.lengthSquared() < 1.0E-6F
                ? new Vector3f(0.0F, 0.0F, 1.0F) : FirewallEffect.toBody(direction, bodyYaw), time);
        EFFECTS().get().put(playerId, new FirewallEffect(type, minecraft.level.getGameTime(),
                direction, bodyYaw, from, selected));
    }

    /** Seen through their own eyes the wearer's effects would only be in the way. */
    static boolean hidden(UUID playerId) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player != null && minecraft.player.getUUID().equals(playerId)
                && minecraft.options.getCameraType().isFirstPerson()
                && (minecraft.getCameraEntity() == null || minecraft.getCameraEntity() == minecraft.player);
    }

    /** What is to be drawn: nothing while {@link #hidden}. */
    static FirewallEffect get(UUID playerId, float time) {
        if (hidden(playerId)) {
            return null;
        }
        FirewallEffect effect = EFFECTS().get().get(playerId);
        if (effect != null && effect.isExpired(time)) {
            EFFECTS().get().remove(playerId);
            return null;
        }
        return effect;
    }

    static FirewallEffect get(UUID playerId) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.level == null ? null
                : get(playerId, minecraft.level.getGameTime() + minecraft.getFrameTime());
    }

    static void tick(Minecraft minecraft) {
        if (minecraft.level == null) {
            EFFECTS().get().clear();
            return;
        }
        float time = minecraft.level.getGameTime() + minecraft.getFrameTime();
        EFFECTS().get().values().removeIf(effect -> effect.isExpired(time));
    }

    private FirewallClientEffects() {}
}
