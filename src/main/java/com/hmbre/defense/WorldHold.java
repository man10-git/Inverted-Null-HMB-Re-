package com.hmbre.defense;

import com.hmbre.HmbRe;
import com.hmbre.guise.Guise;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import com.hmbre.verify.GenericSparringMob;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.util.profiling.metrics.profiling.MetricsRecorder;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.BooleanSupplier;

/**
 * Keeps the world open around a protected player or a Null.
 *
 * <p>Who cannot get at either may close the world instead, and open it again without them. The game
 * itself closes a single player's world only after its player has left it. A server that is told to
 * stop while its player is still in it was told so by somebody else: it goes on.</p>
 *
 * <p>The order is taken back at the last thing the server does in a tick, before it looks whether it is
 * to stop: that is when it closes its measurements. An order from another thread may slip through
 * behind that. The loop of {@code MinecraftServer.runServer} is over then, so it is continued from
 * inside the event that announces the end; when the player leaves, the event returns and the world
 * closes as always. That is the worse way: this mod stands behind everything that happens from then
 * on, and others may refuse to serve themselves because of it.</p>
 *
 * <p>Whoever wanted it keeps a plan: this server together with the name of its save. The plan is let
 * go of, in memory only. No file of anybody is read or written.</p>
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID)
public final class WorldHold {

    private static final Field RUNNING = field("f_129764_");
    private static final Field NEXT_TICK = field("f_129726_");
    private static final Field DELAYED = field("f_129728_");
    private static final Field DELAYED_UNTIL = field("f_129727_");
    private static final Field RECORDER = field("f_177872_");
    private static final Method WAIT = method("m_130012_");
    private static final Method HAVE_TIME = method("m_129960_");
    private static final Method IN_A_TASK = ObfuscationReflectionHelper.findMethod(
            net.minecraft.util.thread.ReentrantBlockableEventLoop.class, "m_18767_");

    private WorldHold() {}

    private static Field field(String name) {
        return ObfuscationReflectionHelper.findField(MinecraftServer.class, name);
    }

    private static Method method(String name) {
        return ObfuscationReflectionHelper.findMethod(MinecraftServer.class, name);
    }

    /** The server's own measuring, with a look at the end of every tick. */
    private record Watch(MinecraftServer server, MetricsRecorder theirs) implements MetricsRecorder {
        @Override
        public void end() {
            theirs.end();
        }

        @Override
        public void cancel() {
            theirs.cancel();
        }

        @Override
        public void startTick() {
            theirs.startTick();
        }

        @Override
        public boolean isRecording() {
            return theirs.isRecording();
        }

        @Override
        public ProfilerFiller getProfiler() {
            return theirs.getProfiler();
        }

        @Override
        public void endTick() {
            theirs.endTick();
            if (!server.isRunning() && isHeld(server)) {
                try {
                    keepOpen(server);
                } catch (IllegalAccessException ignored) {
                    // the event of the end is there, too
                }
            }
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        MinecraftServer server = event.getServer();
        if (event.phase == TickEvent.Phase.END && server != null && !server.isDedicatedServer()) {
            try {
                if (RECORDER.get(server) instanceof MetricsRecorder now && !(Guise.behind(now) instanceof Watch)) {
                    RECORDER.set(server, Guise.plain(MetricsRecorder.class, new Watch(server, now)));
                }
            } catch (IllegalAccessException ignored) {
                // the event of the end is there, too
            }
        }
    }

    private static void keepOpen(MinecraftServer server) throws IllegalAccessException {
        RUNNING.setBoolean(server, true);
        dropPlans(server);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onServerStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        while (!server.isRunning() && isHeld(server)) {
            try {
                keepOpen(server);
                if ((boolean) IN_A_TASK.invoke(server)) {
                    return; // the server is still at work below this: that goes on by itself
                }
                goOn(server);
            } catch (ReflectiveOperationException e) {
                try {
                    RUNNING.setBoolean(server, false);
                } catch (IllegalAccessException ignored) {
                    // then it never went on either
                }
                return;
            }
        }
    }

    /** Single player, the player is there, and there is something to protect. */
    public static boolean isHeld(MinecraftServer server) {
        if (server == null || server.isDedicatedServer()
                || FMLEnvironment.dist != Dist.CLIENT || !OnClient.gameRuns()) {
            return false;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (server.isSingleplayerOwner(player.getGameProfile())) {
                return player.connection != null && player.connection.connection.isConnected()
                        && (DefenseManager.isActive(player) || GenericSparringMob.anySelfDriven());
            }
        }
        return false;
    }

    /** What {@code MinecraftServer.runServer} does between start and end. */
    private static void goOn(MinecraftServer server) throws ReflectiveOperationException {
        if ((boolean) IN_A_TASK.invoke(server)) {
            return; // it would wait for its next tick for ever
        }
        BooleanSupplier time = () -> {
            try {
                return (boolean) HAVE_TIME.invoke(server);
            } catch (ReflectiveOperationException e) {
                return false;
            }
        };
        while (server.isRunning()) {
            long now = Util.getMillis();
            long next = NEXT_TICK.getLong(server);
            // too far behind: the missed ticks are let go of
            NEXT_TICK.setLong(server, (now - next > 2000L ? now : next) + 50L);
            server.getProfiler().push("tick");
            server.tickServer(time);
            server.getProfiler().popPush("nextTickWait");
            DELAYED.setBoolean(server, true);
            DELAYED_UNTIL.setLong(server, Math.max(Util.getMillis() + 50L, NEXT_TICK.getLong(server)));
            WAIT.invoke(server);
            server.getProfiler().pop();
        }
    }

    // ------------------------------------------------------------------ plans

    /** The name of the directory the world is saved in. */
    public static String saveName(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
    }

    /** Lets every mod forget what it wanted to do with this world. */
    private static void dropPlans(MinecraftServer server) {
        String save = saveName(server);
        java.util.Set<Class<?>> done = new java.util.HashSet<>();
        for (Class<?> c : LoadedClasses.all()) {
            if (LoadedClasses.isOfAMod(c) && !done.contains(c) && holdsPlan(c, server, save)) {
                Class<?>[] mod = OwnerClasses.of(c);
                done.addAll(java.util.Arrays.asList(mod));
                done.add(c);
                dropPlans(server, save, mod);
            }
        }
        OnClient.closeForeignScreen();
    }

    public static void dropPlans(MinecraftServer server, String save, Class<?>[] mod) {
        for (Class<?> c : mod) {
            int let = drop(c, server, save);
        }
    }

    /** It knows this server and the name of its save, itself or in one note. */
    public static boolean holdsPlan(Class<?> c, MinecraftServer server, String save) {
        boolean knows = false;
        boolean names = false;
        for (Field f : RawReflect.fields(c)) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            Object v = get(f, null);
            knows |= v == server;
            names |= save.equals(v);
            if ((knows && names) || isPlan(v, server, save)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPlan(Object o, MinecraftServer server, String save) {
        if (o == null || o instanceof MinecraftServer || o instanceof String || !LoadedClasses.isOfAMod(o.getClass())) {
            return false;
        }
        boolean knows = false;
        boolean names = false;
        for (Field f : RawReflect.fields(o.getClass())) {
            if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                Object v = get(f, o);
                knows |= v == server;
                names |= save.equals(v);
            }
        }
        return knows && names;
    }

    private static int drop(Class<?> c, MinecraftServer server, String save) {
        if (!holdsPlan(c, server, save)) {
            return 0;
        }
        int let = 0;
        boolean itself = false;
        for (Field f : RawReflect.fields(c)) {
            itself |= Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive() && save.equals(get(f, null));
        }
        for (Field f : RawReflect.fields(c)) {
            if (!Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            Object v = get(f, null);
            if (isPlan(v, server, save) || itself && (v == server || save.equals(v) || OnClient.isScreen(v))) {
                try {
                    f.set(null, null);
                    let++;
                } catch (IllegalAccessException | IllegalArgumentException ignored) {
                    // held for good
                }
            }
        }
        return let;
    }

    private static Object get(Field f, Object holder) {
        try {
            return f.get(holder);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Apart, so that a dedicated server never comes across the client's classes. */
    private static final class OnClient {
        static boolean gameRuns() {
            return com.hmbre.client.WorldHoldClient.gameRuns();
        }

        static void closeForeignScreen() {
            com.hmbre.client.WorldHoldClient.closeLater();
        }

        static boolean isScreen(Object o) {
            return o != null && FMLEnvironment.dist == Dist.CLIENT && com.hmbre.client.WorldHoldClient.isScreen(o);
        }
    }
}
