package com.hmbre.kill;

import com.hmbre.util.ModClasses;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;

import java.util.Set;
import java.util.Collections;
import java.util.HashSet;

public final class KillEngine {

    /** Classes the user has erased at least once (used to flag same-type respawns). */
    private static final long ERASED_TYPES_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(Collections.synchronizedSet(new HashSet<>()));

    private static com.hmbre.agent.Vault.Cell<Set<String>> ERASED_TYPES() {
        return new com.hmbre.agent.Vault.Cell<>(ERASED_TYPES_AT);
    }

    private static Set<String> erasedTypes() {
        return ERASED_TYPES().get();
    }

    /**
     * Simple-name mirror of {@link #ERASED_TYPES}. A mod's coremod may inject duplicate reference
     * classes whose package is randomized per launch (net.minecraft.&lt;random&gt;.C123), so a
     * full-name-only ban only works on the launches where the original class is the visible one.
     * Matching the simple name covers both variants - and it is what makes "cannot erase the boss
     * on some launches" disappear. Registration stays mod-private/boss oriented, so the simple
     * names in this set are unique obfuscated identifiers, never vanilla class names.
     */
    private static final long ERASED_SIMPLE_TYPES_AT =
            com.hmbre.agent.Vault.Cell.<Set<String>>lay(Collections.synchronizedSet(new HashSet<>()));

    private static com.hmbre.agent.Vault.Cell<Set<String>> ERASED_SIMPLE_TYPES() {
        return new com.hmbre.agent.Vault.Cell<>(ERASED_SIMPLE_TYPES_AT);
    }

    private static Set<String> erasedSimpleTypes() {
        return ERASED_SIMPLE_TYPES().get();
    }

    private static final ClassValue<String> SIMPLE_NAME = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            return com.hmbre.util.ModClasses.simpleKey(type);
        }
    };

    // isErasedType() is called for every entity every tick; Class#getName() allocates a string
    // each call, so the name is resolved once per loaded class and the set lookup stays cheap.
    private static final ClassValue<String> CLASS_NAME = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            return type.getName();
        }
    };

    public static void noteErasedType(Entity e) {
        if (com.hmbre.verify.GenericSparringMob.spared(e)) {
            return;
        }
        if (e == null) return;
        String name = CLASS_NAME.get(e.getClass());
        erasedTypes().add(name);
        erasedSimpleTypes().add(SIMPLE_NAME.get(e.getClass()));
        com.hmbre.verify.Seams.erased(e.getClass());
        // The agent refuses this class at the Forge-bypass insertion point too; without this
        // mirror a boss that respawns via PersistentEntitySectionManager.addNewEntityWithoutEvent
        // never fires EntityJoinLevelEvent and keeps coming back.
        com.hmbre.agent.BodyGuard.blockType(name);
        // BodyGuard also exists in the agent's own classloader; register there too so the injected
        // guards (which run from the agent copy) see the ban instead of an empty blocked set.
        try {
            Class<?> bridge = Class.forName("com.hmbre.agent.AgentBridge", true,
                    ClassLoader.getSystemClassLoader());
            bridge.getMethod("blockType", String.class).invoke(null, name);
            String simple = name.substring(name.lastIndexOf('.') + 1);
            int slash = simple.indexOf('/');
            if (slash >= 0) {
                simple = simple.substring(0, slash);
            }
            bridge.getMethod("blockType", String.class).invoke(null, simple);
        } catch (Throwable ignored) {
        }
    }

    /** The same for a kind that was ended when the game ran last, and of which there is no body yet. */
    public static void banType(String name) {
        erasedTypes().add(name);
        com.hmbre.agent.BodyGuard.blockType(name);
        try {
            Class.forName("com.hmbre.agent.AgentBridge", true, ClassLoader.getSystemClassLoader())
                    .getMethod("blockType", String.class).invoke(null, name);
        } catch (Throwable ignored) {
            // no agent
        }
    }

    /**
     * Un-erases a single class. Used by the sparring-dummy watchdog: if the player ever pressed K
     * on a dummy, its whole class became type-erased, which silently blocked every future dummy
     * (join-event cancel + agent block) and made revival look broken.
     */
    public static boolean clearErasedType(Class<?> type) {
        if (type == null) {
            return false;
        }
        String name = CLASS_NAME.get(type);
        boolean removed = erasedTypes().remove(name);
        erasedSimpleTypes().remove(SIMPLE_NAME.get(type));
        com.hmbre.verify.DeepErase.unban(type);
        com.hmbre.agent.BodyGuard.unblockType(name);
        return removed;
    }

    /**
     * An entity whose health is literally infinite is a boss that a mod resurrects/respawns by
     * design. Once such a body has been erased, keep erasing new instances of that class too
     * (this is what makes "erase the boss" stick). Ordinary mobs have finite health and are
     * unaffected, so a mod's progression gates keep working.
     */
    private static boolean isUnkillable(Entity e) {
        if (!(e instanceof LivingEntity living)) {
            return false;
        }
        return Float.isInfinite(living.getMaxHealth()) || Float.isInfinite(living.getHealth());
    }

    public static boolean isErasedType(Entity e) {
        return e != null && !(e instanceof com.hmbre.verify.GenericSparringMob m && m.selfDriven())
                && (erasedTypes().contains(CLASS_NAME.get(e.getClass()))
                || erasedSimpleTypes().contains(SIMPLE_NAME.get(e.getClass())));
    }

    public static boolean isErasedTypeName(String name) {
        return erasedTypes().contains(name);
    }

    /**
     * Shared pre-removal: registry + its items away + invulnerability off +
     * attribute destruction.
     */
    public static void prepareDeath(Entity target) {
        if (com.hmbre.verify.GenericSparringMob.spared(target)) {
            return;
        }
        // What moves the body goes first, or it makes a new one.
        BodyDrivers.release(target);
        if (target != null && isUnkillable(target)) {
            String name = target.getClass().getName();
            erasedTypes().add(name);
            com.hmbre.agent.BodyGuard.blockType(name);
        }
        DeathRegistry.add(target);
        strip(target);
        if (target instanceof LivingEntity living) {
            living.setInvulnerable(false);
            AttributeInstance maxHp = living.getAttribute(Attributes.MAX_HEALTH);
            if (maxHp != null) maxHp.setBaseValue(0.0D);
            living.setHealth(0.0F);
        }
    }

    /**
     * Some items make whoever holds them unkillable. What is about to be erased needs none of its
     * things; those of the game itself protect nobody. A player's stay: they are not HMB's to take away.
     */
    public static boolean strip(Entity target) {
        if (target instanceof Player || !(target instanceof LivingEntity living)
                || target.getClass().getName().startsWith("com.hmbre.")) {
            return false;
        }
        boolean any = false;
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            try {
                net.minecraft.world.item.ItemStack worn = living.getItemBySlot(slot);
                var name = worn.isEmpty() ? null
                        : net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(worn.getItem());
                if (name != null && !"minecraft".equals(name.getNamespace())) {
                    living.setItemSlot(slot, net.minecraft.world.item.ItemStack.EMPTY);
                    any = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return any;
    }

    private KillEngine() {}
}