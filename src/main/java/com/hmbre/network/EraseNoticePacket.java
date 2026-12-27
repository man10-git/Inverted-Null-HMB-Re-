package com.hmbre.network;

import com.hmbre.client.RenderControllers;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Server→Client: "this entity was just erased". Lets the client strip the mod's
 * render-controller even when it never had the entity itself (e.g. a Moon/Sun titan spawned
 * high in the sky, outside the client's own targeting range).
 */
public class EraseNoticePacket {
    private final UUID target;
    private final String entityClass;
    /** Nothing but the picture is to go: one body among many. */
    private final boolean bodyOnly;

    public EraseNoticePacket(UUID target, String entityClass) {
        this(target, entityClass, false);
    }

    public EraseNoticePacket(UUID target, String entityClass, boolean bodyOnly) {
        this.bodyOnly = bodyOnly;
        this.target = target;
        this.entityClass = entityClass == null ? "" : entityClass;
    }

    public static void encode(EraseNoticePacket msg, FriendlyByteBuf buf) {
        buf.writeUUID(msg.target);
        buf.writeUtf(msg.entityClass, 256);
        buf.writeBoolean(msg.bodyOnly);
    }

    public static EraseNoticePacket decode(FriendlyByteBuf buf) {
        return new EraseNoticePacket(buf.readUUID(), buf.readUtf(256), buf.readBoolean());
    }

    public static void handle(EraseNoticePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
                    if (msg.bodyOnly) {
                        com.hmbre.client.SeenBodies.drop(msg.target);
                        return;
                    }
                    com.hmbre.client.SeenBodies.lookForMore(msg.entityClass);
                    try {
                        RenderControllers.trackErased(msg.target, msg.entityClass);
                    } catch (Throwable t) {
                    }
                    try {
                        com.hmbre.client.SeenBodies.drop(msg.target);
                    } catch (Throwable ignored) {
                    }
                    // Also drop UUID-keyed client state (POJO-boss render state stores and
                    // their recovery backups) so a controller-only boss stops being drawn.
                    com.hmbre.client.SeenBodies.forget(msg.target);
                }));
        ctx.get().setPacketHandled(true);
    }
}
