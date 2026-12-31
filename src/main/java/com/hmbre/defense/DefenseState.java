package com.hmbre.defense;

import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-side per-player "state lock" for the ultimate defense.
 *
 * <p>Semantics chosen by the design: <b>reject harmful changes only</b>. Health never drops
 * below the locked value, harmful/custom effects are refused, drops are cancelled, and any item
 * present at activation is restored if it is lost, replaced or reduced. Beneficial changes
 * (pickups, healing above the lock, XP) are left untouched.
 */
public final class DefenseState {

    public boolean active;

    /** Which key armed this lock. */
    public enum Mode { ASSISTED, GENERIC }

    /** H = ASSISTED (also entered in HMB's list of protected ids), M = GENERIC. */
    public Mode mode = Mode.ASSISTED;

    /**
     * When true, the player is entered in HMB's own list of protected ids every tick.
     */
    public boolean listed = true;

    /** Provided by the worn FIREWALL, not by a key: it ends when the FIREWALL is taken off. */
    public boolean byFirewall;

    /** Lost, swapped or reduced items are put back, and nothing can be tossed. */
    public boolean inventoryLock = true;
    /** Another mod is forcing a death right now: nothing may leave the inventory. */
    public boolean dying;
    /** {@link DefenseManager#enforce} has made the player invulnerable: whoever undoes it interferes. */
    boolean sealed;

    /** Health floor captured at activation (full health at that moment). */
    public float lockedHealth = 20f;

    /** The newest entry of the combat record that has been looked at. */
    net.minecraft.world.damagesource.CombatEntry lastBlow;

    public boolean mayfly;
    public boolean invulnerable;

    /** Attribute floors: a mod lowering these below the snapshot is undone ("harmful only"). */
    private static final Attribute[] LOCKED_ATTRIBUTES = {
            Attributes.MAX_HEALTH,
            Attributes.MOVEMENT_SPEED,
            Attributes.ATTACK_DAMAGE,
            Attributes.ATTACK_SPEED,
            Attributes.KNOCKBACK_RESISTANCE,
            Attributes.ARMOR,
            Attributes.ARMOR_TOUGHNESS,
    };

    private final Map<Attribute, Double> lockedAttributeBase = new HashMap<>();
    private float lockedWalkSpeed;
    private float lockedFlySpeed;

    private final List<ItemStack> snapshot = new ArrayList<>();

    /** Display name of the protected player, captured at activation. */
    public String lockedName = "";

    /**
     * Snapback anchor: the last observed position that was NOT hijacked. Teleporting here is
     * always safe, even when a hijack repeats for several ticks in a row.
     */
    private double saneX;
    private double saneY;
    private double saneZ;
    /** Measurement anchor: always advances so the delta is measured per tick. */
    private double measX;
    private double measY;
    private double measZ;
    private boolean haveLastPos;

    /** More than this distance in one tick (32 blocks) is a hijack push, never normal play. */
    private static final double HIJACK_DISTANCE_SQR = 1024.0;

    /** Ticks the snap-back logic stays quiet after a snap so pushes cannot freeze the player. */
    private int snapCooldown;

    /** Captures the protected state at the moment the defense is switched on. */
    final HiddenHealth hidden = new HiddenHealth();
    /** One for the player's own tick, one for the level's. */
    final Pins ownPins = new Pins();
    final Pins levelPins = new Pins();
    /** How it moved when the world began to tick. */
    net.minecraft.world.phys.Vec3 pace;
    /** The speed the last tick ended with. */
    net.minecraft.world.phys.Vec3 rest;

    public void snapshot(Player player) {
        hidden.remember(player);
        lockedHealth = player.getMaxHealth();
        lockedName = player.getName().getString();
        mayfly = player.getAbilities().mayfly;
        invulnerable = player.getAbilities().invulnerable;
        lockedWalkSpeed = player.getAbilities().getWalkingSpeed();
        lockedFlySpeed = player.getAbilities().getFlyingSpeed();
        lockedAttributeBase.clear();
        for (Attribute a : LOCKED_ATTRIBUTES) {
            AttributeInstance inst = player.getAttribute(a);
            if (inst != null) {
                lockedAttributeBase.put(a, inst.getBaseValue());
            }
        }
        knownHealthModifiers.clear();
        AttributeInstance health = player.getAttribute(Attributes.MAX_HEALTH);
        if (health != null) {
            health.getModifiers().forEach(m -> knownHealthModifiers.add(m.getId()));
        }
        snapshotInventory(player);
        gameType = gameType(player);
        dimension = player.level().dimension();
        if (sanePosition(player.getX(), player.getY(), player.getZ())) {
            measX = saneX = player.getX();
            measY = saneY = player.getY();
            measZ = saneZ = player.getZ();
            haveLastPos = true;
        }
    }

