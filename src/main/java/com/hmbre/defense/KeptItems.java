package com.hmbre.defense;

import com.hmbre.util.LoadedClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.core.NonNullList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * FIREWALL and OVERRIDE stay with whoever has them. A mod that turns them into something else, or
 * takes them, would end the defence before it starts.
 *
 * <p>Whoever moves an item asks the inventory to; that is where it is seen. A player clicking,
 * throwing or typing a command is the game's own code asking, between two ticks. While the world
 * ticks, and at any time from a thread of its own, another mod's code is refused, and what was changed
 * without asking at all, inside the stack or behind the list, is put back. A mod that takes the stacks
 * straight out of the list then gets copies: what it does to them changes nothing. With the inventory
 * defense on this holds for every item. On the client the same is refused, or the hand would seem empty
 * there and could not use what it holds. A forced death of a protected player takes nothing.</p>
 */
public final class KeptItems {

    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Field INNER = inner();
    private static Thread ticking;
    private static Thread clientTicking;
    private static Thread clientThread;
    private static boolean warned;

    private KeptItems() {}

    private static Field inner() {
        for (Field f : RawReflect.fields(NonNullList.class)) {
            if (f.getType() == List.class && !Modifier.isStatic(f.getModifiers())) {
                RawReflect.open(f);
                return f;
            }
        }
        return null;
    }

    private static boolean kept(ItemStack stack) {
        return KeptStack.is(stack);
    }

    /** What an inventory keeps its stacks in. */
    private static final class Guarded extends AbstractList<ItemStack> {
        final List<ItemStack> in;
        final Player owner;

        Guarded(List<ItemStack> in, Player owner) {
            this.in = in;
            this.owner = owner;
        }

        /** Another mod's hand in it could not be the player's doing now. */
        private boolean meddling() {
            Thread me = Thread.currentThread();
            if (owner instanceof ServerPlayer sp) {
                return me == ticking || !sp.server.isSameThread();
            }
            return me == clientTicking || clientThread != null && me != clientThread;
        }

        private boolean locked() {
            DefenseState st = owner instanceof ServerPlayer sp ? DefenseManager.get(sp) : null;
            return st != null && st.inventoryLock;
        }

        /** Told the player when the world has ticked: the culprit may be on any thread. */
        private volatile boolean refused;

        @Override
        public ItemStack get(int i) {
            ItemStack now = read(i);
            return !now.isEmpty() && (kept(now) || locked()) && askedByAMod() ? now.copy() : now;
        }

        private ItemStack read(int i) {
            ItemStack now = in.get(i);
            if (kept(now) && !KeptStack.own(now)) {
                now = own(i, now);
            }
            Record r = records.isEmpty() || looking || !(owner instanceof ServerPlayer sp) || !sp.server.isSameThread() ? null : records.get(i);
            if (r != null && (now != r.stack || rawItem(now) != r.was.getItem())) {
                look(i, ticking != null); // changed since: whoever asks is to get the right one
                return in.get(i);
            }
            return now;
        }

        /** Puts one that answers for itself in the place of an ordinary one. */
        private ItemStack own(int i, ItemStack now) {
            ItemStack kept = KeptStack.of(now);
            in.set(i, kept);
            records.computeIfPresent(i, (k, r) -> r.stack == now ? new Record(kept, r.was) : r);
            return kept;
        }

        @Override
        public int size() {
            return in.size();
        }

        @Override
        public ItemStack set(int i, ItemStack given) {
            ItemStack now = KeptStack.of(given);
            boolean inTick = Thread.currentThread() == (owner.level().isClientSide ? clientTicking : ticking);
            if (inTick && !looking && records.containsKey(i)) {
                look(i, true); // emptied first and then cleared: it was there
            }
            ItemStack have = in.get(i);
            if (now != have && !have.isEmpty() && locked() && otherMod()
                    && !(ItemStack.isSameItemSameTags(have, now) && now.getCount() >= have.getCount())) {
                refused = true;
                return have.copy();
            }
            boolean other = false;
            if (!have.isEmpty() && !now.is(have.getItem())) {
                if (now.isEmpty() && dying(owner)) {
                    return have.copy();
                }
                if (kept(have) && (other = otherMod()) && (inTick || meddling())) {
                    refused = true;
                    return have.copy();
                }
            }
            if (!other) {
                records.remove(i); // asked for by the game; another mod's move is looked at later
            }
            ItemStack old = in.set(i, now);
            if (kept(now) && !owner.level().isClientSide) {
                records.put(i, new Record(now, now.copy()));
            }
            return old;
        }

        final Map<Integer, Record> records = new ConcurrentHashMap<>();

        /** Finds what changed without this list being asked. */
        void look(boolean inTick) {
            if (refused) {
                refused = false;
                if (owner instanceof ServerPlayer player) {
                    FirewallReport.interference(player, "Inventory.setItem()");
                }
            }
            for (int i = 0; i < in.size(); i++) {
                look(i, inTick);
            }
        }

        private boolean looking;

        private void look(int i, boolean inTick) {
            looking = true;
            try {
                ItemStack now = in.get(i);
                if (kept(now) && !KeptStack.own(now)) {
                    now = own(i, now);
                }
                Record r = records.get(i);
                if (kept(now)) {
                    if (r == null || r.stack != now || !ItemStack.matches(r.was, now)) {
                        records.put(i, new Record(now, now.copy()));
                    }
                    return;
                }
                if (r == null) {
                    return;
                }
                records.remove(i);
                boolean usedUp = r.stack == now && now.isEmpty() && !inTick && rawItem(now) == r.was.getItem();
                if (usedUp || has(owner, r.was)
                        || !owner.level().isClientSide && !protects(owner)) {
                    return; // an item frame took it, or it lies somewhere else
                }
                ItemStack back = r.was.copy();
                in.set(i, back);
                records.put(i, new Record(back, back.copy()));
                if (owner instanceof ServerPlayer player) {
                    FirewallReport.interference(player, "Inventory.setItem()");
                }
            } finally {
                looking = false;
            }
        }
    }

