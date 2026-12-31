package com.hmbre.client.firewall;

import com.hmbre.network.FirewallNoticePacket;
import com.hmbre.nullboss.client.NullDraw;
import com.hmbre.nullboss.client.NullFx;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Names of nullified methods: small green lines beside whoever wears the FIREWALL. */
public final class FirewallNotices {

    private static final int GREEN = 0x2BFF6B;
    private static final float SIZE = 0.085F;
    private static final double SPACING = 0.12;
    private static final int ROWS = 5;
    private static final float LIFE = 44.0F;

    private static final class Notice {
        String name;
        int count;
        float shownAt;
        float lastAt;
        int row;
        boolean right;
    }

    private static final long NOTICES_AT =
            com.hmbre.agent.Vault.Cell.<Map<UUID, List<Notice>>>lay(new HashMap<UUID, List<Notice>>());

    private static com.hmbre.agent.Vault.Cell<Map<UUID, List<Notice>>> NOTICES() {
        return new com.hmbre.agent.Vault.Cell<>(NOTICES_AT);
    }

    static {
        NullFx.registerEmitter(new NullFx.Emitter() {
            @Override
            public boolean active() {
                return !NOTICES().get().isEmpty();
            }

            @Override
            public void drawVfx(Vec3 cam, float partial, boolean glow) {
                render(partial);
            }
        });
    }

    private FirewallNotices() {}

    private static float now() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level.getGameTime() + mc.getFrameTime();
    }

    public static void add(UUID player, List<FirewallNoticePacket.Line> lines) {
        if (Minecraft.getInstance().level == null) {
            return;
        }
        float now = now();
        List<Notice> list = NOTICES().get().computeIfAbsent(player, k -> new ArrayList<>());
        for (FirewallNoticePacket.Line line : lines) {
            Notice notice = null;
            for (Notice n : list) {
                if (n.name.equals(line.name())) {
                    notice = n; // still being shown: it counts on where it is
                }
            }
            if (notice == null) {
                notice = new Notice();
                notice.name = line.name();
                notice.shownAt = now;
                place(list, notice);
                list.add(notice);
            }
            notice.count += line.count();
            notice.lastAt = now;
        }
    }

    /** The first free place, left and right in turns; if there is none, that of the oldest line. */
    private static void place(List<Notice> list, Notice notice) {
        for (int slot = 0; slot < ROWS * 2; slot++) {
            int row = slot / 2;
            boolean right = slot % 2 == 0;
            if (list.stream().noneMatch(n -> n.row == row && n.right == right)) {
                notice.row = row;
                notice.right = right;
                return;
            }
        }
        Notice oldest = list.get(0);
        for (Notice n : list) {
            if (n.lastAt < oldest.lastAt) {
                oldest = n;
            }
        }
        list.remove(oldest);
        notice.row = oldest.row;
        notice.right = oldest.right;
    }

    static void tick(Minecraft mc) {
        if (mc.level == null) {
            NOTICES().get().clear();
            return;
        }
        float now = now();
        NOTICES().get().values().removeIf(list -> {
            list.removeIf(n -> now - n.lastAt >= LIFE || now < n.shownAt - 1.0F);
            return list.isEmpty();
        });
    }

    private static void render(float partial) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        float now = now();
        org.joml.Vector3f left = mc.gameRenderer.getMainCamera().getLeftVector();
        Vec3 side = new Vec3(-left.x, -left.y, -left.z);
        for (AbstractClientPlayer player : mc.level.players()) {
            List<Notice> list = NOTICES().get().get(player.getUUID());
            if (list == null || FirewallClientEffects.hidden(player.getUUID())) {
                continue;
            }
            Vec3 feet = player.getPosition(partial);
            FirewallEffect effect = FirewallClientEffects.get(player.getUUID(), now);
            // beside the barrier, not behind it
            double barrier = effect == null ? 0.0 : 1.0 * FirewallAnimator.barrierAlpha(effect, now)
                    * Math.min(1.0F, effect.elapsed(now) / 6.0F);
            for (Notice n : list) {
                float age = now - n.shownAt;
                float in = Math.min(1.0F, Math.max(0.0F, age / 4.0F));
                float alpha = in * Math.min(1.0F, Math.max(0.0F, (LIFE - (now - n.lastAt)) / 12.0F));
                String text = n.count > 1 ? n.name + " x" + n.count : n.name;
                // typed out
                text = text.substring(0, Math.min(text.length(), Math.max(1, (int) (age * 5.0F))));
                double width = mc.font.width(NullDraw.styled(text)) * SIZE / 10.0;
                double out = (0.75 + barrier + (n.right ? 0.0 : width)) * (n.right ? 1.0 : -1.0);
                Vec3 at = feet.add(0, 1.75 - n.row * SPACING, 0).add(side.scale(out));
                NullDraw.text(text, at, SIZE, GREEN, alpha, true, null, false);
            }
        }
    }
}
