package com.hmbre.defense;

import com.hmbre.HmbRe;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import com.hmbre.verify.CoreEraser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.CombatEntry;
import net.minecraft.world.damagesource.CombatTracker;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.forgespi.language.ModFileScanData;
import net.minecraftforge.forgespi.locating.IModFile;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mods whose attacks go around the game, found by what they do.
 *
 * <p>Two signs. A blow is entered in the combat record of a player to whom the game lets no blow
 * through. Or a boss keeps itself out of the world and only has a stand-in there: such a boss is met
 * before its first blow. Nothing is done to these mods; they are only not shown the players under
 * protection, see {@link VeiledGameMode}. Kept until the game is closed.</p>
 */
final class Attackers {

    private static final String[] NOT_A_MOD = {"net.minecraft.", "net.minecraftforge.", "com.mojang.",
            "java.", "jdk.", "sun.", "com.hmbre.", "org.spongepowered.", "cpw.mods."};

    /** Beginnings of their package names. */
    private static final long KNOWN_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(ConcurrentHashMap.newKeySet());

    static com.hmbre.agent.Vault.Cell<Set<String>> KNOWN() {
        return new com.hmbre.agent.Vault.Cell<>(KNOWN_AT);
    }

    static final Map<Class<?>, Boolean> ASKED = new ConcurrentHashMap<>();

    /** Bodies of a mod: how often a kind was looked at, and when next. */
    private static final long KINDS_AT =
            com.hmbre.agent.Vault.Cell.<Map<String, int[]>>lay(new HashMap<String, int[]>());

    private static com.hmbre.agent.Vault.Cell<Map<String, int[]>> KINDS() {
        return new com.hmbre.agent.Vault.Cell<>(KINDS_AT);
    }

    private static final int LOOKS = 4;

    private Attackers() {}

    static boolean any() {
        return !KNOWN().get().isEmpty();
    }

    static boolean isAttacker(Class<?> c) {
        return !KNOWN().get().isEmpty() && ASKED.computeIfAbsent(c, k -> {
            String name = k.getName();
            return !notAMod(name) && KNOWN().get().stream().anyMatch(name::startsWith);
        });
    }

    private static boolean notAMod(String name) {
        for (String p : NOT_A_MOD) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** End of a server tick, while somebody is protected. */
    static void tick(MinecraftServer server) {
        int now = server.getTickCount();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            DefenseState st = DefenseManager.get(player);
            if (st == null) {
                continue;
            }
            blows(player, st);
            if ((now + player.getId()) % 5 == 0) {
                bodies(player.serverLevel(), now);
            }
            VeiledGameMode.set(player, any());
        }
    }

    // ------------------------------------------------------------------ blows

    private static final Field ENTRIES = entries();

    private static Field entries() {
        for (Field f : RawReflect.fields(CombatTracker.class)) {
            if (f.getType() == List.class) {
                return f;
            }
        }
        return null;
    }

    private static CombatEntry last(ServerPlayer player) {
        try {
            List<?> all = (List<?>) ENTRIES.get(player.getCombatTracker());
            return all.isEmpty() ? null : (CombatEntry) all.get(all.size() - 1);
        } catch (Throwable t) {
            return null;
        }
    }

    /** What was entered before the protection began was let through by the game. */
    static void begin(ServerPlayer player, DefenseState st) {
        st.lastBlow = last(player);
    }

    private static void blows(ServerPlayer player, DefenseState st) {
        CombatEntry blow = last(player);
        if (blow == null || blow == st.lastBlow) {
            return;
        }
        st.lastBlow = blow;
        DamageSource source = blow.source();
        FirewallReport.interference(player, "CombatTracker.recordDamage()", FirewallReport.direction(player, source));
        Set<Class<?>> by = new HashSet<>();
        by.add(source.getClass());
        if (source.getEntity() != null) {
            by.add(source.getEntity().getClass());
        }
        if (source.getDirectEntity() != null) {
            by.add(source.getDirectEntity().getClass());
        }
        for (Class<?> c : by) {
            if (!notAMod(c.getName())) {
                add(c.getName(), OwnerClasses.files(c), "a blow went around the game");
            }
        }
        source.typeHolder().unwrapKey().ifPresent(key -> {
            IModFileInfo info = ModList.get().getModFileById(key.location().getNamespace());
            if (info != null && !Set.of("minecraft", "forge", HmbRe.MODID).contains(key.location().getNamespace())) {
                add(null, List.of(info.getFile()), "a blow went around the game");
            }
        });
    }

    // ------------------------------------------------------------------ stand-ins

    private static void bodies(ServerLevel level, int now) {
        for (Entity e : level.getAllEntities()) {
            if (e == null || e instanceof Player || notAMod(e.getClass().getName()) || isAttacker(e.getClass())) {
                continue;
            }
            int[] look = KINDS().get().computeIfAbsent(OwnerClasses.plainName(e.getClass()), k -> new int[]{0, 0});
            if (look[0] >= LOOKS || e.tickCount < 2 || look[1] > now && look[1] - now < 400) {
                continue;
            }
            look[0]++;
            look[1] = now + 60 * look[0];
            if (CoreEraser.standsForCore(level, e)) {
                add(e.getClass().getName(), OwnerClasses.files(e.getClass()), "its boss is kept out of the world");
            }
        }
    }

    private static void add(String name, List<IModFile> files, String why) {
        Set<String> found = new HashSet<>();
        if (name != null) {
            found.add(start(name));
        }
        for (IModFile file : files) {
            for (ModFileScanData.ClassData c : file.getScanResult().getClasses()) {
                found.add(start(c.clazz().getClassName()));
            }
        }
        found.removeIf(p -> notAMod(p) || p.isEmpty());
        if (KNOWN().get().addAll(found)) {
            ASKED.clear();
        }
    }

    /** Up to three parts of the package, with the dot behind them. */
    private static String start(String name) {
        int end = -1;
        for (int i = 0, at; i < 3 && (at = name.indexOf('.', end + 1)) >= 0; i++) {
            end = at;
        }
        return name.substring(0, end + 1);
    }
}