    public void snapshotInventory(Player player) {
        snapshot.clear();
        addAll(player.getInventory().items);
        addAll(player.getInventory().armor);
        addAll(player.getInventory().offhand);
    }

    private GameType gameType;
    private ResourceKey<Level> dimension;
    /** Ticks in which a jump is taken as meant. */
    private int teleportTicks;

    private static GameType gameType(Player player) {
        return player instanceof ServerPlayer sp && sp.gameMode != null ? sp.gameMode.getGameModeForPlayer() : null;
    }

    /** The FIREWALL is worn for long: the abilities of a new game mode replace the remembered ones. */
    public void followGameMode(ServerPlayer player) {
        GameType now = gameType(player);
        if (byFirewall && now != gameType) {
            gameType = now;
            mayfly = player.getAbilities().mayfly;
            invulnerable = player.getAbilities().invulnerable;
        }
    }

    public void expectTeleport() {
        teleportTicks = 3;
    }

    /** Those that were there before, and may have a reason nobody here knows. */
    private final java.util.Set<java.util.UUID> knownHealthModifiers = new java.util.HashSet<>();

    /** Takes off what lowers the maximum health, unless it comes with something worn or an effect. */
    public boolean restoreMaxHealth(Player player) {
        AttributeInstance health = player.getAttribute(Attributes.MAX_HEALTH);
        List<AttributeModifier> lowering = new ArrayList<>();
        if (health != null) {
            for (AttributeModifier m : health.getModifiers()) {
                if (!(m.getAmount() >= 0.0D) && !knownHealthModifiers.contains(m.getId())) {
                    lowering.add(m);
                }
            }
        }
        if (lowering.isEmpty()) {
            return false;
        }
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            for (AttributeModifier own : player.getItemBySlot(slot).getAttributeModifiers(slot).get(Attributes.MAX_HEALTH)) {
                lowering.removeIf(m -> m.getId().equals(own.getId()));
            }
        }
        for (MobEffectInstance effect : player.getActiveEffects()) {
            AttributeModifier own = effect.getEffect().getAttributeModifiers().get(Attributes.MAX_HEALTH);
            lowering.removeIf(m -> own != null && m.getId().equals(own.getId()));
        }
        lowering.forEach(m -> health.removeModifier(m.getId()));
        return !lowering.isEmpty();
    }

    /**
     * Undoes direct attribute/ability destruction (max health to 0, speed to 0, knockback
     * resistance removed, ...). Only drops below the snapshot are harmful; buffs above stay.
     */
    public boolean restoreAttributes(Player player) {
        boolean lowered = false;
        for (Map.Entry<Attribute, Double> e : lockedAttributeBase.entrySet()) {
            AttributeInstance inst = player.getAttribute(e.getKey());
            if (inst != null && inst.getBaseValue() < e.getValue()) {
                inst.setBaseValue(e.getValue());
                lowered = true;
            }
        }
        var ab = player.getAbilities();
        if (lockedWalkSpeed > 0 && ab.getWalkingSpeed() < lockedWalkSpeed) {
            ab.setWalkingSpeed(lockedWalkSpeed);
            player.onUpdateAbilities();
        }
        if (lockedFlySpeed > 0 && ab.getFlyingSpeed() < lockedFlySpeed) {
            ab.setFlyingSpeed(lockedFlySpeed);
            player.onUpdateAbilities();
        }
        return lowered;
    }

    private void addAll(List<ItemStack> src) {
        for (ItemStack s : src) {
            snapshot.add(s.copy());
        }
    }

    /**
     * Restores every protected item that has gone missing, been swapped for a different item, or
     * had its count reduced. Extra/new items are preserved (beneficial) and slots the player left
     * empty are not refilled with anything new.
     */
    public void restoreInventory(Player player) {
        int i = 0;
        i = restoreSlots(player, player.getInventory().items, i);
        i = restoreSlots(player, player.getInventory().armor, i);
        restoreSlots(player, player.getInventory().offhand, i);
        player.inventoryMenu.broadcastChanges();
    }

    private int restoreSlots(Player player, List<ItemStack> live, int snapIndex) {
        for (int k = 0; k < live.size(); k++) {
            if (snapIndex >= snapshot.size()) {
                break;
            }
            ItemStack want = snapshot.get(snapIndex++);
            if (want.isEmpty()) {
                continue;
            }
            ItemStack have = live.get(k);
            if (have.isEmpty() || !ItemStack.isSameItemSameTags(have, want)) {
                takeBack(player, want, want.getCount());
                live.set(k, want.copy());
            } else if (have.getCount() < want.getCount()) {
                takeBack(player, want, want.getCount() - have.getCount());
                have.setCount(want.getCount());
            }
        }
        return snapIndex;
    }

    /**
     * The player moved the item instead of losing it: what is about to be put back is taken from the
     * cursor and from slots it does not belong in, so moving an item does not double it.
     */
    private void takeBack(Player player, ItemStack want, int count) {
        ItemStack carried = player.containerMenu.getCarried();
        if (ItemStack.isSameItemSameTags(carried, want)) {
            int n = Math.min(count, carried.getCount());
            carried.shrink(n);
            count -= n;
        }
        int size = Math.min(snapshot.size(), player.getInventory().getContainerSize());
        for (int i = 0; i < size && count > 0; i++) {
            ItemStack there = player.getInventory().getItem(i);
            if (ItemStack.isSameItemSameTags(there, want)) {
                ItemStack due = snapshot.get(i);
                int extra = there.getCount() - (ItemStack.isSameItemSameTags(due, want) ? due.getCount() : 0);
                int n = Math.min(count, Math.max(0, extra));
                there.shrink(n);
                count -= n;
            }
        }
    }

    /**
     * True when the player moved an impossible distance in a single tick (attack launchers push
     * the player thousands of blocks). The measurement anchor always advances, so repeated
     * hijacks can never freeze the player: after the first snap-back the player is free to walk
     * away from the sane anchor as soon as the push stops.
     */
    public boolean positionHijacked(Player player) {
        if (!haveLastPos) {
            return false;
        }
        boolean elsewhere = dimension != player.level().dimension();
        dimension = player.level().dimension();
        if ((elsewhere || teleportTicks > 0) && sanePosition(player.getX(), player.getY(), player.getZ())) {
            // another world, or a jump that was announced: measure from here on
            teleportTicks = Math.max(0, teleportTicks - 1);
            saneX = measX = player.getX();
            saneY = measY = player.getY();
            saneZ = measZ = player.getZ();
            return false;
        }
        if (snapCooldown > 0) {
            // A snap-back just ran: cool down so a continuous push cannot turn into a stalemate
            // (attacker pushes, we snap back, freeze the tick). During the cooldown the sane
            // anchor follows the player, so normal walking and gravity are never blocked.
            snapCooldown--;
            if (sanePosition(player.getX(), player.getY(), player.getZ())) {
                saneX = measX = player.getX();
                saneY = measY = player.getY();
                saneZ = measZ = player.getZ();
            }
            return false;
        }
        if (!sanePosition(player.getX(), player.getY(), player.getZ())) {
            // Sentinels such as -999999 must never be adopted as the sane anchor.
            return true;
        }
        double dx = player.getX() - measX;
        double dy = player.getY() - measY;
        double dz = player.getZ() - measZ;
        boolean hijack = (dx * dx + dy * dy + dz * dz) > HIJACK_DISTANCE_SQR;
        measX = player.getX();
        measY = player.getY();
        measZ = player.getZ();
        if (!hijack) {
            saneX = measX;
            saneY = measY;
            saneZ = measZ;
        }
        return hijack;
    }

    public void snapBack(Player player) {
        player.teleportTo(saneX, saneY, saneZ);
        player.setDeltaMovement(0, 0, 0);
        player.fallDistance = 0;
        player.hurtMarked = true;
        snapCooldown = 40;
    }

    public static boolean sanePosition(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) < 3.0E7D && Math.abs(z) < 3.0E7D
                && y > -512.0D && y < 4096.0D;
    }

    /**
     * Harmful = vanilla HARMFUL category, or any non-vanilla (mod) effect such as a boss's
     * flight-disabling effect. Vanilla beneficial/neutral effects are allowed through.
     */
    public static boolean isHarmful(MobEffectInstance inst) {
        if (inst == null) {
            return false;
        }
        if (inst.getEffect().getCategory() == MobEffectCategory.HARMFUL) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.MOB_EFFECTS.getKey(inst.getEffect());
        return id == null || !"minecraft".equals(id.getNamespace());
    }
}
