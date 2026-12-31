package com.hmbre.defense;

import com.hmbre.item.FirewallItem;
import com.hmbre.item.ItemModes;
import com.hmbre.network.DefenseStatePacket;
import com.hmbre.network.ModPackets;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.network.NetworkDirection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Registry of active state-locks and the per-tick enforcer that re-asserts the lock. */
public final class DefenseManager {

    private static final long STATES_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, DefenseState>>lay(new HashMap<UUID, DefenseState>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, DefenseState>> STATES() {
        return new com.hmbre.agent.Vault.Cell<>(STATES_AT);
    }

    private static void activate(ServerPlayer player, DefenseState.Mode mode, boolean byFirewall) {
        DefenseState s = new DefenseState();
        s.active = true;
        s.mode = mode;
        s.listed = (mode == DefenseState.Mode.ASSISTED);
        s.byFirewall = byFirewall;
        s.inventoryLock = !byFirewall || ItemModes.inventoryLock(player);
        // Normalize the body before snapshotting: a stale death-lock flag would otherwise make
        // getHealth()/getMaxHealth() lie and poison the locked floor.
        sanitize(player);
        s.snapshot(player);
        Attackers.begin(player, s);
        STATES().get().put(player.getUUID(), s);
        VeiledGameMode.set(player, Attackers.any());
        armGuards();
        tell(player);
    }

    // ------------------------------------------------------------------ FIREWALL

    private static boolean wearsFirewall(Player player) {
        ItemStack worn = player.getItemBySlot(EquipmentSlot.CHEST);
        return worn.getItem() instanceof FirewallItem && !com.hmbre.item.RelicLock.isLocked(worn);
    }

    /** True while the worn FIREWALL provides the defense. */
    public static boolean byFirewall(Player player) {
        DefenseState st = get(player);
        return st != null && st.byFirewall;
    }

    /** Wearing the FIREWALL is the generic defense; H or M on top of it take precedence. */
    private static void syncFirewall(ServerPlayer player) {
        KeptItems.look(player);
        DefenseState st = get(player);
        boolean worn = wearsFirewall(player);
        if (st == null) {
            if (worn) {
                activate(player, DefenseState.Mode.GENERIC, true);
            }
        } else if (st.byFirewall && !worn) {
            if (st.inventoryLock) {
                st.restoreInventory(player); // the lock covers the FIREWALL itself
            } else {
                deactivate(player, st);
            }
        }
        FirewallFlight.sync(player, wearsFirewall(player));
    }

    /** The switch on the FIREWALL's tooltip. */
    public static void firewallInventory(ServerPlayer player, boolean lock) {
        DefenseState st = get(player);
        if (st != null && st.byFirewall && st.inventoryLock != lock) {
            st.inventoryLock = lock;
            if (lock) {
                st.snapshotInventory(player);
            }
            armGuards();
        }
    }

    /** The next jump of this player is meant. */
    public static void expectTeleport(ServerPlayer player) {
        DefenseState st = get(player);
        if (st != null && st.byFirewall) {
            st.expectTeleport();
        }
    }

    /** Tells the client which defense it has. */
    public static void tell(ServerPlayer player) {
        DefenseState st = get(player);
        try {
            ModPackets.CHANNEL.sendTo(new DefenseStatePacket(st == null ? null : st.mode),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        } catch (Throwable ignored) {
            // no real connection
        }
    }

    private static void deactivate(ServerPlayer player, DefenseState st) {
        st.active = false;
        VeiledGameMode.set(player, false);
        // Clear any death-lock flag a mod may have left on this body before letting go,
        // otherwise the player would die the instant the guards stop overriding the state.
        sanitize(player);
        player.setInvulnerable(false);
        player.getAbilities().invulnerable = st.invulnerable;
        player.onUpdateAbilities();
        if (player.deathTime > 0 || player.isDeadOrDying() || player.getHealth() < 1.0F) {
            player.dead = false;
            player.deathTime = 0;
            player.hurtTime = 0;
            player.setHealth(Math.max(1.0F, st.lockedHealth));
        }
        // Force the client to receive a clean health value (the client copy may have been
        // isolated from the server's real health while dead-locked).
        player.connection.send(new ClientboundSetHealthPacket(player.getHealth(),
                player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel()));
        STATES().get().remove(player.getUUID());
        armGuards();
        tell(player);
    }

    /** Clears mod-set synced boolean flags (generic; no mod class names) on a player body. */
    public static void sanitize(Player player) {
        try {
            com.hmbre.agent.BodyGuard.sanitize(player);
        } catch (Throwable ignored) {}
    }

    /**
     * Arms the agent-side guards. When the agent is attached, this resolves parent-first to the
     * agent's own copy (the one the injected call sites call); the system property stays as the
     * cross-copy fallback so arming works even without the agent.
     */
    private static void armGuards() {
        boolean body = false;
        boolean inventory = false;
        for (DefenseState st : STATES().get().values()) {
            body |= st.active;
            inventory |= st.active && st.inventoryLock;
        }
        System.setProperty("hmbre.defense.on", String.valueOf(body));
        System.setProperty("hmbre.defense.inventory", String.valueOf(inventory));
        try {
            com.hmbre.agent.BodyGuard.setArmed(body);
        } catch (Throwable ignored) {}
        try {
            com.hmbre.agent.InvGuard.setArmed(inventory);
        } catch (Throwable ignored) {}
    }

    /** The active state for a player, or null when the defense is off. */
    public static DefenseState get(Player player) {
        DefenseState st = STATES().get().get(player.getUUID());
        return (st != null && st.active) ? st : null;
    }

    /** Currently active states (used by the fake-player eraser). */
    public static java.util.Collection<DefenseState> activeStates() {
        return STATES().get().values();
    }

    public static boolean isActive(Player player) {
        return get(player) != null;
    }

    public static void clear(Player player) {
        STATES().get().remove(player.getUUID());
        armGuards();
    }

    /**
     * Carries an active lock over to the respawned body (same UUID). The clone is a fresh entity,
     * so the snapshot (health floor / item snapshot / attribute floors) must be re-taken against
     * the new instance - but the MODE and the "defense is on" fact persist, otherwise a single
     * forced respawn permanently disables the defense.
     */
    public static void onClone(Player original, Player replacement) {
        if (!(replacement instanceof ServerPlayer fresh)) {
            return;
        }
        DefenseState st = STATES().get().get(original.getUUID());
        if (st == null || !st.active) {
            return;
        }
        DefenseState.Mode mode = st.mode;
        // Re-arm on the new body: rebuild the snapshot from its actual state.
        STATES().get().remove(original.getUUID());
        DefenseState next = new DefenseState();
        next.active = true;
        next.mode = mode;
        next.listed = (mode == DefenseState.Mode.ASSISTED);
        next.byFirewall = st.byFirewall;
        next.inventoryLock = st.inventoryLock;
        try {
            sanitize(fresh);
            if (original.isDeadOrDying() || original.isRemoved()) {
                // forced through against the defence: nothing is lost by it
                fresh.getInventory().replaceWith(original.getInventory());
                fresh.experienceLevel = original.experienceLevel;
                fresh.totalExperience = original.totalExperience;
                fresh.experienceProgress = original.experienceProgress;
            }
            next.snapshot(fresh);
            next.lockedHealth = Math.max(next.lockedHealth, st.lockedHealth);
            Attackers.begin(fresh, next);
            STATES().get().put(fresh.getUUID(), next);
            armGuards();
        } catch (Throwable t) {
            armGuards();
            return;
        }
    }

    /** Re-asserts every invariant of the lock for one player. */
    public static void enforce(ServerPlayer player, boolean restoreInventory) {
        DefenseState st = get(player);
        if (st == null) {
            return;
        }

        st.followGameMode(player);

        // 1. Absolute invulnerability: blocks the whole hurt pipeline at its root.
        if (!player.isInvulnerable()) {
            player.setInvulnerable(true);
            if (st.sealed) {
                FirewallReport.interference(player, "Entity.setInvulnerable()");
            }
        }
        st.sealed = true;
        if (st.listed) {
            com.hmbre.util.ProtectedIds.add(player.getUUID());
        }
        var ab = player.getAbilities();
        if (st.mayfly && !ab.mayfly) {
            ab.mayfly = true;
            player.onUpdateAbilities();
        }

        // 2. Attribute/ability floor: undo direct attribute destruction (max health, speed,
        //    attack, knockback resistance, armor) before touching health, since health is
        //    clamped to the (possibly destroyed) max health.
        if (st.restoreAttributes(player)) {
            FirewallReport.interference(player, "AttributeInstance.setBaseValue()");
        }
        if (st.restoreMaxHealth(player)) {
            FirewallReport.interference(player, "AttributeInstance.addModifier()");
        }

        // 3. Health floor: undo any direct setHealth(0)/kill attempt and any death state.
        keepAlive(player, st);
        player.hurtTime = 0;

        // 4. Strip harmful effects that bypassed the Applicable event.
        List<MobEffect> harmful = null;
        for (MobEffectInstance inst : player.getActiveEffects()) {
            if (DefenseState.isHarmful(inst)) {
                if (harmful == null) {
                    harmful = new ArrayList<>();
                }
                harmful.add(inst.getEffect());
            }
        }
        if (harmful != null) {
            for (MobEffect e : harmful) {
                player.removeEffect(e);
                FirewallReport.effect(player, e);
            }
        }

        // 5. Inventory lock (fallback; the agent guard handles non-interference in real time).
        if (restoreInventory && st.inventoryLock) {
            st.restoreInventory(player);
        }

        // 6. Anti-launch: impossible single-tick displacement -> snap back.
        //    (No blanket speed clamp: the agent-side guards already refuse mod-frame impulses,
        //     and a static clamp crippled normal fast movement like elytra.)
        if (st.positionHijacked(player)) {
            st.snapBack(player);
            FirewallReport.interference(player, "Entity.setPos()");
        }

        if (player.getY() < player.level().getMinBuildHeight() - 16) {
            outOfTheVoid(player, st);
        }

        // 7. Extinguish fire.
        if (player.isOnFire()) {
            player.clearFire();
        }
    }

    /**
     * A protected player who is still connected belongs to a level. Whoever was discarded from it is
     * neither ticked nor sent anything any more: alive, but alone. Leaving and changing the
     * dimension are over by the time this looks, and have reasons of their own.
     */
    private static int putBackTold = Integer.MIN_VALUE / 2;

    private static void keepInWorld(ServerPlayer player) {
        if (!player.connection.connection.isConnected() || player.hasDisconnected()) {
            return;
        }
        if (player.tickCount % 20 == 0) {
            player.resetSentInfo(); // what a mod did to the health on the client only
        }
        net.minecraft.server.level.ServerLevel level = player.serverLevel();
        net.minecraft.world.entity.Entity.RemovalReason reason = player.getRemovalReason();
        if (reason != null && !reason.shouldDestroy() || reason == null && level.players().contains(player)
                && level.getEntity(player.getUUID()) == player && level.getEntity(player.getId()) == player) {
            return;
        }
        HostileLists.struck(player, true);
        FirewallReport.interference(player, reason == null ? "EntityLookup.remove()"
                : reason == net.minecraft.world.entity.Entity.RemovalReason.DISCARDED ? "Entity.discard()" : "Entity.remove()");
        try {
            player.removalReason = null;
            player.reviveCaps();
            // some take it out of one record and leave it in another: out of all, then in again
            level.players().remove(player);
            level.entityManager.visibleEntityStorage.remove(player);
            level.entityManager.knownUuids.remove(player.getUUID());
            level.entityTickList.remove(player);
            try {
                level.getChunkSource().removeEntity(player);
            } catch (RuntimeException gone) {
                // its section was not known there any more: the rest of it went before
            }
            var section = level.entityManager.sectionStorage.getSection(
                    net.minecraft.core.SectionPos.asLong(player.blockPosition()));
            if (section != null) {
                section.remove(player);
            }
            level.addRespawnedPlayer(player);
            if (!level.players().contains(player)) {
                level.entityManager.addNewEntityWithoutEvent(player); // somebody objected to the arrival
            }
            player.connection.resetPosition();
            player.onUpdateAbilities();
            player.resetSentInfo();
            if (player.server.getTickCount() - putBackTold > 100) {
                putBackTold = player.server.getTickCount();
            }
        } catch (Throwable t) {
        }
    }

    /** Health and any death state; also what is only counted in when somebody asks for it. */
    private static void keepAlive(ServerPlayer player, DefenseState st) {
        float health = player.getHealth();
        if (!(health >= st.lockedHealth)) {
            player.setHealth(st.lockedHealth);
            st.hidden.uncover(player, Math.min(st.lockedHealth, player.getMaxHealth()));
            if (!(health >= player.getMaxHealth())) { // a lower maximum alone is nobody's doing
                FirewallReport.interference(player, "LivingEntity.setHealth()");
            }
        }
        if (player.deathTime > 0) {
            player.deathTime = 0;
        }
        if (player.isDeadOrDying()) {
            player.setHealth(st.lockedHealth);
            player.dead = false;
            player.deathTime = 0;
            FirewallReport.interference(player, "LivingEntity.die()");
        }
    }

    /** What came at them outside of the world's tick must not be seen by it, nor told the clients. */
    public static void worldTicks(net.minecraft.server.MinecraftServer server) {
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            DefenseState st = get(player);
            if (st != null) {
                FirewallFlight.begin(player);
                keepAlive(player, st);
                // a trident takes its thrower along; else nobody gets as fast between two ticks by themselves
                if (st.rest != null && !player.isAutoSpinAttack() && launched(st.rest, player.getDeltaMovement())) {
                    takeBack(player, st.rest);
                }
                st.pace = player.getDeltaMovement();
            }
        }
    }

    /**
     * Flung away while the world ticked: nothing a player does to themselves, that comes with their own
     * packets between two ticks.
     */
    private static void notFlung(ServerPlayer player, DefenseState st) {
        if (st.pace != null && flung(st.pace, player.getDeltaMovement())) {
            takeBack(player, st.pace);
        }
    }

    private static void takeBack(ServerPlayer player, net.minecraft.world.phys.Vec3 before) {
        if (launched(before, player.getDeltaMovement())) {
            FirewallReport.interference(player, "Entity.setDeltaMovement()",
                    FirewallReport.unit(before.subtract(player.getDeltaMovement())));
        }
        player.setDeltaMovement(before);
        player.hurtMarked = false;
        // whoever did it may have told the client at once
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(player));
    }

