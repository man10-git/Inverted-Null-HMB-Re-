package com.hmbre.nullboss;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Server -> client: a VFX event decided by the server at run time (positions that depend on
 * where the target is, so they cannot be derived from the attack seed).
 */
public final class NullFxPacket {
    /** DATA RAIN: a pillar will land at (x, y, z) after {@code delay} ticks. */
    public static final byte RAIN_STRIKE = 0;
    /** The next client removal of this entity is legitimate (untrack / end of the Null). */
    public static final byte RELEASE = 1;
    /** This Null has ended. */
    public static final byte GONE = 2;

    public final int entityId;
    public final byte type;
    public final float x;
    public final float y;
    public final float z;
    public final int delay;

    public NullFxPacket(int entityId, byte type, float x, float y, float z, int delay) {
        this.entityId = entityId;
        this.type = type;
        this.x = x;
        this.y = y;
        this.z = z;
        this.delay = delay;
    }

    public static void encode(NullFxPacket p, FriendlyByteBuf buf) {
        buf.writeVarInt(p.entityId);
        buf.writeByte(p.type);
        buf.writeFloat(p.x);
        buf.writeFloat(p.y);
        buf.writeFloat(p.z);
        buf.writeVarInt(p.delay);
    }

    public static NullFxPacket decode(FriendlyByteBuf buf) {
        return new NullFxPacket(buf.readVarInt(), buf.readByte(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readVarInt());
    }

    public static void handle(NullFxPacket p, Supplier<NetworkEvent.Context> ctx) {
        if (p.type == RELEASE) {
            try {
                com.hmbre.agent.BodyGuard.allowNextClientRemove(p.entityId);
            } catch (Throwable ignored) {
            }
            ctx.get().setPacketHandled(true);
            return;
        }
        if (p.type == GONE) {
            ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> com.hmbre.client.EndedBodies.add(p.entityId)));
            ctx.get().setPacketHandled(true);
            return;
        }
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.hmbre.nullboss.client.NullVfx.receive(p));
        ctx.get().setPacketHandled(true);
    }
}
