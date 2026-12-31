package com.hmbre.client;

import com.hmbre.HmbRe;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Draws bodies from their ledger records, independent of the entity pass. When the render event of a
 * frame is silenced, they are drawn at its end with the matrices of the world.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class VisualStateManager {

    private static volatile Matrix4f capView = new Matrix4f();
    private static volatile Matrix4f capProj = new Matrix4f();
    private static volatile boolean projCaptured;
    private static volatile boolean hookRegistered;

    private static void ensureHook() {
        if (hookRegistered) {
            return;
        }
        hookRegistered = true;
        try {
            com.hmbre.agent.BodyGuard.setVisualComposite((Runnable) VisualStateManager::drawMissedBodies);
        } catch (Throwable ignored) {
        }
        try {
            // Presentation independence: take vanilla's real world view + projection every frame
            // from LevelRenderer.renderLevel (an unconditional method call, not a Forge event), so
            // the bodies keep the correct orientation and never freeze during a boss effect.
            com.hmbre.agent.BodyGuard.setWorldMatrixSink((view, proj) -> {
                try {
                    if (view instanceof org.joml.Matrix4f v) {
                        capView = new org.joml.Matrix4f(v);
                    }
                    if (proj instanceof org.joml.Matrix4f pj) {
                        capProj = new org.joml.Matrix4f(pj);
                        projCaptured = true;
                    }
                    worldRendered = true;
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** Draws every body of one kind from its ledger records. */
    public interface BodyDrawer {
        void draw(Vec3 cam, PoseStack pose, float partial);
    }

    private static final long BODY_DRAWERS_AT =
            com.hmbre.agent.Vault.Cell.<List<BodyDrawer>>lay(new java.util.concurrent.CopyOnWriteArrayList<>());

    private static com.hmbre.agent.Vault.Cell<List<BodyDrawer>> BODY_DRAWERS() {
        return new com.hmbre.agent.Vault.Cell<>(BODY_DRAWERS_AT);
    }
    /** This frame's world was rendered / its bodies were drawn. */
    private static volatile boolean worldRendered;
    private static volatile boolean bodiesDrawn;

    public static void registerBodyDrawer(BodyDrawer drawer) {
        BODY_DRAWERS().get().add(drawer);
    }

    /** Before every other AFTER_ENTITIES handler: later passes read the depth of these bodies. */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST, receiveCanceled = true)
    public static void onBodyStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        ensureHook();
        bodiesDrawn = true;
        drawBodies(event.getCamera().getPosition(), event.getPoseStack(), event.getPartialTick());
    }

    private static void drawBodies(Vec3 cam, PoseStack pose, float partial) {
        for (BodyDrawer d : BODY_DRAWERS().get()) {
            pose.pushPose();
            try {
                d.draw(cam, pose, partial);
            } catch (Throwable ignored) {
            } finally {
                pose.popPose();
            }
        }
    }

    /** The render event was silenced this frame: draw at the frame end with the captured matrices. */
    private static void drawMissedBodies() {
        boolean missed = worldRendered && !bodiesDrawn;
        worldRendered = false;
        bodiesDrawn = false;
        Minecraft mc = Minecraft.getInstance();
        if (!missed || !projCaptured || mc.level == null || BODY_DRAWERS().get().isEmpty()) {
            return;
        }
        Matrix4f oldProj = new Matrix4f(com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrix());
        PoseStack mv = com.mojang.blaze3d.systems.RenderSystem.getModelViewStack();
        mv.pushPose();
        try {
            com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(
                    capProj, com.mojang.blaze3d.vertex.VertexSorting.DISTANCE_TO_ORIGIN);
            mv.setIdentity();
            com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
            PoseStack pose = new PoseStack();
            pose.last().pose().set(capView);
            capView.normal(pose.last().normal());
            drawBodies(mc.gameRenderer.getMainCamera().getPosition(), pose, mc.getFrameTime());
        } finally {
            mv.popPose();
            com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
            com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(
                    oldProj, com.mojang.blaze3d.vertex.VertexSorting.ORTHOGRAPHIC_Z);
        }
    }

    private VisualStateManager() {}
}
