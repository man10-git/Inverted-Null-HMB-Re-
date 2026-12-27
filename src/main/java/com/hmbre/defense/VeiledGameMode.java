package com.hmbre.defense;

import com.hmbre.util.RawReflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.function.Supplier;

/**
 * Shows a protected player as a spectator to the code of an attacker, and to nobody else.
 *
 * <p>An attacker that keeps a life of its own for each player never comes to the damage the game
 * would let us refuse, but whom it strikes it still asks the game: spectators are nobody's target.
 * The question can be put in two ways. Asked through a method, the caller is looked at. Read from the
 * field there is no caller to see, so while the veil is up the field holds the answer meant for
 * attackers, and the game's own code in this class works with the true mode.</p>
 */
final class VeiledGameMode extends ServerPlayerGameMode {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private GameType real;
    private boolean veiled;
    private int inside;

    private VeiledGameMode(ServerPlayer player, ServerPlayerGameMode was) throws ReflectiveOperationException {
        super(player);
        for (Field f : RawReflect.fields(ServerPlayerGameMode.class)) {
            if (!Modifier.isStatic(f.getModifiers())) {
                f.set(this, f.get(was));
            }
        }
        real = gameModeForPlayer;
    }

    /** Puts the veil up or takes it down. The player's true mode is the same before and after. */
    static void set(ServerPlayer player, boolean veiled) {
        if (!(player.gameMode instanceof VeiledGameMode) && veiled) {
            if (player.gameMode.getClass() != ServerPlayerGameMode.class) {
                return; // somebody else's: not ours to replace
            }
            try {
                player.gameMode = new VeiledGameMode(player, player.gameMode);
            } catch (ReflectiveOperationException e) {
                return;
            }
        }
        if (player.gameMode instanceof VeiledGameMode v && v.veiled != veiled) {
            v.veiled = veiled;
            v.show();
        }
    }

    private void show() {
        if (inside == 0) {
            gameModeForPlayer = veiled ? GameType.SPECTATOR : real;
        }
    }

    private <T> T truly(Supplier<T> work) {
        if (inside++ == 0) {
            gameModeForPlayer = real;
        }
        try {
            return work.get();
        } finally {
            if (--inside == 0) {
                real = gameModeForPlayer;
                show();
            }
        }
    }

    private void truly(Runnable work) {
        truly(() -> {
            work.run();
            return null;
        });
    }

    @Override
    public GameType getGameModeForPlayer() {
        GameType now = inside > 0 ? gameModeForPlayer : real;
        return veiled && now != GameType.SPECTATOR && askedByAttacker() ? GameType.SPECTATOR : now;
    }

    /** Set while a command of a player is carried out: what they ask for themselves is no attack. */
    private static ServerPlayer commander;

    /** @param player whose command begins, or null when it is over */
    static void command(ServerPlayer player) {
        commander = player;
    }

    /** Only who asks counts: the game may itself be running inside something of the attacker's. */
    private boolean askedByAttacker() {
        if (commander == player && WALKER.walk(frames -> frames.anyMatch(f ->
                f.getDeclaringClass() == net.minecraft.commands.Commands.class))) {
            return false;
        }
        return WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .dropWhile(c -> c == VeiledGameMode.class)
                .limit(8)
                .collect(new AskerCollector())).attacker();
    }

    /** The first class behind the question: past isSpectator and the game's ready-made filters. */
    private static final class AskerCollector implements java.util.stream.Collector<Class<?>, AskerCollector, AskerCollector> {
        private boolean asked;
        private Class<?> who;

        private void next(Class<?> c) {
            if (who != null) {
                return;
            }
            if (!asked && c == ServerPlayer.class) {
                asked = true; // isSpectator itself
            } else if (c != net.minecraft.world.entity.EntitySelector.class && !c.getName().startsWith("java.")) {
                who = c;
            }
            asked = true;
        }

        boolean attacker() {
            return who != null && Attackers.isAttacker(who);
        }

        @Override
        public Supplier<AskerCollector> supplier() {
            return AskerCollector::new;
        }

        @Override
        public java.util.function.BiConsumer<AskerCollector, Class<?>> accumulator() {
            return AskerCollector::next;
        }

        @Override
        public java.util.function.BinaryOperator<AskerCollector> combiner() {
            return (a, b) -> a;
        }

        @Override
        public java.util.function.Function<AskerCollector, AskerCollector> finisher() {
            return java.util.function.Function.identity();
        }

        @Override
        public java.util.Set<Characteristics> characteristics() {
            return java.util.Set.of(Characteristics.IDENTITY_FINISH);
        }
    }

    // ------------------------------------------------------------------ the game's own work

    @Override
    public boolean changeGameModeForPlayer(GameType type) {
        return truly(() -> super.changeGameModeForPlayer(type));
    }

    @Override
    protected void setGameModeForPlayer(GameType type, GameType previous) {
        truly(() -> super.setGameModeForPlayer(type, previous));
    }

    @Override
    public boolean isSurvival() {
        return truly(() -> super.isSurvival());
    }

    @Override
    public boolean isCreative() {
        return truly(() -> super.isCreative());
    }

    @Override
    public void tick() {
        truly(() -> super.tick());
    }

    @Override
    public void handleBlockBreakAction(BlockPos pos, ServerboundPlayerActionPacket.Action action,
                                       Direction side, int height, int sequence) {
        truly(() -> super.handleBlockBreakAction(pos, action, side, height, sequence));
    }

    @Override
    public void destroyAndAck(BlockPos pos, int sequence, String what) {
        truly(() -> super.destroyAndAck(pos, sequence, what));
    }

    @Override
    public boolean destroyBlock(BlockPos pos) {
        return truly(() -> super.destroyBlock(pos));
    }

    @Override
    public InteractionResult useItem(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand) {
        return truly(() -> super.useItem(player, level, stack, hand));
    }

    @Override
    public InteractionResult useItemOn(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                       BlockHitResult hit) {
        return truly(() -> super.useItemOn(player, level, stack, hand, hit));
    }
}
