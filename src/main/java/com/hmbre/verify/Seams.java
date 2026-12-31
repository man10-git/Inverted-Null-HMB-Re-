package com.hmbre.verify;

import com.hmbre.agent.AgentBridge;
import com.hmbre.agent.BodyGuard;
import com.hmbre.agent.Vault;
import com.hmbre.network.ModPackets;
import com.hmbre.network.SeamPacket;
import com.hmbre.util.LiveStack;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.PoolReader;
import com.hmbre.util.RawReflect;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.PacketDistributor;

import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Some bosses are no thing that could be taken away. What they are is a few numbers in the variables of
 * a method that never returns, with copies everywhere, and any copy that is changed is put right again.
 * But numbers do nothing. To put a body into the world, to take an item out of it or to hold a player,
 * their mod has to be asked by the game, and it has written those questions into the game's own classes.
 *
 * <p>So this does not look for the boss but for the seam between the game and its mod. A body that was
 * erased is brought back: at that moment the way there lies open on the stack, and the first method of
 * the mod on it that the game itself calls is where the seam is. That method is left without effect
 * ({@code agent/Seam}): it gives back what it was given, says no, or says nothing, as if the mod had
 * never been asked. If the body still comes, by another way, all the questions to that mod are answered
 * like this, and what its own threads do as well.</p>
 *
 * <p>No name plays a part, and nothing the mod offers of itself. Nothing is written into its data, its
 * memory or its files; the code can be put back at any time.</p>
 */
public final class Seams {

    private static final int FRAMES = 120;
    /** So many times brought back, each in another tick, before anything is done. */
    private static final int AGAIN = 3;
    /** How long a call for somebody counts, and how long they are then waited for. */
    private static final int ON_THE_WAY = 700;

    /** A mod of which a body was erased. */
    private static final class Case {
        final Class<?> type;
        final Map<String, Set<Integer>> ways = new ConcurrentHashMap<>();
        /** What the game asks this mod: class to methods. */
        volatile Map<String, Set<String>> asked;
        volatile Map<String, Set<String>> cut = Map.of();
        volatile Map<String, Set<String>> hands = Map.of();
        volatile boolean all;
        /** So many ticks more the threads are looked after. */
        int rouse;

        Case(Class<?> type) {
            this.type = type;
        }
    }

    private static final long CASES_AT = Vault.Cell.<Map<Module, Case>>lay(new ConcurrentHashMap<>());
    /** Mods that were asked for something, with the tick; and those whose bodies are not to arrive. */
    private static final long CALLED_AT = Vault.Cell.<Map<Module, Integer>>lay(new ConcurrentHashMap<>());
    private static final long AWAITED_AT = Vault.Cell.<Map<Module, Integer>>lay(new ConcurrentHashMap<>());

    private static Map<Module, Case> cases() {
        return new Vault.Cell<Map<Module, Case>>(CASES_AT).get();
    }

    private static Map<Module, Integer> called() {
        return new Vault.Cell<Map<Module, Integer>>(CALLED_AT).get();
    }

    private static Map<Module, Integer> awaited() {
        return new Vault.Cell<Map<Module, Integer>>(AWAITED_AT).get();
    }

    private Seams() {}

    // ------------------------------------------------------------------ what is known of it

    /** A body of this kind was erased, and none of it is let in any more. */
    public static void erased(Class<?> type) {
        if (foreign(type)) {
            cases().computeIfAbsent(type.getModule(), k -> new Case(type));
            watch();
        }
    }

    static void watch() {
        BodyGuard.turnedAwayWitness = o -> {
            if (o instanceof Entity e && e.level() instanceof ServerLevel in) {
                Revivers.caught(in, e);
                turnedAway(in, e);
            }
        };
    }

    private static boolean foreign(Class<?> type) {
        Module mod = type.getModule();
        return mod.isNamed() && mod != Seams.class.getModule() && LoadedClasses.isOfAMod(type);
    }

    /** On the way of whoever brings the body, on any thread. */
    private static void turnedAway(ServerLevel level, Entity body) {
        Case c = cases().get(body.getClass().getModule());
        if (c == null || c.all) {
            return;
        }
        List<LiveStack.Frame> by = LiveStack.here(FRAMES);
        for (int i = by.size() - 1; i >= 0; i--) {
            LiveStack.Frame f = by.get(i);
            if (f.owner().getModule() == c.type.getModule()
                    && asked(c).getOrDefault(f.owner().getName(), Set.of()).contains(f.method())) {
                c.ways.computeIfAbsent(f.owner().getName() + " " + f.method(), k -> ConcurrentHashMap.newKeySet())
                        .add(level.getServer().getTickCount());
                return;
            }
        }
    }

