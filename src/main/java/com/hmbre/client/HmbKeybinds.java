package com.hmbre.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hmbre.HmbRe;
import com.hmbre.config.HmbSettings;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * キー設定防御。
 *
 * <p>他 mod がインスタンス起動時やワールド入場時に全キー割り当てを書き換えてくる問題への対策。
 * 守るべき割り当ては {@link HmbSettings#savedKeys} に<b>キー名ごと</b>に保存し、
 * {@link HmbSettings#keybindDefense} が ON の間、現在値との差分を元へ戻し続ける。
 *
 * <p>まだ記録の無いキーは「今の値」を信用しない（既に書き換えられている可能性がある）。
 * バニラのキーは jar 内の {@code /hmbre/vanilla_keys.json}、mod のキーはその mod が登録した
 * 既定キーを採用する。初回起動は全キーの記録が無い状態なので、同じ処理で守られる。
 *
 * <p>防御中のバニラのキーと被った mod のキーは割り当てなしにする。
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class HmbKeybinds {

    private static final String VANILLA_FILE = "/hmbre/vanilla_keys.json";
    /** バニラの KeyMapping 名 → 既定の割り当て（jar 内の記録）。 */
    @com.hmbre.agent.Firm
    private static final Map<String, Binding> VANILLA = loadVanilla();
    /** 保存文字列の解析結果。毎フレーム照合するためのキャッシュ。 */
    private static final Map<String, Binding> PARSED = new HashMap<>();

    /** キーと修飾キーの組。 */
    public record Binding(KeyModifier modifier, InputConstants.Key key) {

        public static final Binding NONE = new Binding(KeyModifier.NONE, InputConstants.UNKNOWN);

        public Binding {
            // Same normalisation as KeyMapping.setKeyModifierAndCode, so that a stored binding
            // always compares equal to what the mapping reports after it was applied.
            if (modifier == null || key.equals(InputConstants.UNKNOWN)
                    || KeyModifier.isKeyCodeModifier(key)) {
                modifier = KeyModifier.NONE;
            }
        }

        static Binding of(KeyMapping km) {
            return new Binding(km.getKeyModifier(), km.getKey());
        }

        boolean unbound() {
            return key.equals(InputConstants.UNKNOWN);
        }

        String save() {
            return key.getName() + ":" + modifier.name();
        }
    }

    @SubscribeEvent
    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        HmbSettings.load();
    }

    /** ワールドの外（タイトル画面）でも動く監視。 */
    @Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
    public static final class Guard {

        /** Before the tick consumes key presses. */
        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                tick();
            }
        }

        /** Last thing in a frame, right before the window polls the keyboard and mouse. */
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void onRenderTick(TickEvent.RenderTickEvent event) {
            if (event.phase == TickEvent.Phase.END) {
                tick();
            }
        }

        private Guard() {}
    }

    private static void tick() {
        if (!HmbSettings.keybindDefense) {
            return;
        }
        enforce();
    }

    /** 保存値へ今すぐ戻す（画面の Restore now ボタン用）。 */
    public static void restoreNow() {
        enforce();
    }

    /** すべての KeyMapping の現在の割り当て（割り当てなしも含む）を保存する。 */
    public static void saveCurrentBindings() {
        Set<KeyMapping> all = all();
        for (KeyMapping km : all) {
            record(km, Binding.of(km));
        }
        HmbSettings.save();
    }

    /**
     * ユーザーの操作で割り当てを変更し、保存する。
     *
     * @return バニラのキーと被ったため割り当てなしになったキー
     */
    public static List<KeyMapping> assign(Map<KeyMapping, Binding> changes) {
        changes.forEach((km, b) -> {
            record(km, b);
            apply(km, b);
        });
        List<KeyMapping> dropped = Collections.emptyList();
        if (HmbSettings.keybindDefense) {
            Set<KeyMapping> all = all();
            adopt(all);
            dropped = dropOverlaps(all);
            dropped.forEach(km -> apply(km, Binding.NONE));
        }
        KeyMapping.resetMapping();
        HmbSettings.save();
        Minecraft.getInstance().options.save();
        return dropped;
    }

    /** 既定の割り当て。バニラは jar 内の記録、mod はその mod が登録した値。 */
    public static Binding defaultOf(KeyMapping km) {
        Binding vanilla = VANILLA.get(km.getName());
        return vanilla != null ? vanilla : new Binding(km.getDefaultKeyModifier(), km.getDefaultKey());
    }

    public static boolean isDefault(KeyMapping km) {
        return Binding.of(km).equals(defaultOf(km));
    }

    /** 現在の割り当て同士が実際に干渉するか（画面の赤表示用）。 */
    public static boolean overlaps(KeyMapping a, KeyMapping b) {
        return overlaps(a, Binding.of(a), b, Binding.of(b));
    }

    /** 記録と違う割り当てをすべて戻す。変更した件数を返す。 */
    private static int enforce() {
        Set<KeyMapping> all = all();
        boolean dirty = adopt(all);
        dirty |= !dropOverlaps(all).isEmpty();
        int changed = 0;
        for (KeyMapping km : all) {
            if (apply(km, recorded(km))) {
                changed++;
            }
        }
        if (changed > 0) {
            KeyMapping.resetMapping();
        }
        if (dirty) {
            HmbSettings.save();
        }
        return changed;
    }

    /** 記録の無いキーに既定の割り当てを記録する。 */
    private static boolean adopt(Collection<KeyMapping> all) {
        boolean added = false;
        for (KeyMapping km : all) {
            if (recorded(km) == null) {
                record(km, defaultOf(km));
                added = true;
            }
        }
        return added;
    }

    /** バニラのキーと被っている mod のキーを、記録上で割り当てなしにする。 */
    private static List<KeyMapping> dropOverlaps(Collection<KeyMapping> all) {
        Map<InputConstants.Key, List<KeyMapping>> vanilla = new HashMap<>();
        for (KeyMapping km : all) {
            if (VANILLA.containsKey(km.getName()) && !recorded(km).unbound()) {
                vanilla.computeIfAbsent(recorded(km).key(), k -> new ArrayList<>(1)).add(km);
            }
        }
        List<KeyMapping> dropped = new ArrayList<>();
        for (KeyMapping km : all) {
            if (VANILLA.containsKey(km.getName())) {
                continue;
            }
            Binding mine = recorded(km);
            for (KeyMapping v : vanilla.getOrDefault(mine.key(), List.of())) {
                if (overlaps(v, recorded(v), km, mine)) {
                    record(km, Binding.NONE);
                    dropped.add(km);
                    break;
                }
            }
        }
        return dropped;
    }

    /**
     * Same physical key, usable in the same situation. A key that only works inside menus does not
     * get in the way of an in-game key, and a modifier only separates two keys outside the game
     * (Shift+E still opens the inventory while sneaking).
     */
    private static boolean overlaps(KeyMapping a, Binding ab, KeyMapping b, Binding bb) {
        if (ab.unbound() || !ab.key().equals(bb.key())) {
            return false;
        }
        IKeyConflictContext ac = a.getKeyConflictContext();
        IKeyConflictContext bc = b.getKeyConflictContext();
        if (ac == null || bc == null) {
            return true;
        }
        if (!ac.conflicts(bc) && !bc.conflicts(ac)) {
            return false;
        }
        return ab.modifier() == bb.modifier()
                || (ab.modifier() == KeyModifier.NONE || bb.modifier() == KeyModifier.NONE)
                && ac.conflicts(KeyConflictContext.IN_GAME) && bc.conflicts(KeyConflictContext.IN_GAME);
    }

    private static void record(KeyMapping km, Binding b) {
        String s = b.save();
        PARSED.put(s, b); // recorded() can never fail on something we wrote ourselves
        HmbSettings.savedKeys.put(km.getName(), s);
    }

    /** 記録された割り当て。記録が無い・読めないときは null。 */
    private static Binding recorded(KeyMapping km) {
        String s = HmbSettings.savedKeys.get(km.getName());
        if (s == null) {
            return null;
        }
        if (s.indexOf(':') < 0) {
            // Written before modifiers were stored: keep the mapping's own modifier if the key is
            // still its default one.
            Binding b = PARSED.computeIfAbsent(s, HmbKeybinds::parse);
            return b != null && b.key().equals(km.getDefaultKey())
                    ? new Binding(km.getDefaultKeyModifier(), b.key()) : b;
        }
        return PARSED.computeIfAbsent(s, HmbKeybinds::parse);
    }

    private static Binding parse(String s) {
        try {
            int i = s.indexOf(':');
            return i < 0 ? new Binding(KeyModifier.NONE, InputConstants.getKey(s))
                    : new Binding(KeyModifier.valueFromString(s.substring(i + 1)),
                            InputConstants.getKey(s.substring(0, i)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean apply(KeyMapping km, Binding want) {
        if (Binding.of(km).equals(want)) {
            return false;
        }
        km.setKeyModifierAndCode(want.modifier(), want.key());
        return true;
    }

    private static Map<String, Binding> loadVanilla() {
        Map<String, Binding> out = new HashMap<>();
        try (InputStream in = HmbKeybinds.class.getResourceAsStream(VANILLA_FILE)) {
            JsonObject o = JsonParser.parseReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (String name : o.keySet()) {
                out.put(name, new Binding(KeyModifier.NONE,
                        InputConstants.getKey(o.get(name).getAsString())));
            }
        } catch (Exception e) {
        }
        return out;
    }

    /** 登録済みの全 KeyMapping。 */
    static Set<KeyMapping> all() {
        Set<KeyMapping> out = new LinkedHashSet<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.options != null) {
            addAll(out, mc.options.keyMappings);
            // In case another mod took entries out of the main array.
            addAll(out, mc.options.keyHotbarSlots);
        }
        return out;
    }

    private static void addAll(Set<KeyMapping> out, KeyMapping... arr) {
        for (KeyMapping km : arr) {
            if (km != null) {
                out.add(km);
            }
        }
    }

    private HmbKeybinds() {}
}
