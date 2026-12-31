package com.hmbre.defense;

import com.hmbre.config.HmbConfig;
import com.hmbre.item.FirewallItem;
import com.hmbre.network.FirewallNoticePacket;
import com.hmbre.network.FirewallVisualPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the worn FIREWALL shows of what it turned away. Display only: nothing is refused here.
 *
 * <p>Everything that came within one tick is one answer: the small shield towards a weak blow whose
 * direction is known, otherwise the barrier all around. The client lets a barrier that already stands
 * light up instead of building it anew.</p>
 */
public final class FirewallReport {

    /** A continuous attack shows itself no more often than this, in ticks. */
    private static final int AGAIN = 7;
    private static final int NOTICE_WINDOW = 6;
    private static final int NOTICES_AT_ONCE = 6;

    /** No fall, fire or poison of the game itself comes near this. */
    private static final float BEYOND_THE_GAME = 1_000_000.0F;

    private static final class Pending {
        // of this tick
        boolean strong;
        boolean unknown;
        Vec3 weakFrom;
        Vec3 strongFrom;
        DamageSource lastSource;
        // of the window
        final Map<String, Integer> names = new LinkedHashMap<>();
        int noticesAt;
        // sent
        int sentAt = Integer.MIN_VALUE / 2;
        FirewallVisualPacket.Type sent;

        void nextTick() {
            this.strong = false;
            this.unknown = false;
            this.weakFrom = null;
            this.strongFrom = null;
            this.lastSource = null;
        }
    }

