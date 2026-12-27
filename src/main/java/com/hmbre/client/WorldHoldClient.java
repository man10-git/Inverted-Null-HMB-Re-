package com.hmbre.client;

import com.hmbre.HmbRe;
import com.hmbre.defense.WorldHold;
import com.hmbre.util.LoadedClasses;
import com.hmbre.util.OwnerClasses;
import com.hmbre.util.RawReflect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * The visible half of {@link WorldHold}: a mod about to close the world covers it with a screen first.
 * Such a screen is held by a class that also keeps this server and the name of its save. It is taken
 * away and the plan with it, before anything is stopped.
 */
@Mod.EventBusSubscriber(modid = HmbRe.MODID, value = Dist.CLIENT)
public final class WorldHoldClient {

    private static Screen seen;

    private WorldHoldClient() {}

    @SubscribeEvent
    public static void onRender(TickEvent.RenderTickEvent event) {
        Minecraft mc = Minecraft.getInstance();
        Screen now = mc.screen;
        if (event.phase != TickEvent.Phase.START || now == seen) {
            return;
        }
        seen = now;
        IntegratedServer server = mc.getSingleplayerServer();
        if (now == null || mc.level == null || server == null || !LoadedClasses.isOfAMod(now.getClass())
                || !WorldHold.isHeld(server)) {
            return;
        }
        String save = WorldHold.saveName(server);
        Class<?>[] mod = OwnerClasses.of(now.getClass());
        for (Class<?> c : mod) {
            if (holds(c, now) && WorldHold.holdsPlan(c, server, save)) {
                // Only what is on this side: the order itself is met where the server stops. Were it
                // taken back here, it would be given anew at once, with another screen every time.
                WorldHold.dropPlans(server, save, new Class<?>[] {c});
                mc.setScreen(null);
                seen = null;
                return;
            }
        }
    }

    private static boolean holds(Class<?> c, Screen screen) {
        for (Field f : RawReflect.fields(c)) {
            try {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive() && f.get(null) == screen) {
                    return true;
                }
            } catch (Throwable ignored) {
                // not to be read
            }
        }
        return false;
    }

    public static boolean gameRuns() {
        return Minecraft.getInstance().isRunning();
    }

    public static boolean isScreen(Object o) {
        return o instanceof Screen;
    }

    /** After the world was kept open: the screen that was to hide its end. */
    public static void closeLater() {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.screen != null && mc.level != null && LoadedClasses.isOfAMod(mc.screen.getClass())) {
                mc.setScreen(null);
            }
        });
    }
}
