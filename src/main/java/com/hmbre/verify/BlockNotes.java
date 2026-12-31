package com.hmbre.verify;

import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What a boss has done to the ground. Its mod may write down each block it changed, to put it back
 * at the end of the fight. That end does not come when the boss is erased, and the notes go with it:
 * so the blocks are put back here first.
 *
 * <p>A note is a position with two states. Which of them the world has now is seen by looking; the
 * other one is what was there before. Only blocks that still are as the boss left them are touched.</p>
 */
final class BlockNotes {

    private static final int PER_TICK = 2048;

    private record Note(ServerLevel level, BlockPos pos, BlockState first, BlockState second) {}

    private record Change(ServerLevel level, BlockPos pos, BlockState from, BlockState to) {}

    /** Server thread only. */
    private static final long WAITING_AT =
            com.hmbre.agent.Vault.Cell.<ArrayDeque<Change>>lay(new ArrayDeque<Change>());

    private static com.hmbre.agent.Vault.Cell<ArrayDeque<Change>> WAITING() {
        return new com.hmbre.agent.Vault.Cell<>(WAITING_AT);
    }

    private static final ClassValue<Field[]> PARTS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            return Arrays.stream(RawReflect.fields(type)).filter(f -> !Modifier.isStatic(f.getModifiers())
                    && (f.getType() == BlockPos.class || f.getType() == BlockState.class)).toArray(Field[]::new);
        }
    };

    private final List<Note> notes = new ArrayList<>();

    void add(ServerLevel level, Object record) {
        if (level == null || record == null) {
            return;
        }
        BlockPos pos = null;
        List<BlockState> states = new ArrayList<>(2);
        for (Field f : PARTS.get(record.getClass())) {
            Object v = CoreEraser.get(f, record);
            if (v instanceof BlockPos p) {
                pos = p.immutable();
            } else if (v instanceof BlockState s) {
                states.add(s);
            }
        }
        if (pos != null && states.size() == 2 && states.get(0) != states.get(1)) {
            notes.add(new Note(level, pos, states.get(0), states.get(1)));
        }
    }

    void putBack() {
        int first = 0;
        int second = 0;
        for (Note n : notes) {
            if (n.level.isLoaded(n.pos)) {
                BlockState now = n.level.getBlockState(n.pos);
                first += now == n.first ? 1 : 0;
                second += now == n.second ? 1 : 0;
            }
        }
        if (first == second) {
            return; // nothing says which is which
        }
        for (Note n : notes) {
            WAITING().get().add(first > second ? new Change(n.level, n.pos, n.first, n.second)
                    : new Change(n.level, n.pos, n.second, n.first));
        }
    }

    static void tick() {
        for (int i = Math.min(PER_TICK, WAITING().get().size()); i > 0; i--) {
            Change c = WAITING().get().poll();
            if (!c.level.isLoaded(c.pos)) {
                WAITING().get().add(c); // when somebody comes there
            } else if (c.level.getBlockState(c.pos) == c.from) {
                c.level.setBlock(c.pos, c.to, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
    }

    static void clear() {
        WAITING().get().clear();
    }
}
