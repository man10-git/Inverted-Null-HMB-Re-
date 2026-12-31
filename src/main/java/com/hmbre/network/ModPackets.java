package com.hmbre.network;

import com.hmbre.HmbRe;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

public final class ModPackets {
    private static final String PROTOCOL = "1";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(HmbRe.MODID, "main"),
            () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);

    private static int id = 0;

    public static void register() {
        CHANNEL.messageBuilder(EraseNoticePacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(EraseNoticePacket::encode)
                .decoder(EraseNoticePacket::decode)
                .consumerMainThread(EraseNoticePacket::handle)
                .add();
        CHANNEL.messageBuilder(CoreEndedPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(CoreEndedPacket::encode)
                .decoder(CoreEndedPacket::decode)
                .consumerMainThread(CoreEndedPacket::handle)
                .add();
        CHANNEL.messageBuilder(OverrideClickPacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(OverrideClickPacket::encode)
                .decoder(OverrideClickPacket::decode)
                .consumerMainThread(OverrideClickPacket::handle)
                .add();
        CHANNEL.messageBuilder(FirewallVisualPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(FirewallVisualPacket::encode)
                .decoder(FirewallVisualPacket::decode)
                .consumerMainThread(FirewallVisualPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.nullboss.NullAnalysisPacket.class, id++,
                        NetworkDirection.PLAY_TO_CLIENT)
                .encoder(com.hmbre.nullboss.NullAnalysisPacket::encode)
                .decoder(com.hmbre.nullboss.NullAnalysisPacket::decode)
                .consumerMainThread(com.hmbre.nullboss.NullAnalysisPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.override.OverrideFxPacket.class, id++,
                        NetworkDirection.PLAY_TO_CLIENT)
                .encoder(com.hmbre.override.OverrideFxPacket::encode)
                .decoder(com.hmbre.override.OverrideFxPacket::decode)
                .consumerMainThread(com.hmbre.override.OverrideFxPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.nullboss.NullFxPacket.class, id++,
                        NetworkDirection.PLAY_TO_CLIENT)
                .encoder(com.hmbre.nullboss.NullFxPacket::encode)
                .decoder(com.hmbre.nullboss.NullFxPacket::decode)
                .consumerMainThread(com.hmbre.nullboss.NullFxPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.nullworld.NullWorldPacket.class, id++,
                        NetworkDirection.PLAY_TO_CLIENT)
                .encoder(com.hmbre.nullworld.NullWorldPacket::encode)
                .decoder(com.hmbre.nullworld.NullWorldPacket::decode)
                .consumerMainThread(com.hmbre.nullworld.NullWorldPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.nullworld.NullRunFxPacket.class, id++,
                        NetworkDirection.PLAY_TO_CLIENT)
                .encoder(com.hmbre.nullworld.NullRunFxPacket::encode)
                .decoder(com.hmbre.nullworld.NullRunFxPacket::decode)
                .consumerMainThread(com.hmbre.nullworld.NullRunFxPacket::handle)
                .add();
        CHANNEL.messageBuilder(com.hmbre.item.ItemModes.Packet.class, id++,
                        NetworkDirection.PLAY_TO_SERVER)
                .encoder(com.hmbre.item.ItemModes.Packet::encode)
                .decoder(com.hmbre.item.ItemModes.Packet::decode)
                .consumerMainThread(com.hmbre.item.ItemModes.Packet::handle)
                .add();
        CHANNEL.messageBuilder(DefenseStatePacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(DefenseStatePacket::encode)
                .decoder(DefenseStatePacket::decode)
                .consumerMainThread(DefenseStatePacket::handle)
                .add();
        CHANNEL.messageBuilder(SeenBodiesPacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(SeenBodiesPacket::encode)
                .decoder(SeenBodiesPacket::decode)
                .consumerMainThread(SeenBodiesPacket::handle)
                .add();
        CHANNEL.messageBuilder(StillTherePacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(StillTherePacket::encode)
                .decoder(StillTherePacket::decode)
                .consumerMainThread(StillTherePacket::handle)
                .add();
        CHANNEL.messageBuilder(FirewallNoticePacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(FirewallNoticePacket::encode)
                .decoder(FirewallNoticePacket::decode)
                .consumerMainThread(FirewallNoticePacket::handle)
                .add();
        CHANNEL.messageBuilder(RelicLockPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(RelicLockPacket::encode)
                .decoder(RelicLockPacket::decode)
                .consumerMainThread(RelicLockPacket::handle)
                .add();
        CHANNEL.messageBuilder(NamelessEndedPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(NamelessEndedPacket::encode)
                .decoder(NamelessEndedPacket::decode)
                .consumerMainThread(NamelessEndedPacket::handle)
                .add();
        CHANNEL.messageBuilder(SeamPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(SeamPacket::encode)
                .decoder(SeamPacket::decode)
                .consumerMainThread(SeamPacket::handle)
                .add();
        CHANNEL.messageBuilder(SwordPacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(SwordPacket::encode)
                .decoder(SwordPacket::decode)
                .consumerMainThread(SwordPacket::handle)
                .add();
    }

    private ModPackets() {}
}