    /** End of every server tick. */
    static void tick(MinecraftServer server) {
        for (Case c : cases().values()) {
            if (c.all) {
                if (c.rouse > 0 && --c.rouse % 10 == 0) {
                    rouse();
                }
                continue;
            }
            for (Map.Entry<String, Set<Integer>> way : c.ways.entrySet()) {
                if (way.getValue().size() >= AGAIN) {
                    c.ways.clear();
                    cut(server, c, way.getKey());
                    break;
                }
            }
        }
    }

    private static void cut(MinecraftServer server, Case c, String way) {
        long t0 = System.nanoTime();
        int changed;
        if (c.cut.isEmpty()) {
            int at = way.indexOf(' ');
            c.cut = Map.of(way.substring(0, at), Set.of(way.substring(at + 1)));
            changed = change(c.type, c.cut, false, true);
        } else {
            changed = cutAll(c);
            EndedCores.of(server).addKind(c.type.getName());
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                tell(p, c.type);
            }
        }
    }

    private static int cutAll(Case c) {
        c.all = true;
        c.cut = asked(c);
        c.hands = hands(c.type);
        int done = change(c.type, c.cut, false, true) + change(c.type, c.hands, true, true);
        c.rouse = 60;
        rouse();
        return done;
    }

    /**
     * Such a boss may have stopped the threads of whoever it fought, and only it would let them go on.
     * One that stands still for good can hold up the whole game when it closes. Those nobody has stopped
     * do not notice.
     */
    @SuppressWarnings({"deprecation", "removal"})
    private static void rouse() {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            try {
                t.resume();
            } catch (Throwable ignored) {
                // later versions of Java can neither stop one like that nor wake it
            }
        }
    }

    public static void onServerStopping() {
        if (cases().values().stream().anyMatch(c -> c.all)) {
            rouse();
        }
    }

    private static void mend(Case c) {
        change(c.type, c.cut, false, false);
        change(c.type, c.hands, true, false);
    }

    // ------------------------------------------------------------------ the seam

    /** Methods of the mod the game's own classes call, which they never did when they were written. */
    private static Map<String, Set<String>> asked(Case c) {
        Map<String, Set<String>> asked = c.asked;
        if (asked == null) {
            synchronized (c) {
                if ((asked = c.asked) == null) {
                    long t0 = System.nanoTime();
                    Map<String, Set<String>> found = new HashMap<>();
                    Set<Class<?>> game = new HashSet<>();
                    LoadedClasses.since(0L, k -> {
                        if (k.getModule() == Entity.class.getModule() || k.getModule() == MinecraftForge.class.getModule()) {
                            game.add(k);
                        }
                    });
                    game.forEach(k -> PoolReader.calls(k, (owner, method) -> add(found, c.type, owner, method)));
                    c.asked = asked = found;
                }
            }
        }
        return asked;
    }

    /** What the threads of the mod call over and over. */
    private static Map<String, Set<String>> hands(Class<?> type) {
        Map<String, Set<String>> found = new HashMap<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            Object work = Revivers.targetOf(t);
            Class<?> own = (work != null ? work : t).getClass();
            if (own.getModule() == type.getModule()) {
                PoolReader.calls(Revivers.host(own), (owner, method) -> {
                    if (!own.isHidden() || method.endsWith(")V")) {
                        add(found, type, owner, method);
                    }
                });
            }
        }
        return found;
    }

    /** Under the class that has the method; a call may name one that inherits it. */
    private static void add(Map<String, Set<String>> to, Class<?> type, String owner, String method) {
        int dot = owner.lastIndexOf('.');
        if (method.startsWith("<") || dot < 0 || !type.getModule().getPackages().contains(owner.substring(0, dot))) {
            return;
        }
        try {
            Class<?> c = Class.forName(owner, false, type.getClassLoader());
            for (; c != null && c.getModule() == type.getModule(); c = c.getSuperclass()) {
                for (Method m : RawReflect.methods(c)) {
                    if (method.startsWith(m.getName()) && method.equals(m.getName()
                            + MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString())) {
                        to.computeIfAbsent(c.getName(), k -> new HashSet<>()).add(method);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
            // of the other side, or not there at all
        }
    }

    private static int change(Class<?> type, Map<String, Set<String>> methods, boolean round, boolean off) {
        if (methods.isEmpty()) {
            return 0;
        }
        List<Class<?>> classes = new ArrayList<>();
        for (String name : methods.keySet()) {
            try {
                classes.add(Class.forName(name, false, type.getClassLoader()));
            } catch (Throwable ignored) {
                // it was there a moment ago
            }
        }
        Class<?>[] all = classes.toArray(new Class<?>[0]);
        int done = -1;
        try { // the copy that holds the way into the virtual machine is the one of the agent
            done = (int) Class.forName("com.hmbre.agent.AgentBridge", true, ClassLoader.getSystemClassLoader())
                    .getMethod("seam", Class[].class, Map.class, boolean.class, boolean.class)
                    .invoke(null, all, methods, round, off);
        } catch (Throwable ignored) {
            // or this one, when it was borrowed from another mod
        }
        return done >= 0 ? done : AgentBridge.seam(all, methods, round, off);
    }

    // ------------------------------------------------------------------ those who are still on their way

    /** A mod was asked for something, by a command or with an item: somebody may be coming. */
    public static void called(MinecraftServer server, Class<?> by) {
        if (by != null && foreign(by)) {
            called().put(by.getModule(), server.getTickCount());
        }
    }

    /**
     * The sword was drawn against everything there is. That includes who was called and is not there
     * yet, and what only the wielder is shown.
     */
    public static void swept(ServerLevel level) {
        int now = level.getServer().getTickCount();
        called().forEach((mod, since) -> {
            if (now - since < ON_THE_WAY) {
                awaited().put(mod, now);
            }
        });
        called().clear();
    }

    /** What the wielder has in sight, by kind; the server itself may not be shown it. */
    public static void seen(ServerPlayer by, Iterable<ResourceLocation> kinds) {
        for (ResourceLocation kind : kinds) {
            if (BuiltInRegistries.ENTITY_TYPE.containsKey(kind)) {
                ModList.get().getModContainerById(kind.getNamespace()).map(c -> c.getMod())
                        .ifPresent(m -> called(by.server, m.getClass()));
            }
        }
    }

    /**
     * Somebody arrives.
     *
     * @return whether they had been swept away before they came
     */
    static boolean arrives(ServerLevel level, Entity body) {
        if (called().isEmpty() && awaited().isEmpty()) {
            return false;
        }
        Module mod = body.getClass().getModule();
        called().remove(mod);
        Integer since = awaited().get(mod);
        if (since == null || !foreign(body.getClass())) {
            return false;
        }
        if (level.getServer().getTickCount() - since > ON_THE_WAY) {
            awaited().remove(mod);
            return false;
        }
        // an animal the game itself puts there is not who was called
        if (LiveStack.here(FRAMES).stream().noneMatch(f -> f.owner().getModule() == mod && !Entity.class.isAssignableFrom(f.owner()))) {
            return false;
        }
        awaited().remove(mod);
        com.hmbre.kill.KillEngine.noteErasedType(body);
        return true;
    }

    // ------------------------------------------------------------------ worlds and players

    /** A boss that was ended this way still has its numbers in its file, and starts with the world. */
    public static void onServerStarted(MinecraftServer server) {
        for (String name : EndedCores.of(server).kinds()) {
            try {
                Class<?> type = Class.forName(name, false, Seams.class.getClassLoader());
                if (foreign(type)) {
                    com.hmbre.kill.KillEngine.banType(type.getName());
                    watch();
                    Case c = cases().computeIfAbsent(type.getModule(), k -> new Case(type));
                }
            } catch (ClassNotFoundException gone) {
                // its mod is not there any more
            } catch (Throwable t) {
            }
        }
    }

    public static void onServerStopped() {
        called().clear();
        awaited().clear();
        cases().values().forEach(c -> c.ways.clear());
    }

    /** Whose game runs elsewhere has the same questions written into it. */
    public static void greet(ServerPlayer player) {
        for (Case c : cases().values()) {
            if (c.all) {
                tell(player, c.type);
            }
        }
    }

    private static void tell(ServerPlayer player, Class<?> type) {
        if (player.connection != null && !player.connection.connection.isMemoryConnection()) {
            ModPackets.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SeamPacket(type.getName()));
        }
    }

    /** On the game of a player who is on somebody else's server. */
    public static void toldByServer(String name) {
        try {
            Class<?> type = Class.forName(name, false, Seams.class.getClassLoader());
            if (Entity.class.isAssignableFrom(type) && foreign(type)) {
                Case c = cases().computeIfAbsent(type.getModule(), k -> new Case(type));
                if (!c.all) {
                    cutAll(c);
                }
            }
        } catch (Throwable ignored) {
            // this game does not have it
        }
    }

    /** Everything is to be let in again. */
    public static void clear() {
        cases().values().forEach(Seams::mend);
        cases().clear();
    }

    public static void unban(Class<?> type) {
        Case c = cases().get(type.getModule());
        if (c != null && c.type == type) {
            cases().remove(type.getModule());
            mend(c);
        }
    }
}
