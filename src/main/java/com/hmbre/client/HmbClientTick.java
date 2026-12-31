package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.item.OverrideSword;
import com.hmbre.network.ModPackets;
import com.hmbre.util.TargetPicker;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class HmbClientTick {

    /** Rising edge tracker for OVERRIDE left-click erase. */
    private static boolean overrideAttackWasDown;

    /**
     * Last word on rendering: a protected dummy is alive on the server, so no client mod may
     * suppress its drawing through a cancellable render event. Runs at LOWEST priority, i.e.
     * after every other handler, and un-cancels only HMB bodies.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void forceDummyRender(RenderLivingEvent.Pre<?, ?> event) {
        boolean ours = event.getEntity() instanceof com.hmbre.verify.GenericSparringMob;
        if (event.isCanceled() && ours) {
            event.setCanceled(false);
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.START && event.player == Minecraft.getInstance().player) {
            com.hmbre.defense.KeptItems.clientTicks(event.player);
        }
        if (event.phase == TickEvent.Phase.END && event.player == Minecraft.getInstance().player) {
            UnharmedClient.pins(event.player, true);
        }
    }

    /** Time that stands still for everybody does not for the protected player. */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLiving(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent event) {
        if (event.isCanceled() && event.getEntity() == Minecraft.getInstance().player && DefenseClient.isActive()) {
            event.setCanceled(false);
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onPlayerTicked(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.player == Minecraft.getInstance().player) {
            UnharmedClient.pins(event.player, false);
            UnharmedClient.moved(event.player);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            com.hmbre.verify.Statics.keep();
        }
        Minecraft mc = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START && mc.getConnection() != null) {
            com.hmbre.network.OwnDoor.keep(mc.getConnection().getConnection());
        }
        if (mc.player == null || mc.level == null) return;
        UnharmedClient.tick(mc.player, event.phase == TickEvent.Phase.END);
        com.hmbre.defense.KeptItems.clientTicked(mc.player); // at the start too, should the end be missed
        SwordHold.tick(mc);
        if (event.phase == TickEvent.Phase.END) {
            EndedBodies.tick(mc);
        }
        if (event.phase == TickEvent.Phase.START) {
            // Restore before the level processes the tick, so a packet-driven erase from the
            // previous frame is undone before anything can act on it.
            keepPresent(mc);
            return;
        }
        if (event.phase != TickEvent.Phase.END) return;
        com.hmbre.client.item.TooltipSwitch.sync(mc.player);
        // Agent reliability backstop: try the frame-end composite hook ONE time per session.
        // Repeating the retransform every few seconds causes visible frame stutter, and if the
        // first attempt does not make the hook alive, more attempts do not help either.
        if (!renderBackstopAttempted) {
            renderBackstopAttempted = true;
            if (!com.hmbre.agent.BodyGuard.visualCompositeAlive()) {
                try {
                    retransformClientRenderThroughAgent();
                } catch (Throwable ignored) {
                }
            }
        }
        RenderControllers.sweep();
        keepPresent(mc);
        // OVERRIDE: broad-ray left click erase. This deliberately does not require a vanilla
        // hitbox, so enemies that cannot normally be attacked can still be erased.
        boolean holdingOverride = mc.player.getMainHandItem().getItem() instanceof OverrideSword
                && !com.hmbre.item.RelicLock.isLockedHere(mc.player.getMainHandItem());
        boolean attackDown = mc.options.keyAttack.isDown();
        if (holdingOverride && attackDown && !overrideAttackWasDown) {
            Entity hit = pickOverrideTarget(mc);
            // a Null only yields to the debug space (right click)
            if (hit != null && !(hit instanceof net.minecraft.world.entity.player.Player)
                    && !(hit instanceof com.hmbre.nullboss.InvertedNullEntity)) {
                // presentation first: it snapshots the body before the ghost is dropped
                com.hmbre.override.client.OverrideStrikeFx.start(hit);
                // a killed body leaves by its own death; only a removed one is dropped here at once
                if (!com.hmbre.config.HmbSettings.overrideKill) {
                    eraseClientGhost(mc, hit);
                }
                ModPackets.CHANNEL.sendToServer(new com.hmbre.network.OverrideClickPacket(
                        hit.getUUID(), hit.getClass().getName()));
            }
        }
        overrideAttackWasDown = attackDown;
    }

    /** A removal on this side only does not take a Null away while the server still has its body. */
    private static void keepPresent(Minecraft mc) {
        if (mc.level == null
                || com.hmbre.verify.GenericSparringMob.clientBodies().isEmpty()) {
            return;
        }
        java.util.Iterator<com.hmbre.verify.GenericSparringMob> it =
                com.hmbre.verify.GenericSparringMob.clientBodies().iterator();
        java.util.Set<java.util.UUID> readded = new java.util.HashSet<>();
        while (it.hasNext()) {
            com.hmbre.verify.GenericSparringMob mob = it.next();
            if (mob.level() != mc.level) {
                it.remove();
                continue;
            }
            if (!com.hmbre.verify.GenericSparringMob.isLiveOnServer(mob.getUUID())) {
                it.remove();
                continue;
            }
            if (mob.isRemoved()) {
                Entity.RemovalReason reason = mob.getRemovalReason();
                boolean unloadLike = reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                        || reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                        || reason == Entity.RemovalReason.CHANGED_DIMENSION;
                boolean chunkHere = mc.level.hasChunkAt(net.minecraft.core.BlockPos.containing(
                        mob.getX(), mob.getY(), mob.getZ()));
                if (unloadLike && chunkHere) {
                    mob.forceClientPresent(true);
                } else {
                    it.remove();
                    continue;
                }
            } else {
                mob.forceClientPresent(false);
            }
            Entity cur = mc.level.getEntity(mob.getId());
            if (cur != mob) {
                if (cur instanceof com.hmbre.verify.GenericSparringMob other && other != mob
                        && other.getUUID().equals(mob.getUUID())) {
                    it.remove();
                    continue;
                }
                if (!readded.add(mob.getUUID())) {
                    it.remove(); // one copy is enough: erased ones pile up under a repeated sweep
                    continue;
                }
                mc.level.putNonPlayerEntity(mob.getId(), mob);
            }
        }
    }

    /** OVERRIDE also aims at a Null that is only shown by its stand-in. */
    private static Entity pickOverrideTarget(Minecraft mc) {
        return pickClientTarget(mc, com.hmbre.nullboss.client.NullPresence.standIns());
    }

    private static Entity pickClientTarget(Minecraft mc, List<Entity> more) {
        List<Entity> candidates = new ArrayList<>(more);
        for (Entity e : mc.level.entitiesForRendering()) {
            candidates.add(e);
        }
        try {
            for (Entity e : com.hmbre.util.PrivateTickLists.snapshotAll()) {
                if (e != null && e.level() == mc.level && !candidates.contains(e)) {
                    candidates.add(e);
                }
            }
        } catch (Throwable ignored) {
        }
        Entity hit = TargetPicker.pickFromRay(mc.player, candidates, 512.0);
        if (hit == null) {
            hit = TargetPicker.pickAimedBroad(mc.player, candidates, 512.0);
        }
        if (hit == null) {
            // Ray-independent fallback: a custom-render boss can park its real body away from the
            // visible model, so every geometric pick misses. Prefer the nearest mod-private
            // (likely-boss) entity, then simply the nearest non-player.
            hit = TargetPicker.pickNearest(mc.player, candidates, 512.0,
                    e -> e != null && !(e instanceof net.minecraft.world.entity.player.Player)
                            && com.hmbre.util.ModClasses.isModPrivate(e.getClass()));
        }
        if (hit == null) {
            hit = TargetPicker.pickNearest(mc.player, candidates, 512.0,
                    e -> e != null && !(e instanceof net.minecraft.world.entity.player.Player));
        }
        return hit;
    }

    /**
     * Client-side half of the generic erase. The visible boss is often a CLIENT-ONLY proxy (or a
     * render controller), so erasing the server body alone leaves the model on screen even when
     * the server verdict is STICK-OK. Purge the client structures with the same structural sweep,
     * then strip render controllers whose titan is gone.
     */
    private static void eraseClientGhost(Minecraft mc, Entity target) {
        java.util.List<String> hits = new java.util.ArrayList<>();
        int purged = purgeOneClient(mc, target, hits);
        // A multi-body boss shows several same-class proxies at once; purge the whole visible
        // group, otherwise the untouched clones keep the boss on screen after a STICK-OK.
        try {
            String targetName = target.getClass().getName();
            if (!targetName.startsWith("net.minecraft.world.entity.")
                    && !targetName.startsWith("com.hmbre.")) {
                java.util.List<Entity> siblings = new java.util.ArrayList<>();
                for (Entity e : mc.level.entitiesForRendering()) {
                    if (e != null && e != target
                            && !(e instanceof net.minecraft.world.entity.player.Player)
                            && com.hmbre.util.ModClasses.sameSimpleClass(
                                    e.getClass(), target.getClass())) {
                        siblings.add(e);
                    }
                }
                for (Entity e : siblings) {
                    purged += purgeOneClient(mc, e, hits);
                    try {
                        RenderControllers.track(e);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            RenderControllers.track(target);
        } catch (Throwable ignored) {
        }
        try {
            RenderControllers.stripLingering();
        } catch (Throwable ignored) {
        }
    }

    static int purgeOneClient(Minecraft mc, Entity target, java.util.List<String> hits) {
        try {
            target.removalReason = Entity.RemovalReason.KILLED;
        } catch (Throwable ignored) {
        }
        try {
            target.levelCallback = net.minecraft.world.level.entity.EntityInLevelCallback.NULL;
        } catch (Throwable ignored) {
        }
        try {
            target.isAddedToWorld = false;
        } catch (Throwable ignored) {
        }
        return com.hmbre.util.StructuralSweep.purge(mc.level, target, hits);
    }

    /** Uses the agent-loaded bridge; the mod loader's HmbAgent has no Instrumentation. */
    private static int retransformClientRenderThroughAgent() {
        try {
            Class<?> bridge = Class.forName("com.hmbre.agent.AgentBridge", true,
                    ClassLoader.getSystemClassLoader());
            Object result = bridge.getMethod("retransformClientRender").invoke(null);
            return result instanceof Number n ? n.intValue() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static volatile boolean renderBackstopAttempted;

    private HmbClientTick() {}
}
