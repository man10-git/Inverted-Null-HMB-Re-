package com.hmbre.event;

import com.hmbre.util.RawReflect;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.BusBuilderImpl;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.IEventBusInvokeDispatcher;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A mod may put a bus of its own in place of Forge's and pass on only what suits it: no ticks, no
 * drawing, for anybody. This one goes in front of such a bus. It hands every event on to it first, so
 * for all others nothing changes, and then gives HMB's handlers what they were not given. It is there
 * only as long as the other one is: the mod that has put its bus there can still take it away.
 */
final class KeptBus extends EventBus {

    private static final sun.misc.Unsafe UNSAFE;
    private static final Object BASE;
    private static final long OFFSET;
    private static final AtomicInteger IDS;

    static {
        sun.misc.Unsafe unsafe = null;
        Object base = null;
        long offset = 0L;
        AtomicInteger ids = null;
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            unsafe = (sun.misc.Unsafe) f.get(null);
            Field bus = MinecraftForge.class.getDeclaredField("EVENT_BUS");
            base = unsafe.staticFieldBase(bus);
            offset = unsafe.staticFieldOffset(bus);
            for (Field id : RawReflect.fields(EventBus.class)) {
                if (id.getType() == AtomicInteger.class && Modifier.isStatic(id.getModifiers())) {
                    RawReflect.open(id);
                    ids = (AtomicInteger) id.get(null);
                }
            }
        } catch (Throwable t) {
        }
        UNSAFE = unsafe;
        BASE = base;
        OFFSET = offset;
        IDS = ids;
    }

    private static KeptBus own;

    /** One event on its way, and who has had it. Events are posted from within events. */
    private record Way(Event event, Set<Object> given) {}

    private static final ThreadLocal<ArrayDeque<Way>> WAYS = ThreadLocal.withInitial(ArrayDeque::new);

    static void given(Event event, Object handler) {
        if (own != null) {
            for (Way way : WAYS.get()) {
                if (way.event == event) {
                    way.given.add(handler);
                    return;
                }
            }
        }
    }

    private volatile EventBus theirs;
    private int posts;

    private KeptBus() {
        super(new BusBuilderImpl());
    }

    private static void put(IEventBus bus) {
        UNSAFE.putObjectVolatile(BASE, OFFSET, bus);
    }

    /** Goes in front of whatever stands where Forge's bus was. */
    static synchronized void check() {
        IEventBus now = MinecraftForge.EVENT_BUS;
        if (BASE == null || now == own || now.getClass() == EventBus.class || !(now instanceof EventBus other)) {
            return;
        }
        if (own == null) {
            own = new KeptBus();
        }
        own.follow(other);
        put(own);
    }

    private void follow(EventBus other) {
        try {
            for (Field f : RawReflect.fields(EventBus.class)) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    RawReflect.open(f);
                    f.set(this, f.get(other));
                }
            }
            theirs = other;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean post(Event event) {
        return post(event, null);
    }

    @Override
    public boolean post(Event event, IEventBusInvokeDispatcher dispatcher) {
        EventBus to = theirs;
        boolean tick = event instanceof TickEvent.ServerTickEvent t && t.phase == TickEvent.Phase.START;
        int ids = IDS == null ? 0 : IDS.get();
        // now and then it finds its own bus in place again, and may take it away
        boolean open = tick && ++posts % 20 == 0;
        if (open) {
            put(to);
        }
        boolean canceled;
        Way way = new Way(event, Collections.newSetFromMap(new IdentityHashMap<>()));
        WAYS.get().push(way);
        try {
            canceled = dispatcher == null ? to.post(event) : to.post(event, dispatcher);
        } finally {
            WAYS.get().pop();
            if (open || MinecraftForge.EVENT_BUS != this) {
                if (IDS != null && !open) {
                    // it makes a new one each time it does not find its own; the numbers must not run out
                    IDS.compareAndSet(ids + 1, ids);
                }
                check();
            }
        }
        EventAnchor.deliver(event, way.given);
        return canceled || event.isCancelable() && event.isCanceled();
    }
}
