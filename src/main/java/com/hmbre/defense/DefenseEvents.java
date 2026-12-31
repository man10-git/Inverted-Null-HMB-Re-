package com.hmbre.defense;

import com.hmbre.HmbRe;
import com.hmbre.event.EventAnchor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityTeleportEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.LivingKnockBackEvent;
import net.minecraftforge.event.entity.living.MobEffectEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Server-side neutralization of every harmful player interaction while the defense is active.
 * Event cancellation is the first line; {@link DefenseManager#onPlayerTick} re-asserts the lock
 * for attacks that bypass the event bus.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class DefenseEvents {

    private static ServerPlayer protectedPlayer(LivingEntity e) {
        return (e instanceof ServerPlayer sp && DefenseManager.isActive(sp)) ? sp : null;
    }

    /** Seen here only when the blow did not come through {@code ServerPlayer.hurt}. */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onAttack(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
        ServerPlayer sp = protectedPlayer(event.getEntity());
        if (sp != null) {
            FirewallReport.event(sp, event.getSource(), event.getAmount());
        }
    }

    /** Time that stands still for everybody does not for them. */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLiving(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent event) {
        if (event.isCanceled() && protectedPlayer(event.getEntity()) != null) {
            event.setCanceled(false);
        }
    }

    /** Instant-kill / damage: cancelled outright. */
    @SubscribeEvent
    public static void onHurt(LivingHurtEvent event) {
        if (protectedPlayer(event.getEntity()) != null) {
            event.setAmount(0f);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onDamage(LivingDamageEvent event) {
        if (protectedPlayer(event.getEntity()) != null) {
            event.setAmount(0f);
            event.setCanceled(true);
        }
    }

    /** Death: cancelled and health re-asserted, so no death screen appears. */
    @SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        ServerPlayer sp = protectedPlayer(event.getEntity());
        if (sp != null) {
            event.setCanceled(true);
            DefenseState st = DefenseManager.get(sp);
            if (st != null) {
                sp.setHealth(st.lockedHealth);
                st.dying = true; // the cancelling may be cancelled in its turn
                HostileLists.struck(sp, false);
                FirewallReport.interference(sp, "LivingEntity.die()");
            }
        }
    }

    /** Notch/Herobrine launch: knockback vector cancelled. */
    @SubscribeEvent
    public static void onKnockback(LivingKnockBackEvent event) {
        ServerPlayer sp = protectedPlayer(event.getEntity());
        if (sp != null) {
            event.setCanceled(true);
            net.minecraft.world.phys.Vec3 from = FirewallReport.unit(
                    new net.minecraft.world.phys.Vec3(event.getRatioX(), 0, event.getRatioZ()));
            if (event.getStrength() > 2.0F) {
                FirewallReport.interference(sp, "LivingEntity.knockback()", from);
            } else {
                FirewallReport.minor(sp, "LivingEntity.knockback()", from);
            }
        }
    }

    /**
     * Flight-disabling (and any other harmful/mod) effect: refused at the applicability check,
     * the earliest point, before the effect is ever stored on the player.
     */
    @SubscribeEvent
    public static void onEffectApplicable(MobEffectEvent.Applicable event) {
        ServerPlayer sp = protectedPlayer(event.getEntity());
        if (sp == null) {
            return;
        }
        MobEffectInstance inst = event.getEffectInstance();
        if (DefenseState.isHarmful(inst)) {
            event.setResult(Event.Result.DENY);
            FirewallReport.effect(sp, inst.getEffect());
        }
    }

    /** Gorilla: forced item drops blocked. */
    @SubscribeEvent
    public static void onDrops(LivingDropsEvent event) {
        if (protectedPlayer(event.getEntity()) != null) {
            event.getDrops().clear();
            event.setCanceled(true);
        }
    }

    /** Player item toss (Q) blocked so the inventory lock is not defeated by manual loss. */
    @SubscribeEvent
    public static void onToss(ItemTossEvent event) {
        ServerPlayer sp = protectedPlayer(event.getPlayer());
        if (sp != null && DefenseManager.get(sp).inventoryLock) {
            event.setCanceled(true);
        } else if (event.getPlayer() instanceof ServerPlayer thrower) {
            KeptItems.thrown(thrower, event.getEntity().getItem());
        }
    }

    /**
     * A spectator is out of the game without being dead. Nobody but the player, or somebody with a
     * command, does that to one who is protected.
     */
    private static void onGameMode(PlayerEvent.PlayerChangeGameModeEvent event) {
        ServerPlayer player = protectedPlayer(event.getEntity());
        if (player != null && event.getNewGameMode() == net.minecraft.world.level.GameType.SPECTATOR
                && KeptItems.pushedByAMod()) {
            event.setCanceled(true);
            FirewallReport.interference(player, "ServerPlayer.setGameMode()");
        }
    }

    /** Without an annotation: some mods empty the annotated tick handlers of other mods. */
    public static void install() {
        FirewallReport.install();
        EventAnchor.anchor(PlayerEvent.PlayerChangeGameModeEvent.class, EventPriority.HIGHEST, DefenseEvents::onGameMode);
        EventAnchor.anchor(TickEvent.PlayerTickEvent.class, EventPriority.NORMAL, DefenseManager::onPlayerTick);
        for (boolean first : new boolean[] {true, false}) {
            EventPriority when = first ? EventPriority.HIGHEST : EventPriority.LOWEST;
            EventAnchor.anchor(TickEvent.PlayerTickEvent.class, when, event -> {
                if (event.phase == TickEvent.Phase.END && event.player instanceof ServerPlayer player) {
                    DefenseManager.pins(player, false, first);
                }
            });
            EventAnchor.anchor(TickEvent.LevelTickEvent.class, when, event -> {
                if (event.phase == TickEvent.Phase.END) {
                    DefenseManager.levelPins(event.level, first);
                }
            });
        }
        EventAnchor.anchor(TickEvent.LevelTickEvent.class, EventPriority.HIGHEST, event -> {
            if (event.phase == TickEvent.Phase.START && !event.level.isClientSide()) {
                DefenseManager.levelTicks(event.level);
            }
        });
        EventAnchor.anchor(TickEvent.ServerTickEvent.class, EventPriority.HIGHEST, event -> {
            if (event.phase == TickEvent.Phase.START) {
                for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
                    com.hmbre.network.OwnDoor.keep(player.connection.connection);
                }
                KeptItems.begin(event.getServer());
                DefenseManager.worldTicks(event.getServer());
            }
        });
        EventAnchor.anchor(TickEvent.ServerTickEvent.class, EventPriority.LOWEST, event -> {
            if (event.phase == TickEvent.Phase.END) {
                KeptItems.end(event.getServer());
            }
        });
    }

    /** Commands, pearls and the like: an announced jump is not a hijack. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTeleport(EntityTeleportEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            DefenseManager.expectTeleport(sp);
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer joined) {
            com.hmbre.verify.Seams.greet(joined);
        }
        if (event.getEntity() instanceof ServerPlayer sp) {
            DefenseManager.tell(sp); // the client may still show the state of the last world
        }
    }

    /**
     * Runs after every entity (including the boss) has ticked, so a same-tick lethal hit is
     * undone before the death is acknowledged.
     */
    /** A mod's own command, given by the player it may not see: it is to be answered all the same. */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onCommand(net.minecraftforge.event.CommandEvent event) {
        VeiledGameMode.command(event.getParseResults().getContext().getSource().getEntity()
                instanceof ServerPlayer player ? player : null);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        VeiledGameMode.command(null);
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        DefenseManager.enforceAll(net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer());
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (DefenseManager.isActive(event.getEntity())) {
            event.getEntity().setInvulnerable(false); // would be saved with the player
        }
        DefenseManager.clear(event.getEntity());
        FirewallReport.forget(event.getEntity().getUUID());
        FirewallFlight.forget(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        // A respawn must NOT silently drop the lock: the new body replaces the old one with the
        // same UUID, so carrying the mode over is what keeps H/M effective across a death that
        // another mod forced. Regression: clearing here made the defense (especially the generic
        // M mode) look weak, because one forced respawn turned it off forever.
        DefenseManager.onClone(event.getOriginal(), event.getEntity());
    }

    private DefenseEvents() {}
}
