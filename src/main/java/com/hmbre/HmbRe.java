package com.hmbre;

import com.hmbre.agent.AutoAttacher;
import com.hmbre.config.HmbConfig;
import com.hmbre.item.HmbItems;
import com.hmbre.network.ModPackets;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * HMB-Re entry point.
 */
@Mod(HmbRe.MODID)
public final class HmbRe {
    public static final String MODID = "hmbre";

    // Before anything else of this mod is touched.
    static {
        SelfLoad.run(selfJarFromModList());
    }

    public HmbRe() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, HmbConfig.COMMON);
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, com.hmbre.config.HmbClientConfig.CLIENT);
        ModPackets.register();
        com.hmbre.item.HmbTab.register(FMLJavaModLoadingContext.get().getModEventBus());
        HmbItems.register(FMLJavaModLoadingContext.get().getModEventBus());
        // Inverted Null boss (entity + spawn egg).
        com.hmbre.nullboss.NullBoss.register(FMLJavaModLoadingContext.get().getModEventBus());
        com.hmbre.nullboss.NullEnchantments.register(FMLJavaModLoadingContext.get().getModEventBus());
        // No-JVM-arg mode: if -javaagent was not used, spawn the attach helper now. The
        // helper attaches this same jar via the Attach API (agentmain + retransform).
        // Pass the EXACT jar path from FML: under ModLauncher the code-source URI is a
        // union:/jar: SecureJar, so reflection-based self-location fails ("URI scheme is not
        // file"), which silently left production runs without the agent.
        java.io.File self = selfJarFromModList();
        com.hmbre.util.OwnFile.hold(self);
        AutoAttacher.maybeSpawn(self);
    }

    /**
     * The exact on-disk jar of this mod, via FML's own bookkeeping (works under SecureJar where
     * the code-source URI is {@code union:}/{@code jar:}). Returns null in a dev classpath run.
     */
    private static java.io.File selfJarFromModList() {
        try {
            net.minecraftforge.fml.ModList modList = net.minecraftforge.fml.ModList.get();
            if (modList == null) {
                return null;
            }
            net.minecraftforge.forgespi.language.IModFileInfo info =
                    modList.getModFileById(MODID);
            if (info == null || info.getFile() == null) {
                return null;
            }
            java.nio.file.Path p = info.getFile().getFilePath();
            if (p == null) {
                return null;
            }
            java.io.File f = p.toFile();
            return f.isFile() ? f : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}