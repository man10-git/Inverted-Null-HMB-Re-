package com.hmbre.nullworld;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server -> client: OVERRIDE sectors near the player in the Null world (flag 1 = rift open). */
public final class NullWorldPacket {
    public final int[] xs;
    public final int[] zs;
    public final byte[] flags;
    /** The player's own road: its zone, the distance it started from and 1 = travelling, 2 = reached. */
    public final Run run;

    public record Run(int zx, int zz, float d0, byte state) {}

    public NullWorldPacket(int[] xs, int[] zs, byte[] flags, Run run) {
        this.xs = xs;
        this.zs = zs;
        this.flags = flags;
        this.run = run;
    }

    public static void encode(NullWorldPacket p, FriendlyByteBuf buf) {
        buf.writeVarInt(p.xs.length);
        for (int i = 0; i < p.xs.length; i++) {
            buf.writeInt(p.xs[i]);
            buf.writeInt(p.zs[i]);
            buf.writeByte(p.flags[i]);
        }
        buf.writeInt(p.run.zx());
        buf.writeInt(p.run.zz());
        buf.writeFloat(p.run.d0());
        buf.writeByte(p.run.state());
    }

    public static NullWorldPacket decode(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), 512);
        int[] xs = new int[n];
        int[] zs = new int[n];
        byte[] fl = new byte[n];
        for (int i = 0; i < n; i++) {
            xs[i] = buf.readInt();
            zs[i] = buf.readInt();
            fl[i] = buf.readByte();
        }
        Run run = new Run(buf.readInt(), buf.readInt(), buf.readFloat(), buf.readByte());
        return new NullWorldPacket(xs, zs, fl, run);
    }

    public static void handle(NullWorldPacket p, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> com.hmbre.nullworld.client.NullWorldClient.receive(p));
        ctx.get().setPacketHandled(true);
    }
}
