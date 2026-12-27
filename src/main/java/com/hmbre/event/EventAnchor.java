package com.hmbre.event;

import com.hmbre.HmbRe;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventListener;
import net.minecraftforge.eventbus.api.IGenericEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Keeps this mod's event handlers attached.
 *
 * <p>Any mod can walk the Forge bus' subscriber table and unregister everybody else. That stops the
 * ledger, the drawing and every effect at once. After loading, the handlers are therefore attached
 * to the event types themselves, without an entry in that table, and {@link #verify()} puts back
 * whatever is missing. It is called from the server's own tick list and from the client's texture
 * tick as well as from an event, so no single one of them has to survive.</p>
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class EventAnchor {

    private static final String OWN = "com.hmbre.";

    private static final class Anchored {
        final Class<?> type;
        final ListenerList list;
        final EventPriority priority;
        final IEventListener listener;

        Anchored(Class<?> type, EventPriority priority, IEventListener call) {
            this.type = type;
            this.list = EventListenerHelper.getListenerList(type);
            this.priority = priority;
            this.listener = new IEventListener() {
                @Override
                public void invoke(Event event) {
                    KeptBus.given(event, Anchored.this);
                    call.invoke(event);
                }

                @Override
                public String toString() {
                    return call.toString();
                }
            };
        }
    }

    private static final Map<Class<?>, List<Anchored>> BY_EVENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** Gives the handlers an event that the bus kept from them. */
    static void deliver(Event event, java.util.Set<Object> given) {
        for (Anchored a : BY_EVENT.computeIfAbsent(event.getClass(), c -> {
            List<Anchored> out = new ArrayList<>(ANCHORED);
            out.removeIf(x -> !x.type.isAssignableFrom(c));
            out.sort(java.util.Comparator.comparing(x -> x.priority));
            return out;
        })) {
            if (!given.contains(a)) {
                a.listener.invoke(event);
            }
        }
    }

    private static final List<Anchored> ANCHORED = new CopyOnWriteArrayList<>();
    private static Field canceled;
    private static Object busSeen;
    private static int busId = -1;
    private static long restored;

    private EventAnchor() {}

    @SubscribeEvent
    public static void onLoadComplete(FMLLoadCompleteEvent event) {
        event.enqueueWork(EventAnchor::anchorAll);
        event.enqueueWork(() -> anchor(net.minecraftforge.event.entity.EntityJoinLevelEvent.class,
                EventPriority.HIGHEST, com.hmbre.verify.DeepErase::onJoin));
        event.enqueueWork(com.hmbre.nullworld.NullWorld::install);
        event.enqueueWork(com.hmbre.defense.DefenseEvents::install);
        event.enqueueWork(com.hmbre.verify.KillErase::install);
        event.enqueueWork(com.hmbre.item.RelicLock::install);
        event.enqueueWork(com.hmbre.nullboss.NullDomain::install);
        event.enqueueWork(com.hmbre.nullboss.NullSummon::install);
    }

    /** Handlers currently held (diagnostics and tests). */
    public static int size() {
        return ANCHORED.size();
    }

    private static void anchorAll() {
        try {
            Object bus = MinecraftForge.EVENT_BUS;
            int id = busId(bus);
            Map<?, ?> table = (Map<?, ?>) field(bus, "listeners").get(bus);
            for (Object key : new ArrayList<>(table.keySet())) {
                if (!(key instanceof Class<?> c) || !c.getName().startsWith(OWN)) {
                    continue;
                }
                List<Anchored> own = new ArrayList<>();
                if (!collect(c, own)) {
                    continue; // stays registered the ordinary way
                }
                detach(key); // calls of EventBus.unregister may have been cut out of this class
                for (Anchored a : own) {
                    a.list.register(id, a.priority, a.listener);
                }
                ANCHORED.addAll(own);
                BY_EVENT.clear();
            }
        } catch (Throwable t) {
        }
    }

    private static boolean collect(Class<?> c, List<Anchored> out) {
        try {
            for (Method m : c.getDeclaredMethods()) {
                SubscribeEvent s = m.getAnnotation(SubscribeEvent.class);
                if (s == null || !Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?> type = m.getParameterTypes()[0];
                if (IGenericEvent.class.isAssignableFrom(type)) {
                    return false;
                }
                m.setAccessible(true);
                MethodHandle call = MethodHandles.lookup().unreflect(m)
                        .asType(MethodType.methodType(void.class, Event.class));
                out.add(new Anchored(type, s.priority(),
                        new Handler(call, s.receiveCanceled(), c.getSimpleName() + "." + m.getName())));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Attaches a handler that has no annotation and no entry in the bus' table. */
    public static <T extends Event> void anchor(Class<T> type, EventPriority priority, Consumer<T> handler) {
        try {
            Anchored a = new Anchored(type, priority, event -> {
                if (!event.isCancelable() || !event.isCanceled()) {
                    handler.accept(type.cast(event));
                }
            });
            a.list.register(busId(MinecraftForge.EVENT_BUS), a.priority, a.listener);
            ANCHORED.add(a);
            BY_EVENT.clear();
        } catch (Throwable t) {
        }
    }

    /** {@code setCanceled} calls of other mods may have been cut out of their code. */
    public static void cancel(Event event) {
        try {
            if (canceled == null) {
                Field f = Event.class.getDeclaredField("isCanceled");
                f.setAccessible(true);
                canceled = f;
            }
            canceled.setBoolean(event, true);
        } catch (Throwable t) {
            event.setCanceled(true);
        }
    }

    /** Takes an object off the bus for good: an erased body must not go on listening. */
    public static void detach(Object subscriber) {
        try {
            Object bus = MinecraftForge.EVENT_BUS;
            int id = busId(bus);
            Object own = ((Map<?, ?>) field(bus, "listeners").get(bus)).remove(subscriber);
            if (own instanceof List<?> listeners) {
                Field all = ListenerList.class.getDeclaredField("allLists");
                all.setAccessible(true);
                for (Object list : new ArrayList<>((List<?>) all.get(null))) {
                    for (Object l : listeners) {
                        ((ListenerList) list).unregister(id, (IEventListener) l);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Puts back every handler that is missing. */
    public static void verify() {
        if (ANCHORED.isEmpty()) {
            return;
        }
        try {
            KeptBus.check();
            int id = busId(MinecraftForge.EVENT_BUS);
            int n = 0;
            for (Anchored a : ANCHORED) {
                if (!attached(a, id)) {
                    a.list.register(id, a.priority, a.listener);
                    n++;
                }
            }
            if (n > 0) {
                restored += n;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean attached(Anchored a, int id) {
        for (IEventListener l : a.list.getListeners(id)) {
            if (l == a.listener) {
                return true;
            }
        }
        return false;
    }

    /** The bus object itself may be exchanged, too. */
    private static synchronized int busId(Object bus) throws ReflectiveOperationException {
        if (bus != busSeen) {
            busId = field(bus, "busID").getInt(bus);
            busSeen = bus;
        }
        return busId;
    }

    private static Field field(Object bus, String name) throws ReflectiveOperationException {
        if (!(bus instanceof EventBus)) {
            throw new NoSuchFieldException(name);
        }
        Field f = EventBus.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static final class Handler implements IEventListener {
        private final MethodHandle call;
        private final boolean receiveCanceled;
        private final String name;

        Handler(MethodHandle call, boolean receiveCanceled, String name) {
            this.call = call;
            this.receiveCanceled = receiveCanceled;
            this.name = name;
        }

        @Override
        public void invoke(Event event) {
            if (event.isCancelable() && event.isCanceled() && !this.receiveCanceled) {
                return;
            }
            try {
                this.call.invokeExact(event);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        @Override
        public String toString() {
            return this.name;
        }
    }
}
