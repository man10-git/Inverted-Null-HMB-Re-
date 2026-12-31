package com.hmbre.nullboss.client;

import com.hmbre.HmbRe;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.util.FormattedCharSequence;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * The name card shown with the first shockwave (start of EXPAND): "INVERTED NULL" for about
 * three seconds. Letters are decoded out of noise, hold, then break apart.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class NullTitle {

    /** Total display time in ticks. */
    private static final float LEN = 62.0F;
    private static final String NAME = "INVERTED NULL";
    private static final String NOISE = "#%&01/\\\\<>?!*=+";

    private NullTitle() {}

    /** Ticks since the first shockwave, or -1 when the card is not shown. */
    private static float since(InvertedNullEntity e, float partial) {
        if (e == null) {
            return -1.0F;
        }
        float st = e.stateTime(partial);
        if (e.getState() == NullState.EXPAND) {
            return st;
        }
        if (e.getState() == NullState.CORRUPT) {
            return NullState.EXPAND.duration + st;
        }
        return -1.0F;
    }

    private static float hash(int a, int b) {
        int h = a * 374761393 + b * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (float) 0x1000000;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.options.hideGui) {
            return;
        }
        NullFx.barOfItsOwn(event.getGuiGraphics());
        float partial = event.getPartialTick();
        InvertedNullEntity e = NullFx.nearestNull();
        float t = since(e, partial);
        if (t < 0.0F || t > LEN) {
            return;
        }
        GuiGraphics g = event.getGuiGraphics();
        Font font = mc.font;
        int sw = g.guiWidth();
        int sh = g.guiHeight();
        int tick = (int) t;
        float in = Mth.clamp(t / 10.0F, 0.0F, 1.0F);
        float out = Mth.clamp((LEN - t) / 12.0F, 0.0F, 1.0F);
        float alpha = Math.min(in * 1.4F, out);

        // letters: decoded left to right out of noise, broken again at the end
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < NAME.length(); i++) {
            char ch = NAME.charAt(i);
            float decode = t - 2.0F - i * 0.9F;
            boolean noisy = decode < 0.0F || (out < 1.0F && hash(tick, i + 40) > out)
                    || hash(tick / 2, i + 90) > 0.985F;
            if (ch != ' ' && noisy) {
                ch = NOISE.charAt((int) (hash(tick, i) * NOISE.length()));
            }
            sb.append(ch).append(' ');
        }
        String text = sb.toString().trim();
        FormattedCharSequence styled = NullDraw.styled(text);
        float scale = 3.0F;
        int tw = font.width(styled);
        float cx = sw / 2.0F;
        float cy = sh * 0.34F;
        int a = (int) (alpha * 255);
        if (a <= 4) {
            return;
        }
        // thin rules that open with the shockwave
        float open = 1.0F - (float) Math.pow(1.0F - Mth.clamp(t / 14.0F, 0, 1), 3);
        int half = (int) (tw * scale * 0.6F * open);
        int ruleCol = (Math.min(255, (int) (a * 0.8F)) << 24) | 0xFFFFFF;
        g.fill((int) cx - half, (int) (cy - 8 * scale), (int) cx + half, (int) (cy - 8 * scale) + 1, ruleCol);
        g.fill((int) cx - half, (int) (cy + 12 * scale), (int) cx + half, (int) (cy + 12 * scale) + 1, ruleCol);

        g.pose().pushPose();
        g.pose().translate(cx, cy, 0);
        g.pose().scale(scale, scale, 1.0F);
        // chromatic split + slice jitter on a glitch frame
        boolean glitch = hash(tick, 7) > 0.8F || t < 6.0F;
        int slip = glitch ? (int) ((hash(tick, 8) - 0.5F) * 4) : 0;
        if (glitch) {
            NullDraw.text(g, font, styled, -tw / 2 - 1 + slip, -4, (a / 2 << 24) | 0x40FF60);
            NullDraw.text(g, font, styled, -tw / 2 + 1 - slip, -4, (a / 2 << 24) | 0xFF3060);
        }
        NullDraw.text(g, font, styled, -tw / 2 + slip, -4, (a << 24) | 0xF4F6FF);
        g.pose().popPose();

        // subtitle
        String sub = "// UNREGISTERED ENTITY : NULL_REF";
        FormattedCharSequence ss = NullDraw.styled(sub);
        int sa = (int) (a * Mth.clamp((t - 14.0F) / 8.0F, 0, 1));
        if (sa > 4) {
            NullDraw.text(g, font, ss, (int) (cx - font.width(ss) / 2.0F), (int) (cy + 16 * scale), (sa << 24) | 0xB0B8C8);
        }
    }
}
