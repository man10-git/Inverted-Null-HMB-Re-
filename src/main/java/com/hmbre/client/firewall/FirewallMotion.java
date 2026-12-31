package com.hmbre.client.firewall;

import com.hmbre.item.HmbItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;

/** Twelve independent spring motions, with organic movement even while the player is stationary. */
final class FirewallMotion {
    private static final long STATES_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, State>>lay(new HashMap<UUID, State>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, State>> STATES() {
        return new com.hmbre.agent.Vault.Cell<>(STATES_AT);
    }

    private static final State EMPTY = new State();
    static final UUID PREVIEW_ID = new UUID(0x4649524557414C4CL, 0x5052455649455721L);

    static State sample(UUID playerId) {
        return STATES().get().getOrDefault(playerId, EMPTY);
    }

    static void tick(Minecraft minecraft) {
        if (minecraft.level == null) {
            STATES().get().clear();
            return;
        }
        float time = minecraft.level.getGameTime();
        // a stationary wearer for the inventory preview
        State preview = STATES().get().computeIfAbsent(PREVIEW_ID, ignored -> new State());
        if (!preview.initialized) {
            // a standing wearer: the 12 small cores sit in their idle circle from the start
            // (otherwise they all stay stacked at the anchor, hidden behind the main core)
            for (CoreMotion core : preview.cores) {
                core.returnToCircle(time - 12.0F);
            }
            preview.initialized = true;
        }
        preview.updateEnvironment(time);
        preview.updateCores(time);
        for (AbstractClientPlayer player : minecraft.level.players()) {
            UUID id = player.getUUID();
            if (!player.getItemBySlot(EquipmentSlot.CHEST).is(HmbItems.FIREWALL.get())) {
                STATES().get().remove(id);
                continue;
            }
            State state = STATES().get().computeIfAbsent(id, ignored -> new State());
            double x = player.getX();
            double y = player.getY();
            double z = player.getZ();
            float yaw = player.yBodyRot;
            if (!state.initialized) {
                state.lastX = x;
                state.lastY = y;
                state.lastZ = z;
                state.lastYaw = yaw;
                state.initialized = true;
            } else {
                double rawX = x - state.lastX;
                double rawY = y - state.lastY;
                double rawZ = z - state.lastZ;
                state.speed = (float) Math.sqrt(rawX * rawX + rawY * rawY + rawZ * rawZ);
                double dx = Mth.clamp(rawX, -0.75, 0.75);
                double dy = Mth.clamp(rawY, -0.75, 0.75);
                double dz = Mth.clamp(rawZ, -0.75, 0.75);
                float yawDelta = Mth.wrapDegrees(yaw - state.lastYaw);
                float yawRadians = (float) Math.toRadians(yaw);
                float forward = (float) (-dx * Math.sin(yawRadians) - dz * Math.cos(yawRadians));
                float strafe = (float) (dx * Math.cos(yawRadians) - dz * Math.sin(yawRadians));
                state.targetX = clamp(-strafe * 0.40F, 0.45F);
                state.targetY = clamp(-(float) dy * 0.32F, 0.35F);
                state.targetZ = clamp(forward * 0.40F, 0.45F);
                state.targetYaw = clamp(-yawDelta * 0.05F, 0.65F);
                state.lastX = x;
                state.lastY = y;
                state.lastZ = z;
                state.lastYaw = yaw;
            }
            state.updateEnvironment(time);
            state.updateCores(time);
        }
    }

    private static float clamp(float value, float limit) {
        return Mth.clamp(value, -limit, limit);
    }

    static final class State {
        private final CoreMotion[] cores = new CoreMotion[FirewallAccessoryModel.SMALL_CORE_COUNT];
        private float targetX;
        private float targetY;
        private float targetZ;
        private float targetYaw;
        private float speed;
        private float orbitAngle;
        private float trailStrength;
        private final SplittableRandom random = new SplittableRandom();
        private boolean wasMoving;
        private double lastX;
        private double lastY;
        private double lastZ;
        private float lastYaw;
        private boolean initialized;

        State() {
            for (int index = 0; index < this.cores.length; index++) {
                this.cores[index] = new CoreMotion(index);
            }
        }

        float coreX(int index) {
            return this.cores[index].x;
        }

        float coreY(int index) {
            return this.cores[index].y;
        }

        float coreZ(int index) {
            return this.cores[index].z;
        }

        float coreYaw(int index) {
            return this.cores[index].yaw;
        }

        float speed() {
            return this.speed;
        }

        boolean isStationary() {
            return this.speed < com.hmbre.firewall.FirewallMotionRules.STATIONARY_LIMIT;
        }

        float scatterX(int index) {
            return this.cores[index].scatterX;
        }

        float scatterY(int index) {
            return this.cores[index].scatterY;
        }

        float scatterZ(int index) {
            return this.cores[index].scatterZ;
        }

        Vector3f anchorPosition(int index, float time, Vector3f out) {
            return this.cores[index].anchorPosition(time, out);
        }

        float orbitAngle() {
            return this.orbitAngle;
        }

        float trailStrength() {
            return this.trailStrength;
        }

        float organicScale() {
            return com.hmbre.firewall.FirewallMotionRules.organicScale(this.speed);
        }

        private void updateEnvironment(float time) {
            boolean moving = this.speed >= com.hmbre.firewall.FirewallMotionRules.STATIONARY_LIMIT;
            if (moving && !this.wasMoving) {
                for (CoreMotion core : this.cores) {
                    core.shuffle(this.random, time);
                }
            } else if (!moving && this.wasMoving) {
                for (CoreMotion core : this.cores) {
                    core.returnToCircle(time);
                }
            }
            this.wasMoving = moving;
            if (!com.hmbre.firewall.FirewallMotionRules.shouldOrbit(this.speed)) {
                this.orbitAngle = 0.0F;
            } else {
                float cycle = (time % 160.0F) / 160.0F;
                this.orbitAngle = cycle < 0.4F
                        ? (float) (Math.PI * 2.0D * com.hmbre.firewall.FirewallEase.easeInOutCubic(cycle / 0.4F))
                        : 0.0F;
            }
            this.trailStrength = com.hmbre.firewall.FirewallMotionRules.shouldTrail(this.speed)
                    ? Math.min(1.0F, this.trailStrength + 0.18F)
                    : this.trailStrength * 0.90F;
        }

        float coreVelocityX(int index) {
            return this.cores[index].velocityX;
        }

        float coreVelocityY(int index) {
            return this.cores[index].velocityY;
        }

        float coreVelocityZ(int index) {
            return this.cores[index].velocityZ;
        }

        private void updateCores(float time) {
            for (CoreMotion core : this.cores) {
                core.update(this, time);
            }
        }
    }

    private static final class CoreMotion {
        private final int index;
        private final float phase;
        private final float influence;
        private final float stiffness;
        private final float damping;
        private float x;
        private float y;
        private float z;
        private float yaw;
        private float velocityX;
        private float velocityY;
        private float velocityZ;
        private float velocityYaw;
        private float scatterX;
        private float scatterY;
        private float scatterZ;
        private float anchorX;
        private float anchorY;
        private float anchorZ;
        private float anchorFromX;
        private float anchorFromY;
        private float anchorFromZ;
        private float anchorTargetX;
        private float anchorTargetY;
        private float anchorTargetZ;
        private float anchorStart = -100.0F;

        CoreMotion(int index) {
            this.index = index;
            this.phase = index * 0.83F + (index % 3) * 0.41F;
            this.influence = 0.85F + index * 0.075F;
            this.stiffness = 0.035F + (index % 4) * 0.008F;
            this.damping = 0.82F + (index % 3) * 0.025F;
        }

        void shuffle(SplittableRandom random, float time) {
            this.scatterX = (float) random.nextDouble(-0.65D, 0.65D);
            this.scatterY = (float) random.nextDouble(-0.45D, 0.45D);
            this.scatterZ = (float) random.nextDouble(0.0D, 0.65D);
            this.anchorFromX = this.anchorX;
            this.anchorFromY = this.anchorY;
            this.anchorFromZ = this.anchorZ;
            this.anchorTargetX = this.scatterX;
            this.anchorTargetY = this.scatterY;
            this.anchorTargetZ = this.scatterZ;
            this.anchorStart = time;
            this.velocityX = (float) random.nextDouble(-0.12D, 0.12D);
            this.velocityY = (float) random.nextDouble(-0.08D, 0.08D);
            this.velocityZ = (float) random.nextDouble(-0.12D, 0.12D);
            this.velocityYaw = (float) random.nextDouble(-0.10D, 0.10D);
        }

        void returnToCircle(float time) {
            this.anchorFromX = this.anchorX;
            this.anchorFromY = this.anchorY;
            this.anchorFromZ = this.anchorZ;
            com.hmbre.firewall.FirewallFormation.Point point =
                    com.hmbre.firewall.FirewallFormation.circle().get(this.index);
            this.anchorTargetX = point.x() * 0.575F;
            this.anchorTargetY = point.y() * 0.575F;
            this.anchorTargetZ = point.z();
            this.anchorStart = time;
        }

        Vector3f anchorPosition(float time, Vector3f out) {
            float progress = com.hmbre.firewall.FirewallEase.easeInOutCubic(
                    (time - this.anchorStart) / 12.0F);
            this.anchorX = this.anchorFromX + (this.anchorTargetX - this.anchorFromX) * progress;
            this.anchorY = this.anchorFromY + (this.anchorTargetY - this.anchorFromY) * progress;
            this.anchorZ = this.anchorFromZ + (this.anchorTargetZ - this.anchorFromZ) * progress;
            return out.set(this.anchorX, this.anchorY, this.anchorZ);
        }

        void update(State state, float time) {
            float organicX = (float) Math.sin(time * 0.031F + this.phase * 1.7F) * 0.120F
                    + (float) Math.sin(time * 0.013F + this.phase) * 0.060F;
            float organicY = (float) Math.sin(time * 0.043F + this.phase * 1.3F) * 0.100F;
            float organicZ = (float) Math.cos(time * 0.027F + this.phase * 1.9F) * 0.120F;
            float organicYaw = (float) Math.sin(time * 0.021F + this.phase) * 0.180F;
            float organicScale = state.organicScale();
            float targetX = state.targetX * this.influence + organicX * organicScale;
            float targetY = state.targetY * this.influence + organicY * organicScale;
            float targetZ = state.targetZ * this.influence + organicZ * organicScale;
            float targetYaw = state.targetYaw * this.influence + organicYaw * organicScale;
            this.velocityX = (this.velocityX + (targetX - this.x) * this.stiffness) * this.damping;
            this.velocityY = (this.velocityY + (targetY - this.y) * this.stiffness) * this.damping;
            this.velocityZ = (this.velocityZ + (targetZ - this.z) * this.stiffness) * this.damping;
            this.velocityYaw = (this.velocityYaw + (targetYaw - this.yaw) * this.stiffness) * this.damping;
            this.x = clamp(this.x + this.velocityX, 0.90F);
            this.y = clamp(this.y + this.velocityY, 0.65F);
            this.z = clamp(this.z + this.velocityZ, 0.90F);
            this.yaw = clamp(this.yaw + this.velocityYaw, 1.0F);
        }
    }

    private FirewallMotion() {}
}
