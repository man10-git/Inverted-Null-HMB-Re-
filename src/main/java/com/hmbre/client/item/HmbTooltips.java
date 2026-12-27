package com.hmbre.client.item;

import com.hmbre.HmbRe;
import com.hmbre.client.firewall.FirewallPreview;
import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.NullBoss;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.datafixers.util.Either;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector2ic;
import org.joml.Vector3f;

import java.util.List;

/**
 * Tooltips of the special items: every line in the mod font (attributes included, OVERRIDE's
 * damage reads INF, FIREWALL's armor NaN), a live model preview under the name and an animated
 * wireframe background (white / black for Null, green / black for OVERRIDE and FIREWALL).
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class HmbTooltips {

    private static final ResourceLocation FONT = NullBoss.FONT;
    private static final int PREVIEW_W = 84;
    private static final int PREVIEW_H = 58;

    private HmbTooltips() {}

    // =====================================================================================
    // Registration
    // =====================================================================================

    /** The animated title (replaces the plain name line). */
    public record Name(String text, HmbItemStyle style) implements TooltipComponent {
    }

    public record Preview(ItemStack stack, HmbItemStyle style) implements TooltipComponent {
    }

    @Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Factories {
        @SubscribeEvent
        public static void onRegister(RegisterClientTooltipComponentFactoriesEvent event) {
            event.register(Preview.class, PreviewComponent::new);
            event.register(Name.class, NameComponent::new);
        }

        private Factories() {}
    }

    // =====================================================================================
    // Text: font, INF / NaN
    // =====================================================================================

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemTooltip(ItemTooltipEvent event) {
        HmbItemStyle style = HmbItemStyle.of(event.getItemStack());
        if (style == null) {
            return;
        }
        List<Component> lines = event.getToolTip();
        if (com.hmbre.item.RelicLock.isLockedHere(event.getItemStack())) {
            lines.add(Component.translatable("tooltip.hmbre.locked").withStyle(ChatFormatting.RED));
        }
        if (style == HmbItemStyle.FIREWALL) {
            lines.add(Component.empty());
            lines.add(Component.translatable("item.modifiers.chest").withStyle(ChatFormatting.GRAY));
            lines.add(Component.literal(" ").append(Component.translatable("attribute.modifier.plus.0", "NaN",
                    Component.translatable("attribute.name.generic.armor"))).withStyle(ChatFormatting.BLUE));
            lines.add(Component.literal(" ").append(Component.translatable("attribute.modifier.plus.0", "NaN",
                    Component.translatable("attribute.name.generic.armor_toughness"))).withStyle(ChatFormatting.BLUE));
        }
        boolean first = true;
        for (TooltipSwitch t : TooltipSwitch.values()) {
            if (t.item != style) {
                continue;
            }
            if (first) {
                lines.add(Component.empty());
                first = false;
            }
            // thorough search is a way of removing: it rests while the sword kills
            boolean idle = t == TooltipSwitch.OVERRIDE_DEEP && TooltipSwitch.OVERRIDE_KILL.isOn();
            ChatFormatting state = idle ? ChatFormatting.DARK_GRAY
                    : t.isOn() ? green(style, ChatFormatting.GREEN) : ChatFormatting.RED;
            int mashed = t.mashed();
            lines.add(Component.translatable(t.ctrl ? "tooltip.hmbre.key.ctrl"
                            : "tooltip.hmbre.key.space")
                    .withStyle(ChatFormatting.DARK_GRAY)
                    .append(Component.translatable(t.label).withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(" [" + (mashed > 0
                            ? "■".repeat(mashed) + "□".repeat(TooltipSwitch.MASH - mashed) : t.state()) + "]")
                            .withStyle(mashed > 0 ? ChatFormatting.LIGHT_PURPLE : state)));
            if (t.isOn() && !idle && t != TooltipSwitch.FIREWALL_KEYBINDS) {
                boolean most = t == TooltipSwitch.OVERRIDE_DEEP && OverrideTint.full();
                lines.add(Component.translatable(t.label + (most ? ".full" : ".on"))
                        .withStyle(green(style, ChatFormatting.DARK_GREEN)));
            }
            if (t == TooltipSwitch.OVERRIDE_DEEP && !OverrideTint.full()) {
                lines.add(Component.translatable("tooltip.hmbre.key.space_mash").withStyle(ChatFormatting.DARK_GRAY)
                        .append(Component.translatable("tooltip.hmbre.override.full").withStyle(ChatFormatting.GRAY)));
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            Component line = lines.get(i);
            if (style == HmbItemStyle.OVERRIDE && mentions(line, "attribute.name.generic.attack_damage")) {
                line = Component.literal(" ").append(Component.translatable("attribute.modifier.equals.0", "INF",
                        Component.translatable("attribute.name.generic.attack_damage")))
                        .withStyle(OverrideTint.text(ChatFormatting.DARK_GREEN));
            }
            MutableComponent styled = style == HmbItemStyle.OVERRIDE ? tinted(line) : line.copy();
            lines.set(i, styled.withStyle(st -> st.withFont(FONT)));
        }
    }

    /** The game writes its own lines in green, too. */
    private static MutableComponent tinted(Component line) {
        if (!OverrideTint.full()) {
            return line.copy();
        }
        MutableComponent out = MutableComponent.create(line.getContents()).setStyle(line.getStyle());
        var color = line.getStyle().getColor();
        for (ChatFormatting green : new ChatFormatting[]{ChatFormatting.GREEN, ChatFormatting.DARK_GREEN}) {
            if (color != null && color.equals(net.minecraft.network.chat.TextColor.fromLegacyFormat(green))) {
                out.withStyle(OverrideTint.text(green));
            }
        }
        line.getSiblings().forEach(sibling -> out.append(tinted(sibling)));
        return out;
    }

    private static ChatFormatting green(HmbItemStyle style, ChatFormatting color) {
        return style == HmbItemStyle.OVERRIDE ? OverrideTint.text(color) : color;
    }

    private static boolean mentions(Component c, String key) {
        if (c.getContents() instanceof TranslatableContents tc) {
            if (tc.getKey().equals(key)) {
                return true;
            }
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component ac && mentions(ac, key)) {
                    return true;
                }
            }
        }
        for (Component sib : c.getSiblings()) {
            if (mentions(sib, key)) {
                return true;
            }
        }
        return false;
    }

    // =====================================================================================
    // Preview component
    // =====================================================================================

    @SubscribeEvent
    public static void onGather(RenderTooltipEvent.GatherComponents event) {
        HmbItemStyle style = HmbItemStyle.of(event.getItemStack());
        if (style == null) {
            return;
        }
        List<Either<net.minecraft.network.chat.FormattedText, TooltipComponent>> el = event.getTooltipElements();
        if (!el.isEmpty() && el.get(0).left().isPresent()) {
            el.set(0, Either.right(new Name(event.getItemStack().getHoverName().getString(), style)));
        }
        el.add(Math.min(1, el.size()), Either.right(new Preview(event.getItemStack(), style)));
    }

    private static Name shownName;
    private static long shownSince;
    private static long shownLast;

    private static final class NameComponent implements ClientTooltipComponent {
        private final Name data;

        NameComponent(Name data) {
            this.data = data;
        }

        @Override
        public int getHeight() {
            return NameFx.height(NameFx.mode(this.data.style()));
        }

        @Override
        public int getWidth(Font font) {
            return NameFx.width(NameFx.mode(this.data.style()), this.data.text());
        }

        @Override
        public void renderImage(Font font, int x, int y, GuiGraphics gg) {
            // the animation starts over whenever the cursor comes to the item anew
            long now = net.minecraft.Util.getMillis();
            if (!this.data.equals(shownName) || now - shownLast > 200L) {
                shownName = this.data;
                shownSince = now;
            }
            shownLast = now;
            NameFx.drawTooltip(gg, NameFx.mode(this.data.style()), this.data.text(), x + 1, y + 1,
                    (now - shownSince) / 50.0F);
        }
    }

    private static final class PreviewComponent implements ClientTooltipComponent {
        private final Preview data;

        PreviewComponent(Preview data) {
            this.data = data;
        }

        /** FIREWALL is a wide, deep accessory: its preview is 1.5x the others. */
        private float sizeScale() {
            return this.data.style() == HmbItemStyle.FIREWALL ? 1.5F : 1.0F;
        }

        private int w() {
            return Math.round(PREVIEW_W * sizeScale());
        }

        private int h() {
            return Math.round(PREVIEW_H * sizeScale());
        }

        @Override
        public int getHeight() {
            return h() + 6;
        }

        @Override
        public int getWidth(Font font) {
            return w();
        }

        @Override
        public void renderImage(Font font, int x, int y, GuiGraphics gg) {
            Minecraft mc = Minecraft.getInstance();
            float time = time();
            int cx = x + w() / 2;
            int cy = y + h() / 2;
            HmbItemStyle style = this.data.style();
            ResourceLocation tex = switch (style) {
                case OVERRIDE -> net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS;
                case FIREWALL -> FirewallPreview.TEXTURE;
                case NULL, HALO -> NullBoss.SKIN;
            };
            float[] c = style.isNull() ? new float[]{1.0F, 1.0F, 1.0F} :
                    OverrideTint.of(style == HmbItemStyle.OVERRIDE && OverrideTint.full(), 0.3F, 1.0F, 0.55F);
            float pulse = 0.85F + 0.15F * (float) Math.sin(time * 0.2F);
            try {
                // glowing outline: soft outer rings, then a thin solid bright ring, then the model
                MultiBufferSource sil = HaloItemRenderer.silhouette(gg.bufferSource(), tex);
                // hairline: offsets of one real screen pixel (not one GUI pixel); Null gets none
                if (!style.isNull()) {
                    float px = 1.0F / (float) mc.getWindow().getGuiScale();
                    HaloItemRenderer.silhouetteColor(c[0] * pulse, c[1] * pulse, c[2] * pulse, 1.0F);
                    for (int i = 0; i < 8; i++) {
                        float dx = (float) Math.cos(i * Math.PI / 4) * px;
                        float dy = (float) Math.sin(i * Math.PI / 4) * px;
                        gg.pose().pushPose();
                        gg.pose().translate(dx, dy, 0.0F);
                        draw(gg, mc, sil, cx, cy, y, time, false);
                        gg.pose().popPose();
                    }
                    gg.flush();
                }
                draw(gg, mc, gg.bufferSource(), cx, cy, y, time, true);
                gg.flush();
            } catch (Throwable t) {
                if (!failed) {
                    failed = true;
                }
            }
            Lighting.setupFor3DItems();
            // separator
            int rgb = style.rgb();
            for (int i = 0; i < w(); i++) {
                float f = 1.0F - Math.abs(i - w() / 2.0F) / (w() / 2.0F);
                gg.fill(x + i, y + h() + 2, x + i + 1, y + h() + 3, ((int) (f * 200) << 24) | rgb);
            }
        }

        private void draw(GuiGraphics gg, Minecraft mc, MultiBufferSource buffers, int cx, int cy, int top, float time,
                          boolean main) {
            switch (this.data.style()) {
                case OVERRIDE -> renderItem(gg, mc, buffers, cx, cy, time, main);
                case FIREWALL -> renderFirewall(gg, buffers, cx, cy, time, main);
                case NULL -> renderNull(gg, mc, buffers, cx, top + h() - 2, time, main);
                case HALO -> renderHalo(gg, cx, cy, time);
            }
        }

        private void renderItem(GuiGraphics gg, Minecraft mc, MultiBufferSource buffers, int cx, int cy, float time,
                                boolean main) {
            PoseStack ps = gg.pose();
            ps.pushPose();
            ps.translate(cx, cy, 150.0F);
            ps.scale(44.0F, -44.0F, 44.0F);
            ps.mulPose(Axis.YP.rotationDegrees(40.0F * (float) Math.sin(time * 0.05F)));
            ps.mulPose(Axis.XP.rotationDegrees(8.0F * (float) Math.sin(time * 0.037F)));
            if (main) {
                Lighting.setupForFlatItems();
            }
            mc.getItemRenderer().renderStatic(this.data.stack(), ItemDisplayContext.FIXED, 0xF000F0,
                    OverlayTexture.NO_OVERLAY, ps, buffers, mc.level, 0);
            ps.popPose();
        }

        private void renderFirewall(GuiGraphics gg, MultiBufferSource buffers, int cx, int cy, float time, boolean main) {
            PoseStack ps = gg.pose();
            ps.pushPose();
            ps.translate(cx, cy, 150.0F);
            ps.scale(45.0F, 45.0F, 45.0F);
            if (main) {
                Lighting.setupForEntityInInventory();
            }
            FirewallPreview.render(ps, buffers, time, main);
            ps.popPose();
        }

        private void renderNull(GuiGraphics gg, Minecraft mc, MultiBufferSource buffers, int cx, int bottom, float time,
                                boolean main) {
            InvertedNullEntity e = previewNull(mc);
            if (e == null) {
                return;
            }
            e.tickCount = (int) time;
            float yaw = 20.0F * (float) Math.sin(time * 0.04F);
            e.yBodyRot = e.yBodyRotO = 180.0F + yaw;
            e.yHeadRot = e.yHeadRotO = 180.0F + yaw;
            e.setYRot(180.0F + yaw);
            e.setXRot(0.0F);
            e.xRotO = 0.0F;
            PoseStack ps = gg.pose();
            ps.pushPose();
            ps.translate(cx, bottom, 150.0F);
            ps.mulPoseMatrix(new Matrix4f().scaling(26.0F, 26.0F, -26.0F));
            ps.mulPose(new Quaternionf().rotateZ((float) Math.PI));
            if (main) {
                Lighting.setupForEntityInInventory();
            }
            var dispatcher = mc.getEntityRenderDispatcher();
            dispatcher.setRenderShadow(false);
            dispatcher.render(e, 0.0D, 0.0D, 0.0D, 0.0F, 1.0F, ps, buffers, 0xF000F0);
            dispatcher.setRenderShadow(true);
            ps.popPose();
        }
    }

    // ---- Null Halo: the structure worn behind the head, as projected wireframe ----------------

    private static final Vector3f[] ICO = new Vector3f[12];
    private static final List<int[]> ICO_EDGES = new java.util.ArrayList<>();

    static {
        float g = 1.618034F;
        int k = 0;
        for (int a = -1; a <= 1; a += 2) {
            for (int b = -1; b <= 1; b += 2) {
                ICO[k++] = new Vector3f(0, a, b * g).normalize();
                ICO[k++] = new Vector3f(a, b * g, 0).normalize();
                ICO[k++] = new Vector3f(b * g, 0, a).normalize();
            }
        }
        for (int i = 0; i < 12; i++) {
            for (int j = i + 1; j < 12; j++) {
                if (ICO[i].distance(ICO[j]) < 1.1F) {
                    ICO_EDGES.add(new int[]{i, j});
                }
            }
        }
    }

    private static void renderHalo(GuiGraphics gg, int cx, int cy, float time) {
        PoseStack ps = gg.pose();
        ps.pushPose();
        ps.translate(0.0F, 0.0F, 10.0F);
        Matrix4f m = ps.last().pose();
        VertexConsumer vc = gg.bufferSource().getBuffer(RenderType.gui());
        Quaternionf view = new Quaternionf().rotateX(0.18F + 0.1F * (float) Math.sin(time * 0.031F))
                .rotateY(0.75F * (float) Math.sin(time * 0.035F));
        float rot = time * 0.02F;
        float s = 27.0F;
        int white = 0xFFFFFF;
        int dim = 0xA8ACB8;
        ico3d(vc, m, view, new Quaternionf().rotateY(rot).rotateX(0.35F), 0.62F * s, cx, cy, white, 0.95F);
        ico3d(vc, m, view, new Quaternionf().rotateY(-rot * 1.7F).rotateZ(0.6F), 0.33F * s, cx, cy, dim, 0.8F);
        ring3d(vc, m, view, 0.86F * s, cx, cy, white, 0.85F);
        ring3d(vc, m, view, 0.98F * s, cx, cy, dim, 0.6F);
        for (int i = 0; i < 24; i++) {
            double a = i * Math.PI / 12 + rot * 2;
            float c = (float) Math.cos(a);
            float n = (float) Math.sin(a);
            float out = (i % 3 == 0 ? 0.98F : 0.92F) * s;
            seg3d(vc, m, view, new Vector3f(c * 0.87F * s, n * 0.87F * s, 0), new Vector3f(c * out, n * out, 0),
                    cx, cy, white, 0.8F, s);
        }
        ps.popPose();
    }

    private static void ico3d(VertexConsumer vc, Matrix4f m, Quaternionf view, Quaternionf spin, float r, float cx,
                              float cy, int rgb, float a) {
        for (int[] e : ICO_EDGES) {
            seg3d(vc, m, view, spin.transform(new Vector3f(ICO[e[0]]).mul(r)),
                    spin.transform(new Vector3f(ICO[e[1]]).mul(r)), cx, cy, rgb, a, r);
        }
    }

    private static void ring3d(VertexConsumer vc, Matrix4f m, Quaternionf view, float r, float cx, float cy, int rgb,
                               float a) {
        Vector3f prev = null;
        for (int i = 0; i <= 40; i++) {
            double ang = i * Math.PI / 20;
            Vector3f p = new Vector3f((float) Math.cos(ang) * r, (float) Math.sin(ang) * r, 0);
            if (prev != null) {
                seg3d(vc, m, view, new Vector3f(prev), new Vector3f(p), cx, cy, rgb, a, r);
            }
            prev = p;
        }
    }

    /** One wire with a soft glow; the far side is dimmer. */
    private static void seg3d(VertexConsumer vc, Matrix4f m, Quaternionf view, Vector3f p, Vector3f q, float cx,
                              float cy, int rgb, float a, float r) {
        view.transform(p);
        view.transform(q);
        float depth = 0.7F + 0.3F * (p.z + q.z) * 0.5F / r;
        line(vc, m, cx + p.x, cy - p.y, cx + q.x, cy - q.y, 2.6F, argb(a * depth * 0.13F, rgb));
        line(vc, m, cx + p.x, cy - p.y, cx + q.x, cy - q.y, 0.7F, argb(a * depth, rgb));
    }

    private static boolean failed;
    private static final java.util.concurrent.atomic.AtomicReference<InvertedNullEntity> PREVIEW =
            new java.util.concurrent.atomic.AtomicReference<>();

    private static InvertedNullEntity previewNull(Minecraft mc) {
        if (mc.level == null) {
            return null;
        }
        if (PREVIEW.get() == null || PREVIEW.get().level() != mc.level) {
            PREVIEW.set(new InvertedNullEntity(NullBoss.INVERTED_NULL.get(), mc.level));
            PREVIEW.get().setPreviewPose();
        }
        return PREVIEW.get();
    }

    private static float time() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null ? mc.level.getGameTime() + mc.getFrameTime()
                : (System.currentTimeMillis() % 1000000L) / 50.0F;
    }

    // =====================================================================================
    // Background
    // =====================================================================================

    @SubscribeEvent
    public static void onColor(RenderTooltipEvent.Color event) {
        if (HmbItemStyle.of(event.getItemStack()) == null) {
            return;
        }
        event.setBackground(0);
        event.setBorderStart(0);
        event.setBorderEnd(0);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPre(RenderTooltipEvent.Pre event) {
        HmbItemStyle style = HmbItemStyle.of(event.getItemStack());
        if (style == null || event.isCanceled()) {
            return;
        }
        Font font = event.getFont();
        List<ClientTooltipComponent> comps = event.getComponents();
        int w = 0;
        int h = comps.size() == 1 ? -2 : 0;
        for (ClientTooltipComponent c : comps) {
            w = Math.max(w, c.getWidth(font));
            h += c.getHeight();
        }
        Vector2ic pos = event.getTooltipPositioner().positionTooltip(event.getScreenWidth(), event.getScreenHeight(),
                event.getX(), event.getY(), w, h);
        drawBackground(event.getGraphics(), pos.x() - 4, pos.y() - 4, pos.x() + w + 4, pos.y() + h + 4, style, time());
    }

    private static void drawBackground(GuiGraphics gg, int x0, int y0, int x1, int y1, HmbItemStyle style, float t) {
        boolean nul = style.isNull();
        int line = style.rgb();
        PoseStack ps = gg.pose();
        ps.pushPose();
        ps.translate(0.0F, 0.0F, 400.0F);
        gg.fillGradient(x0, y0, x1, y1, nul ? 0xF2000000 : style.tint(0xF2000502),
                nul ? 0xF2101010 : style.tint(0xF2021A0A));
        gg.enableScissor(x0, y0, x1, y1);
        Matrix4f m = ps.last().pose();
        VertexConsumer vc = gg.bufferSource().getBuffer(RenderType.gui());
        float w = x1 - x0;
        float h = y1 - y0;
        float vx = x0 + w * 0.5F + (float) Math.sin(t * 0.013F) * w * 0.15F;
        float hy = y0 + h * 0.42F;
        // perspective floor and ceiling (a corridor of data) running towards the viewer
        int n = 9;
        float scroll = (t * 0.04F) % 1.0F;
        for (int i = 0; i < n; i++) {
            float d = 1.0F + (n - (i + scroll)) * 1.1F;
            float a = Math.max(0.0F, 0.55F - d * 0.045F);
            float yF = hy + (y1 - hy) * 1.6F / d;
            float yC = hy - (hy - y0) * 1.6F / d;
            line(vc, m, x0, yF, x1, yF, 0.8F, argb(a, line));
            line(vc, m, x0, yC, x1, yC, 0.8F, argb(a * 0.5F, line));
        }
        for (int k = -10; k <= 10; k++) {
            float far = vx + k * w * 0.02F;
            float near = vx + k * w * 0.14F;
            line(vc, m, far, hy, near, y1 + 20, 0.8F, argb(0.35F, line));
            line(vc, m, far, hy, near, y0 - 20, 0.8F, argb(0.15F, line));
        }
        // rotating wireframe solids
        cube(vc, m, x0 + w * 0.18F, y0 + h * 0.24F, Math.min(w, h) * 0.09F, t * 0.03F, argb(0.6F, line));
        cube(vc, m, x1 - w * 0.17F, y1 - h * 0.2F, Math.min(w, h) * 0.12F, -t * 0.022F, argb(0.45F, line));
        cube(vc, m, x1 - w * 0.12F, y0 + h * 0.15F, Math.min(w, h) * 0.05F, t * 0.05F, argb(0.5F, line));
        // a data streak sliding down
        float sy = y0 + (t * 1.3F % (h + 30)) - 15;
        line(vc, m, x0, sy, x1, sy, 1.2F, argb(0.25F, line));
        if (nul) {
            // inverted bands every now and then
            int q = (int) (t * 0.5F);
            if (Math.floorMod(q * 1103515245, 13) == 0) {
                float by = y0 + Math.floorMod(q * 7919, Math.max(1, (int) h));
                quad(vc, m, x0, by, x1, by, x1, by + 3, x0, by + 3, argb(0.85F, 0xFFFFFF));
            }
        }
        gg.flush();
        gg.disableScissor();
        // frame and corner brackets
        int frame = argb(0.9F, line);
        gg.fill(x0, y0, x1, y0 + 1, frame);
        gg.fill(x0, y1 - 1, x1, y1, frame);
        gg.fill(x0, y0, x0 + 1, y1, frame);
        gg.fill(x1 - 1, y0, x1, y1, frame);
        int br = argb(1.0F, nul ? 0xFFFFFF : style.tint(0x9BFFC0));
        int bl = 6;
        gg.fill(x0 - 1, y0 - 1, x0 + bl, y0 + 1, br);
        gg.fill(x0 - 1, y0 - 1, x0 + 1, y0 + bl, br);
        gg.fill(x1 - bl, y0 - 1, x1 + 1, y0 + 1, br);
        gg.fill(x1 - 1, y0 - 1, x1 + 1, y0 + bl, br);
        gg.fill(x0 - 1, y1 - 1, x0 + bl, y1 + 1, br);
        gg.fill(x0 - 1, y1 - bl, x0 + 1, y1 + 1, br);
        gg.fill(x1 - bl, y1 - 1, x1 + 1, y1 + 1, br);
        gg.fill(x1 - 1, y1 - bl, x1 + 1, y1 + 1, br);
        float fl = TooltipSwitch.flash(style);
        if (fl > 0.0F) {
            // toggle flash: the frame burns white (ON) / red (OFF) and a halo spreads outwards
            int hot = TooltipSwitch.flippedOn() ? style.tint(0xE8FFF0) : 0xFF4A4A;
            float e = fl * fl;
            gg.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, argb(0.18F * e, hot));
            for (int k = 0; k < 4; k++) {
                int o = k + (int) ((1.0F - fl) * 4.0F);
                int c = argb(e * (1.0F - k / 4.0F), hot);
                gg.fill(x0 - o, y0 - o, x1 + o, y0 - o + 1, c);
                gg.fill(x0 - o, y1 + o - 1, x1 + o, y1 + o, c);
                gg.fill(x0 - o, y0 - o, x0 - o + 1, y1 + o, c);
                gg.fill(x1 + o - 1, y0 - o, x1 + o, y1 + o, c);
            }
        }
        ps.popPose();
    }

    private static int argb(float a, int rgb) {
        return ((int) (Math.max(0.0F, Math.min(1.0F, a)) * 255.0F) << 24) | (rgb & 0xFFFFFF);
    }

    private static void quad(VertexConsumer vc, Matrix4f m, float ax, float ay, float bx, float by, float cx, float cy,
                             float dx, float dy, int col) {
        int a = col >>> 24;
        int r = (col >> 16) & 255;
        int g = (col >> 8) & 255;
        int b = col & 255;
        vc.vertex(m, ax, ay, 0).color(r, g, b, a).endVertex();
        vc.vertex(m, bx, by, 0).color(r, g, b, a).endVertex();
        vc.vertex(m, cx, cy, 0).color(r, g, b, a).endVertex();
        vc.vertex(m, dx, dy, 0).color(r, g, b, a).endVertex();
    }

    private static void line(VertexConsumer vc, Matrix4f m, float ax, float ay, float bx, float by, float width, int col) {
        float dx = bx - ax;
        float dy = by - ay;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1.0E-3F) {
            return;
        }
        float nx = -dy / len * width * 0.5F;
        float ny = dx / len * width * 0.5F;
        // both windings so the quad survives either cull state
        quad(vc, m, ax - nx, ay - ny, bx - nx, by - ny, bx + nx, by + ny, ax + nx, ay + ny, col);
        quad(vc, m, ax + nx, ay + ny, bx + nx, by + ny, bx - nx, by - ny, ax - nx, ay - ny, col);
    }

    private static void cube(VertexConsumer vc, Matrix4f m, float cx, float cy, float size, float ang, int col) {
        Quaternionf q = new Quaternionf().rotateY(ang).rotateX(ang * 0.7F + 0.5F);
        float[][] p = new float[8][2];
        for (int i = 0; i < 8; i++) {
            Vector3f v = new Vector3f((i & 1) == 0 ? -1 : 1, (i & 2) == 0 ? -1 : 1, (i & 4) == 0 ? -1 : 1);
            q.transform(v);
            float persp = 3.0F / (3.0F + v.z);
            p[i][0] = cx + v.x * size * persp;
            p[i][1] = cy + v.y * size * persp;
        }
        int[][] e = {{0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        for (int[] k : e) {
            line(vc, m, p[k[0]][0], p[k[0]][1], p[k[1]][0], p[k[1]][1], 0.9F, col);
        }
    }
}
