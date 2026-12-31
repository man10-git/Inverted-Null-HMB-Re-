package com.hmbre.network;

import com.hmbre.HmbRe;
import com.hmbre.util.RawReflect;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.ICustomPacket;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.simple.SimpleChannel;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * HMB's messages come through the one place where the game hands out those of all mods. Whoever stands
 * there can cut a mod off without touching the mod. They are taken out of the connection before they
 * get there. The game's own way stays, for when this one cannot be laid.
 */
public final class OwnDoor extends ChannelInboundHandlerAdapter {

    private static final String BEFORE = "packet_handler";
    private static final ResourceLocation NAME = new ResourceLocation(HmbRe.MODID, "main");

    /** Forge's own reader of the channel's messages. */
    private static Object reader;
    private static Method read;
    private static Constructor<?> context;
    private static boolean failed;

    private final Connection connection;

    private OwnDoor(Connection connection) {
        this.connection = connection;
    }

    /** Once a tick: it may have been taken out again. */
    public static void keep(Connection connection) {
        Channel channel = connection == null || failed ? null : connection.channel();
        if (channel == null || !channel.isOpen() || !ready()) {
            return;
        }
        try {
            ChannelHandlerContext last = channel.pipeline().context(BEFORE);
            if (last != null && channel.pipeline().get(OwnDoor.class) == null) {
                channel.pipeline().addBefore(BEFORE, null, new OwnDoor(connection));
            }
        } catch (RuntimeException ignored) {
            // closing just now, or somebody else was faster
        }
    }

    private static boolean ready() {
        if (read != null) {
            return true;
        }
        try {
            for (Field f : RawReflect.fields(SimpleChannel.class)) {
                if (f.getType().getSimpleName().equals("IndexedMessageCodec")) {
                    reader = f.get(ModPackets.CHANNEL);
                }
            }
            for (Constructor<?> c : NetworkEvent.Context.class.getDeclaredConstructors()) {
                if (c.getParameterCount() == 3 && c.getParameterTypes()[0] == Connection.class
                        && c.getParameterTypes()[2] == int.class) {
                    RawReflect.open(c);
                    context = c;
                }
            }
            for (Method m : RawReflect.methods(reader.getClass())) {
                if (m.getName().equals("consume") && m.getParameterCount() == 3 && context != null) {
                    RawReflect.open(m);
                    read = m;
                }
            }
        } catch (Throwable t) {
        }
        failed = read == null;
        return !failed;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) throws Exception {
        if (message instanceof ICustomPacket<?> packet && NAME.equals(packet.getName()) && take(packet)) {
            return;
        }
        super.channelRead(ctx, message);
    }

    /** @return false when it was not read: the usual way may still manage */
    private boolean take(ICustomPacket<?> packet) {
        NetworkDirection to = packet.getDirection();
        FriendlyByteBuf data = packet.getInternalData();
        if (to != NetworkDirection.PLAY_TO_CLIENT && to != NetworkDirection.PLAY_TO_SERVER || data == null) {
            return false;
        }
        int start = data.readerIndex();
        try {
            NetworkEvent.Context about = (NetworkEvent.Context) context.newInstance(this.connection, to, packet.getIndex());
            Supplier<NetworkEvent.Context> asked = () -> about;
            read.invoke(reader, data, packet.getIndex(), asked);
            return true;
        } catch (Throwable t) {
            data.readerIndex(start);
            return false;
        }
    }
}
