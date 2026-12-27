package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.config.HmbSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * カメラ防御。
 *
 * <p>バニラの {@code GameRenderer.bobView()} は、{@code hurtTime} で「被弾の揺れ」、
 * {@code isDeadOrDying()}（体力0）時の {@code deathTime} で「死亡チルト」をカメラに与える。
 * 他 mod の剣には「殺す→HMBが蘇生」を毎秒繰り返すものがあり、この 2 つが毎フレーム揺れを生み、
 * 視点がガクガクになる。
 *
 * <p>このクラスは <b>カメラの角度固定はしない（マウス操作は自由）</b>。代わりに、
 * 上の「死亡・被弾に由来するカメラ移動」だけを毎フレーム打ち消す:
 * <ul>
 *   <li>{@code hurtTime} / {@code hurtDuration} を 0 に保つ（被弾の揺れ・赤みを消す）。</li>
 *   <li>{@code deathTime} を 0 に保つ（死亡チルト・倒れ込みを消す）。</li>
 *   <li>クライアント側の体力が 0 の瞬間があっても 1 以上に戻し、{@code isDeadOrDying()} を
 *       false に保つ（サーバー側の蘇生と同期するので、正規の移動・視線はそのまま追従する）。</li>
 * </ul>
 * プレイヤーの<b>正規の移動</b>（位置・視線・歩行ボブ）には一切触れない。
 *
 * <p>{@code positionLock} を ON にした場合のみ、H 発動時の座標へ強い固定を行う（既定 OFF）。
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class CameraDefense {

    private static boolean anchored;
    private static double anchorX;
    private static double anchorY;
    private static double anchorZ;

    /** H 発動時に呼ぶ: 位置固定用のアンカーを記録（角度は固定しない）。 */
    public static void anchorNow(LocalPlayer player) {
        if (player == null) {
            return;
        }
        anchorX = player.getX();
        anchorY = player.getY();
        anchorZ = player.getZ();
        anchored = true;
    }

    public static void release() {
        anchored = false;
    }

    /**
     * 描画フレームごと（20tickより高頻度）に死亡・被弾のカメラ効果を打ち消す。
     * これが「ガクつき」の直接原因（bobView の hurt/death チルト）を消す本体。
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        // START fires immediately BEFORE GameRenderer.render for this frame, so the values are
        // already sanitised when bobView() reads them. END would be one frame late.
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        sanitize();
    }

    /** クライアント tick でも消す（サーバー由来の hurt/death パケットはこのtickで適用される）。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        sanitize();
    }

    private static void sanitize() {
        if (!HmbSettings.cameraDefense) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc == null ? null : mc.player;
        if (p == null || mc.level == null) {
            return;
        }
        // 被弾の揺れ（bobView の hurt 分岐・赤いオーバーレイ）を毎フレーム消す。
        // hurtTime=0 なら bobView は hurt 分岐に到達しない（f = 0 - partialTick < 0 → return）。
        p.hurtTime = 0;
        p.hurtDuration = 0;
        // 死亡チルト（isDeadOrDying() の deathTime 分岐）を消す。
        p.deathTime = 0;
        if (p.dead) {
            p.dead = false;
        }
        // クライアントの体力が 0 になった瞬間（サーバー蘇生前の1フレーム）でも isDeadOrDying を
        // false に保つ。サーバー側で蘇生済みなので、次tickで同期される。
        if (p.getHealth() < 1.0F) {
            p.setHealth(p.getMaxHealth());
        }
        // 任意の強い位置固定（既定 OFF）。角度・マウスには触れない。
        if (HmbSettings.positionLock && anchored) {
            double dx = p.getX() - anchorX;
            double dy = p.getY() - anchorY;
            double dz = p.getZ() - anchorZ;
            if (dx * dx + dy * dy + dz * dz > 0.0001D) {
                p.setPos(anchorX, anchorY, anchorZ);
                p.setDeltaMovement(0, 0, 0);
                p.fallDistance = 0.0F;
            }
        }
    }

    private CameraDefense() {}
}
