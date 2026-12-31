package com.hmbre.client.firewall;

import com.hmbre.item.HmbItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Continuous world-space line trails for fast players; no particle sprites are used. */
final class FirewallTrailManager {
    private static final int HISTORY = 24;
    /** 帯の半幅(ブロック)。0.003 だと 3 人称距離で 1px 未満になり描画されないことがある。 */
    private static final float TRAIL_HALF_WIDTH = 0.02F;
    private static int debugCounter;
    private static final long TRAILS_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, TrailSet>>lay(new HashMap<UUID, TrailSet>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, TrailSet>> TRAILS() {
        return new com.hmbre.agent.Vault.Cell<>(TRAILS_AT);
    }

    private static final Vector3f SCRATCH = new Vector3f();

    /** ワールド描画開始時のビュー行列(カメラ回転・ボブ込み)の逆行列。 */
    private static final Matrix4f INV_VIEW = new Matrix4f();
    private static boolean viewCaptured;

    /** AFTER_SKY ステージで、レベルの PoseStack を渡して呼ぶ(エンティティ描画より前)。 */
    static void captureView(com.mojang.blaze3d.vertex.PoseStack levelPoseStack) {
        INV_VIEW.set(levelPoseStack.last().pose()).invert();
        viewCaptured = true;
    }

    static void record(com.mojang.blaze3d.vertex.PoseStack poseStack,
                       AbstractClientPlayer player, FirewallAccessoryModel model) {
        FirewallMotion.State motion = FirewallMotion.sample(player.getUUID());
        TrailSet trails = TRAILS().get().computeIfAbsent(player.getUUID(), TrailSet::new);
        if (motion.speed() < 0.75F && motion.trailStrength() <= 0.0F) {
            trails.clear();
            return;
        }
        net.minecraft.client.Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 cameraPosition = camera.getPosition();
        Matrix4f pose = poseStack.last().pose();
        for (int index = 0; index < FirewallAccessoryModel.SMALL_CORE_COUNT; index++) {
            model.corePositionForRender(index, SCRATCH);
            // corePositionForRender は Y を反転して返すが、poseStack 側に既に (-1,-1,1) スケールが
            // かかっているので、ModelPart の実座標 (x, y, z)/16 に戻してから変換する
            Vector3f p = new Vector3f(SCRATCH.x, -SCRATCH.y, SCRATCH.z);
            pose.transformPosition(p);                 // ビュー空間
            if (viewCaptured) {
                INV_VIEW.transformPosition(p);         // ボブ込みのビュー行列を打ち消す
            } else {
                camera.rotation().transform(p);        // フォールバック: カメラ回転の逆変換
            }
            if (index == 0 && ++debugCounter % 20 == 0) {
                // 一時デバッグ: p はカメラ相対のはずなので、数ブロック以内に収まるか確認する
            }
            trails.cores[index].add(p.x + cameraPosition.x,
                    p.y + cameraPosition.y, p.z + cameraPosition.z);
        }
    }

    static void render(com.mojang.blaze3d.vertex.PoseStack poseStack,
                       net.minecraft.client.renderer.MultiBufferSource buffers, Vec3 camera) {
        com.mojang.blaze3d.vertex.VertexConsumer consumer = buffers.getBuffer(FirewallRenderTypes.TRAIL);
        Matrix4f pose = poseStack.last().pose();
        debugQuads(consumer, pose, camera);
        for (TrailSet trails : TRAILS().get().values()) {
            FirewallMotion.State motion = FirewallMotion.sample(trails.playerId);
            float strength = motion.trailStrength();
            if (++debugCounter % 60 == 0) {
                // 一時デバッグ: ここで skip されていないか、点が溜まっているかを確認する
            }
            if (strength <= 0.001F) continue;
            for (int core = 0; core < trails.cores.length; core++) {
                Trail trail = trails.cores[core];
                if (trail.count < 2) continue;
                trail.updateWidths(camera);
                for (int index = 0; index < trail.count - 1; index++) {
                    int aIndex = trail.index(index);
                    int bIndex = trail.index(index + 1);
                    float ax = trail.xs[aIndex];
                    float ay = trail.ys[aIndex];
                    float az = trail.zs[aIndex];
                    float bx = trail.xs[bIndex];
                    float by = trail.ys[bIndex];
                    float bz = trail.zs[bIndex];
                    float dx = bx - ax;
                    float dy = by - ay;
                    float dz = bz - az;
                    float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (length < 1.0E-5F) continue;
                    float aWidthX = trail.widthXs[aIndex];
                    float aWidthY = trail.widthYs[aIndex];
                    float aWidthZ = trail.widthZs[aIndex];
                    float bWidthX = trail.widthXs[bIndex];
                    float bWidthY = trail.widthYs[bIndex];
                    float bWidthZ = trail.widthZs[bIndex];
                    float alpha = strength * (0.35F + 0.45F * (index + 1) / trail.count);
                    float red = core % 3 == 0 ? 0.35F : 0.12F;
                    float blue = core % 3 == 0 ? 0.95F : 0.52F;
                    vertex(consumer, pose, ax + aWidthX, ay + aWidthY, az + aWidthZ, red, blue, alpha);
                    vertex(consumer, pose, ax - aWidthX, ay - aWidthY, az - aWidthZ, red, blue, alpha);
                    vertex(consumer, pose, bx - bWidthX, by - bWidthY, bz - bWidthZ, red, blue, alpha);
                    vertex(consumer, pose, bx + bWidthX, by + bWidthY, bz + bWidthZ, red, blue, alpha);
                }
            }
        }
    }

    /**
     * 一時デバッグ: コア0の最新点に大きな四角を描く。
     * 赤 = イベントの poseStack で描画 / 緑 = 保存したビュー行列から作った pose で描画(0.5 上にずらす)。
     */
    private static void debugQuads(com.mojang.blaze3d.vertex.VertexConsumer consumer,
                                   Matrix4f eventPose, Vec3 camera) {
        Matrix4f own = new Matrix4f(INV_VIEW).invert()
                .translate((float) -camera.x, (float) -camera.y, (float) -camera.z);
        for (TrailSet set : TRAILS().get().values()) {
            Trail trail = set.cores[0];
            if (trail.count == 0) continue;
            int i = trail.index(trail.count - 1);
            debugQuad(consumer, eventPose, trail.xs[i], trail.ys[i], trail.zs[i], 1.0F, 0.0F, 0.0F);
            debugQuad(consumer, own, trail.xs[i], trail.ys[i] + 0.5F, trail.zs[i], 0.0F, 1.0F, 0.0F);
        }
    }

    private static void debugQuad(com.mojang.blaze3d.vertex.VertexConsumer consumer, Matrix4f pose,
                                  float x, float y, float z, float r, float g, float b) {
        float h = 0.15F;
        consumer.vertex(pose, x - h, y - h, z).color(r, g, b, 1.0F).endVertex();
        consumer.vertex(pose, x + h, y - h, z).color(r, g, b, 1.0F).endVertex();
        consumer.vertex(pose, x + h, y + h, z).color(r, g, b, 1.0F).endVertex();
        consumer.vertex(pose, x - h, y + h, z).color(r, g, b, 1.0F).endVertex();
    }

    private static void vertex(com.mojang.blaze3d.vertex.VertexConsumer consumer, Matrix4f pose,
                               float x, float y, float z, float red, float blue, float alpha) {
        consumer.vertex(pose, x, y, z).color(red, 1.0F, blue, alpha).endVertex();
    }

    static void tick(Minecraft minecraft) {
        if (minecraft.level == null) {
            TRAILS().get().clear();
            return;
        }
        Set<UUID> equipped = new HashSet<>();
        for (AbstractClientPlayer player : minecraft.level.players()) {
            if (player.getItemBySlot(EquipmentSlot.CHEST).is(HmbItems.FIREWALL.get())) {
                equipped.add(player.getUUID());
            }
        }
        TRAILS().get().keySet().removeIf(id -> !equipped.contains(id));
    }

    private static final class TrailSet {
        final UUID playerId;
        final Trail[] cores = new Trail[FirewallAccessoryModel.SMALL_CORE_COUNT];

        TrailSet(UUID playerId) {
            this.playerId = playerId;
            for (int index = 0; index < this.cores.length; index++) {
                this.cores[index] = new Trail();
            }
        }

        void clear() {
            for (Trail trail : this.cores) trail.clear();
        }
    }

    private static final class Trail {
        final float[] xs = new float[HISTORY];
        final float[] ys = new float[HISTORY];
        final float[] zs = new float[HISTORY];
        final float[] widthXs = new float[HISTORY];
        final float[] widthYs = new float[HISTORY];
        final float[] widthZs = new float[HISTORY];
        int head;
        int count;

        void add(double x, double y, double z) {
            if (this.count > 0) {
                int last = this.index(this.count - 1);
                double dx = this.xs[last] - x;
                double dy = this.ys[last] - y;
                double dz = this.zs[last] - z;
                if (dx * dx + dy * dy + dz * dz < 1.0E-6D) return;
            }
            this.xs[this.head] = (float) x;
            this.ys[this.head] = (float) y;
            this.zs[this.head] = (float) z;
            this.head = (this.head + 1) % HISTORY;
            if (this.count < HISTORY) this.count++;
        }

        int index(int age) {
            return (this.head - this.count + age + HISTORY) % HISTORY;
        }

        void updateWidths(Vec3 camera) {
            for (int age = 0; age < this.count; age++) {
                int previous = this.index(Math.max(0, age - 1));
                int next = this.index(Math.min(this.count - 1, age + 1));
                float dx = this.xs[next] - this.xs[previous];
                float dy = this.ys[next] - this.ys[previous];
                float dz = this.zs[next] - this.zs[previous];
                float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (length < 1.0E-5F) {
                    dx = 0.0F;
                    dy = 0.0F;
                    dz = 1.0F;
                } else {
                    dx /= length;
                    dy /= length;
                    dz /= length;
                }
                int current = this.index(age);
                float viewX = (float) (camera.x - this.xs[current]);
                float viewY = (float) (camera.y - this.ys[current]);
                float viewZ = (float) (camera.z - this.zs[current]);
                float wx = dy * viewZ - dz * viewY;
                float wy = dz * viewX - dx * viewZ;
                float wz = dx * viewY - dy * viewX;
                float widthLength = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
                if (widthLength < 1.0E-5F) {
                    this.widthXs[current] = 0.0F;
                    this.widthYs[current] = TRAIL_HALF_WIDTH;
                    this.widthZs[current] = 0.0F;
                } else {
                    float width = TRAIL_HALF_WIDTH / widthLength;
                    this.widthXs[current] = wx * width;
                    this.widthYs[current] = wy * width;
                    this.widthZs[current] = wz * width;
                }
            }
        }

        void clear() {
            this.head = 0;
            this.count = 0;
        }
    }

    private FirewallTrailManager() {}
}
