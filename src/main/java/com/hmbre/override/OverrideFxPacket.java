package com.hmbre.override;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server -> client: an OVERRIDE debug-space sequence starts, or a held one goes on. */
public final class OverrideFxPacket {
    public enum Kind {
        /** The whole sequence at once. */
        RUN,
        /** Deploy the space and wait. */
        HOLD,
        /** The held item was let go: delete the targets. */
        RELEASE,
        /** Holding was broken off: fold back. */
        CANCEL
    }

    public final Kind kind;
    /** HOLD: the space unfolds against a Null space. */
    public final boolean slow;
    /** RELEASE, CANCEL: ticks since the start. */
    public final int resumeAt;
    public final int userId;
    public final double x;
    public final double y;
    public final double z;
    /** Floor of the debug space: the world bottom, wherever the sword is used. */
    public final double floorY;
    public final float radius;
    public final long startTime;
    public final boolean erase;
    /** The user's sword is switched to the thorough erase: everybody sees it in purple. */
    public final boolean full;
    /** Targets chosen by the server, in deletion order (a Null always last). */
    public final int[] targets;

    public OverrideFxPacket(Kind kind, boolean slow, int resumeAt, int userId, double x, double y, double z, double floorY, float radius, long startTime,
                            boolean erase, boolean full, int[] targets) {
        this.kind = kind;
        this.slow = slow;
        this.resumeAt = resumeAt;
        this.floorY = floorY;
        this.targets = targets;
        this.userId = userId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.radius = radius;
        this.startTime = startTime;
        this.erase = erase;
        this.full = full;
    }

    public static void encode(OverrideFxPacket p, FriendlyByteBuf buf) {
        buf.writeEnum(p.kind);
        buf.writeBoolean(p.slow);
        buf.writeVarInt(p.resumeAt);
        buf.writeVarInt(p.userId);
        buf.writeDouble(p.x);
        buf.writeDouble(p.y);
        buf.writeDouble(p.z);
        buf.writeDouble(p.floorY);
        buf.writeFloat(p.radius);
        buf.writeLong(p.startTime);
        buf.writeBoolean(p.erase);
        buf.writeBoolean(p.full);
        buf.writeVarIntArray(p.targets);
    }

    public static OverrideFxPacket decode(FriendlyByteBuf buf) {
        return new OverrideFxPacket(buf.readEnum(Kind.class), buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readDouble(), buf.readFloat(), buf.readLong(), buf.readBoolean(), buf.readBoolean(), buf.readVarIntArray());
    }

    public static void handle(OverrideFxPacket p, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.hmbre.override.client.OverrideFx.receive(p));
        ctx.get().setPacketHandled(true);
    }
}
