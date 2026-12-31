package com.hmbre.client.item;

import com.hmbre.HmbRe;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Replaces the vanilla item name above the hotbar by the animated one for the special items. */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class HeldNameOverlay {

    private static Item item;
    @com.hmbre.agent.Firm
    private static String name = "";
    private static long since;

    private HeldNameOverlay() {}

    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ItemStack held = mc.player == null ? ItemStack.EMPTY : mc.player.getMainHandItem();
        Item now = HmbItemStyle.of(held) == null ? null : held.getItem();
        String n = now == null ? "" : held.getHoverName().getString();
        if (now != item || !n.equals(name)) {
            item = now;
            name = n;
            since = Util.getMillis();
        }
    }

    @SubscribeEvent
    public static void onOverlay(RenderGuiOverlayEvent.Pre event) {
        if (!event.getOverlay().id().equals(VanillaGuiOverlay.ITEM_NAME.id())) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gameMode == null || mc.options.hideGui
                || mc.gameMode.getPlayerMode() == GameType.SPECTATOR) {
            return;
        }
        ItemStack held = mc.player.getMainHandItem();
        HmbItemStyle style = HmbItemStyle.of(held);
        if (style == null) {
            return;
        }
        event.setCanceled(true);
        if (held.getItem() != item) {
            return; // the new item starts with the next tick
        }
        NameFx.Mode mode = NameFx.mode(style);
        float t = (Util.getMillis() - since) / 50.0F;
        float life = NameFx.hotbarTicks(mode) * mc.options.notificationDisplayTime().get().floatValue();
        if (t >= life) {
            return;
        }
        int shift = mc.gui instanceof ForgeGui g ? Math.max(g.leftHeight, g.rightHeight) : 59;
        int y = event.getWindow().getGuiScaledHeight() - Math.max(shift, 59);
        if (!mc.gameMode.canHurtPlayer()) {
            y += 14;
        }
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        NameFx.drawCentered(event.getGuiGraphics(), mode, name, event.getWindow().getGuiScaledWidth() / 2.0F, y, t,
                Mth.clamp((life - t) / 10.0F, 0.0F, 1.0F));
    }
}
