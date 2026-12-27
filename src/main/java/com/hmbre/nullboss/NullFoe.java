package com.hmbre.nullboss;

import com.hmbre.verify.BodilessBosses;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stands for an enemy that has no body: it is where that enemy's records say it is. It is never put
 * into the world, it only gives the Null something to look at, fly to and aim for.
 */
final class NullFoe extends ArmorStand {

    /** A record that says nothing new for this long is one of something that has ended. */
    private static final int SILENCE = 100;
    /** Something at rest for this long may be another place the record knows, not where it is. */
    private static final int REST = 100;
    private static final double REACH = 128.0D;

    private final UUID who;
    private final List<BodilessBosses.Source> sources;
    private final Map<String, Vec3> last = new HashMap<>();
    private final Map<String, Integer> moved = new HashMap<>();
    private String chosen;
    private String state = "";
    private int changed;
    private int seen = -1;
    private boolean over;

    NullFoe(ServerLevel level, UUID who, List<BodilessBosses.Source> sources) {
        super(level, 0.0D, 0.0D, 0.0D);
        this.who = who;
        this.sources = sources;
        this.changed = level.getServer().getTickCount();
        setNoGravity(true);
    }

    /** Goes where the records are now. @return false when there is nothing left to follow */
    boolean follow(InvertedNullEntity by) {
        ServerLevel level = (ServerLevel) level();
        int now = level.getServer().getTickCount();
        if (this.over || this.seen == now) {
            return !this.over;
        }
        this.seen = now;
        Map<String, BodilessBosses.Place> places = new LinkedHashMap<>();
        StringBuilder said = new StringBuilder();
        for (BodilessBosses.Source source : this.sources) {
            for (Object o : source.now(this.who)) {
                if (BodilessBosses.isIn(o, level)) {
                    int i = 0;
                    for (BodilessBosses.Place p : BodilessBosses.placesOf(o)) {
                        places.putIfAbsent(o.getClass().getName() + '#' + i++, p);
                    }
                    said.append(BodilessBosses.stateOf(o));
                }
            }
        }
        if (!said.toString().equals(this.state)) {
            this.state = said.toString();
            this.changed = now;
        }
        places.forEach((key, p) -> {
            Vec3 before = this.last.put(key, p.at());
            if (before != null && before.distanceToSqr(p.at()) > 1.0E-6D) {
                this.moved.put(key, now);
            }
        });
        if (this.tickCount % 20 == 0 || !places.containsKey(this.chosen)) {
            this.chosen = choose(places, level, by, now);
        }
        if (this.chosen == null || now - this.changed > SILENCE) {
            this.over = true;
            return false;
        }
        Vec3 p = places.get(this.chosen).at();
        Vec3 step = this.tickCount++ == 0 ? Vec3.ZERO : p.subtract(this.position);
        this.deltaMovement = step.lengthSqr() < 16.0D ? step : Vec3.ZERO;
        goTo(p);
        return true;
    }

    private boolean movedLately(String key, int now) {
        return this.moved.containsKey(key) && now - this.moved.get(key) <= REST;
    }

    /**
     * A record may know other places than its own: a home, a speed, where its prey is, and numbers in
     * a row can be read in more than one way. Its own is one that moves, that other records of it
     * name as well, that is near, and that is not where a player stands.
     */
    private String choose(Map<String, BodilessBosses.Place> places, ServerLevel level, InvertedNullEntity by, int now) {
        String best = null;
        double least = Double.MAX_VALUE;
        for (Map.Entry<String, BodilessBosses.Place> e : places.entrySet()) {
            Vec3 p = e.getValue().at();
            double far = p.distanceTo(by.position());
            if (!(far <= REACH)) {
                continue;
            }
            double score = far / 32.0D - Math.min(5L, places.values().stream()
                    .filter(q -> q.at().distanceToSqr(p) < 1.0D).count());
            score += movedLately(e.getKey(), now) ? 0.0D : 2.0D;
            score += e.getValue().whole() ? 0.0D : 1.5D;
            score += p.lengthSqr() < 16.0D ? 8.0D : 0.0D;
            for (ServerPlayer player : level.players()) {
                score += p.distanceToSqr(player.position()) < 0.25D ? 1.0D : 0.0D;
            }
            if (score < least) {
                least = score;
                best = e.getKey();
            }
        }
        return best;
    }

    /** What {@code Entity.setPosRaw} does; other mods keep some bodies from being moved. */
    private void goTo(Vec3 p) {
        this.position = p;
        this.blockPosition = net.minecraft.core.BlockPos.containing(p);
        this.bb = getDimensions(getPose()).makeBoundingBox(p);
    }

    @Override
    public boolean isAlive() {
        return !this.over;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public boolean onGround() {
        return false;
    }
}
