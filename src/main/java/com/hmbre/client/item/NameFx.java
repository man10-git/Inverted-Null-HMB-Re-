package com.hmbre.client.item;

import com.hmbre.nullboss.InvertedNullEntity;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

/**
 * Animated item names of the special items (tooltip title and the name above the hotbar).
 *
 * <p>Every character of the FINAL name owns a fixed cell; whatever is shown in its place (a
 * block, a wrong letter, fragments) is drawn inside that cell. The text therefore never moves
 * while it is being revealed or corrupted, whatever the widths of the substitutes are.</p>
 */
public final class NameFx {

    public enum Mode { OVERRIDE, FIREWALL, NULL_FIRST, NULL_FINAL }

    private static final int WHITE = 0xFFFFFF;
    private static final int NEON = 0x39FF7A;
    private static final int CYAN = 0x4FEFFF;
    private static final int GREY = 0x8C9690;
    private static final String NOISE = "#%&$@?/\\<>[]{}=+*01";
    private static final String[] STATUS = {
            "[DEFENSE SYSTEM: ONLINE]", "[THREAT MONITORING: ACTIVE]", "[PROTECTION: ENABLED]"};
    private static final String AUTHORIZED = "AUTHORIZED";
    private static final String[] BROKEN = {
            "NaN", "0x00000000", "undefined", "NU#L_PTR", "Segfault", "[object Null]", "ERR:NULL_REF", "-1"};
    private static final float STATUS_SCALE = 0.75F;

    // OVERRIDE
    private static final float REVEAL_DELAY = 4.0F;
    private static final float REVEAL_TOTAL = 20.0F;
    // FIREWALL
    private static final float SCAN0 = 6.0F;
    private static final float SCAN1 = 26.0F;
    private static final float AUTH0 = 30.0F;
    private static final float AUTH1 = 46.0F;
    private static final float STATUS0 = 58.0F;
    private static final float STATUS_PERIOD = 90.0F;
    private static final float STATUS_SHOWN = 64.0F;
    // NULL
    private static final float NULL_CYCLE = 84.0F;

    private NameFx() {}

    public static Mode mode(HmbItemStyle style) {
        return switch (style) {
            case OVERRIDE -> Mode.OVERRIDE;
            case FIREWALL -> Mode.FIREWALL;
            case HALO -> Mode.NULL_FINAL; // the halo is the structure of the final form
            case NULL -> {
                InvertedNullEntity n = NullFx.nearestNull();
                yield n != null && n.getPhase() >= 4 ? Mode.NULL_FINAL : Mode.NULL_FIRST;
            }
        };
    }

    /** How long the name stays above the hotbar (ticks, before the user's display-time option). */
    public static float hotbarTicks(Mode m) {
        return m == Mode.FIREWALL ? 150.0F : 110.0F;
    }

    // ---------------------------------------------------------------- layout

    private static final class Layout {
        String[] ch;
        float[] x;
        float[] w;
        float width;
    }

    private static Font font() {
        return Minecraft.getInstance().font;
    }

    private static float width(String s) {
        return font().getSplitter().stringWidth(NullDraw.styled(s));
    }

    private static Layout layout(String name) {
        Layout l = new Layout();
        l.ch = name.codePoints().mapToObj(Character::toString).toArray(String[]::new);
        l.x = new float[l.ch.length];
        l.w = new float[l.ch.length];
        for (int i = 0; i < l.ch.length; i++) {
            l.x[i] = l.width;
            l.w[i] = width(l.ch[i]);
            l.width += l.w[i];
        }
        return l;
    }

    /** Width of everything the animation may show (constant, so the tooltip never resizes). */
    public static int width(Mode m, String name) {
        float w = layout(name).width;
        if (m == Mode.FIREWALL) {
            w = Math.max(w, width(AUTHORIZED));
            for (String s : STATUS) {
                w = Math.max(w, width(s) * STATUS_SCALE);
            }
        }
        return Mth.ceil(w) + 2;
    }

    /** Height of the tooltip title (FIREWALL keeps a line for its status). */
    public static int height(Mode m) {
        return m == Mode.FIREWALL ? 18 : 10;
    }

    // ---------------------------------------------------------------- drawing

    /** Tooltip: left aligned, status under the name. */
    public static void drawTooltip(GuiGraphics gg, Mode m, String name, float x, float y, float t) {
        draw(gg, m, layout(name), x, y, x, false, y + 10.0F, t, 1.0F);
    }

