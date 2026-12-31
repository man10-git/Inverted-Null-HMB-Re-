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
 *
 * <p>Such a mod remembers the bus it found in the place as Forge's, and that may be this one. What
 * comes back that way goes on to Forge's own, or nobody would be told of anything any more. And it
 * looks for its bus at moments of its own, finds this one, and leaves everything as it is when it is
 * done. So Forge's own is put back now and then: who still wants another puts it there again.</p>
 */
final class KeptBus extends EventBus {

    private static final sun.misc.Unsafe UNSAFE;
    private static final Object BASE;
    /**
     * Where the field is, in an array on purpose. Were it a constant, the compiler would see that a
     * final field is read, and put what was in it at that moment into the code: after some time of play
     * no exchange of the bus would be noticed any more.
     */
    private static final long[] OFFSET;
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
        OFFSET = new long[]{offset};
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

    /** Forge's own, as it was before anybody took its place. */
    private static volatile EventBus forge;

    /** Ticks until Forge's is tried again: longer each time that somebody wants another all the same. */
    private static final int FIRST = 100;
    private static final int LAST = 1280;
    private static int every = FIRST;
    private static volatile int left = FIRST;
    /** When that was done last, or 0 if another has been put there since. */
    private static long tried;
    private static int idsThen;

    /** Put there again and again for so many ticks, and then no more for so many: nobody wants it. */
    private static final int INSISTENT = 10;
    private static final int GIVEN_UP = 5;
    private static volatile boolean claimed;
    private static int insisted;
    private static int quiet;

    /**
     * Whoever put a bus there may be gone now. The client hears of it a little later and may put it
     * there once more in the meantime, so it is tried for some seconds, every few ticks.
     */
    static void ask() {
        every = FIRST;
        eager = EAGER;
    }

    private static final int EAGER = 100;
    private static final int EAGER_EVERY = 10;
    private static volatile int eager;

    private static synchronized void giveBack() {
        left = every;
        insisted = quiet = 0;
        if (inPlace() == own) {
            tried = System.nanoTime() | 1L;
            idsThen = IDS == null ? 0 : IDS.get();
            put(forge);
        }
    }

    private static boolean due() {
        if (claimed) {
            claimed = false;
            insisted++;
            quiet = 0;
        } else if (++quiet >= GIVEN_UP) {
            if (insisted >= INSISTENT) {
                return true;
            }
            insisted = 0;
        }
        if (eager > 0 && --eager % EAGER_EVERY == EAGER_EVERY - 1) {
            return true;
        }
        return --left <= 0;
    }

    /** Once a tick, on whichever side there is. */
    private static boolean ticks(Event event) {
        return event instanceof TickEvent.ServerTickEvent t ? t.phase == TickEvent.Phase.START
                : event instanceof TickEvent.ClientTickEvent c && c.phase == TickEvent.Phase.START
                && net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer() == null;
    }

    private KeptBus() {
        super(new BusBuilderImpl());
    }

    /** The field is final, and compiled code may go on with what was in it at first. */
    private static IEventBus inPlace() {
        return BASE == null ? MinecraftForge.EVENT_BUS : (IEventBus) UNSAFE.getObjectVolatile(BASE, OFFSET[0]);
    }

    private static void put(IEventBus bus) {
        UNSAFE.putObjectVolatile(BASE, OFFSET[0], bus);
    }

    /** Goes in front of whatever stands where Forge's bus was. */
    static synchronized void check() {
        IEventBus now = inPlace();
        if (forge == null && now.getClass() == EventBus.class) {
            forge = (EventBus) now;
        }
        if (BASE == null || now == own || now.getClass() == EventBus.class || !(now instanceof EventBus other)) {
            return;
        }
        claimed = true;
        if (tried != 0L) {
            every = eager > 0 || System.nanoTime() - tried > 10_000_000_000L ? FIRST : Math.min(every * 2, LAST);
            left = every;
            tried = 0L;
            if (IDS != null && own != null && other != own.theirs) {
                IDS.compareAndSet(idsThen + 1, idsThen);
            }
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
        EventBus first = forge;
        for (Way way : WAYS.get()) {
            if (way.event == event && first != null) {
                return dispatcher == null ? first.post(event) : first.post(event, dispatcher); // handed back
            }
        }
        boolean behind = inPlace() != this;
        EventBus to = behind && first != null ? first : theirs;
        claimed |= behind;
        boolean tick = ticks(event);
        int ids = IDS == null ? 0 : IDS.get();
        // now and then it finds its own bus in place again, and may take it away
        boolean open = tick && to == theirs && ++posts % 20 == 0;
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
            if (open || inPlace() != this) {
                if (IDS != null && !open) {
                    // it makes a new one each time it does not find its own; the numbers must not run out
                    IDS.compareAndSet(ids + 1, ids);
                }
                check();
            }
        }
        if (tick && first != null && due()) {
            giveBack();
        }
        EventAnchor.deliver(event, way.given);
        return canceled || event.isCancelable() && event.isCanceled();
    }
}
