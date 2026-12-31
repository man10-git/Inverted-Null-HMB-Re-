package com.hmbre.verify;

import com.hmbre.agent.Vault;
import com.hmbre.util.RawReflect;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.common.ForgeHooks;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The kinds of the self-driven bodies as they were registered. No body can be made any more once the
 * recipe in its type, its attributes or its entry in the registry is gone; all of that is an ordinary
 * object somewhere that anyone can empty. What is missing is put back before a body is made.
 */
public final class Kinds {

    private record Entry(Field field, Object value) {}

    private record Known(EntityType<?> type, List<Entry> entries, Map<Object, Object> attributes, Object supplier) {}

    private static final long KNOWN_AT = Vault.Cell.<Map<String, Known>>lay(new ConcurrentHashMap<>());

    private static Vault.Cell<Map<String, Known>> KNOWN() {
        return new Vault.Cell<>(KNOWN_AT);
    }

    private Kinds() {}

    /** Called once everything is registered. */
    public static void remember(EntityType<?> type) {
        List<Entry> entries = new ArrayList<>();
        for (Class<?> c = type.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : RawReflect.fields(c)) {
                try {
                    Object v = Modifier.isStatic(f.getModifiers()) ? null : f.get(type);
                    if (v != null) {
                        entries.add(new Entry(f, v));
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // stays as it is
                }
            }
        }
        Map<Object, Object> attributes = null;
        for (Field f : RawReflect.fields(ForgeHooks.class)) {
            try {
                if (Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())
                        && f.get(null) instanceof Map<?, ?> m && m.containsKey(type)) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> found = (Map<Object, Object>) m;
                    attributes = found;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // another map
            }
        }
        KNOWN().get().put(String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(type)),
                new Known(type, entries, attributes, attributes == null ? null : attributes.get(type)));
    }

    /** Puts back what is missing of this kind. */
    public static void mend(EntityType<?> type) {
        for (Known k : KNOWN().get().values()) {
            if (k.type != type) {
                continue;
            }
            for (Entry e : k.entries) {
                try {
                    if (!e.value.equals(e.field.get(type))) {
                        com.hmbre.util.ContainerRewrite.write(e.field, type, e.value);
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // cannot be read: cannot be put back
                }
            }
            if (k.supplier != null && k.attributes.get(type) != k.supplier) {
                k.attributes.put(type, k.supplier);
            }
        }
    }

    static EntityType<?> byId(String id) {
        ResourceLocation at = ResourceLocation.tryParse(id);
        EntityType<?> found = BuiltInRegistries.ENTITY_TYPE.containsKey(at) ? BuiltInRegistries.ENTITY_TYPE.get(at) : null;
        if (found == null) {
            Known k = KNOWN().get().get(id);
            found = k == null ? null : k.type;
        }
        return found;
    }

    /** A body of this kind, also when its recipe was taken away. */
    public static Entity make(EntityType<?> type, net.minecraft.world.level.Level level) {
        mend(type);
        return type.create(level);
    }
}