    /** Last moment before this level tells the clients; a mod may have come in since the tick began. */
    static void levelTicks(net.minecraft.world.level.Level level) {
        if (STATES().get().isEmpty() || level.getServer() == null) {
            return;
        }
        for (ServerPlayer player : new ArrayList<>(level.getServer().getPlayerList().getPlayers())) {
            DefenseState st = player.level() == level ? get(player) : null;
            if (st != null) {
                keepAlive(player, st);
                notFlung(player, st);
            }
        }
    }

    /** The ground was blown away under them: nobody comes back from there alone. The nearest place to stand. */
    private static void outOfTheVoid(ServerPlayer player, DefenseState st) {
        net.minecraft.server.level.ServerLevel level = player.serverLevel();
        net.minecraft.core.BlockPos at = player.blockPosition();
        for (int r = 0; r <= 48; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz += Math.abs(dx) == r || r == 0 ? 1 : 2 * r) {
                    int x = at.getX() + dx;
                    int z = at.getZ() + dz;
                    if (!level.hasChunk(x >> 4, z >> 4)) {
                        continue;
                    }
                    int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                    if (y > level.getMinBuildHeight()) {
                        st.expectTeleport();
                        player.setDeltaMovement(0, 0, 0);
                        player.fallDistance = 0;
                        player.teleportTo(x + 0.5D, y, z + 0.5D);
                        return;
                    }
                }
            }
        }
    }

    /** No ordinary blow is as hard. */
    public static boolean flung(net.minecraft.world.phys.Vec3 before, net.minecraft.world.phys.Vec3 now) {
        return !(now.distanceToSqr(before) <= 1.0D);
    }

    /** Of what {@link #flung} takes back, only this is worth telling: friction and landing are no attack. */
    public static boolean launched(net.minecraft.world.phys.Vec3 before, net.minecraft.world.phys.Vec3 now) {
        double x = beyond(before.x, now.x);
        double y = beyond(before.y, now.y);
        double z = beyond(before.z, now.z);
        return !(x * x + y * y + z * z <= 1.0D);
    }

    /** Slowing down, by friction or on landing, is no push: only what goes past standing still or gets faster is. */
    private static double beyond(double before, double now) {
        return now - (now < 0 ? Math.max(now, Math.min(before, 0)) : now > 0 ? Math.min(now, Math.max(before, 0)) : now);
    }

    /** Re-asserts the lock for all protected players (runs after entities have ticked). */
    public static void enforceAll(net.minecraft.server.MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            syncFirewall(player); // a mod may keep the player's own tick from happening
            if (get(player) != null) {
                keepInWorld(player);
            }
        }
        HostileLists.tick(server); // first off the lists, or the health is wrong again at once
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            enforce(player, false);
            DefenseState st = get(player);
            if (st != null) {
                FirewallFlight.end(player);
                notFlung(player, st);
                st.pace = null;
                st.rest = player.getDeltaMovement();
                st.dying = false;
            }
        }
        if (!STATES().get().isEmpty()) {
            Attackers.tick(server);
            for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
                FirewallReport.send(player);
            }
        }
    }

    /** Around everything other mods do at the end of the player's tick, or of the level's. */
    static void pins(ServerPlayer player, boolean level, boolean begin) {
        DefenseState st = get(player);
        if (st == null) {
            return;
        }
        Pins pins = level ? st.levelPins : st.ownPins;
        if (begin) {
            pins.begin(player);
        } else if (pins.end(player)) {
            FirewallReport.interference(player, "Entity.setPos()");
        }
    }

    static void levelPins(net.minecraft.world.level.Level level, boolean begin) {
        if (!STATES().get().isEmpty() && level instanceof net.minecraft.server.level.ServerLevel here) {
            for (ServerPlayer player : new ArrayList<>(here.players())) {
                pins(player, true, begin);
            }
        }
    }

    /** Called from the player-tick subscriber. */
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (!(event.player instanceof ServerPlayer player)) {
            return;
        }
        if (event.phase == TickEvent.Phase.START) {
            syncFirewall(player);
            enforce(player, false);
        } else {
            enforce(player, true);
        }
    }

    private DefenseManager() {}
}
