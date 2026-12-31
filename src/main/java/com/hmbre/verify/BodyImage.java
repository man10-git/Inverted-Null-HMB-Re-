package com.hmbre.verify;

import com.hmbre.agent.Vault;
import com.hmbre.util.RawReflect;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What a self-driven body was like when it was last at work itself.
 *
 * <p>A body is an object like any other: every field of it can be emptied, set to nonsense or
 * exchanged from outside, without a method being called. It is not worth finding out what was
 * changed for which purpose. Whatever the body did not do by its own hand is put back before it goes
 * on ({@link GenericSparringMob#byOwnHand}). The images are kept in the {@link Vault}.</p>
 */
final class BodyImage {

    private static final sun.misc.Unsafe UNSAFE = unsafe();
    private static final long ALL_AT = Vault.Cell.<List<BodyImage>>lay(new CopyOnWriteArrayList<>());

    private static Vault.Cell<List<BodyImage>> ALL() {
        return new Vault.Cell<>(ALL_AT);
    }

    /** Tells which fields are put back (diagnostics: a deed of its own that is not marked as one). */
    private static final boolean TELL = Boolean.getBoolean("hmbre.image.tell");

    private static final int REF = 0;
    private static final int BOOLEAN = 1;
    private static final int BYTE = 2;
    private static final int SHORT = 3;
    private static final int CHAR = 4;
    private static final int INT = 5;
    private static final int LONG = 6;
    private static final int FLOAT = 7;
    private static final int DOUBLE = 8;

    private record Layout(Field[] fields, long[] at, int[] kind) {}

    private static final ClassValue<Layout> LAYOUT = new ClassValue<>() {
        @Override
        protected Layout computeValue(Class<?> type) {
            List<Field> all = new ArrayList<>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : RawReflect.fields(c)) {
                    if (c == GenericSparringMob.class && !f.getName().equals("ranTicks") && !f.getName().equals("notes")) {
                        continue; // the ledger's own
                    }
                    if (!Modifier.isStatic(f.getModifiers()) && !f.isAnnotationPresent(Loose.class)) {
                        all.add(f);
                    }
                }
            }
            long[] at = new long[all.size()];
            int[] kind = new int[all.size()];
            for (int i = 0; i < at.length; i++) {
                Field f = all.get(i);
                at[i] = UNSAFE.objectFieldOffset(f);
                Class<?> t = f.getType();
                kind[i] = !t.isPrimitive() ? REF : t == boolean.class ? BOOLEAN : t == byte.class ? BYTE
                        : t == short.class ? SHORT : t == char.class ? CHAR : t == int.class ? INT
                        : t == long.class ? LONG : t == float.class ? FLOAT : DOUBLE;
            }
            return new Layout(all.toArray(new Field[0]), at, kind);
        }
    };

    /**
     * How long the word is by which an object knows its class (behind the eight bytes every object
     * begins with), 0 when this Java keeps it differently.
     */
    private static final int HEAD = headLength();
    private static final long HEAD_AT = 8L;

    private static int headLength() {
        int before = UNSAFE.arrayBaseOffset(byte[].class); // the two of them and the length
        int n = UNSAFE.addressSize() != 8 ? 0 : before == 16 ? 4 : before == 20 || before == 24 ? 8 : 0;
        Object one = new Object();
        return n != 0 && head(one, n) == head(new Object(), n) && head(one, n) != head(new Vec3(1, 2, 3), n) ? n : 0;
    }

    private static long head(Object o, int length) {
        return length == 4 ? UNSAFE.getIntVolatile(o, HEAD_AT) : UNSAFE.getLongVolatile(o, HEAD_AT);
    }

    /** Not typed: what is in here may have been made to look like something else. */
    private final WeakReference<Object> of;
    private final Class<?> type;
    private final long head;
    /** The only thread the body works on. */
    final Thread thread = Thread.currentThread();
    /** How many of its deeds are under way, one inside the other. */
    int busy;
    int ticks;
    /** How often something was missing in the middle of this body's own work. */
    int gaps;
    final boolean client;
    private boolean taken;

    private Object[] refs;
    private long[] bits;
    /** The next picture is made here: only a complete one counts. */
    private Object[] nextRefs;
    private long[] nextBits;
    // what the body answers with when it is asked in the very moment something is missing in it
    Vec3 position;
    Vec3 motion;
    AABB bb;
    net.minecraft.world.level.Level level;
    java.util.UUID uuid;
    net.minecraft.world.entity.EntityType<?> kind;
    SynchedEntityData data;
    private double x;
    private double y;
    private double z;
    private double mx;
    private double my;
    private double mz;
    private final double[] box = new double[6];
    private SynchedEntityData.DataItem<?>[] items = {};
    private Object[] values = {};

    private BodyImage(GenericSparringMob mob) {
        this.of = new WeakReference<>(mob);
        this.type = mob.getClass();
        this.head = HEAD == 0 ? 0L : head(mob, HEAD);
        this.client = mob.level().isClientSide;
        Layout l = LAYOUT.get(mob.getClass());
        this.refs = new Object[l.at.length];
        this.bits = new long[l.at.length];
        this.nextRefs = new Object[l.at.length];
        this.nextBits = new long[l.at.length];
    }

    private static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * An object can be turned into one of another class while it keeps all it has: then it does what
     * that class does, usually nothing. Comes before everything else, since not even the question
     * whose body this is would be answered by its own class.
     */
    static void rightClasses() {
        if (HEAD == 0) {
            return;
        }
        for (BodyImage i : ALL().get()) {
            Object body = i.of.get();
            if (body == null || body.getClass() == i.type) {
                continue;
            }
            if (HEAD == 4) {
                UNSAFE.putIntVolatile(body, HEAD_AT, (int) i.head);
            } else {
                UNSAFE.putLongVolatile(body, HEAD_AT, i.head);
            }
        }
    }

    static BodyImage of(GenericSparringMob mob) {
        for (BodyImage i : ALL().get()) {
            if (i.of.get() == mob) {
                return i;
            }
        }
        return null;
    }

    static BodyImage start(GenericSparringMob mob) {
        BodyImage i = of(mob);
        if (i == null) {
            ALL().get().removeIf(x -> x.of.get() == null);
            i = new BodyImage(mob);
            ALL().get().add(i);
        }
        return i;
    }

    static void forget(GenericSparringMob mob) {
        ALL().get().removeIf(x -> x.of.get() == mob || x.of.get() == null);
    }

    /** The part of the body that is of this type. */
    <T> T part(Class<T> type) {
        for (Object o : this.refs) {
            if (type.isInstance(o)) {
                return type.cast(o);
            }
        }
        return null;
    }

    boolean ready() {
        return this.taken;
    }

    /** Notes everything as it is. A body that has been taken apart is not worth a picture. */
    void take(GenericSparringMob mob) {
        if (!mob.sound()) {
            return;
        }
        Layout l = LAYOUT.get(mob.getClass());
        for (int i = 0; i < l.at.length; i++) {
            if (l.kind[i] == REF) {
                this.nextRefs[i] = UNSAFE.getObjectVolatile(mob, l.at[i]);
            } else {
                this.nextBits[i] = read(mob, l.at[i], l.kind[i]);
            }
        }
        Vec3 p = mob.position;
        Vec3 m = mob.deltaMovement;
        AABB b = mob.bb;
        var lv = mob.level;
        var id = mob.uuid;
        var k0 = mob.type;
        SynchedEntityData d = mob.entityData;
        if (p == null || m == null || b == null || lv == null || id == null || k0 == null || d == null || !mob.sound()) {
            return; // somebody is at it this very moment, from another thread
        }
        Object[] oldRefs = this.refs;
        long[] oldBits = this.bits;
        this.refs = this.nextRefs;
        this.bits = this.nextBits;
        this.nextRefs = oldRefs;
        this.nextBits = oldBits;
        this.position = p;
        this.motion = m;
        this.bb = b;
        this.level = lv;
        this.uuid = id;
        this.kind = k0;
        this.data = d;
        this.x = p.x;
        this.y = p.y;
        this.z = p.z;
        this.mx = m.x;
        this.my = m.y;
        this.mz = m.z;
        this.box[0] = b.minX;
        this.box[1] = b.minY;
        this.box[2] = b.minZ;
        this.box[3] = b.maxX;
        this.box[4] = b.maxY;
        this.box[5] = b.maxZ;
        this.ticks = mob.tickCount;
        var data = d.itemsById;
        int n = data.size();
        if (this.items.length != n) {
            this.items = new SynchedEntityData.DataItem<?>[n];
            this.values = new Object[n];
        }
        int k = 0;
        for (var item : data.values()) {
            if (k == n) {
                break;
            }
            this.items[k] = item;
            this.values[k++] = copy(item.getValue());
        }
        this.taken = true;
    }

    /** A vector can be changed from within. */
    private static Object copy(Object value) {
        return value instanceof Vector3f v ? new Vector3f(v) : value;
    }

    /** Puts everything back that is different now. */
    void restore(GenericSparringMob mob) {
        if (!this.taken) {
            return;
        }
        Layout l = LAYOUT.get(mob.getClass());
        for (int i = 0; i < l.at.length; i++) {
            if (l.kind[i] == REF) {
                if (UNSAFE.getObject(mob, l.at[i]) != this.refs[i]) {
                    tell(l.fields[i], mob);
                    UNSAFE.putObjectVolatile(mob, l.at[i], this.refs[i]);
                }
            } else if (read(mob, l.at[i], l.kind[i]) != this.bits[i]) {
                tell(l.fields[i], mob);
                write(mob, l.at[i], l.kind[i], this.bits[i]);
            }
        }
        // the numbers inside these can be exchanged as well
        Vec3 p = mob.position;
        if (p == null || p.x != this.x || p.y != this.y || p.z != this.z) {
            mob.position = new Vec3(this.x, this.y, this.z);
        }
        Vec3 m = mob.deltaMovement;
        if (m == null || m.x != this.mx || m.y != this.my || m.z != this.mz) {
            mob.deltaMovement = new Vec3(this.mx, this.my, this.mz);
        }
        AABB b = mob.bb;
        double[] o = this.box;
        if (b == null || b.minX != o[0] || b.minY != o[1] || b.minZ != o[2] || b.maxX != o[3] || b.maxY != o[4] || b.maxZ != o[5]) {
            mob.bb = new AABB(o[0], o[1], o[2], o[3], o[4], o[5]);
        }
        restoreData(this.data);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void restoreData(SynchedEntityData data) {
        boolean changed = false;
        for (int i = 0; i < this.items.length; i++) {
            SynchedEntityData.DataItem item = this.items[i];
            int id = item.getAccessor().getId();
            if (data.itemsById.get(id) != item) {
                data.itemsById.put(id, item);
                changed = true;
            }
            if (!java.util.Objects.equals(item.getValue(), this.values[i])) {
                item.setValue(copy(this.values[i]));
                item.setDirty(true);
                changed = true;
            }
        }
        if (changed) {
            for (long at : DIRTY) {
                UNSAFE.putBooleanVolatile(data, at, true);
            }
        }
    }

    /** The one flag that says there is something to send. */
    private static final long[] DIRTY = dirty();

    private static long[] dirty() {
        List<Long> at = new ArrayList<>();
        for (Field f : RawReflect.fields(SynchedEntityData.class)) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class) {
                at.add(UNSAFE.objectFieldOffset(f));
            }
        }
        return at.stream().mapToLong(Long::longValue).toArray();
    }

    private static void tell(Field f, GenericSparringMob mob) {
    }

    private static long read(Object o, long at, int kind) {
        return switch (kind) {
            case BOOLEAN -> UNSAFE.getBoolean(o, at) ? 1L : 0L;
            case BYTE -> UNSAFE.getByte(o, at);
            case SHORT -> UNSAFE.getShort(o, at);
            case CHAR -> UNSAFE.getChar(o, at);
            case INT, FLOAT -> UNSAFE.getInt(o, at);
            default -> UNSAFE.getLong(o, at);
        };
    }

    private static void write(Object o, long at, int kind, long value) {
        switch (kind) {
            case BOOLEAN -> UNSAFE.putBooleanVolatile(o, at, value != 0L);
            case BYTE -> UNSAFE.putByteVolatile(o, at, (byte) value);
            case SHORT -> UNSAFE.putShortVolatile(o, at, (short) value);
            case CHAR -> UNSAFE.putCharVolatile(o, at, (char) value);
            case INT, FLOAT -> UNSAFE.putIntVolatile(o, at, (int) value);
            default -> UNSAFE.putLongVolatile(o, at, value);
        }
    }
}
