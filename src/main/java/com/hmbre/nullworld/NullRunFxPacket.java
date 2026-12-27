package com.hmbre.nullworld;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server -> client: one piece of the Null's interference on the road (eyes, strikes, walls). */
public final class NullRunFxPacket {
    public static final byte EYES_NEAR = 0;
    public static final byte EYES_SKY = 1;
    /** pos = impact on the road, aux = where it comes from, dur = warning ticks. */
    public static final byte STRIKE = 2;
    /** pos = wall centre, aux = (dirX, 0, dirZ). */
    public static final byte WALL = 3;
    public static final byte DISSOLVE = 4;
    /** The OVERRIDE zone was reached: interference stops. pos = zone centre. */
    public static final byte HALT = 5;
    /** A beam across the road from the side. pos = emitter, aux = far end, dur = warning ticks. */
    public static final byte BEAM = 6;
    /** A void beside the road that drags the player off it. pos = centre, dur = length. */
    public static final byte PULL = 7;
    /** A stretch of road deleted for a while. pos = from, aux = to, dur = warning ticks. */
    public static final byte GAP = 8;

    public final byte type;
    public final Vec3 pos;
    public final Vec3 aux;
    public final int dur;

    public NullRunFxPacket(byte type, Vec3 pos, Vec3 aux, int dur) {
        this.type = type;
        this.pos = pos;
        this.aux = aux;
        this.dur = dur;
    }

    public static void encode(NullRunFxPacket p, FriendlyByteBuf buf) {
        buf.writeByte(p.type);
        buf.writeDouble(p.pos.x);
        buf.writeDouble(p.pos.y);
        buf.writeDouble(p.pos.z);
        buf.writeFloat((float) p.aux.x);
        buf.writeFloat((float) p.aux.y);
        buf.writeFloat((float) p.aux.z);
        buf.writeVarInt(p.dur);
    }

    public static NullRunFxPacket decode(FriendlyByteBuf buf) {
        byte type = buf.readByte();
        Vec3 pos = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
        Vec3 aux = new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat());
        return new NullRunFxPacket(type, pos, aux, buf.readVarInt());
    }

    public static void handle(NullRunFxPacket p, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.hmbre.nullworld.client.NullRunClient.receive(p));
        ctx.get().setPacketHandled(true);
    }
}
