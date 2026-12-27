package com.hmbre.client.firewall;

import com.hmbre.HmbRe;
import com.hmbre.firewall.FirewallBarrierTimeline;
import com.hmbre.firewall.FirewallEase;
import com.hmbre.firewall.FirewallGeometry;
import com.hmbre.network.FirewallVisualPacket;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.UUID;

/** Runtime Blockbench-inspired FIREWALL geometry. Every animated part has its own ModelPart. */
final class FirewallAccessoryModel {
    static final int SMALL_CORE_COUNT = 12;
    static final ResourceLocation TEXTURE =
            new ResourceLocation(HmbRe.MODID, "textures/entity/firewall.png");

    private static final int UV_METAL = 4;
    private static final int UV_DARK_GREEN = 36;
    private static final int UV_GREEN = 68;
    private static final int UV_CYAN = 100;
    private static final int UV_WHITE = 132;
    private static final int UV_HOLOGRAM = 164;

    private final ModelPart coreMetal;
    private final ModelPart coreGlow;
    private final ModelPart coreCyan;
    private final ModelPart ringOuterMount;
    private final ModelPart ringInnerMount;
    private final ModelPart ringOuterSpin;
    private final ModelPart ringInnerSpin;
    private final ModelPart[] smallCores = new ModelPart[SMALL_CORE_COUNT];
    private final Quaternionf[] coreOrientations = new Quaternionf[SMALL_CORE_COUNT];
    private final Quaternionf[] flightOrientationTargets = new Quaternionf[SMALL_CORE_COUNT];
    private final ModelPart localShield;
    private final Vector3f scratch = new Vector3f();

    FirewallAccessoryModel(ModelPart root) {
        ModelPart core = root.getChild("core_fixed");
        this.coreMetal = core.getChild("metal");
        this.coreGlow = core.getChild("glow");
        this.coreCyan = core.getChild("cyan");
        this.ringOuterMount = root.getChild("ring_outer_mount");
        this.ringInnerMount = root.getChild("ring_inner_mount");
        this.ringOuterSpin = this.ringOuterMount.getChild("ring_outer_spin");
        this.ringInnerSpin = this.ringInnerMount.getChild("ring_inner_spin");
        for (int index = 0; index < SMALL_CORE_COUNT; index++) {
            this.smallCores[index] = root.getChild(coreName(index));
            this.coreOrientations[index] = new Quaternionf();
            this.flightOrientationTargets[index] = new Quaternionf();
        }
        this.localShield = root.getChild("local_shield");
    }

    static LayerDefinition createBodyLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        PartDefinition core = root.addOrReplaceChild("core_fixed", CubeListBuilder.create(), PartPose.ZERO);
        PartDefinition metal = core.addOrReplaceChild("metal", CubeListBuilder.create(), PartPose.ZERO);
        PartDefinition glow = core.addOrReplaceChild("glow", CubeListBuilder.create(), PartPose.ZERO);
        PartDefinition cyan = core.addOrReplaceChild("cyan", CubeListBuilder.create(), PartPose.ZERO);

        box(metal, "mount", 0, 0, -2, 3.6F, 3.6F, 2.2F, UV_METAL);
        box(metal, "mount_right", 1.45F, 0, -3.15F, 0.75F, 4.5F, 1.1F, UV_METAL);
        box(metal, "mount_left", -1.45F, 0, -3.15F, 0.75F, 4.5F, 1.1F, UV_METAL);
        rotatedBox(metal, "outer_diamond", 0, 0, 0, 7.2F, 7.2F, 1.5F, 0, 0, 45, UV_METAL);
        rotatedBox(metal, "circuit", 0, 0, 0.85F, 5.8F, 5.8F, 0.5F, 0, 0, 45, UV_DARK_GREEN);
        rotatedBox(metal, "inner_armor", 0, 0, 1.15F, 4.7F, 4.7F, 0.5F, 0, 0, 45, UV_METAL);
        rotatedBox(metal, "back_circuit", 0, 0, -0.95F, 5.4F, 5.4F, 0.45F, 0, 0, 45, UV_DARK_GREEN);
        rotatedBox(glow, "green_diamond", 0, 0, 1.5F, 3.4F, 3.4F, 0.5F, 0, 0, 45, UV_GREEN);
        rotatedBox(glow, "back_green", 0, 0, -1.25F, 3.0F, 3.0F, 0.4F, 0, 0, 45, UV_GREEN);
        rotatedBox(glow, "rear_green", 0, 0, -3.6F, 1.4F, 1.4F, 0.3F, 0, 0, 45, UV_GREEN);
        rotatedBox(cyan, "center_cyan", 0, 0, 1.85F, 1.8F, 1.8F, 0.35F, 0, 0, 45, UV_CYAN);
        addCoreClamps(metal, glow);

