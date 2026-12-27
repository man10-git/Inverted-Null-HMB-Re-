package com.hmbre.client.firewall;

import com.hmbre.firewall.FirewallBarrierTimeline;
import com.hmbre.firewall.FirewallGeometry;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/** Independent edge and triangle-surface passes for the cached regular icosahedron. */
final class FirewallBarrierRenderer {

    static void render(PoseStack poseStack, MultiBufferSource buffers,
                       FirewallEffect effect, float time, float visibility, float flash, boolean edges) {
        float radius = FirewallAnimator.barrierRadius();
        if (edges) {
            renderEdges(poseStack, buffers, effect, time, radius, visibility, flash);
        }
        renderSurfaces(poseStack, buffers, effect, time, radius, visibility, flash);
    }

    private static void renderEdges(PoseStack poseStack, MultiBufferSource buffers,
                                    FirewallEffect effect, float time,
                                    float radius, float visibility, float flash) {
        VertexConsumer consumer = buffers.getBuffer(RenderType.lines());
        Matrix4f pose = poseStack.last().pose();
        Matrix3f normal = poseStack.last().normal();
        int index = 0;
        for (FirewallGeometry.Edge edge : FirewallGeometry.edges()) {
            float progress = FirewallBarrierTimeline.edgeProgress(index, effect.elapsed(time));
            if (progress <= 0.0F) {
                index++;
                continue;
            }
            FirewallGeometry.Vertex a = FirewallGeometry.vertices().get(edge.a());
            FirewallGeometry.Vertex b = FirewallGeometry.vertices().get(edge.b());
            float ax = a.x() * radius;
            float ay = -a.y() * radius;
            float az = a.z() * radius;
            float bx = b.x() * radius;
            float by = -b.y() * radius;
            float bz = b.z() * radius;
            float endX = ax + (bx - ax) * progress;
            float endY = ay + (by - ay) * progress;
            float endZ = az + (bz - az) * progress;
            float dx = bx - ax;
            float dy = by - ay;
            float dz = bz - az;
            float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length < 1.0E-6F) {
                index++;
                continue;
            }
            dx /= length;
            dy /= length;
            dz /= length;
            boolean cyan = index++ % 5 == 0;
            float red = (cyan ? 0.35F : 0.2F) + flash * 0.45F;
            float green = 1.0F;
            float blue = Math.min(1.0F, (cyan ? 0.95F : 0.48F) + flash * 0.4F);
            float alpha = Math.min(1.0F, 0.9F * visibility + flash * 0.35F);
            consumer.vertex(pose, ax, ay, az)
                    .color(red, green, blue, alpha).normal(normal, dx, dy, dz).endVertex();
            consumer.vertex(pose, endX, endY, endZ)
                    .color(red, green, blue, alpha).normal(normal, dx, dy, dz).endVertex();
        }
    }

    private static void renderSurfaces(PoseStack poseStack, MultiBufferSource buffers,
                                       FirewallEffect effect, float time,
                                       float radius, float visibility, float flash) {
        VertexConsumer consumer = buffers.getBuffer(FirewallRenderTypes.BARRIER);
        Matrix4f pose = poseStack.last().pose();
        int faceIndex = 0;
        for (FirewallGeometry.Face face : FirewallGeometry.faces()) {
            float progress = FirewallBarrierTimeline.faceProgress(faceIndex++, effect.elapsed(time));
            if (progress <= 0.0F) continue;
            FirewallGeometry.Vertex a = FirewallGeometry.vertices().get(face.a());
            FirewallGeometry.Vertex b = FirewallGeometry.vertices().get(face.b());
            FirewallGeometry.Vertex c = FirewallGeometry.vertices().get(face.c());
            float centerX = (a.x() + b.x() + c.x()) / 3.0F;
            float centerY = (a.y() + b.y() + c.y()) / 3.0F;
            float centerZ = (a.z() + b.z() + c.z()) / 3.0F;
            float contact = centerX * effect.direction.x + centerY * effect.direction.y
                    + centerZ * effect.direction.z;
            boolean highlighted = effect.known && contact > 0.78F;
            float red = Math.min(1.0F, (highlighted ? 0.42F : 0.16F) + flash * 0.4F);
            float green = highlighted ? 1.0F : Math.min(1.0F, 0.82F + flash * 0.18F);
            float blue = Math.min(1.0F, (highlighted ? 0.95F : 0.42F) + flash * 0.45F);
            float alpha = Math.min(0.85F,
                    (highlighted ? 0.32F : 0.22F) * visibility * progress + flash * 0.22F);
            vertex(consumer, pose, a, centerX, centerY, centerZ, progress, radius,
                    red, green, blue, alpha);
            vertex(consumer, pose, b, centerX, centerY, centerZ, progress, radius,
                    red, green, blue, alpha);
            vertex(consumer, pose, c, centerX, centerY, centerZ, progress, radius,
                    red, green, blue, alpha);
        }
    }

    private static void vertex(VertexConsumer consumer, Matrix4f pose, FirewallGeometry.Vertex vertex,
                               float centerX, float centerY, float centerZ, float progress,
                               float radius, float red, float green, float blue, float alpha) {
        float x = centerX + (vertex.x() - centerX) * progress;
        float y = centerY + (vertex.y() - centerY) * progress;
        float z = centerZ + (vertex.z() - centerZ) * progress;
        float u = (vertex.x() + 1.0F) * 0.5F;
        float v = (vertex.y() + 1.0F) * 0.5F;
        consumer.vertex(pose, x * radius, -y * radius, z * radius)
                .color(red, green, blue, alpha).uv(u, v).endVertex();
    }

    private FirewallBarrierRenderer() {}
}