    /** Above the hotbar: centred, status over the name (hearts / armour are below it). */
    public static void drawCentered(GuiGraphics gg, Mode m, String name, float cx, float y, float t, float alpha) {
        Layout l = layout(name);
        draw(gg, m, l, cx - l.width / 2.0F, y, cx, true, y - 9.0F, t, alpha);
    }

    private static void draw(GuiGraphics gg, Mode m, Layout l, float x, float y, float anchor, boolean centered,
                             float statusY, float t, float alpha) {
        if (l.ch.length == 0 || alpha <= 0.02F) {
            return;
        }
        switch (m) {
            case OVERRIDE -> override(gg, l, x, y, t, alpha);
            case FIREWALL -> firewall(gg, l, x, y, anchor, centered, statusY, t, alpha);
            default -> nul(gg, l, x, y, t, alpha, m == Mode.NULL_FINAL);
        }
        gg.flush();
    }

    private static void text(GuiGraphics gg, String s, float x, float y, int rgb, float a) {
        int ia = (int) (Mth.clamp(a, 0.0F, 1.0F) * 255.0F);
        if (ia < 5 || s.isBlank()) {
            return;
        }
        FormattedCharSequence seq = NullDraw.styled(s);
        font().drawInBatch(seq, x, y, (ia << 24) | rgb, false, gg.pose().last().pose(), gg.bufferSource(),
                Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
    }

    /** A character in the middle of cell i. */
    private static void cell(GuiGraphics gg, Layout l, int i, String s, float x, float y, int rgb, float a) {
        float off = s.equals(l.ch[i]) ? 0.0F : (l.w[i] - width(s)) * 0.5F;
        text(gg, s, x + l.x[i] + off, y, rgb, a);
    }

    private static void shadowed(GuiGraphics gg, Layout l, int i, String s, float x, float y, int rgb, float a) {
        cell(gg, l, i, s, x + 0.7F, y + 0.7F, 0x000000, a * 0.75F);
        cell(gg, l, i, s, x, y, rgb, a);
    }

    private static void rect(GuiGraphics gg, float x0, float y0, float x1, float y1, int rgb, float a) {
        int ia = (int) (Mth.clamp(a, 0.0F, 1.0F) * 255.0F);
        if (ia <= 0) {
            return;
        }
        Matrix4f p = gg.pose().last().pose();
        VertexConsumer vc = gg.bufferSource().getBuffer(RenderType.gui());
        int r = rgb >> 16 & 255;
        int g = rgb >> 8 & 255;
        int b = rgb & 255;
        vc.vertex(p, x0, y0, 0).color(r, g, b, ia).endVertex();
        vc.vertex(p, x0, y1, 0).color(r, g, b, ia).endVertex();
        vc.vertex(p, x1, y1, 0).color(r, g, b, ia).endVertex();
        vc.vertex(p, x1, y0, 0).color(r, g, b, ia).endVertex();
    }

    private static float hash(int a, int b) {
        int h = a * 374761393 + b * 668265263 + 0x5bd1e995;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (float) 0x1000000;
    }

    private static int mix(int a, int b, float k) {
        k = Mth.clamp(k, 0.0F, 1.0F);
        int r = (int) Mth.lerp(k, a >> 16 & 255, b >> 16 & 255);
        int g = (int) Mth.lerp(k, a >> 8 & 255, b >> 8 & 255);
        int bl = (int) Mth.lerp(k, a & 255, b & 255);
        return r << 16 | g << 8 | bl;
    }

    private static String noise(int a, int b) {
        return String.valueOf(NOISE.charAt((int) (hash(a, b) * NOISE.length())));
    }

    // ---------------------------------------------------------------- OVERRIDE

    private static void override(GuiGraphics gg, Layout l, float x, float y, float t, float a) {
        int neon = OverrideTint.rgb(NEON);
        int cyan = OverrideTint.rgb(CYAN);
        int n = l.ch.length;
        // one letter per step; a long (renamed) name is not slower than the real one
        float step = Math.min(2.5F, REVEAL_TOTAL / n);
        int open = t < REVEAL_DELAY ? 0 : Mth.clamp((int) ((t - REVEAL_DELAY) / step) + 1, 0, n);
        float idle = t - (REVEAL_DELAY + step * n);
        int tick = (int) t;

        float slip = 0.0F;
        int wrong = -1;
        int leet = -1;
        int shard0 = -1;
        int shard1 = -1;
        float shardU = 0.0F;
        if (idle > 8.0F) {
            int wa = (int) (idle / 22.0F);
            if (idle - wa * 22.0F < 3.0F) {
                wrong = (int) (hash(wa, 1) * n);
            }
            int wb = (int) (idle / 47.0F);
            float lb = idle - wb * 47.0F - 30.0F;
            if (lb >= 0.0F && lb < 2.0F) {
                slip = hash(wb, 2) < 0.5F ? -2.0F : 2.0F;
            }
            int wc = (int) (idle / 70.0F);
            float lc = idle - wc * 70.0F - 14.0F;
            if (lc >= 0.0F && lc < 14.0F) {
                shard0 = (int) (hash(wc, 3) * n);
                shard1 = Math.min(n - 1, shard0 + 1);
                shardU = lc / 14.0F;
            }
            int wd = (int) (idle / 130.0F);
            float ld = idle - wd * 130.0F - 48.0F;
            if (ld >= 0.0F && ld < 7.0F) {
                leet = wd;
            }
        }
        for (int i = 0; i < n; i++) {
            if (l.ch[i].isBlank()) {
                continue;
            }
            float cx = x + l.x[i];
            if (i >= open) {
                // the hidden letter: a block that exactly fills the cell
                boolean next = i == open && tick % 2 == 0;
                rect(gg, cx + 0.5F, y + 0.4F, cx + l.w[i] - 0.5F, y + 7.6F, OverrideTint.rgb(0x03150A), a);
                rect(gg, cx + 0.9F, y + 0.8F, cx + l.w[i] - 0.9F, y + 7.2F, next ? WHITE : neon,
                        a * (next ? 0.95F : 0.75F));
                continue;
            }
            if (i == shard0 || i == shard1) {
                shards(gg, l, i, cx, y, shardU, a);
                continue;
            }
            float since = t - (REVEAL_DELAY + step * i);
            float wave = 0.5F + 0.5F * Mth.sin(t * 0.16F - i * 0.75F);
            int col = mix(mix(neon, WHITE, wave * 0.85F), WHITE, 1.0F - since / 5.0F);
            String s = l.ch[i];
            if (leet >= 0) {
                String r = leet(s);
                // one kind of letter at a time: OVERR1DE, OV3RRID3, 0VERRIDE
                if (!r.equals(s) && s.equals(leetLetter(leet))) {
                    s = r;
                    col = cyan;
                }
            }
            if (i == wrong) {
                float by = y + hash(tick, 5) * 5.0F;
                rect(gg, cx, by, cx + l.w[i], by + 2.0F, 0x000000, a);
                s = noise(tick, i);
                col = hash(tick, 9) < 0.5F ? cyan : neon;
            }
            if (slip != 0.0F) {
                cell(gg, l, i, s, x - slip * 1.5F, y, cyan, a * 0.55F);
                cell(gg, l, i, s, x + slip * 1.5F, y, neon, a * 0.55F);
            }
            shadowed(gg, l, i, s, x + slip, y, col, a);
        }
        if (idle > 0.0F) {
            runner(gg, x - 1.5F, y - 1.5F, l.width + 3.0F, 11.0F, idle, a);
        }
    }

    private static String leetLetter(int k) {
        return switch (k % 3) {
            case 0 -> "I";
            case 1 -> "O";
            default -> "E";
        };
    }

    private static String leet(String s) {
        return switch (s) {
            case "O" -> "0";
            case "I" -> "1";
            case "E" -> "3";
            default -> s;
        };
    }

    /** A green cursor running around the edge of the text. */
    private static void runner(GuiGraphics gg, float x, float y, float w, float h, float t, float a) {
        float per = 2.0F * (w + h);
        float head = t * 2.4F % (per * 1.5F); // rests between two laps
        for (int k = 0; k < 14; k++) {
            float d = head - k;
            if (d < 0.0F || d > per) {
                continue;
            }
            float px;
            float py;
            if (d < w) {
                px = x + d;
                py = y;
            } else if (d < w + h) {
                px = x + w;
                py = y + d - w;
            } else if (d < 2 * w + h) {
                px = x + w - (d - w - h);
                py = y + h;
            } else {
                px = x;
                py = y + h - (d - 2 * w - h);
            }
            float s = k == 0 ? 0.9F : 0.5F;
            rect(gg, px - s, py - s, px + s, py + s, k == 0 ? WHITE : OverrideTint.rgb(NEON), a * (1.0F - k / 14.0F));
        }
    }

    /** The letter blown into data fragments that fly out and assemble again. */
    private static void shards(GuiGraphics gg, Layout l, int i, float cx, float y, float u, float a) {
        float out = Mth.sin((float) Math.PI * u);
        for (int gy = 0; gy < 4; gy++) {
            for (int gx = 0; gx < 3; gx++) {
                int id = i * 31 + gy * 3 + gx;
                float bx = cx + (gx + 0.5F) * l.w[i] / 3.0F + (hash(id, 11) - 0.5F) * 12.0F * out;
                float by = y + 1.0F + gy * 1.8F + (hash(id, 12) - 0.5F) * 10.0F * out;
                float s = 0.75F;
                int col = hash(id, 13) < 0.3F ? OverrideTint.rgb(CYAN) : hash(id, 14) < 0.4F ? WHITE : OverrideTint.rgb(NEON);
                rect(gg, bx - s, by - s, bx + s, by + s, col, a);
            }
        }
        if (u < 0.12F || u > 0.8F) {
            cell(gg, l, i, l.ch[i], cx - l.x[i], y, WHITE, a * 0.6F);
        }
    }

    // ---------------------------------------------------------------- FIREWALL

    private static void firewall(GuiGraphics gg, Layout l, float x, float y, float anchor, boolean centered,
                                 float statusY, float t, float a) {
        if (t >= AUTH0 && t < AUTH1) {
            float in = Mth.clamp((t - AUTH0) / 3.0F, 0.0F, 1.0F) * Mth.clamp((AUTH1 - t) / 3.0F, 0.0F, 1.0F);
            Layout au = layout(AUTHORIZED);
            float ax = centered ? anchor - au.width / 2.0F : anchor;
            rect(gg, ax - 1.5F, y - 1.0F, ax + au.width + 1.5F, y + 9.0F, NEON, a * in * 0.22F);
            for (int i = 0; i < au.ch.length; i++) {
                shadowed(gg, au, i, au.ch[i], ax, y, mix(WHITE, NEON, (t - AUTH0) / 10.0F), a * in);
            }
        } else {
            float sx = Mth.lerp(Mth.clamp((t - SCAN0) / (SCAN1 - SCAN0), 0.0F, 1.0F), -1.0F, l.width + 2.0F);
            boolean scanning = t < SCAN1;
            // afterwards a calm highlight passes now and then: steadily running, never unstable
            float glint = t >= AUTH1 ? (t - AUTH1) % 70.0F / 24.0F * (l.width + 16.0F) - 8.0F : -100.0F;
            for (int i = 0; i < l.ch.length; i++) {
                float mid = l.x[i] + l.w[i] * 0.5F;
                int col;
                if (scanning && mid > sx) {
                    col = GREY;
                } else if (scanning) {
                    col = mix(WHITE, NEON, (sx - mid) / 14.0F);
                } else {
                    col = mix(NEON, WHITE, 0.75F * (1.0F - Math.abs(mid - glint) / 8.0F));
                }
                shadowed(gg, l, i, l.ch[i], x, y, col, a);
            }
            if (t >= SCAN0 && scanning) {
                rect(gg, x + sx - 5.0F, y - 1.0F, x + sx, y + 9.0F, NEON, a * 0.18F);
                rect(gg, x + sx, y - 1.5F, x + sx + 1.0F, y + 9.5F, 0xC8FFE0, a);
            }
        }
        // status line
        float st = t - STATUS0;
        if (st < 0.0F) {
            return;
        }
        int idx = (int) (st / STATUS_PERIOD);
        float lt = st - idx * STATUS_PERIOD;
        if (lt > STATUS_SHOWN) {
            return;
        }
        String full = STATUS[idx % STATUS.length];
        String s = full.substring(0, Mth.clamp((int) (lt * 2.5F), 0, full.length()));
        float sa = a * Mth.clamp((STATUS_SHOWN - lt) / 8.0F, 0.0F, 1.0F);
        float w = width(full) * STATUS_SCALE;
        gg.pose().pushPose();
        gg.pose().translate(centered ? anchor - w / 2.0F : anchor, statusY, 0.0F);
        gg.pose().scale(STATUS_SCALE, STATUS_SCALE, 1.0F);
        text(gg, s, 0.8F, 0.8F, 0x000000, sa * 0.7F);
        text(gg, s, 0.0F, 0.0F, 0x9BFFC0, sa * 0.9F);
        gg.pose().popPose();
    }

    // ---------------------------------------------------------------- NULL

    /**
     * Cycle: normal - letters drop out one by one - all black - white flash - a broken string -
     * normal again, as if nothing had happened.
     */
    private static void nul(GuiGraphics gg, Layout l, float x, float y, float t, float a, boolean last) {
        int tick = (int) t;
        int cyc = (int) (t / NULL_CYCLE);
        float c = t - cyc * NULL_CYCLE;
        // 0..26 normal, 26..42 vanish, 42..47 black, 47..60 flash, 60..67 broken, 67.. normal
        if (c >= 60.0F && c < 67.0F) {
            broken(gg, l, x, y, tick, cyc, a, last);
            return;
        }
        boolean black = c >= 42.0F && c < 47.0F;
        float flash = c >= 47.0F && c < 60.0F ? 1.0F - (c - 47.0F) / 13.0F : 0.0F;
        boolean calm = !black && flash <= 0.0F;
        for (int i = 0; i < l.ch.length; i++) {
            if (l.ch[i].isBlank()) {
                continue;
            }
            if (c >= 26.0F && c < 42.0F && c - 26.0F > hash(cyc * 131 + i, 21) * 15.0F) {
                continue; // gone
            }
            float px = x;
            float py = y;
            if (calm && hash(tick / 2, i * 7 + 3) > 0.86F) {
                px += (hash(tick, i + 50) - 0.5F) * 2.4F;
                py += (hash(tick, i + 90) - 0.5F) * 2.0F;
            }
            boolean odd = calm && hash(tick / 3, i * 13 + 8) > 0.975F;
            String s = odd ? noise(tick, i) : l.ch[i];
            if (black || last && calm) {
                // black letters: only their dim rim can be seen
                rim(gg, l, i, s, px, py, black ? 0x6A6A72 : 0x8A8A94, a * (black ? 0.35F : 0.55F), 0.5F);
                cell(gg, l, i, s, px, py, 0x000000, a);
                if (!black && hash(tick / 3, i * 17 + 5) > 0.9F) {
                    // a white letter surfaces for an instant
                    rim(gg, l, i, s, px, py, WHITE, a * 0.35F, 0.5F);
                    cell(gg, l, i, s, px, py, WHITE, a);
                }
                continue;
            }
            if (flash > 0.0F) {
                for (int k = 3; k >= 1; k--) {
                    rim(gg, l, i, s, px, py, last ? WHITE : CYAN, a * flash * 0.3F / k, k * 0.7F);
                }
                if (last) {
                    rim(gg, l, i, s, px, py, 0x8A8A94, a * 0.5F * (1.0F - flash), 0.5F);
                }
                cell(gg, l, i, s, px, py, last ? mix(0x000000, WHITE, flash * 1.6F) : WHITE, a);
                continue;
            }
            // first form: white with a cyan ghost that will not stay in place
            float gx = 0.8F + 0.5F * Mth.sin(t * 0.21F + i);
            cell(gg, l, i, s, px + gx, py, CYAN, a * 0.55F);
            cell(gg, l, i, s, px, py, odd ? CYAN : WHITE, a);
        }
    }

    private static void broken(GuiGraphics gg, Layout l, float x, float y, int tick, int cyc, float a, boolean last) {
        String s = BROKEN[(int) (hash(cyc, 31) * BROKEN.length)];
        // never wider than the name itself
        while (s.length() > 1 && width(s) > l.width + 1.0F) {
            s = s.substring(0, s.length() - 1);
        }
        float sx = x + (hash(tick, 32) - 0.5F) * 3.0F;
        int main = last ? WHITE : CYAN;
        text(gg, s, sx + 1.2F, y, last ? 0x000000 : 0xFF2A6A, a * 0.7F);
        text(gg, s, sx, y, main, a);
        // torn band
        float by = y + hash(tick, 33) * 7.0F;
        rect(gg, x - 1.0F, by, x + l.width * hash(tick, 34), by + 1.0F, main, a * 0.8F);
    }

    private static void rim(GuiGraphics gg, Layout l, int i, String s, float x, float y, int rgb, float a, float d) {
        if (a <= 0.02F) {
            return;
        }
        cell(gg, l, i, s, x - d, y, rgb, a);
        cell(gg, l, i, s, x + d, y, rgb, a);
        cell(gg, l, i, s, x, y - d, rgb, a);
        cell(gg, l, i, s, x, y + d, rgb, a);
    }
}
