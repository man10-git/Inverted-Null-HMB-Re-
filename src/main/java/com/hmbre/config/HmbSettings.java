package com.hmbre.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * HMB 自身のキー割り当てと防御トグルを保存する小さな設定ストア。
 *
 * <p>バニラの {@code options.txt} / {@code KeyMapping} は他の mod が起動時・ワールド入場時に
 * 書き換えてくるため、そこに HMB の設定を預けると「毎回キー設定を変えられる」。
 * ここでは {@code config/hmbre-settings.json} に HMB 専用の値を保存し、HMB 側で読み書きする。
 *
 * <p>ファイル:
 * <pre>
 * {
 *   "cameraDefense": true,
 *   "keybindDefense": true,
 *   "positionLock": false,
 *   "overrideThorough": false,
 *   "overrideFull": false,
 *   "overrideKill": false,
 *   "firewallInventory": false,
 *   "keys": { "key.inventory": "key.keyboard.e:NONE" }
 * }
 * </pre>
 */
public final class HmbSettings {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE = "hmbre-settings.json";

    /**
     * カメラ防御: H 発動時の位置をアンカーに視点（カメラ）を固定する。
     * 他の mod が hurtTime / bob / カメラ回転を毎フレーム書き換えても、こちらの値で上書きし続ける。
     */
    public static volatile boolean cameraDefense = true;

    /**
     * キー設定防御: 全 {@code KeyMapping} の割り当てをスナップショットし、他 mod による
     * 改変を毎 tick 復元する。HMB 自身のキーもこのスナップショットから復元する。
     */
    public static volatile boolean keybindDefense = true;

    /** OVERRIDE の徹底探索: 相手の mod まで調べ、復活させ続ける mod の本体も消す。スペース 1 回で切り替え。 */
    public static volatile boolean overrideDeep = false;

    /** OVERRIDE の最深探索: 重さを気にせず、消した体を作り直す相手まで追って消す。スペース連打で入る。 */
    public static volatile boolean overrideFull = false;

    /** OVERRIDE の消去方式: true = 正規の死亡として倒す、false = ワールドから取り除く。 */
    public static volatile boolean overrideKill = false;

    /** FIREWALL 着用中の防御に、持ち物の固定も含めるか。 */
    public static volatile boolean firewallInventory = false;

    /** 位置固定: カメラ防御に加えて、プレイヤーの座標も H 発動位置に固定する（強い）。 */
    public static volatile boolean positionLock = false;

    /**
     * 守るべきキー割り当て: KeyMapping.getName() → "key.keyboard.k:NONE"（キー:修飾キー）。
     * 名前で保存するので、後から mod を追加しても既存の記録は壊れない。記録が無いキーの扱いは
     * {@link com.hmbre.client.HmbKeybinds} が決める（バニラは jar 内の既定値、mod は既定キー）。
     */
    public static final java.util.Map<String, String> savedKeys =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve(FILE);
    }

    public static synchronized void load() {
        Path p = file();
        if (!Files.isRegularFile(p)) {
            save();
            return;
        }
        try {
            String s = Files.readString(p, StandardCharsets.UTF_8);
            JsonObject o = GSON.fromJson(s, JsonObject.class);
            if (o == null) {
                return;
            }
            if (o.has("cameraDefense")) {
                cameraDefense = o.get("cameraDefense").getAsBoolean();
            }
            if (o.has("keybindDefense")) {
                keybindDefense = o.get("keybindDefense").getAsBoolean();
            }
            if (o.has("positionLock")) {
                positionLock = o.get("positionLock").getAsBoolean();
            }
            if (o.has("overrideThorough")) {
                overrideDeep = o.get("overrideThorough").getAsBoolean();
            }
            if (o.has("overrideFull")) {
                overrideFull = o.get("overrideFull").getAsBoolean();
            }
            if (o.has("overrideKill")) {
                overrideKill = o.get("overrideKill").getAsBoolean();
            }
            if (o.has("firewallInventory")) {
                firewallInventory = o.get("firewallInventory").getAsBoolean();
            }
            savedKeys.clear();
            if (o.has("keys") && o.get("keys").isJsonObject()) {
                JsonObject keys = o.getAsJsonObject("keys");
                for (String k : keys.keySet()) {
                    savedKeys.put(k, keys.get(k).getAsString());
                }
            }
        } catch (Throwable t) {
        }
    }

    public static synchronized void save() {
        JsonObject o = new JsonObject();
        o.addProperty("cameraDefense", cameraDefense);
        o.addProperty("keybindDefense", keybindDefense);
        o.addProperty("positionLock", positionLock);
        o.addProperty("overrideThorough", overrideDeep);
        o.addProperty("overrideFull", overrideFull);
        o.addProperty("overrideKill", overrideKill);
        o.addProperty("firewallInventory", firewallInventory);
        JsonObject keys = new JsonObject();
        synchronized (savedKeys) {
            for (java.util.Map.Entry<String, String> e : savedKeys.entrySet()) {
                keys.addProperty(e.getKey(), e.getValue());
            }
        }
        o.add("keys", keys);
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (IOException t) {
        }
    }

    private HmbSettings() {}
}
