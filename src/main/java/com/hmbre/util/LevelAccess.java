package com.hmbre.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * The one way to a level's entity manager.
 *
 * <p>Some mods scan every class that is loaded after them for a direct read of
 * {@code ServerLevel.entityManager} and empty the methods that contain one. That silently switched
 * the whole defence ledger off. Read through a method handle, no class of this mod contains such a
 * read. Never write {@code level.entityManager} anywhere else.</p>
 */
public final class LevelAccess {

    private static final MethodHandle MANAGER = find();

    private LevelAccess() {}

    private static MethodHandle find() {
        try {
            for (Field f : ServerLevel.class.getDeclaredFields()) {
                if (f.getType() == PersistentEntitySectionManager.class && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return MethodHandles.lookup().unreflectGetter(f).asType(
                            MethodType.methodType(PersistentEntitySectionManager.class, ServerLevel.class));
                }
            }
        } catch (Throwable t) {
            throw new IllegalStateException("entity manager not reachable", t);
        }
        throw new IllegalStateException("entity manager not found");
    }

    @SuppressWarnings("unchecked")
    public static PersistentEntitySectionManager<Entity> entities(ServerLevel level) {
        try {
            return (PersistentEntitySectionManager<Entity>) (PersistentEntitySectionManager<?>)
                    (PersistentEntitySectionManager) MANAGER.invokeExact(level);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