        createRing(root, "ring_outer_mount", "ring_outer_spin", 32, 7.2F,
                1.15F, 0.42F, 0.65F, 90, 0, UV_GREEN);
        createRing(root, "ring_inner_mount", "ring_inner_spin", 24, 5.9F,
                0.9F, 0.32F, 0.5F, 60, -20, UV_CYAN);

        for (int index = 0; index < SMALL_CORE_COUNT; index++) {
            createSmallCore(root, coreName(index));
        }
        createLocalShield(root);
        return LayerDefinition.create(mesh, 256, 256);
    }

    private static void addCoreClamps(PartDefinition metal, PartDefinition glow) {
        String[] names = {"top", "bottom", "right", "left"};
        float[][] centers = {{0, 5.05F, 0}, {0, -5.05F, 0}, {5.05F, 0, 0}, {-5.05F, 0, 0}};
        float[][] sizes = {{2.2F, 1, 1.8F}, {2.2F, 1, 1.8F}, {1, 2.2F, 1.8F}, {1, 2.2F, 1.8F}};
        float[][] lightSizes = {{0.85F, 0.34F, 0.35F}, {0.85F, 0.34F, 0.35F},
                {0.34F, 0.85F, 0.35F}, {0.34F, 0.85F, 0.35F}};
        for (int index = 0; index < names.length; index++) {
            float[] center = centers[index];
            box(metal, "clamp_" + names[index], center[0], center[1], center[2],
                    sizes[index][0], sizes[index][1], sizes[index][2], UV_METAL);
            box(glow, "clamp_light_" + names[index], center[0], center[1], 1.05F,
                    lightSizes[index][0], lightSizes[index][1], lightSizes[index][2], UV_GREEN);
        }
    }

    private static void createRing(PartDefinition root, String mountName, String spinName,
                                   int count, float radius, float width, float height, float depth,
                                   float mountX, float mountY, int uv) {
        PartDefinition mount = root.addOrReplaceChild(mountName, CubeListBuilder.create(),
                PartPose.rotation((float) Math.toRadians(mountX), (float) Math.toRadians(mountY), 0));
        PartDefinition spin = mount.addOrReplaceChild(spinName, CubeListBuilder.create(), PartPose.ZERO);
        for (int index = 0; index < count; index++) {
            float angle = (float) (Math.PI * 2.0D * index / count);
            float x = (float) Math.cos(angle) * radius;
            float z = (float) Math.sin(angle) * radius;
            spin.addOrReplaceChild("segment_" + index,
                    CubeListBuilder.create().texOffs(0, uv)
                            .addBox(-width / 2, -height / 2, -depth / 2, width, height, depth),
                    PartPose.offsetAndRotation(x, 0, z, 0,
                            (float) (Math.PI / 2.0D) - angle, 0));
        }
    }

    private static void createSmallCore(PartDefinition root, String name) {
        PartDefinition core = root.addOrReplaceChild(name, CubeListBuilder.create(), PartPose.ZERO);
        rotatedBox(core, "field", 0, 0, -0.08F, 1.65F, 1.65F, 0.14F, 0, 0, 45, UV_HOLOGRAM);
        rotatedBox(core, "center", 0, 0, 0.18F, 0.68F, 0.68F, 0.2F, 0, 0, 45, UV_CYAN);
        rotatedBox(core, "frame_ne", 0.6F, 0.6F, 0, 1.7F, 0.16F, 0.18F, 0, 0, -45, UV_GREEN);
        rotatedBox(core, "frame_se", 0.6F, -0.6F, 0, 1.7F, 0.16F, 0.18F, 0, 0, 45, UV_GREEN);
        rotatedBox(core, "frame_sw", -0.6F, -0.6F, 0, 1.7F, 0.16F, 0.18F, 0, 0, -45, UV_GREEN);
        rotatedBox(core, "frame_nw", -0.6F, 0.6F, 0, 1.7F, 0.16F, 0.18F, 0, 0, 45, UV_GREEN);
        box(core, "grid_top", 0, 0.28F, 0.12F, 1.05F, 0.1F, 0.12F, UV_GREEN);
        box(core, "grid_bottom", 0, -0.28F, 0.12F, 1.05F, 0.1F, 0.12F, UV_GREEN);
    }

    private static void createLocalShield(PartDefinition root) {
        PartDefinition shield = root.addOrReplaceChild("local_shield", CubeListBuilder.create(), PartPose.ZERO);
        box(shield, "field", 0, 0, 0, 5.6F, 7.6F, 0.12F, UV_HOLOGRAM);
        box(shield, "frame_top", 0, 3.9F, 0.12F, 6, 0.22F, 0.2F, UV_GREEN);
        box(shield, "frame_bottom", 0, -3.9F, 0.12F, 6, 0.22F, 0.2F, UV_GREEN);
        box(shield, "frame_pos_x", 2.9F, 0, 0.12F, 0.22F, 8, 0.2F, UV_GREEN);
        box(shield, "frame_neg_x", -2.9F, 0, 0.12F, 0.22F, 8, 0.2F, UV_GREEN);
        for (int index = 0; index < 3; index++) {
            box(shield, "grid_h" + index, 0, -2.4F + index * 2.4F, 0.1F,
                    5.3F, 0.12F, 0.14F, UV_GREEN);
        }
        for (int index = 0; index < 2; index++) {
            box(shield, "grid_v" + index, -1.5F + index * 3.0F, 0, 0.1F,
                    0.12F, 7.1F, 0.14F, UV_GREEN);
        }
        box(shield, "data_cyan", -1.1F, 3.1F, 0.22F, 2.2F, 0.36F, 0.16F, UV_CYAN);
        box(shield, "data_white", 1.8F, -3.1F, 0.22F, 0.5F, 0.5F, 0.16F, UV_WHITE);
    }

    private static void box(PartDefinition parent, String name, float x, float y, float z,
                            float width, float height, float depth, int uv) {
        parent.addOrReplaceChild(name, CubeListBuilder.create().texOffs(0, uv)
                        .addBox(-width / 2, -height / 2, -depth / 2, width, height, depth),
                PartPose.offset(x, -y, z));
    }

    private static void rotatedBox(PartDefinition parent, String name, float x, float y, float z,
                                   float width, float height, float depth, float rx, float ry, float rz,
                                   int uv) {
        parent.addOrReplaceChild(name, CubeListBuilder.create().texOffs(0, uv)
                        .addBox(-width / 2, -height / 2, -depth / 2, width, height, depth),
                PartPose.offsetAndRotation(x, -y, z,
                        (float) -Math.toRadians(rx), (float) Math.toRadians(ry),
                        (float) -Math.toRadians(rz)));
    }

    void update(UUID playerId, FirewallEffect effect, float time) {
        FirewallMotion.State motion = FirewallMotion.sample(playerId);
        this.ringOuterSpin.yRot = time * 0.025F + (float) Math.sin(time * 0.04F) * 0.4F;
        this.ringInnerSpin.yRot = -time * 0.035F + (float) Math.cos(time * 0.033F) * 0.25F;
        for (int index = 0; index < SMALL_CORE_COUNT; index++) {
            FirewallAnimator.corePosition(index, playerId, effect, time, this.scratch);
            float motionFreedom = 1.0F - coreMotionLock(index, effect, time);
            float yaw = (motion.coreYaw(index) + motion.orbitAngle()) * motionFreedom;
            float yawCos = (float) Math.cos(yaw);
            float yawSin = (float) Math.sin(yaw);
            float rotatedX = this.scratch.x * yawCos + this.scratch.z * yawSin;
            float rotatedZ = -this.scratch.x * yawSin + this.scratch.z * yawCos;
            ModelPart part = this.smallCores[index];
            part.x = (rotatedX + motion.coreX(index) * motionFreedom) * 16.0F;
            part.y = -(this.scratch.y + motion.coreY(index) * motionFreedom) * 16.0F;
            part.z = (rotatedZ + motion.coreZ(index) * motionFreedom) * 16.0F;
            orientSmallCore(index, part, effect, time, rotatedX, this.scratch.y, rotatedZ,
                    (float) Math.sin(time * 0.041F + index * 0.73F) * 0.08F, motion);
        }
        updateShield(effect, time);
    }

    private float coreMotionLock(int index, FirewallEffect effect, float time) {
        if (effect == null) return 0.0F;
        float elapsed = effect.elapsed(time);
        if (effect.type == FirewallVisualPacket.Type.STRONGATTACK) {
            return elapsed < FirewallBarrierTimeline.CORE_TRAVEL_TICKS
                    ? FirewallEase.easeOutExpo(elapsed / FirewallBarrierTimeline.CORE_TRAVEL_TICKS)
                    : elapsed < FirewallEffect.BARRIER_COLLAPSE_START_TICK ? 1.0F
                    : 1.0F - FirewallEase.easeInOutCubic(
                    (elapsed - FirewallEffect.BARRIER_COLLAPSE_START_TICK) / 30.0F);
        }
        if (index != effect.selectedCore) return 0.0F;
        return elapsed < 8.0F ? FirewallEase.easeOutCubic(elapsed / 8.0F)
                : elapsed < FirewallEffect.MINI_PANEL_END_TICK ? 1.0F
                : 1.0F - FirewallEase.easeInOutCubic(
                (elapsed - FirewallEffect.MINI_PANEL_END_TICK) / 20.0F);
    }

    private void orientSmallCore(int index, ModelPart part, FirewallEffect effect, float time,
                                 float idleX, float idleY, float idleZ, float idleRoll,
                                 FirewallMotion.State motion) {
        if (effect == null || effect.elapsed(time) >= FirewallEffect.BARRIER_COLLAPSE_END_TICK
                || (effect.type == FirewallVisualPacket.Type.MINIATTACK
                && index != effect.selectedCore)) {
            orientIdleFlight(index, part, motion, idleRoll);
            return;
        }
        float normalX = idleX;
        float normalY = idleY;
        float normalZ = idleZ;
        float blend = 0.0F;
        float targetX = normalX;
        float targetY = normalY;
        float targetZ = normalZ;
        if (effect != null && effect.type == FirewallVisualPacket.Type.MINIATTACK
                && index == effect.selectedCore) {
            float elapsed = effect.elapsed(time);
            targetX = effect.direction.x;
            targetY = effect.direction.y;
            targetZ = effect.direction.z;
            blend = elapsed < 8.0F ? FirewallEase.easeOutCubic(elapsed / 8.0F)
                    : elapsed < FirewallEffect.MINI_PANEL_END_TICK ? 1.0F
                    : 1.0F - FirewallEase.easeInOutCubic(
                    (elapsed - FirewallEffect.MINI_PANEL_END_TICK) / 20.0F);
        } else if (effect != null && effect.type == FirewallVisualPacket.Type.STRONGATTACK) {
            float elapsed = effect.elapsed(time);
            FirewallGeometry.Vertex vertex = FirewallGeometry.vertices().get(index);
            targetX = vertex.x();
            targetY = vertex.y();
            targetZ = vertex.z();
            blend = elapsed < FirewallBarrierTimeline.CORE_TRAVEL_TICKS
                    ? FirewallEase.easeOutExpo(elapsed / FirewallBarrierTimeline.CORE_TRAVEL_TICKS)
                    : elapsed < FirewallEffect.BARRIER_COLLAPSE_START_TICK ? 1.0F
                    : 1.0F - FirewallEase.easeInOutCubic(
                    (elapsed - FirewallEffect.BARRIER_COLLAPSE_START_TICK) / 30.0F);
        }
        if (blend > 0.0F) {
            normalX += (targetX - normalX) * blend;
            normalY += (targetY - normalY) * blend;
            normalZ += (targetZ - normalZ) * blend;
        }
        float length = (float) Math.sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ);
        if (length < 1.0E-5F) {
            normalX = 0.0F;
            normalY = 0.0F;
            normalZ = 1.0F;
        } else {
            normalX /= length;
            normalY /= length;
            normalZ /= length;
        }
        part.setRotation(0.0F, 0.0F, idleRoll * (1.0F - blend));
        this.coreOrientations[index].rotationTo(0.0F, 0.0F, 1.0F, normalX, normalY, normalZ);
    }

    private void orientIdleFlight(int index, ModelPart part, FirewallMotion.State motion, float roll) {
        float velocityX = motion.coreVelocityX(index);
        float velocityY = motion.coreVelocityY(index);
        float velocityZ = motion.coreVelocityZ(index);
        float lengthSqr = velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ;
        if (lengthSqr > 1.0E-7F) {
            this.flightOrientationTargets[index].rotationTo(0.0F, 0.0F, 1.0F,
                    velocityX, velocityY, velocityZ);
            this.coreOrientations[index].slerp(this.flightOrientationTargets[index], 0.14F);
        }
        part.setRotation(0.0F, 0.0F, roll);
    }

    private void updateShield(FirewallEffect effect, float time) {
        if (!FirewallAnimator.localShieldVisible(effect, time)) return;
        ModelPart projector = this.smallCores[effect.selectedCore];
        this.localShield.x = projector.x;
        this.localShield.y = projector.y;
        this.localShield.z = projector.z;
        Vector3f direction = effect.direction;
        this.localShield.yRot = (float) Math.atan2(direction.x, direction.z);
        this.localShield.xRot = -(float) Math.atan2(direction.y,
                Math.sqrt(direction.x * direction.x + direction.z * direction.z));
        this.localShield.zRot = 0.0F;
        float scale = FirewallAnimator.localShieldScale(effect, time);
        this.localShield.xScale = this.localShield.yScale = this.localShield.zScale = scale;
    }

    void renderCore(PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        VertexConsumer solid = buffers.getBuffer(RenderType.entityCutoutNoCull(TEXTURE));
        this.coreMetal.render(pose, solid, light, overlay);
        this.coreGlow.render(pose, solid, 0xF000F0, overlay);
        this.coreCyan.render(pose, solid, 0xF000F0, overlay);
    }

    /** Emissive parts of the core only (for the bloom buffer). */
    void renderCoreGlow(PoseStack pose, MultiBufferSource buffers, int overlay, float strength) {
        VertexConsumer consumer = buffers.getBuffer(FirewallRenderTypes.HOLOGRAM);
        this.coreGlow.render(pose, consumer, 0xF000F0, overlay, 0.6F, 1.0F, 0.7F, strength);
        this.coreCyan.render(pose, consumer, 0xF000F0, overlay, 0.6F, 1.0F, 1.0F, strength);
    }

    /** Pose-space centre of the local shield's projector (same space as renderSmallCore). */
    Vector3f shieldCentre(int index, Vector3f out) {
        ModelPart part = this.smallCores[index];
        return out.set(part.x / 16.0F, part.y / 16.0F, part.z / 16.0F);
    }

    void renderRings(PoseStack pose, MultiBufferSource buffers, int overlay, float alpha) {
        VertexConsumer consumer = buffers.getBuffer(FirewallRenderTypes.HOLOGRAM);
        this.ringOuterMount.render(pose, consumer, 0xF000F0, overlay, 0.55F, 1.0F, 0.75F, alpha);
        this.ringInnerMount.render(pose, consumer, 0xF000F0, overlay, 0.45F, 1.0F, 0.95F, alpha);
    }

    Vector3f corePositionForRender(int index, Vector3f out) {
        ModelPart part = this.smallCores[index];
        return out.set(part.x / 16.0F, -part.y / 16.0F, part.z / 16.0F);
    }

    void renderSmallCore(int index, PoseStack pose, MultiBufferSource buffers, int overlay, float alpha) {
        ModelPart part = this.smallCores[index];
        float x = part.x;
        float y = part.y;
        float z = part.z;
        part.x = 0.0F;
        part.y = 0.0F;
        part.z = 0.0F;
        try {
            // Rotate around this core's own centre, never around the barrier/player origin.
            pose.pushPose();
            pose.translate(x / 16.0F, y / 16.0F, z / 16.0F);
            pose.mulPose(this.coreOrientations[index]);
            part.render(pose, buffers.getBuffer(FirewallRenderTypes.HOLOGRAM),
                    0xF000F0, overlay, 0.5F, 1.0F, 0.72F, alpha);
            pose.popPose();
        } finally {
            part.x = x;
            part.y = y;
            part.z = z;
        }
    }

    void renderLocalShield(PoseStack pose, MultiBufferSource buffers, int overlay, float alpha) {
        this.localShield.render(pose, buffers.getBuffer(FirewallRenderTypes.HOLOGRAM),
                0xF000F0, overlay, 0.45F, 1.0F, 0.72F, alpha);
    }

    private static String coreName(int index) {
        return String.format("small_core_%02d", index);
    }

}
