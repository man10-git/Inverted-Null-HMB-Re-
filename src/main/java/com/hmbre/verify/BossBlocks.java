package com.hmbre.verify;

import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.forgespi.locating.IModFile;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The part of a boss that is made of blocks.
 *
 * <p>A mod may keep its boss in a record and show it in the world as blocks, set again whenever one is
 * missing. Such a block stands where the record says, belongs to the same mod, and is nothing a player
 * could have placed: there is no item for it. Once the record is nobody's the blocks are only left
 * over, and are taken away.</p>
 */
final class BossBlocks {

    private static final int MOST = 64;
    private static final int MOST_LISTED = 1024;
    /** Gone for this long: its mod does not set it again. */
    private static final int CLEAR_TICKS = 40;
    private static final int LIMIT_TICKS = 200;
    /** A mod may protect its blocks for a moment longer than it keeps the boss. */
    private static final int PATIENCE = 5;

    private static final ClassValue<Field[]> PLACES = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = type; c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
                Arrays.stream(RawReflect.fields(c)).filter(f -> !Modifier.isStatic(f.getModifiers())
                        && f.getType() == BlockPos.class).forEach(out::add);
            }
            return out.toArray(new Field[0]);
        }
    };

    private static final class Job {
        final ServerLevel level;
        final Set<BlockPos> blocks;
        final Set<String> mods;
        int age;
        int clear;

        Job(ServerLevel level, Set<BlockPos> blocks, Set<String> mods) {
            this.level = level;
            this.blocks = blocks;
            this.mods = mods;
        }
    }

    /** Server thread only. */
    private static final long JOBS_AT = com.hmbre.agent.Vault.Cell.<List<Job>>lay(new ArrayList<Job>());

    private static com.hmbre.agent.Vault.Cell<List<Job>> JOBS() {
        return new com.hmbre.agent.Vault.Cell<>(JOBS_AT);
    }

    private BossBlocks() {}

    /** The places a record states. */
    static Set<BlockPos> placesIn(Object record) {
        Set<BlockPos> out = new LinkedHashSet<>();
        for (Field f : PLACES.get(record.getClass())) {
            if (CoreEraser.get(f, record) instanceof BlockPos p) {
                out.add(p.immutable());
            }
        }
        return out;
    }

    /** The places on the lists of a record. */
    private static Set<BlockPos> listedIn(Object record) {
        Set<BlockPos> out = new LinkedHashSet<>();
        for (Class<?> c = record.getClass(); c != null && !CoreEraser.foreign(c); c = c.getSuperclass()) {
            for (Field f : RawReflect.fields(c)) {
                Object v = Modifier.isStatic(f.getModifiers()) ? null : CoreEraser.get(f, record);
                Object[] all = v instanceof java.util.Map<?, ?> map ? map.keySet().toArray()
                        : v instanceof java.util.Collection<?> list ? list.toArray() : v instanceof Object[] array ? array : new Object[0];
                for (Object o : all) {
                    if (o instanceof BlockPos p && out.size() < MOST_LISTED) {
                        out.add(p.immutable());
                    }
                }
            }
        }
        return out;
    }

    /**
     * To be called while a record that is known to be nothing but the boss still has its lists: what
     * its mod has set at the places on them belongs to the boss, whether there is an item for it or not.
     */
    static void takeListed(ServerLevel level, Object record) {
        Set<String> mods = modsOf(record.getClass());
        Set<BlockPos> theirs = listedIn(record);
        theirs.removeIf(p -> !level.isLoaded(p) || !belongs(level.getBlockState(p), mods));
        if (!theirs.isEmpty()) {
            JOBS().get().add(new Job(level, theirs, mods));
        }
    }

    static Set<String> modsOf(Class<?> member) {
        Set<String> out = new LinkedHashSet<>();
        for (IModFile file : OwnerClasses.files(member)) {
            file.getModInfos().stream().map(IModInfo::getModId).forEach(out::add);
        }
        return out;
    }

    private static boolean belongs(BlockState state, Set<String> mods) {
        return !state.isAir() && mods.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
    }

    private static boolean isPart(ServerLevel level, BlockPos pos, Set<String> mods) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return belongs(state, mods) && state.getBlock().asItem() == Items.AIR;
    }

    /** The boss's blocks at the places its record states, and those they are joined to. */
    private static Set<BlockPos> partsAt(ServerLevel level, Set<BlockPos> places, Set<String> mods) {
        Set<BlockPos> out = new LinkedHashSet<>();
        ArrayDeque<BlockPos> next = new ArrayDeque<>();
        for (BlockPos p : places) {
            next.add(p);
            next.add(p.below()); // it may state where the boss stands
        }
        while (!next.isEmpty() && out.size() < MOST) {
            BlockPos p = next.poll();
            if (!out.contains(p) && isPart(level, p, mods)) {
                out.add(p);
                for (Direction d : Direction.values()) {
                    next.add(p.relative(d));
                }
            }
        }
        return out;
    }

    /** Whether a record has blocks for a body in this level. */
    static boolean standsFor(ServerLevel level, Object record) {
        Set<BlockPos> places = placesIn(record);
        return !places.isEmpty() && !partsAt(level, places, modsOf(record.getClass())).isEmpty();
    }

    /** To be called while the record still says where; what is found goes once it does not any more. */
    static void take(MinecraftServer server, Object record, ServerLevel filedIn) {
        Set<BlockPos> places = placesIn(record);
        if (places.isEmpty()) {
            return;
        }
        Set<String> mods = modsOf(record.getClass());
        boolean says = false;
        for (ServerLevel level : server.getAllLevels()) {
            if (BodilessBosses.isIn(record, level)) {
                says = true;
                take(level, places, mods);
            }
        }
        if (!says && filedIn != null) {
            take(filedIn, places, mods);
        }
    }

    private static void take(ServerLevel level, Set<BlockPos> places, Set<String> mods) {
        Set<BlockPos> parts = partsAt(level, places, mods);
        if (!parts.isEmpty()) {
            JOBS().get().add(new Job(level, parts, mods));
        }
        letGo(level, places, mods);
    }

    /** One block that is known to be the boss, whatever it is. */
    static void takeOne(ServerLevel level, BlockPos pos, Set<String> mods) {
        if (level.isLoaded(pos) && belongs(level.getBlockState(pos), mods)) {
            JOBS().get().add(new Job(level, Set.of(pos.immutable()), mods));
        }
        letGo(level, Set.of(pos), mods);
    }

    /** The chunks its mod keeps loaded for it; the game would do so for ever. */
    private static void letGo(ServerLevel level, Set<BlockPos> places, Set<String> mods) {
        for (String mod : mods) {
            if (!ModList.get().isLoaded(mod)) {
                continue;
            }
            for (BlockPos owner : places) {
                for (BlockPos p : places) {
                    ChunkPos at = new ChunkPos(p);
                    for (int i = 0; i < 18; i++) {
                        ForgeChunkManager.forceChunk(level, mod, owner, at.x + i / 2 % 3 - 1, at.z + i / 6 - 1,
                                false, i % 2 == 0);
                    }
                }
            }
        }
    }

    static void tick() {
        for (Iterator<Job> it = JOBS().get().iterator(); it.hasNext(); ) {
            Job job = it.next();
            job.age++;
            boolean left = false;
            for (BlockPos p : job.blocks) {
                if (job.level.isLoaded(p) && belongs(job.level.getBlockState(p), job.mods)) {
                    left = true;
                    remove(job.level, p, job.age > PATIENCE);
                }
            }
            job.clear = left ? 0 : job.clear + 1;
            if (job.clear >= CLEAR_TICKS || job.age >= LIMIT_TICKS) {
                it.remove();
            }
        }
    }

    private static void remove(ServerLevel level, BlockPos pos, boolean refused) {
        BlockState air = Blocks.AIR.defaultBlockState();
        level.setBlock(pos, air, Block.UPDATE_ALL);
        if (!refused || level.getBlockState(pos).isAir()) {
            return;
        }
        // the way through the chunk is watched by its mod, and nobody lifts that any more
        LevelChunk chunk = level.getChunkAt(pos);
        chunk.removeBlockEntity(pos);
        chunk.getSection(chunk.getSectionIndex(pos.getY()))
                .setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, air);
        chunk.setUnsaved(true);
        level.getChunkSource().blockChanged(pos);
        level.getChunkSource().getLightEngine().checkBlock(pos);
    }

    static void clear() {
        JOBS().get().clear();
    }
}
