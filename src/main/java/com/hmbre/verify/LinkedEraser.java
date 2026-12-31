package com.hmbre.verify;

import com.hmbre.util.StructuralSweep;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Linked erase: a proxy/visual body is only the front of the real boss. Follow the erased
 * entity's own instance fields (depth-limited) and kill what actually drives the fight:
 * <ul>
 *   <li>linked ENTITIES (a controller's body, a parent's second hitbox) are structurally erased
 *       and type-banned like the original target;</li>
 *   <li>linked CONTROLLER OBJECTS (plain objects that tick and can be ended, see
 *       {@link StructuralSweep#isController}) are told that it is over and purged from every
 *       static container so their manager never ticks them again.</li>
 * </ul>
 * Everything is matched by types and everyday verbs, never by mod or class names. This is what makes
 * "the proxy is gone but something keeps attacking" (a proxy-driven boss) actually die.
 */
public final class LinkedEraser {

    private static final int MAX_DEPTH = 2;
    private static final int MAX_NODES = 64;

    public static void eraseLinked(ServerLevel level, Entity root) {
        if (com.hmbre.verify.GenericSparringMob.spared(root)) {
            return;
        }
        if (level == null || root == null) {
            return;
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> queue = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        seen.add(root);
        queue.add(root);
        depths.add(0);
        while (!queue.isEmpty() && seen.size() < MAX_NODES) {
            Object node = queue.poll();
            int depth = depths.poll();
            if (depth > MAX_DEPTH) {
                continue;
            }
            for (Field f : instanceFields(node.getClass())) {
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(node);
                } catch (Throwable ignored) {
                    continue;
                }
                if (value == null || !seen.add(value)) {
                    continue;
                }
                if (value instanceof Entity e) {
                    if (e == root || e instanceof Player) {
                        continue;
                    }
                    try {
                        GenericOps.erase(level, e);
                        if (!e.getClass().getName().startsWith("com.hmbre.")) {
                            com.hmbre.kill.KillEngine.noteErasedType(e);
                            com.hmbre.level.SpawnBlocklist.add(e);
                        }
                    } catch (Throwable ignored) {
                    }
                    queue.add(e);
                    depths.add(depth + 1);
                } else if (isController(value)) {
                    killController(value, node, f);
                    queue.add(value);
                    depths.add(depth + 1);
                }
            }
        }
    }

    private static boolean isController(Object value) {
        if (value instanceof net.minecraft.world.level.Level) {
            return false;
        }
        return StructuralSweep.isController(value.getClass());
    }

    private static void killController(Object controller, Object owner, Field link) {
        String desc = controller.getClass().getName() + " (via "
                + owner.getClass().getSimpleName() + "#" + link.getName() + ")";
        StructuralSweep.endController(controller);
        int purged = StructuralSweep.purgeObjectStatics(controller);
    }

    private static Iterable<Field> instanceFields(Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Collections.addAll(out, c.getDeclaredFields());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private LinkedEraser() {}
}
