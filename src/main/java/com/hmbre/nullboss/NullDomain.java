package com.hmbre.nullboss;

import com.hmbre.event.EventAnchor;
import com.hmbre.verify.GenericSparringMob;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;

import java.util.ArrayList;
import java.util.List;

/**
 * Leaves the Null alone with those worth fighting: the harmless creatures of the game die when its
 * space spreads over them, and nothing new spawns as long as a Null is there.
 */
public final class NullDomain {

    /** As far as the space spreads. */
    static final double WHOLE = 480.0D;
    private static final int LOOK_EVERY = 20;
    /** A Null that is only out of its body for a moment is still there. */
    private static final int GRACE = 5;

    private static int absent;

    private NullDomain() {}

    public static void install() {
        EventAnchor.anchor(TickEvent.ServerTickEvent.class, EventPriority.NORMAL, event -> {
            if (event.phase == TickEvent.Phase.END && event.getServer().getTickCount() % LOOK_EVERY == 0) {
                look(event.getServer());
            }
        });
        // the world must not be left behind with the rule switched off
        EventAnchor.anchor(ServerStoppingEvent.class, EventPriority.NORMAL, event -> release(event.getServer()));
    }

    /** Kills what the front of the space has passed. */
    static void sweep(InvertedNullEntity by, double radius) {
        if (!(by.level() instanceof ServerLevel level)) {
            return;
        }
        List<Mob> harmless = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof Mob mob && !(e instanceof Enemy) && mob.isAlive() && by.distanceToSqr(e) <= radius * radius
                    && BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getNamespace().equals("minecraft")) {
                harmless.add(mob);
            }
        }
        harmless.forEach(Mob::kill);
    }

    // ---- doMobSpawning ----

    /** Set while the rule is off because of a Null; kept with the world in case the game crashes. */
    private static final class Held extends SavedData {
        private boolean held;

        private static Held of(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(tag -> {
                Held h = new Held();
                h.held = tag.getBoolean("held");
                return h;
            }, Held::new, "hmbre_spawning");
        }

        @Override
        public CompoundTag save(CompoundTag tag) {
            tag.putBoolean("held", this.held);
            return tag;
        }

        private void set(boolean to) {
            this.held = to;
            setDirty();
        }
    }

    private static void look(MinecraftServer server) {
        if (!GenericSparringMob.selfDrivenRecords().isEmpty()) {
            absent = 0;
            GameRules.BooleanValue rule = server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING);
            Held held = Held.of(server);
            if (!held.held && rule.get()) {
                held.set(true);
                rule.set(false, server);
            }
        } else if (++absent >= GRACE) {
            release(server);
        }
    }

    private static void release(MinecraftServer server) {
        Held held = Held.of(server);
        if (held.held) {
            held.set(false);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server);
        }
    }
}
