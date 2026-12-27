package com.hmbre.network;

import com.hmbre.defense.DefenseState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server -> client: the defense this player has now, null for none. */
public record DefenseStatePacket(DefenseState.Mode mode) {

    public static void encode(DefenseStatePacket p, FriendlyByteBuf buf) {
        buf.writeByte(p.mode == null ? -1 : p.mode.ordinal());
    }

    public static DefenseStatePacket decode(FriendlyByteBuf buf) {
        int i = buf.readByte();
        return new DefenseStatePacket(i < 0 ? null : DefenseState.Mode.values()[i]);
    }

    public static void handle(DefenseStatePacket p, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.hmbre.client.DefenseClient.set(p.mode));
        ctx.get().setPacketHandled(true);
    }
}