    private record Record(ItemStack stack, ItemStack was) {}

    private static Object rawItem(ItemStack stack) {
        return KeptStack.raw(stack);
    }

    private static boolean dying(Player player) {
        DefenseState st = player instanceof ServerPlayer sp ? DefenseManager.get(sp) : null;
        return st != null && (st.dying || player.dead || player.isDeadOrDying());
    }

    /** An ordinary death takes everything along. */
    private static boolean protects(Player player) {
        return player instanceof ServerPlayer sp && DefenseManager.get(sp) != null || !player.isDeadOrDying() && !player.isRemoved();
    }

    /** A mod does this of its own accord: no command, and nothing the player's client asked for. */
    static boolean pushedByAMod() {
        return otherMod() && STACK.walk(s -> s.noneMatch(f ->
                f.getDeclaringClass() == net.minecraft.commands.Commands.class
                        || f.getDeclaringClass() == net.minecraft.server.network.ServerGamePacketListenerImpl.class));
    }

    private static boolean otherMod() {
        return STACK.walk(s -> s.anyMatch(f -> LoadedClasses.isOfAMod(f.getDeclaringClass())));
    }

    /** Whether a mod wants the stack: it asks the list, or the player whose list it is. */
    private static boolean askedByAMod() {
        return STACK.walk(s -> s.filter(f -> !passesOn(f))
                .findFirst().map(f -> LoadedClasses.isOfAMod(f.getDeclaringClass())).orElse(false));
    }

    /** Only hands over the stack; the game's code that fills or empties the inventory is not meant. */
    private static boolean passesOn(StackWalker.StackFrame f) {
        Class<?> c = f.getDeclaringClass();
        return c.getClassLoader() == null || c == NonNullList.class || c == Guarded.class || c == KeptItems.class
                || f.getMethodType().returnType() == ItemStack.class && !LoadedClasses.isOfAMod(c)
                && (Inventory.class.isAssignableFrom(c) || net.minecraft.world.entity.LivingEntity.class.isAssignableFrom(c));
    }

    private static NonNullList<?>[] lists(Inventory inv) {
        return new NonNullList<?>[]{inv.items, inv.armor, inv.offhand};
    }

    @SuppressWarnings("unchecked")
    public static void guard(Player player) {
        if (INNER == null) {
            return;
        }
        for (NonNullList<?> list : lists(player.getInventory())) {
            try {
                List<ItemStack> in = (List<ItemStack>) INNER.get(list);
                if (!(in instanceof Guarded g)) {
                    INNER.set(list, new Guarded(in, player));
                } else if (g.owner != player) {
                    INNER.set(list, new Guarded(g.in, player)); // respawned with the old one's things
                }
            } catch (Throwable t) {
                if (!warned) {
                    warned = true;
                }
            }
        }
    }

    /** What lies in the menu that is open, and what the mouse holds. */
    private static void own(Player player) {
        net.minecraft.world.inventory.AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) {
            return;
        }
        ItemStack carried = menu.getCarried();
        if (KeptStack.of(carried) != carried) {
            menu.setCarried(KeptStack.of(carried));
        }
        for (Slot slot : menu.slots) {
            if (slot.container instanceof Inventory) {
                continue;
            }
            ItemStack in = slot.getItem();
            if (KeptStack.of(in) != in) {
                slot.set(KeptStack.of(in));
            }
        }
    }

    /** The world starts to tick. */
    static void begin(MinecraftServer server) {
        ticking = null;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            guard(player);
            own(player);
            look(player);
        }
        ticking = Thread.currentThread();
    }

    /** The world has ticked. */
    static void end(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            look(player);
        }
        ticking = null;
    }

    public static void look(ServerPlayer player) {
        for (NonNullList<?> list : lists(player.getInventory())) {
            try {
                if (INNER.get(list) instanceof Guarded g) {
                    g.look(ticking != null);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * The client's world ticks from here to {@link #clientTicked}. The player's own clicks and what the
     * server says come outside of that, so whatever empties a stack in between is a mod.
     */
    public static void clientTicks(Player player) {
        own(player);
        clientTicking = clientThread = Thread.currentThread();
        clientGuarded(player, g -> {
            g.records.clear();
            g.look(true);
        });
    }

    public static void clientTicked(Player player) {
        if (clientTicking == null) {
            return; // paused, or the player was not ticked
        }
        clientTicking = null;
        clientGuarded(player, g -> {
            g.look(true);
            g.records.clear();
        });
    }

    private static void clientGuarded(Player player, java.util.function.Consumer<Guarded> then) {
        for (NonNullList<?> list : lists(player.getInventory())) {
            try {
                if (INNER.get(list) instanceof Guarded g) {
                    then.accept(g);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Thrown away on purpose. */
    static void thrown(ServerPlayer player, ItemStack what) {
        for (NonNullList<?> list : lists(player.getInventory())) {
            try {
                if (INNER.get(list) instanceof Guarded g) {
                    g.records.values().removeIf(r -> r.was.is(what.getItem()));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean has(Player player, ItemStack what) {
        if (player.containerMenu.getCarried().is(what.getItem())) {
            return true;
        }
        for (Slot slot : player.containerMenu.slots) {
            if (slot.getItem().is(what.getItem())) {
                return true;
            }
        }
        for (NonNullList<?> list : lists(player.getInventory())) {
            for (Object s : list) {
                if (s instanceof ItemStack stack && stack.is(what.getItem())) {
                    return true;
                }
            }
        }
        return false;
    }
}
