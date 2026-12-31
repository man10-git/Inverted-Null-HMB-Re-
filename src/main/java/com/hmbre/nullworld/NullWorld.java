package com.hmbre.nullworld;

import com.hmbre.HmbRe;
import com.hmbre.defense.DefenseManager;
import com.hmbre.event.EventAnchor;
import com.hmbre.item.HmbItems;
import com.hmbre.network.ModPackets;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullBoss;
import com.hmbre.nullboss.NullState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingFallEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * The underside world ("Null world"), reached by jumping into the rift a Null crawls out of
 * while wearing its halo. Almost everything is Phase 0 Null space; here and there a 10x10
 * OVERRIDE sector holds a floating OVERRIDE and FIREWALL. Taking both opens a rift back to the
 * Null in the world the player came from.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class NullWorld {

    public static final ResourceKey<Level> KEY =
            ResourceKey.create(Registries.DIMENSION, new ResourceLocation(HmbRe.MODID, "null_world"));

    /** Standing height of the flat floor. */
    public static final int FLOOR_Y = 64;
    /** Standing height of the roads, floating high over the Phase 0 floor. */
    public static final int PATH_Y = FLOOR_Y + 40;
    /** Falling this far below the road returns the player to the last safe spot. */
    private static final double FALL_LIMIT = 16.0D;
    private static final String TAG_RUN = "hmbreNullRun";
    private static final String TAG_CHECKPOINT = "hmbreNullCheckpoint";
    /** Half size of an OVERRIDE sector (10 x 10). */
    public static final int SECTOR_HALF = 5;

    private static final String TAG_SECTOR = "hmbreSector";
    private static final String TAG_RETURN = "hmbreNullReturn";

    /** Game time each rift opened this session: it takes hold a moment later, not under your feet. */
    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap OPENED_AT =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    private NullWorld() {}

    public static boolean isNullWorld(Level level) {
        return level != null && level.dimension() == KEY;
    }

    // =====================================================================================
    // Sectors
    // =====================================================================================

    /** Sector id = packed centre position. */
    public static long id(int x, int z) {
        return BlockPos.asLong(x, FLOOR_Y, z);
    }

    /** OVERRIDE zones (the end of every road) whose centre is within {@code radius}. */
    public static List<BlockPos> sectorsNear(ServerLevel level, double x, double z, double radius) {
        List<BlockPos> out = new ArrayList<>();
        double r2 = radius * radius;
        for (NullRun run : NullWorldData.get(level).runs) {
            double dx = run.zx - x;
            double dz = run.zz - z;
            if (dx * dx + dz * dz <= r2) {
                out.add(BlockPos.of(run.zoneId())); // sector id = packed position (FLOOR_Y)
            }
        }
        return out;
    }

    /** The road the player is on (null when none). */
    public static NullRun runOf(ServerPlayer sp) {
        if (!(sp.level() instanceof ServerLevel sl) || !isNullWorld(sl)) {
            return null;
        }
        CompoundTag tag = sp.getPersistentData();
        return tag.contains(TAG_RUN) ? NullWorldData.get(sl).runByStart(tag.getLong(TAG_RUN)) : null;
    }

    // =====================================================================================
    // Tick
    // =====================================================================================

    /** Without an annotation: some mods empty the annotated tick handlers of other mods. */
    public static void install() {
        EventAnchor.anchor(TickEvent.PlayerTickEvent.class, EventPriority.NORMAL, NullWorld::onPlayerTick);
        EventAnchor.anchor(LivingEvent.LivingTickEvent.class, EventPriority.NORMAL, NullWorld::onLivingTick);
        EventAnchor.anchor(net.minecraftforge.event.entity.living.LivingDeathEvent.class, EventPriority.LOWEST, event -> {
            if (event.getEntity() instanceof ServerPlayer sp) {
                lost(sp);
            }
        });
    }

    /** Ticks each player has stood on a rift that would not let them through. */
    private static final long STUCK_AT =
            com.hmbre.agent.Vault.Cell.<java.util.Map<java.util.UUID, Integer>>lay(new java.util.HashMap<java.util.UUID, Integer>());

    private static com.hmbre.agent.Vault.Cell<java.util.Map<java.util.UUID, Integer>> STUCK() {
        return new com.hmbre.agent.Vault.Cell<>(STUCK_AT);
    }

    private static final int STUCK_TICKS = 10;

    /**
     * Some mods refuse every write to a player's {@code noPhysics}, so the ground stays solid. The
     * rift then takes the player after a moment without the fall.
     */
    private static boolean stuckOver(ServerPlayer sp) {
        if (sp.noPhysics) {
            STUCK().get().remove(sp.getUUID());
            return false;
        }
        if (STUCK().get().merge(sp.getUUID(), 1, Integer::sum) < STUCK_TICKS) {
            return false;
        }
        STUCK().get().remove(sp.getUUID());
        return true;
    }

    private static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer sp)) {
            return;
        }
        if (sp.isDeadOrDying()) {
            lost(sp); // not every death is announced
            return;
        }
        // dropped deep enough through a rift: carried over to the other side
        Hole h = holeUnder(sp);
        if (h != null && (sp.getY() < h.surface() - DROP_DEPTH || stuckOver(sp))) {
            if (h.exit()) {
                leave(sp);
            } else {
                enter(sp, h.origin());
            }
            return;
        }
        if (h == null) {
            STUCK().get().remove(sp.getUUID());
        }
        if (isNullWorld(sp.level())) {
            tickInside(sp);
        }
    }

    // =====================================================================================
    // Falling through a rift
    // =====================================================================================

    /** How far below the surface the player falls before being carried over. */
    private static final double DROP_DEPTH = 1.8D;
    /** Height above the Null world floor the player arrives at (a short fall into Phase 0 space). */
    private static final double ARRIVE_DROP = 7.0D;

    /** A rift the player is dropping through: {@code surface} is the ground level it opens in. */
    public record Hole(BlockPos origin, double surface, boolean exit) {}

    /** Armed return rifts as the client knows them (sector ids); set by the client packet handler. */
    @com.hmbre.agent.Firm
    public static volatile long[] clientArmed = new long[0];

    /**
     * The rift the player is inside (and therefore falls through), or null. Evaluated on both
     * sides with the same synced data so the client's own movement agrees with the server.
     * On the surface the whole body must be within the opening; once below it, the player keeps
     * falling until carried over.
     */
    public static Hole holeUnder(Player p) {
        if (p.isSpectator()) {
            return null;
        }
        Level level = p.level();
        if (isNullWorld(level)) {
            long[] ids = level.isClientSide ? clientArmed : armedServer((ServerLevel) level);
            for (long id : ids) {
                BlockPos c = BlockPos.of(id);
                double dx = p.getX() - (c.getX() + 0.5D);
                double dz = p.getZ() - (c.getZ() + 0.5D);
                double d = Math.sqrt(dx * dx + dz * dz);
                double y = p.getY();
                boolean surface = y >= PATH_Y - 0.05D;
                if (surface ? d < EXIT_INNER && y < PATH_Y + 0.5D : d < EXIT_INNER + 1.0D && y > PATH_Y - 10.0D) {
                    return new Hole(c, PATH_Y, true);
                }
            }
            return null;
        }
        if (!p.getItemBySlot(EquipmentSlot.HEAD).is(NullBoss.NULL_HALO.get())) {
            return null;
        }
        for (InvertedNullEntity n : level.getEntitiesOfClass(InvertedNullEntity.class,
                p.getBoundingBox().inflate(8.0D, 12.0D, 8.0D))) {
            BlockPos o = n.getOrigin();
            double dx = p.getX() - (o.getX() + 0.5D);
            double dz = p.getZ() - (o.getZ() + 0.5D);
            double y = p.getY();
            if (y < o.getY() - 0.05D) {
                // already below the ground: keep falling
                if (dx * dx + dz * dz < 2.5D * 2.5D && y > o.getY() - 10.0D) {
                    return new Hole(o, o.getY(), false);
                }
                continue;
            }
            if (y > o.getY() + 0.5D || !riftOpen(n)) {
                continue;
            }
            // body fully inside the rift
            if (inRift(n, p.getX(), p.getZ(), 0.28D)) {
                return new Hole(o, o.getY(), false);
            }
        }
        return null;
    }

    /** The rift a Null crawls out of is open wide enough to drop through. */
    public static boolean riftOpen(InvertedNullEntity n) {
        if (n.getState() != NullState.EMERGE) {
            return false;
        }
        float st = n.stateTime(0.0F);
        return st >= 48.0F && st <= NullState.EMERGE.duration - 14;
    }

    /**
     * Whether (x, z) lies inside the rift outline, an ellipse turned with the Null (see
     * NullVfx.Rift), shrunk by {@code margin} blocks.
     */
    public static boolean inRift(InvertedNullEntity n, double x, double z, double margin) {
        BlockPos o = n.getOrigin();
        double dx = x - (o.getX() + 0.5D);
        double dz = z - (o.getZ() + 0.5D);
        double a = Math.toRadians(-n.yBodyRot);
        double cy = Math.cos(a);
        double sy = Math.sin(a);
        double lx = dx * cy + dz * sy;
        double lz = -dx * sy + dz * cy;
        double ex = lx / (1.05D * 0.8D - margin);
        double ez = lz / (1.75D * 0.8D - margin);
        return ex * ex + ez * ez < 1.0D;
    }

    /** Inner radius of a return rift that a body fits through (the drawn rim is ~1.9). */
    private static final double EXIT_INNER = 1.45D;

    private static long[] armedServer(ServerLevel level) {
        NullWorldData data = NullWorldData.get(level);
        if (data.opened.isEmpty()) {
            return new long[0];
        }
        long now = level.getGameTime();
        return data.opened.longStream()
                .filter(id -> now - OPENED_AT.getOrDefault(id, Long.MIN_VALUE / 2) > 40L)
                .toArray();
    }

    /** Whether a sector's return rift takes hold yet (it opens a moment after the relics go). */
    private static boolean armed(ServerLevel level, long id) {
        return level.getGameTime() - OPENED_AT.getOrDefault(id, Long.MIN_VALUE / 2) > 40L;
    }

    /**
     * Inside a rift the ground under the player has no collision: the body passes through the
     * blocks and actually falls. Runs after Player.tick resets noPhysics, before the move.
     */
    private static void onLivingTick(LivingEvent.LivingTickEvent event) {
        if (event.getEntity() instanceof Player p && holeUnder(p) != null) {
            p.noPhysics = true;
            p.setOnGround(false);
            p.fallDistance = 0.0F;
        }
    }

    /** The Null world is a place to fall into, not to be hurt by. */
    @SubscribeEvent
    public static void onFall(LivingFallEvent event) {
        if (event.getEntity() instanceof Player && isNullWorld(event.getEntity().level())) {
            event.setDamageMultiplier(0.0F);
        }
    }

    /** The connection puts a player back to where the tick began: that is here now. */
    private static void arrived(ServerPlayer sp) {
        sp.connection.resetPosition();
    }

    /** Whoever dies in here has nobody to go back to: the Null they came from leaves ({@link NullMercy}). */
    private static void lost(ServerPlayer sp) {
        CompoundTag ret = sp.getPersistentData().getCompound(TAG_RETURN);
        if (ret.contains("dim") && isNullWorld(sp.level())) {
            sp.getPersistentData().remove(TAG_RETURN);
            NullWorldData.get(sp.serverLevel()).letGo(ret.getString("dim"),
                    new BlockPos(ret.getInt("x"), ret.getInt("y"), ret.getInt("z")), sp.level().getGameTime());
        }
    }

    private static void enter(ServerPlayer sp, BlockPos origin) {
        ServerLevel dst = sp.server.getLevel(KEY);
        if (dst == null) {
            return;
        }
        CompoundTag ret = new CompoundTag();
        ret.putString("dim", sp.level().dimension().location().toString());
        ret.putInt("x", origin.getX());
        ret.putInt("y", origin.getY());
        ret.putInt("z", origin.getZ());
        sp.getPersistentData().put(TAG_RETURN, ret);
        NullRun run = startRun(dst, sp, origin.getX(), origin.getZ());
        sp.getPersistentData().putLong(TAG_FELL, run.startId());
        double x = run.sx + 0.5D;
        double z = run.sz + 0.5D;
        sp.level().playSound(null, sp.blockPosition(), SoundEvents.PORTAL_TRAVEL, SoundSource.PLAYERS, 0.4F, 0.5F);
        sp.teleportTo(dst, x, PATH_Y + ARRIVE_DROP, z, sp.getYRot(), sp.getXRot());
        sp.fallDistance = 0.0F;
        sp.setDeltaMovement(0.0D, -0.3D, 0.0D);
        sp.hurtMarked = true;
        arrived(sp);
        dst.playSound(null, BlockPos.containing(x, PATH_Y, z), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 2.0F, 0.5F);
    }

    /**
     * The road from an arrival point: joined while it is still being travelled, rebuilt once its
     * zone has been used.
     */
    private static NullRun startRun(ServerLevel dst, ServerPlayer sp, int sx, int sz) {
        NullWorldData data = NullWorldData.get(dst);
        // every entry starts over: all roads are taken down and one new road is built, except
        // the ones other players are still on in here
        java.util.Set<Long> busy = new java.util.HashSet<>();
        for (ServerPlayer other : dst.players()) {
            if (other != sp && other.getPersistentData().contains(TAG_RUN)) {
                busy.add(other.getPersistentData().getLong(TAG_RUN));
            }
        }
        for (NullRun old : new ArrayList<>(data.runs)) {
            if (busy.contains(old.startId())) {
                continue;
            }
            old.clear(dst);
            data.runs.remove(old);
            data.opened.remove(old.zoneId());
            data.spawned.remove(old.zoneId());
            OPENED_AT.remove(old.zoneId());
        }
        NullRun run = data.runByStart(id(sx, sz));
        if (run == null) {
            run = NullRun.create(dst, sp.getRandom(), sx, sz);
            data.runs.add(run);
        }
        data.setDirty();
        sp.getPersistentData().putLong(TAG_RUN, run.startId());
        sp.getPersistentData().putLong(TAG_CHECKPOINT, BlockPos.asLong(run.sx, PATH_Y, run.sz));
        NullGauntlet.reset(sp);
        return run;
    }

    /** Relics left behind by a road that was taken down are gone with it. */
    @SubscribeEvent
    public static void onPickup(net.minecraftforge.event.entity.player.EntityItemPickupEvent event) {
        ItemEntity it = event.getItem();
        if (!it.getPersistentData().contains(TAG_SECTOR) || !(it.level() instanceof ServerLevel sl)) {
            return;
        }
        long id = it.getPersistentData().getLong(TAG_SECTOR);
        for (NullRun r : NullWorldData.get(sl).runs) {
            if (r.zoneId() == id) {
                if (!com.hmbre.item.RelicLock.mayTake(event.getEntity(), it.getItem())) {
                    event.setCanceled(true);
                }
                return;
            }
        }
        event.setCanceled(true);
        it.discard();
    }

    private static final String TAG_FELL = "hmbreFellIn";

    /**
     * A relic lying at the end of the road {@code player} is on, as opposed to one from anywhere
     * else. Only for someone who fell through a rift to get there.
     */
    public static boolean isRelic(ItemEntity it, ServerPlayer player) {
        CompoundTag tag = it.getPersistentData();
        NullRun run = runOf(player);
        return run != null && tag.contains(TAG_SECTOR) && tag.getLong(TAG_SECTOR) == run.zoneId()
                && player.getPersistentData().contains(TAG_FELL)
                && player.getPersistentData().getLong(TAG_FELL) == run.startId();
    }

    /** One that this world itself has laid out. */
    public static boolean isLaidOut(ItemEntity it, ServerLevel level) {
        return isNullWorld(level) && it.getPersistentData().contains(TAG_SECTOR)
                && NullWorldData.get(level).runs.stream()
                        .anyMatch(r -> r.zoneId() == it.getPersistentData().getLong(TAG_SECTOR));
    }

    private static void tickInside(ServerPlayer sp) {
        ServerLevel level = (ServerLevel) sp.level();
        NullRun run = runOf(sp);
        if (run == null) {
            // here without a road (older save): one starts under the player
            run = startRun(level, sp, sp.getBlockX(), sp.getBlockZ());
            DefenseManager.expectTeleport(sp);
            sp.teleportTo(run.sx + 0.5D, PATH_Y + ARRIVE_DROP, run.sz + 0.5D);
            sp.fallDistance = 0.0F;
            arrived(sp);
            return;
        }
        CompoundTag tag = sp.getPersistentData();
        if (sp.getY() < PATH_Y - FALL_LIMIT) {
            // fell off the road: back to the last safe spot
            // the road there may have been deleted or broken up since: the nearest solid floor
            // at or before that point is used
            BlockPos cp = BlockPos.of(tag.getLong(TAG_CHECKPOINT));
            BlockPos safe = run.safeSpot(level, run.project(cp.getX() + 0.5D, cp.getZ() + 0.5D));
            tag.putLong(TAG_CHECKPOINT, safe.asLong());
            DefenseManager.expectTeleport(sp);
            sp.teleportTo(safe.getX() + 0.5D, safe.getY() + 0.05D, safe.getZ() + 0.5D);
            sp.setDeltaMovement(Vec3.ZERO);
            sp.fallDistance = 0.0F;
            arrived(sp);
            sp.hurt(sp.damageSources().fellOutOfWorld(), 3.0F);
            level.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 1.0F, 0.5F);
        } else if (sp.tickCount % 10 == 0 && sp.onGround() && sp.getY() > PATH_Y - 0.3D && sp.getY() < PATH_Y + 2.5D
                && run.distanceToRoad(sp.getX(), sp.getZ()) < 1.6D) {
            tag.putLong(TAG_CHECKPOINT, sp.blockPosition().asLong());
        }
        NullGauntlet.tick(sp, level, run);
        if (sp.tickCount % 5 != 0) {
            return;
        }
        NullWorldData data = NullWorldData.get(level);
        List<BlockPos> near = sectorsNear(level, sp.getX(), sp.getZ(), 260.0D);
        for (BlockPos c : near) {
            long id = c.asLong();
            double dx = sp.getX() - (c.getX() + 0.5D);
            double dz = sp.getZ() - (c.getZ() + 0.5D);
            double d2 = dx * dx + dz * dz;
            if (data.opened.contains(id)) {
                continue;
            }
            if (d2 > 48.0D * 48.0D) {
                continue;
            }
            if (!data.spawned.contains(id)) {
                spawnRelics(level, c, id);
                data.spawned.add(id);
                data.setDirty();
            } else if (sp.tickCount % 20 == 0 && countRelics(level, c, id) == 0) {
                // both relics taken: the way back opens
                data.opened.add(id);
                data.setDirty();
                OPENED_AT.put(id, level.getGameTime());
                level.playSound(null, c.above(), SoundEvents.END_PORTAL_SPAWN, SoundSource.PLAYERS, 1.2F, 0.6F);
            }
        }
        if (sp.tickCount % 10 == 0) {
            NullWorldPacket.Run info = new NullWorldPacket.Run(run.zx, run.zz, run.d0, run.reached ? (byte) 2 : (byte) 1);
            int[] xs = new int[near.size()];
            int[] zs = new int[near.size()];
            byte[] fl = new byte[near.size()];
            for (int i = 0; i < near.size(); i++) {
                BlockPos c = near.get(i);
                xs[i] = c.getX();
                zs[i] = c.getZ();
                fl[i] = (byte) (!data.opened.contains(c.asLong()) ? 0 : armed(level, c.asLong()) ? 2 : 1);
            }
            ModPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> sp), new NullWorldPacket(xs, zs, fl, info));
        }
    }

    private static void spawnRelics(ServerLevel level, BlockPos c, long id) {
        ItemStack[] relics = {new ItemStack(HmbItems.OVERRIDE.get()), new ItemStack(HmbItems.FIREWALL.get())};
        for (int i = 0; i < relics.length; i++) {
            ItemEntity it = new ItemEntity(level, c.getX() + 0.5D + (i == 0 ? -1.6D : 1.6D), PATH_Y + 1.6D,
                    c.getZ() + 0.5D, relics[i]);
            it.setNoGravity(true);
            it.setDeltaMovement(Vec3.ZERO);
            it.setUnlimitedLifetime();
            it.setNoPickUpDelay();
            it.setInvulnerable(true);
            it.getPersistentData().putLong(TAG_SECTOR, id);
            level.addFreshEntity(it);
        }
    }

    private static int countRelics(ServerLevel level, BlockPos c, long id) {
        AABB box = new AABB(c.getX(), PATH_Y, c.getZ(), c.getX() + 1, PATH_Y + 1, c.getZ() + 1).inflate(SECTOR_HALF + 3, 12, SECTOR_HALF + 3);
        int n = 0;
        for (ItemEntity it : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (it.getPersistentData().getLong(TAG_SECTOR) == id) {
                n++;
            }
        }
        return n;
    }

    /** Back to the Null in the world the player came from. */
    private static void leave(ServerPlayer sp) {
        MinecraftServer server = sp.server;
        CompoundTag ret = sp.getPersistentData().getCompound(TAG_RETURN);
        ServerLevel dst = null;
        BlockPos o;
        if (ret.contains("dim")) {
            dst = server.getLevel(ResourceKey.create(Registries.DIMENSION, new ResourceLocation(ret.getString("dim"))));
            o = new BlockPos(ret.getInt("x"), ret.getInt("y"), ret.getInt("z"));
        } else {
            o = server.overworld().getSharedSpawnPos();
        }
        if (dst == null) {
            dst = server.overworld();
        }
        // land beside the rift, never in it
        int x = o.getX() + 7;
        int z = o.getZ();
        dst.getChunk(x >> 4, z >> 4);
        int y = Math.max(dst.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), o.getY());
        sp.getPersistentData().remove(TAG_RETURN);
        sp.level().playSound(null, sp.blockPosition(), SoundEvents.PORTAL_TRAVEL, SoundSource.PLAYERS, 0.4F, 0.6F);
        sp.teleportTo(dst, x + 0.5D, y, z + 0.5D, sp.getYRot(), sp.getXRot());
        sp.fallDistance = 0.0F;
        arrived(sp);
        dst.playSound(null, BlockPos.containing(x, y, z), SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 2.0F, 0.5F);
    }
}
