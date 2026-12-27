package com.hmbre.nullboss;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Server -> client: Null analysed an incoming interference and nullified it. The client shows
 * the nature of the interference (value / vector / method name) and then breaks it apart.
 */
public final class NullAnalysisPacket {
    public static final byte DAMAGE = 0;
    public static final byte KNOCKBACK = 1;
    public static final byte METHOD = 2;
    public static final byte CRITICAL = 3;
    public static final byte SAMPLE = 4;
    /** A direct memory / field level write (the large presentation, client NullBreachFx). */
    public static final byte BREACH = 5;

    public final int entityId;
    public final byte kind;
    public final float value;
    public final float vx;
    public final float vy;
    public final float vz;
    public final String text;
    /** How many interferences of this kind this one notice stands for (spam is merged). */
    public final int count;

    public NullAnalysisPacket(int entityId, byte kind, float value, float vx, float vy, float vz,
                              String text) {
        this(entityId, kind, value, vx, vy, vz, text, 1);
    }

    public NullAnalysisPacket(int entityId, byte kind, float value, float vx, float vy, float vz,
                              String text, int count) {
        this.count = Math.max(1, count);
        this.entityId = entityId;
        this.kind = kind;
        this.value = value;
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
        this.text = text == null ? "" : text;
    }

    public static void encode(NullAnalysisPacket p, FriendlyByteBuf buf) {
        buf.writeVarInt(p.entityId);
        buf.writeByte(p.kind);
        buf.writeFloat(p.value);
        buf.writeFloat(p.vx);
        buf.writeFloat(p.vy);
        buf.writeFloat(p.vz);
        buf.writeUtf(p.text, 256);
        buf.writeVarInt(p.count);
    }

    public static NullAnalysisPacket decode(FriendlyByteBuf buf) {
        return new NullAnalysisPacket(buf.readVarInt(), buf.readByte(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readUtf(256), buf.readVarInt());
    }

    public static void handle(NullAnalysisPacket p, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.hmbre.nullboss.client.NullAnalysisFx.receive(p));
        ctx.get().setPacketHandled(true);
    }
}
