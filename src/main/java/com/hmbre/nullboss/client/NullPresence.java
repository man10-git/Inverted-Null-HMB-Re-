package com.hmbre.nullboss.client;

import com.hmbre.client.VisualStateManager;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullAutopilot;
import com.hmbre.nullboss.NullState;
import com.hmbre.nullboss.NullWatch;
import com.hmbre.verify.GenericSparringMob;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Draws the Null body the way the sparring bodies' box is drawn: from the defence ledger, through
 * {@link VisualStateManager}, and not through the entity pass. The look is the Null's own
 * ({@link InvertedNullRenderer#renderBody}).
 *
 * <p>The client entity only supplies the pose while it is intact. When it was removed, hidden or
 * thrown away, a stand-in fed from the ledger record takes its place, for the body as well as for
 * the space and the other effects ({@link #tick}). Without a ledger on this side (dedicated
 * server) the client entities are drawn directly.</p>
 */
public final class NullPresence {

    private static final double RANGE = 256.0D;
    /** The entity pass takes over again when this pipeline has not run for so long. */
    private static final long STALLED_NANOS = 1_000_000_000L;
    /** The stand-in stays until the client entity has been intact for so long (no flicker). */
    private static final int TAKE_BACK = 20;
    /** Farther than this in one tick is a blink, not a movement. */
    private static final double BLINK = 3.0D;

    private static final MultiBufferSource.BufferSource BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(1 << 16));

    /** One logical Null, keyed by its ledger record. */
    private static final class Shown {
        InvertedNullEntity client;
        InvertedNullEntity standIn;
        /** Ticks the client entity has been intact while the stand-in is shown. */
        int intact;
        /** Ticks the client entity has shown something else than there is. */
        int astray;
        /** Moves the picture while the server side has nothing to show (see {@link NullAutopilot}). */
        NullAutopilot pilot;
        boolean piloted;
        double lastX;
        double lastY;
        double lastZ;
    }

    /** Client ticks without a sign of life from the server side before the picture goes on alone. */
    private static final int SILENCE = 8;
    /** Client ticks an entity may lag behind the real one before it no longer counts as its picture. */
    private static final int ASTRAY = 12;
    private static final double ASTRAY_DISTANCE = 5.0D;
    /** How fast the picture returns to the real place afterwards (blocks per tick). */
    private static final double RETURN = 0.6D;

    private static long heard;
    private static int silent;

    /** Listens for the server side. A pause does not count: neither side ticks then. */
    private static void listen() {
        long signs = NullWatch.signs();
        var server = Minecraft.getInstance().getSingleplayerServer();
        silent = server == null || signs != heard ? 0 : silent + 1;
        heard = signs;
        if (silent > 0 && silent % SILENCE == 0) {
            NullWatch.fromClient(server);
        }
    }

    /** Nothing on the server moves this Null now: its body is gone for the moment, or all is quiet. */
    private static boolean abandoned(GenericSparringMob.SelfDrivenRecord rec) {
        return silent >= SILENCE || rec.body() == null;
    }

    private static final long SHOWN_AT = com.hmbre.verify.Shelf.lay();

    private static com.hmbre.verify.Shelf<Long, Shown> SHOWN() {
        return new com.hmbre.verify.Shelf<>(SHOWN_AT);
    }

    private static long lastPass;

    static {
        VisualStateManager.registerBodyDrawer(NullPresence::draw);
    }

    private NullPresence() {}

    /** True when this pipeline draws {@code e}, so the entity pass must not. */
    static boolean draws(InvertedNullEntity e) {
        ClientLevel level = Minecraft.getInstance().level;
        return level != null && level.getEntity(e.getId()) == e
                && System.nanoTime() - lastPass < STALLED_NANOS;
    }

    /** The entity with this id, or the Null shown in its place when it was erased from the client. */
    public static Entity find(ClientLevel level, int id) {
        Entity e = level.getEntity(id);
        if (e != null) {
            return e;
        }
        for (GenericSparringMob.SelfDrivenRecord rec : records(level)) {
            Shown s = SHOWN().get(rec.id());
            if (s != null && s.standIn != null && (rec.entityId() == id || s.standIn.getId() == id)) {
                return s.standIn;
            }
        }
        return null;
    }

    /** The ledger record shown by the entity with this id, 0 when there is none. */
    public static long recordOf(ClientLevel level, int id) {
        for (GenericSparringMob.SelfDrivenRecord rec : records(level)) {
            Shown s = SHOWN().get(rec.id());
            if (rec.entityId() == id || s != null && (s.standIn != null && s.standIn.getId() == id
                    || s.client != null && s.client.getId() == id)) {
                return rec.id();
            }
        }
        return 0L;
    }

    /** What is on screen for this record now (it changes when the body is replaced), or null. */
    public static InvertedNullEntity shown(long record) {
        Shown s = SHOWN().get(record);
        return s == null ? null : s.standIn != null ? s.standIn : s.client;
    }

    /** The Nulls on screen that the level does not list: they can be aimed at all the same. */
    public static List<Entity> standIns() {
        List<Entity> out = new ArrayList<>();
        for (Shown s : SHOWN().values()) {
            if (s.standIn != null) {
                out.add(s.standIn);
            }
        }
        return out;
    }

    /** Client tick: advances the stand-ins and returns every Null the effects should follow. */
    static List<InvertedNullEntity> tick(ClientLevel level) {
        List<InvertedNullEntity> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        Set<java.util.UUID> replaced = new HashSet<>();
        listen();
        GenericSparringMob.rightClasses();
        for (GenericSparringMob.SelfDrivenRecord rec : records(level)) {
            seen.add(rec.id());
            Shown s = SHOWN().computeIfAbsent(rec.id(), k -> new Shown());
            s.astray = astray(level, rec) ? s.astray + 1 : 0;
            s = resolve(level, rec);
            s.intact = s.standIn != null && s.astray == 0 && intact(level, rec) != null ? s.intact + 1 : 0;
            if (s.standIn != null) {
                replaced.add(rec.uuid());
                show(s, rec);
                out.add(s.standIn);
            }
            note(s, rec);
        }
        SHOWN().keySet().retainAll(seen);
        for (Entity e : level.entitiesForRendering()) {
            if (e instanceof InvertedNullEntity n && !replaced.contains(n.getUUID())) {
                out.add(n);
            }
        }
        return out;
    }

    private static List<GenericSparringMob.SelfDrivenRecord> records(ClientLevel level) {
        List<GenericSparringMob.SelfDrivenRecord> out = new ArrayList<>();
        for (GenericSparringMob.SelfDrivenRecord rec : GenericSparringMob.selfDrivenRecords()) {
            if (rec.dimension() == level.dimension()) {
                out.add(rec);
            }
        }
        return out;
    }

    /** Picks the intact client entity, or makes sure there is a stand-in. */
    private static Shown resolve(ClientLevel level, GenericSparringMob.SelfDrivenRecord rec) {
        Shown s = SHOWN().computeIfAbsent(rec.id(), k -> new Shown());
        InvertedNullEntity n = intact(level, rec);
        if (n != null && s.astray <= ASTRAY && !abandoned(rec) && (s.standIn == null || s.intact >= TAKE_BACK && !s.piloted)) {
            InvertedNullEntity shown = s.standIn != null ? s.standIn : s.client;
            if (shown != null && shown != n && n.tickCount < shown.tickCount) {
                n.tickCount = shown.tickCount; // sent again: its animation goes on
            }
            s.client = n;
            s.standIn = null;
            return s;
        }
        if (s.standIn == null || s.standIn.level() != level) {
            s.standIn = createStandIn(level, rec, s.client);
        }
        return s;
    }

    /** The client entity is there, but not where or not what the real one is. */
    private static boolean astray(ClientLevel level, GenericSparringMob.SelfDrivenRecord rec) {
        InvertedNullEntity n = intact(level, rec);
        if (n == null || !(rec.body() instanceof InvertedNullEntity body)) {
            return false;
        }
        double dx = n.getX() - rec.x();
        double dy = n.getY() - rec.y();
        double dz = n.getZ() - rec.z();
        return dx * dx + dy * dy + dz * dz > ASTRAY_DISTANCE * ASTRAY_DISTANCE
                || n.isInvisible() != body.isInvisible()
                || n.deathTime > 0 && body.deathTime == 0
                || n.getHealth() <= 0.0F && body.getHealth() > 0.0F;
    }

    private static InvertedNullEntity intact(ClientLevel level, GenericSparringMob.SelfDrivenRecord rec) {
        return level.getEntity(rec.entityId()) instanceof InvertedNullEntity n && n.getRemovalReason() == null
                && n.getUUID().equals(rec.uuid()) && sane(n.getX(), n.getY(), n.getZ()) ? n : null;
    }

    private static InvertedNullEntity createStandIn(ClientLevel level, GenericSparringMob.SelfDrivenRecord rec,
                                                    InvertedNullEntity last) {
        Entity made;
        GenericSparringMob.AS_PROXY.set(Boolean.TRUE);
        try {
            made = com.hmbre.verify.Kinds.make(rec.type(), level);
        } finally {
            GenericSparringMob.AS_PROXY.remove();
        }
        if (!(made instanceof InvertedNullEntity p)) {
            return null;
        }
        // same id as the entity it replaces: the effects keep their history
        p.setId(last != null ? last.getId() : rec.entityId());
        if (last != null) {
            copyData(last, p);
            p.tickCount = last.tickCount;
            p.yBodyRot = last.yBodyRot;
            p.yHeadRot = last.yHeadRot;
        } else if (rec.state() != null) {
            p.applyLedgerState(rec.state());
        }
        p.moveTo(rec.x(), rec.y(), rec.z(), rec.yRot(), 0.0F);
        if (last != null && abandoned(rec)) {
            p.moveTo(last.getX(), last.getY(), last.getZ(), last.getYRot(), last.getXRot());
        } else {
            follow(p, rec, new Vec3(rec.x(), rec.y(), rec.z()));
        }
        settle(p);
        return p;
    }

    /** Notes for the pilot, taken from what is on screen while it is real. */
    private static void note(Shown s, GenericSparringMob.SelfDrivenRecord rec) {
        InvertedNullEntity e = s.standIn != null ? s.standIn : s.client;
        if (e == null || s.piloted) {
            return;
        }
        if (s.pilot == null) {
            s.pilot = new NullAutopilot(rec.id() ^ 0x5DEECE66DL);
        }
        s.pilot.remember(e.getX(), e.getY(), e.getZ());
        s.pilot.rememberPace(Math.sqrt(e.distanceToSqr(s.lastX, s.lastY, s.lastZ)));
        Vec3 ahead = Vec3.directionFromRotation(0.0F, e.getYRot()).scale(5.0D);
        s.pilot.rememberFocus(e.getX() + ahead.x, e.getY(), e.getZ() + ahead.z);
        s.lastX = e.getX();
        s.lastY = e.getY();
        s.lastZ = e.getZ();
    }

    /** One tick of a stand-in: by the server's body, or by the pilot while there is none to follow. */
    private static void show(Shown s, GenericSparringMob.SelfDrivenRecord rec) {
        InvertedNullEntity p = s.standIn;
        if (abandoned(rec) && s.pilot != null) {
            if (!s.piloted) {
                s.piloted = true;
                p.startPilot(s.pilot, (int) p.level().getGameTime());
            }
            settle(p);
            boolean free = p.getState() == NullState.FIGHT && !p.isHeld()
                    && p.getForce() == com.hmbre.nullboss.force.NullForce.NONE;
            s.pilot.step(free, free, !p.attacksWithoutMotion());
            p.followPilot(s.pilot, free);
            p.tickCount++;
            walk(p);
            return;
        }
        if (s.piloted) {
            // back to the real one: walked, not jumped
            Vec3 way = new Vec3(rec.x() - p.getX(), rec.y() - p.getY(), rec.z() - p.getZ());
            double d = way.length();
            if (d > RETURN && d < 24.0D) {
                follow(p, rec, p.position().add(way.scale(Math.max(RETURN, d * 0.25D) / d)));
                return;
            }
            s.piloted = false;
        }
        follow(p, rec, new Vec3(rec.x(), rec.y(), rec.z()));
    }

    /** One tick of a stand-in: the ledger position, and the state of the server body if there is one. */
    private static void follow(InvertedNullEntity p, GenericSparringMob.SelfDrivenRecord rec, Vec3 at) {
        settle(p);
        if (p.distanceToSqr(at) > BLINK * BLINK) {
            // the entity event does not reach a client without the entity
            p.handleEntityEvent(InvertedNullEntity.EVENT_BLINK);
            p.setPos(at);
            p.setOldPosAndRot();
        }
        p.setPos(at);
        p.setYRot(rec.yRot());
        p.tickCount++;
        if (rec.body() instanceof InvertedNullEntity body) {
            copyData(body, p);
            p.setXRot(body.getXRot());
            p.yBodyRot = body.yBodyRot;
            p.yHeadRot = body.yHeadRot;
            p.deathTime = body.deathTime;
        }
        walk(p);
    }

    private static void walk(InvertedNullEntity p) {
        double dx = p.getX() - p.xo;
        double dz = p.getZ() - p.zo;
        p.walkAnimation.update(Math.min(1.0F, (float) Math.sqrt(dx * dx + dz * dz) * 4.0F), 0.4F);
    }

    private static void settle(InvertedNullEntity p) {
        p.setOldPosAndRot();
        p.yBodyRotO = p.yBodyRot;
        p.yHeadRotO = p.yHeadRot;
    }

    private static void copyData(InvertedNullEntity from, InvertedNullEntity to) {
        // Not getNonDefaultValues(): it leaves out what has gone back to its default, and an
        // attack that is over (NONE) would stay on the stand-in for good.
        List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> changed = new ArrayList<>();
        for (var item : from.getEntityData().itemsById.values()) {
            var mine = to.getEntityData().itemsById.get(item.getAccessor().getId());
            if (mine == null || !java.util.Objects.equals(mine.getValue(), item.getValue())) {
                changed.add(item.value());
            }
        }
        if (!changed.isEmpty()) {
            to.getEntityData().assignValues(changed);
        }
    }

    private static boolean sane(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) < 3.0E7D && Math.abs(z) < 3.0E7D && y > -512.0D && y < 4096.0D;
    }

    private static void draw(Vec3 cam, PoseStack pose, float partial) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        InvertedNullRenderer renderer = InvertedNullRenderer.instance();
        if (level == null || renderer == null) {
            return;
        }
        Set<InvertedNullEntity> bodies = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Integer> ids = new HashSet<>();
        for (GenericSparringMob.SelfDrivenRecord rec : records(level)) {
            Shown s = resolve(level, rec);
            InvertedNullEntity e = s.standIn != null ? s.standIn : s.client;
            if (e != null && ids.add(e.getId())) {
                bodies.add(e);
            }
            if (s.standIn != null) {
                ids.add(rec.entityId());
            }
        }
        for (Entity e : level.entitiesForRendering()) {
            if (e instanceof InvertedNullEntity n && ids.add(n.getId())) {
                bodies.add(n);
            }
        }
        lastPass = System.nanoTime();
        NullFx.keepAdvancing();
        if (bodies.isEmpty()) {
            return;
        }
        mc.getMainRenderTarget().bindWrite(false);
        for (InvertedNullEntity e : bodies) {
            double dx = Mth.lerp(partial, e.xo, e.getX()) - cam.x;
            double dy = Mth.lerp(partial, e.yo, e.getY()) - cam.y;
            double dz = Mth.lerp(partial, e.zo, e.getZ()) - cam.z;
            if (dx * dx + dy * dy + dz * dz > RANGE * RANGE) {
                continue;
            }
            pose.pushPose();
            pose.translate(dx, dy, dz);
            try {
                renderer.renderBody(e, partial, pose, BUFFERS);
            } finally {
                pose.popPose();
            }
        }
        BUFFERS.endBatch();
    }
}