    private static final long PENDING_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, Pending>>lay(new ConcurrentHashMap<UUID, Pending>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, Pending>> PENDING() {
        return new com.hmbre.agent.Vault.Cell<>(PENDING_AT);
    }

    private static volatile boolean warned;

    private FirewallReport() {}

    private static boolean shows(ServerPlayer player) {
        return DefenseManager.isActive(player)
                && player.getItemBySlot(EquipmentSlot.CHEST).getItem() instanceof FirewallItem;
    }

    private static Pending of(ServerPlayer player) {
        return PENDING().get().computeIfAbsent(player.getUUID(), k -> new Pending());
    }

    private static synchronized void add(ServerPlayer player, boolean strong, Vec3 from, String name) {
        Pending p = of(player);
        if (strong) {
            p.strong = true;
            if (from != null) {
                p.strongFrom = from;
            }
        } else if (from != null) {
            p.weakFrom = from;
        } else {
            p.unknown = true;
        }
        if (p.names.size() < 32 || p.names.containsKey(name)) {
            p.names.merge(name, 1, Integer::sum);
        }
    }

    // ------------------------------------------------------------------ what comes in

    /** Called first thing in {@code ServerPlayer.hurt}, see coremods/hmbre_blows.js. Must never throw. */
    public static void blow(ServerPlayer player, DamageSource source, float amount) {
        try {
            if (source == null || !shows(player)) {
                return;
            }
            of(player).lastSource = source;
            if (fromNobody(player, source, amount)) {
                return;
            }
            Vec3 from = direction(player, source);
            boolean strong = powerful(player, source, amount);
            add(player, strong, from, nameOf(source));
        } catch (Throwable t) {
            warn(t);
        }
    }

    /** The same blow seen later, by an event: only counts if {@link #blow} was not told of it. */
    static void event(ServerPlayer player, DamageSource source, float amount) {
        Pending p = PENDING().get().get(player.getUUID());
        if (p == null || p.lastSource != source) {
            blow(player, source, amount);
        }
    }

    /** Something reached for the player without striking: health, removal, launching. Always grave. */
    public static void interference(ServerPlayer player, String name) {
        interference(player, name, null);
    }

    static void interference(ServerPlayer player, String name, Vec3 from) {
        try {
            if (shows(player)) {
                add(player, true, from, name);
            }
        } catch (Throwable t) {
            warn(t);
        }
    }

    /** Refused, but no grave matter. */
    static void minor(ServerPlayer player, String name, Vec3 from) {
        try {
            if (shows(player)) {
                add(player, false, from, name);
            }
        } catch (Throwable t) {
            warn(t);
        }
    }

    private static void warn(Throwable t) {
        if (!warned) {
            warned = true;
        }
    }

    // ------------------------------------------------------------------ judging

    private static String nameOf(DamageSource source) {
        String id = String.valueOf(source.getMsgId());
        return id.equals("genericKill") ? "Entity.kill()"
                : "LivingEntity.hurt(" + (id.length() > 40 ? id.substring(0, 40) : id) + ")";
    }

    /**
     * The game's own hurts that come from no side: falling, fire, drowning, hunger, poison and so on.
     * They are no attack, so there is nothing to show. What a mod does under such a name is one, if it
     * kills outright or hurts beyond anything the game does.
     */
    static boolean fromNobody(ServerPlayer player, DamageSource source, float amount) {
        if (source.getEntity() != null || source.getDirectEntity() != null || source.sourcePositionRaw() != null
                || !Float.isFinite(amount) || amount >= BEYOND_THE_GAME || source.is(DamageTypes.GENERIC_KILL)) {
            return false;
        }
        if (source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
            return player.getY() < player.level().getMinBuildHeight() - 32;
        }
        return source.typeHolder().unwrapKey().map(k -> k.location().getNamespace().equals("minecraft")).orElse(false);
    }

    /** A harmful effect was turned away. The game's own ones are no more of an attack than their hurt. */
    static void effect(ServerPlayer player, MobEffect effect) {
        var key = ForgeRegistries.MOB_EFFECTS.getKey(effect);
        if (key == null || !key.getNamespace().equals("minecraft")) {
            minor(player, "LivingEntity.addEffect()", null);
        }
    }

    static boolean powerful(ServerPlayer player, DamageSource source, float amount) {
        return !Float.isFinite(amount) || amount >= HmbConfig.FIREWALL_STRONG_DAMAGE.get()
                || amount >= player.getMaxHealth() || source.is(DamageTypeTags.BYPASSES_INVULNERABILITY);
    }

    /** Unit vector from the player to where the blow came from, or null if that cannot be told. */
    static Vec3 direction(ServerPlayer player, DamageSource source) {
        Vec3 middle = player.position().add(0, player.getBbHeight() * 0.5, 0);
        Entity direct = source.getDirectEntity();
        if (direct instanceof Projectile && direct.getDeltaMovement().lengthSqr() > 0.01) {
            return unit(direct.getDeltaMovement().scale(-1)); // it is already inside the player
        }
        Vec3 from = null;
        if (direct != null && direct != player) {
            from = unit(direct.getBoundingBox().getCenter().subtract(middle));
        }
        if (from == null && source.sourcePositionRaw() != null) {
            from = unit(source.sourcePositionRaw().subtract(middle));
        }
        if (from == null && source.getEntity() != null && source.getEntity() != player) {
            from = unit(source.getEntity().getBoundingBox().getCenter().subtract(middle));
        }
        return from;
    }

    static Vec3 unit(Vec3 v) {
        double length = v.length();
        return Double.isFinite(length) && length > 1.0E-3 ? v.scale(1.0 / length) : null;
    }

    // ------------------------------------------------------------------ what goes out

    /** End of the server's tick, after everything was put right again. */
    static synchronized void send(ServerPlayer player) {
        Pending p = PENDING().get().get(player.getUUID());
        if (p == null) {
            return;
        }
        int now = player.server.getTickCount();
        try {
            Answer answer = answer(p);
            if (answer != null) {
                FirewallVisualPacket.Type type = answer.type;
                boolean graver = type == FirewallVisualPacket.Type.STRONGATTACK && p.sent == FirewallVisualPacket.Type.MINIATTACK;
                if (graver || now - p.sentAt >= AGAIN) {
                    FirewallVisualPacket.broadcast(player, type, answer.from);
                    p.sentAt = now;
                    p.sent = type;
                }
            }
            if (!p.names.isEmpty() && now - p.noticesAt >= NOTICE_WINDOW) {
                p.noticesAt = now;
                List<FirewallNoticePacket.Line> lines = new ArrayList<>();
                p.names.entrySet().stream().limit(NOTICES_AT_ONCE)
                        .forEach(e -> lines.add(new FirewallNoticePacket.Line(e.getKey(), e.getValue())));
                p.names.clear();
                FirewallNoticePacket.broadcast(player, lines);
            }
        } catch (Throwable t) {
            warn(t);
        } finally {
            p.nextTick();
        }
    }

    record Answer(FirewallVisualPacket.Type type, Vec3 from) {}

    /** To everything of one tick, or null if there was nothing. */
    private static Answer answer(Pending p) {
        if (p.strong) {
            return new Answer(FirewallVisualPacket.Type.STRONGATTACK, p.strongFrom == null ? Vec3.ZERO : p.strongFrom);
        }
        if (p.weakFrom != null) {
            return new Answer(FirewallVisualPacket.Type.MINIATTACK, p.weakFrom);
        }
        return p.unknown ? new Answer(FirewallVisualPacket.Type.STRONGATTACK, Vec3.ZERO) : null;
    }

    static void forget(UUID player) {
        PENDING().get().remove(player);
    }

    /** Refusals of the agent's guards are not seen by anything else. */
    static void install() {
        try {
            com.hmbre.agent.BodyGuard.setRefusalSink((entity, name) -> {
                if (entity instanceof ServerPlayer player) {
                    interference(player, name);
                } else if (entity instanceof com.hmbre.nullboss.InvertedNullEntity n) {
                    n.guardRefused(name);
                }
            });
        } catch (Throwable ignored) {
            // an older agent is attached
        }
    }
}
