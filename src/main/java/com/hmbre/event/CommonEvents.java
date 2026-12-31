package com.hmbre.event;

import com.hmbre.HmbRe;
import com.hmbre.kill.DeathEnforcer;
import com.hmbre.kill.DeathRegistry;
import com.hmbre.kill.KillEngine;
import com.hmbre.level.SpawnBlocklist;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.ServerLifecycleHooks;


/** Server/common side enforcement points. */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class CommonEvents {

    /**
     * Two denials in one hook:
     *  A. SpawnBlocklist         → erased types cannot re-enter the level
     *  B. DeathRegistry          → "dead" entities cannot revive by re-joining
     *     (covers boss mods that respawn via chunk reload / summon logic)
     */
    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        Entity e = event.getEntity();
        // Vanilla players (ServerPlayer / LocalPlayer) are untouchable. Anything else that
        // presents itself as a Player (a fake player entity: a Player subclass
        // from their private loader, used as a killer with the real player's name) joins -> cancel.
        if (e instanceof Player && !(e instanceof net.minecraft.server.level.ServerPlayer)
                && !(e instanceof net.minecraft.client.player.LocalPlayer)) {
            event.setCanceled(true);
            return;
        }
        if (e instanceof Player) {
            // v9 §2.1: register the protected player(s) and the game classloader so the Guarded*
            // collections treat vanilla frames as trusted and this player as protected.
            try {
                com.hmbre.agent.guard.Trust.setGameLoader(e.getClass().getClassLoader());
                com.hmbre.agent.guard.Prot.registerPlayer(e.getUUID());
            } catch (Throwable ignored) {
            }
            return; // real players are never touched here
        }
        if (event.getLevel().isClientSide()) {
            // Prevent ghost copies on the client as well.
            if (SpawnBlocklist.isBlocked(e) || DeathRegistry.contains(e) || KillEngine.isErasedType(e)) {
                event.setCanceled(true);
            }
            return;
        }

        if (SpawnBlocklist.isBlocked(e) || DeathRegistry.contains(e)
                || KillEngine.isErasedType(e)) {
            event.setCanceled(true);
            return;
        }
    }

    /**
     * OVERRIDE right-click on an entity. Vanilla runs the target's own {@code interact} before the
     * item is used, so a talkative or rideable target would consume the click. The interaction is
     * passed over on both sides; the click then goes to the item, as it does in the air.
     */
    @SubscribeEvent
    public static void onEntityInteract(
            net.minecraftforge.event.entity.player.PlayerInteractEvent.EntityInteract event) {
        if (event.getItemStack().getItem() instanceof com.hmbre.item.OverrideSword) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onEntityInteractAt(
            net.minecraftforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific event) {
        if (event.getItemStack().getItem() instanceof com.hmbre.item.OverrideSword) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (!(event.level instanceof ServerLevel lvl)) return;
        if (event.phase == TickEvent.Phase.START) {
            com.hmbre.verify.Statics.keep();
            // Un-poison our dummies before vanilla walks the entity tick list: a body whose
            // removalReason was written directly by a killer would otherwise be skipped for the
            // tick and mistaken for a deleted dummy (kill/revive churn).
            com.hmbre.verify.GenericSparringMob.pretick(lvl);
            com.hmbre.verify.GenericSparringMob.sweepPassive(lvl);
            return;
        }
        if (event.phase != TickEvent.Phase.END) return;
        // Enforce every tick: a respawn loop re-adds instances faster than a 10-tick scan.
        DeathEnforcer.enforce(lvl);
        // Structural-removal watchdog: some mods deregister an entity from PESM/ChunkMap directly
        // (bypassing all overridable removal methods). Re-add our dummies so their H still holds.
        // Managed movement now runs in the ServerLevel.tickEntities TAIL hook (before tracking),
        // so it is not repeated here.
        // Managed movement (Movement subsystem) MUST advance the canonical ledger every tick. This
        // runs on the guaranteed LevelTick END path. Presentation reads the same ledger (single JVM)
        // so the visible dummy follows it without relying on network packets.
        com.hmbre.nullboss.NullWatch.fromLedger(lvl);
        com.hmbre.verify.GenericSparringMob.tickOwn(lvl);
        com.hmbre.nullboss.InvertedNullEntity.sweepBars();
        com.hmbre.verify.GenericSparringMob.tickLedgerMovement(lvl);
        com.hmbre.verify.GenericSparringMob.reassert(lvl);
        if (++sinceAgentCheck >= 200) {
            sinceAgentCheck = 0;
            lookForInstrumentation();
        }
    }

    private static int sinceAgentCheck;

    /**
     * No -javaagent and no launch plugin: takes whatever Instrumentation this JVM already holds and
     * registers HMB's own transformer on it. By shape, never by a mod or class name. Repeated until it
     * succeeds, because someone else may attach late.
     */
    private static void lookForInstrumentation() {
        if (System.getProperty("hmbre.agent") != null) {
            return;
        }
        try {
            java.lang.instrument.Instrumentation grabbed = com.hmbre.agent.InstrumentationGrabber.grab();
            if (grabbed != null) {
                com.hmbre.agent.HmbAgent.attachGrabbed(grabbed);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Last word of the server tick (LOWEST priority, END): re-assert the dummies' sane position and
     * forced movement AFTER every other server-tick handler, so a boss that writes a poisoned
     * position outside the level tick cannot leave the body teleported.
     */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onServerTickLast(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        com.hmbre.verify.GenericSparringMob.reassertPositions(
                ServerLifecycleHooks.getCurrentServer());
        com.hmbre.verify.GenericEraseJob.tick(ServerLifecycleHooks.getCurrentServer());
        com.hmbre.verify.CoreEraser.tick(event.getServer());
        com.hmbre.verify.DeepErase.tick(ServerLifecycleHooks.getCurrentServer());
        com.hmbre.verify.KillErase.tick();
        com.hmbre.nullboss.NullWrath.tick();
        com.hmbre.verify.BodilessBosses.tick();
    }

    /** A mod is asked for something: the sword is to know of it before there is anything to be struck. */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onCommand(net.minecraftforge.event.CommandEvent event) {
        var parsed = event.getParseResults().getContext();
        for (var c = parsed; c != null; c = c.getChild()) {
            if (c.getCommand() != null) {
                com.hmbre.verify.Seams.called(parsed.getSource().getServer(), c.getCommand().getClass());
            }
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onItemUsed(net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickItem event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer by) {
            com.hmbre.verify.Seams.called(by.server, event.getItemStack().getItem().getClass());
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onItemUsedOnBlock(net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer by) {
            com.hmbre.verify.Seams.called(by.server, event.getItemStack().getItem().getClass());
        }
    }

    /** The server's own tick list does not go through the event bus. */
    @SubscribeEvent
    public static void onServerStarted(net.minecraftforge.event.server.ServerStartedEvent event) {
        com.hmbre.agent.AutoAttacher.attachLast();
        event.getServer().addTickable(com.hmbre.guise.Guise.plain(Runnable.class, EventAnchor::verify));
        com.hmbre.nullboss.NullWatch.start(event.getServer());
        com.hmbre.verify.Seams.onServerStarted(event.getServer());
    }

    /** Last word: a body the ledger brings back may not be turned away by another handler. */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST, receiveCanceled = true)
    public static void onRevivalJoin(EntityJoinLevelEvent event) {
        if (event.isCanceled() && !event.getLevel().isClientSide()
                && event.getEntity() instanceof com.hmbre.verify.GenericSparringMob mob && mob.isLedgerRevival()
                && !SpawnBlocklist.isBlocked(mob) && !DeathRegistry.contains(mob)
                && !KillEngine.isErasedType(mob)) {
            event.setCanceled(false);
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onServerStopping(net.minecraftforge.event.server.ServerStoppingEvent event) {
        com.hmbre.verify.Seams.onServerStopping();
        com.hmbre.verify.GenericSparringMob.bringIn(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        com.hmbre.nullboss.NullWatch.stop();
        com.hmbre.verify.GenericSparringMob.onServerStopped();
        com.hmbre.verify.DeepErase.onServerStopped();
        com.hmbre.verify.CoreEraser.onServerStopped();
        com.hmbre.verify.KillErase.clear();
        com.hmbre.nullboss.NullWrath.clear();
        com.hmbre.nullboss.NullFoes.clear();
        com.hmbre.nullboss.NullSummon.clear();
        com.hmbre.verify.BodilessBosses.onServerStopped();
    }

    private CommonEvents() {}
}